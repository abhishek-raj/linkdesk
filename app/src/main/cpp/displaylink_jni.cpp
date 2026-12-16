// JNI bridge between dev.rajab.linkdesk.displaylink.DisplayLinkNative and DisplayLink Direct.
//
// LinkDesk drives every monitor of every attached adapter. Each monitor it uses is a Monitor,
// known to Kotlin by a slot number. SDK lifecycle calls (initialise, attach, detach, looking
// displays up, teardown) and the slot table are serialised by g_mutex; each monitor's own calls
// (power, show, settle) by its own mutex, so one slow monitor does not hold up the others.
// Lock order: g_mutex, then a monitor's mutex, then g_removalsMutex.
//
// Frames are sent from a private copy of each monitor's last frame (its shadow). Each new frame
// is compared with it tile by tile; only changed tiles are copied in and sent. Because the SDK
// reads from the shadow, a frame is not waited for when it is submitted, but just before the
// next one changes the shadow, so the adapter transmits while the app prepares the next frame.

#include <algorithm>
#include <android/bitmap.h>
#include <atomic>
#include <android/log.h>
#include <cstdlib>
#include <cstring>
#include <dlsdk/dlsdk.h>
#include <jni.h>
#include <map>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "tile_diff.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LinkDeskDisplayLink", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "LinkDeskDisplayLink", __VA_ARGS__)

namespace {

constexpr size_t kShadowAlignment = 64;
constexpr uint32_t kPowerOffWaitMs = 1000;

struct Shadow {
  uint8_t* pixels = nullptr;
  size_t stride = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  // False until it holds a frame that the display also shows.
  bool valid = false;
};

// Removal counts per display id and per device id. The hotplug callback runs on an SDK thread and
// must not take g_mutex or a monitor's mutex (SDK calls made under them may wait for it), so it
// only counts removals here. A monitor remembers the counts from when it was looked up; once
// they move on, its handle is never used again.
std::mutex g_removalsMutex;
std::map<std::string, uint64_t> g_displayRemovals;
std::map<std::string, uint64_t> g_deviceRemovals;
// Every removal, to notice one that happened while displays were being looked up.
std::atomic<uint64_t> g_allRemovals{0};

struct Removals {
  uint64_t display = 0;
  uint64_t device = 0;

  bool operator!=(const Removals& other) const { return display != other.display || device != other.device; }
};

Removals removalsFor(const std::string& displayId, const std::string& deviceId)
{
  std::lock_guard<std::mutex> lock(g_removalsMutex);
  Removals removals;
  auto display = g_displayRemovals.find(displayId);
  if (display != g_displayRemovals.end()) removals.display = display->second;
  auto device = g_deviceRemovals.find(deviceId);
  if (device != g_deviceRemovals.end()) removals.device = device->second;
  return removals;
}

struct Monitor {
  std::string id;
  std::string deviceId;
  dlsdk_display_handle display = nullptr;
  Removals removalsBefore;

  // Guards everything below.
  std::mutex mutex;
  // Set once the handle must not be used again: removed, detached or closed.
  bool gone = false;
  bool poweredOn = false;
  dlsdk_rect size{0, 0};
  Shadow shadow;
  linkdesk::TileDiff tiles;
  std::vector<linkdesk::Region> regions;
  // A shown frame has not been waited for yet.
  bool showPending = false;
  // The adapter dropped the last frame, so the next one must be sent whole.
  bool resendWhole = false;

  ~Monitor() { std::free(shadow.pixels); }
};

std::mutex g_mutex;
bool g_initialised = false;
std::map<jint, std::shared_ptr<Monitor>> g_monitors;
jint g_nextSlot = 1;

JavaVM* g_vm = nullptr;
jclass g_nativeClass = nullptr;
jmethodID g_onHotplug = nullptr;
dlsdk_hotplug_callback_handle g_hotplugHandle = nullptr;

// Counters for diagnostics, summed over all monitors.
struct FrameStats {
  std::atomic<int64_t> submitted{0};
  std::atomic<int64_t> unchanged{0};
  std::atomic<int64_t> whole{0};
  std::atomic<int64_t> partial{0};
  std::atomic<int64_t> changedPixels{0};
  std::atomic<int64_t> dropped{0};
} g_stats;

void freeShadow(Monitor& monitor)
{
  std::free(monitor.shadow.pixels);
  monitor.shadow = Shadow{};
}

bool ensureShadow(Monitor& monitor, uint32_t width, uint32_t height)
{
  Shadow& shadow = monitor.shadow;
  if (shadow.pixels != nullptr && shadow.width == width && shadow.height == height) return true;
  freeShadow(monitor);
  // 64-byte aligned rows, as the SDK prefers.
  const size_t stride = (width * linkdesk::TileDiff::kBytesPerPixel + kShadowAlignment - 1) /
                        kShadowAlignment * kShadowAlignment;
  void* pixels = std::aligned_alloc(kShadowAlignment, stride * height);
  if (pixels == nullptr) return false;
  shadow.pixels = static_cast<uint8_t*>(pixels);
  shadow.stride = stride;
  shadow.width = width;
  shadow.height = height;
  monitor.tiles.reset(width, height);
  return true;
}

// Under the monitor's mutex, before its handle is used. Returns true if it must not be used.
bool goneLocked(Monitor& monitor)
{
  if (monitor.gone) return true;
  if (!(removalsFor(monitor.id, monitor.deviceId) != monitor.removalsBefore)) return false;
  // Removed: not even powered off or waited for; a frame still pending is abandoned with it.
  monitor.gone = true;
  monitor.poweredOn = false;
  monitor.showPending = false;
  monitor.resendWhole = false;
  monitor.shadow.valid = false;
  monitor.size = {0, 0};
  return true;
}

void powerOffLocked(Monitor& monitor)
{
  if (!goneLocked(monitor) && monitor.poweredOn) {
    // The SDK may still be reading the shadow; powering off ends that before it changes.
    if (monitor.showPending) dlsdk_display_wait_on_show_for(monitor.display, kPowerOffWaitMs);
    dlsdk_display_power_off(monitor.display);
  }
  monitor.poweredOn = false;
  monitor.showPending = false;
  monitor.resendWhole = false;
  monitor.shadow.valid = false;
}

void closeLocked(Monitor& monitor)
{
  powerOffLocked(monitor);
  monitor.gone = true;
  monitor.size = {0, 0};
  freeShadow(monitor);
}

std::shared_ptr<Monitor> monitorFor(jint slot)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  auto found = g_monitors.find(slot);
  return found == g_monitors.end() ? nullptr : found->second;
}

// Waits for the previously shown frame. A dropped frame is not an error: the next one is sent
// whole from the shadow, which already holds everything it contained. After a timeout the SDK
// may still be reading the shadow, so the frame stays pending and the shadow must not change.
dlsdk_status finishPendingShowLocked(Monitor& monitor, uint32_t timeoutMs)
{
  if (!monitor.showPending) return DLSDK_SUCCESS;
  const dlsdk_status status = dlsdk_display_wait_on_show_for(monitor.display, timeoutMs);
  if (status == DLSDK_TIMEOUT) return status;
  monitor.showPending = false;
  if (status == DLSDK_BUSY) {
    ++g_stats.dropped;
    monitor.resendWhole = true;
    return DLSDK_SUCCESS;
  }
  return status;
}

// Calls an SDK "fill this array, or tell me how big it must be" function until it fits.
template <typename Handle, typename Fn>
std::vector<Handle> listHandles(Fn&& fill)
{
  unsigned int count = 0;
  if (fill(nullptr, &count) != DLSDK_SUCCESS && count == 0) return {};
  std::vector<Handle> handles(count);
  dlsdk_status status = DLSDK_NOT_ENOUGH_SPACE;
  while (!handles.empty() && status == DLSDK_NOT_ENOUGH_SPACE) {
    count = static_cast<unsigned int>(handles.size());
    status = fill(handles.data(), &count);
    if (status == DLSDK_NOT_ENOUGH_SPACE) handles.resize(count);
  }
  if (status != DLSDK_SUCCESS) return {};
  handles.resize(count);
  return handles;
}

std::vector<dlsdk_display_handle> displaysOf(dlsdk_device_handle device)
{
  return listHandles<dlsdk_display_handle>([device](dlsdk_display_handle* out, unsigned int* count) {
    return dlsdk_device_get_displays(device, out, count);
  });
}

std::string orEmpty(const char* text) { return text != nullptr ? text : ""; }

// Calls `visit(device, deviceId, display, displayId)` for every connected display. Under g_mutex.
template <typename Visit>
void forEachDisplayLocked(Visit&& visit)
{
  for (dlsdk_device_handle device : listHandles<dlsdk_device_handle>(dlsdk_get_devices)) {
    if (device == nullptr) continue;
    const std::string deviceId = orEmpty(dlsdk_device_id(device));
    for (dlsdk_display_handle display : displaysOf(device)) {
      if (display != nullptr) visit(device, deviceId, display, orEmpty(dlsdk_display_id(display)));
    }
  }
}

void onHotplug(dlsdk_hotplug_event_data* data, void*)
{
  if (data == nullptr) return;
  const std::string displayId = orEmpty(data->display_id);
  const std::string deviceId = orEmpty(data->device_id);
  // Removing a device invalidates its displays without a removal event for each.
  if (data->event == DLSDK_HOTPLUG_EVENT_DEVICE_REMOVED || data->event == DLSDK_HOTPLUG_EVENT_DISPLAY_REMOVED) {
    // Together, so a look-up that sees the new count also sees the total move on.
    std::lock_guard<std::mutex> lock(g_removalsMutex);
    if (data->event == DLSDK_HOTPLUG_EVENT_DEVICE_REMOVED) {
      ++g_deviceRemovals[deviceId];
    } else {
      ++g_displayRemovals[displayId];
    }
    g_allRemovals.fetch_add(1);
  }
  if (g_vm == nullptr || g_onHotplug == nullptr) return;
  JNIEnv* env = nullptr;
  if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK &&
      g_vm->AttachCurrentThreadAsDaemon(&env, nullptr) != JNI_OK) {
    return;
  }
  const bool forDisplay = data->event == DLSDK_HOTPLUG_EVENT_DISPLAY_ARRIVED ||
                          data->event == DLSDK_HOTPLUG_EVENT_DISPLAY_REMOVED;
  jstring id = env->NewStringUTF((forDisplay ? displayId : deviceId).c_str());
  env->CallStaticVoidMethod(g_nativeClass, g_onHotplug, static_cast<jint>(data->event), id);
  if (env->ExceptionCheck()) env->ExceptionClear();
  if (id != nullptr) env->DeleteLocalRef(id);
}

// Closes every monitor, or those of the device whose USB serial number is `serial`. Under g_mutex.
void closeMonitorsLocked(const std::string& serial)
{
  const std::string suffix = "-" + serial;
  for (auto it = g_monitors.begin(); it != g_monitors.end();) {
    Monitor& monitor = *it->second;
    const bool ofDevice = serial.empty() ||
                          (monitor.deviceId.size() >= suffix.size() &&
                           monitor.deviceId.compare(monitor.deviceId.size() - suffix.size(), suffix.size(), suffix) == 0);
    if (!ofDevice) {
      ++it;
      continue;
    }
    std::lock_guard<std::mutex> lock(monitor.mutex);
    closeLocked(monitor);
    it = g_monitors.erase(it);
  }
}

jintArray toIntArray(JNIEnv* env, const std::vector<jint>& values)
{
  jintArray array = env->NewIntArray(static_cast<jsize>(values.size()));
  if (array != nullptr) env->SetIntArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
  return array;
}

std::string toString(JNIEnv* env, jstring text)
{
  if (text == nullptr) return {};
  const char* chars = env->GetStringUTFChars(text, nullptr);
  if (chars == nullptr) return {};
  std::string result(chars);
  env->ReleaseStringUTFChars(text, chars);
  return result;
}

}  // namespace

extern "C" {

JNIEXPORT jint JNI_OnLoad(JavaVM* vm, void*)
{
  JNIEnv* env = nullptr;
  if (vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return JNI_ERR;
  jclass nativeClass = env->FindClass("dev/rajab/linkdesk/displaylink/DisplayLinkNative");
  if (nativeClass == nullptr) return JNI_ERR;
  g_nativeClass = static_cast<jclass>(env->NewGlobalRef(nativeClass));
  g_onHotplug = env->GetStaticMethodID(nativeClass, "onHotplug", "(ILjava/lang/String;)V");
  if (g_onHotplug == nullptr) {
    env->ExceptionClear();
    LOGW("DisplayLinkNative.onHotplug not found; monitors are only found by polling");
  }
  g_vm = vm;
  return JNI_VERSION_1_6;
}

JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeInitialise(JNIEnv* env, jobject, jstring home)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (g_initialised) return DLSDK_SUCCESS;

  // The SDK keeps a settings file in $HOME, which app processes do not have.
  const std::string homePath = toString(env, home);
  if (homePath.empty()) return DLSDK_INVALID_ARGS;
  setenv("HOME", homePath.c_str(), 1);
  setenv("TMPDIR", homePath.c_str(), 0);

  dlsdk_config config;
  DLSDK_CONFIG_INIT(&config);
  // Apps cannot scan the USB bus; devices come from UsbManager through attach().
  config.flags = DLSDK_CONFIG_FLAG_EXTERNAL_USB_DEVICES;
  // Never flash adapter firmware.
  config.firmwarePath = nullptr;
  const dlsdk_status status = dlsdk_initialise_with_config(&config);
  if (status == DLSDK_SUCCESS) {
    g_initialised = true;
    LOGI("DisplayLink Direct %s initialised", dlsdk_version());
    if (dlsdk_register_hotplug_callback(onHotplug, nullptr, &g_hotplugHandle) != DLSDK_SUCCESS) {
      g_hotplugHandle = nullptr;
      LOGW("Hotplug events unavailable; monitors are only found by polling");
    }
  } else {
    LOGW("dlsdk_initialise_with_config failed: %d", status);
  }
  return status;
}

JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeAttach(JNIEnv*, jobject, jint fd, jint bus,
                                                                    jint address)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return DLSDK_UNSUCCESSFUL;
  dlsdk_usb_device_params params;
  DLSDK_USB_DEVICE_PARAMS_INIT(&params, fd, bus, address);
  const dlsdk_status status = dlsdk_usb_attach_device(&params);
  LOGI("Attach bus %d address %d -> %d", bus, address, status);
  return status;
}

// Detaching invalidates every handle of the device, so its monitors are closed first. They are
// found by the adapter's USB serial number, which DisplayLink's device ids end with; without one,
// every monitor is closed.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDetach(JNIEnv* env, jobject, jint bus, jint address,
                                                                    jstring serial)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return DLSDK_UNSUCCESSFUL;
  closeMonitorsLocked(toString(env, serial));
  const dlsdk_status status = dlsdk_usb_detach_device(static_cast<uint16_t>(bus), static_cast<uint16_t>(address));
  LOGI("Detach bus %d address %d -> %d", bus, address, status);
  return status;
}

// The ids of all connected displays, on every attached adapter.
JNIEXPORT jobjectArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeListDisplays(JNIEnv* env, jobject)
{
  std::vector<std::string> ids;
  {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_initialised) {
      forEachDisplayLocked([&ids](dlsdk_device_handle, const std::string&, dlsdk_display_handle,
                                  const std::string& displayId) {
        if (!displayId.empty()) ids.push_back(displayId);
      });
    }
  }
  jclass stringClass = env->FindClass("java/lang/String");
  if (stringClass == nullptr) return nullptr;
  jobjectArray array = env->NewObjectArray(static_cast<jsize>(ids.size()), stringClass, nullptr);
  if (array == nullptr) return nullptr;
  for (size_t i = 0; i < ids.size(); ++i) {
    jstring id = env->NewStringUTF(ids[i].c_str());
    if (id == nullptr) return nullptr;
    env->SetObjectArrayElement(array, static_cast<jsize>(i), id);
    env->DeleteLocalRef(id);
  }
  return array;
}

// Looks the display with this id up, without powering it on. Returns its slot, or 0 if it is not
// connected (or was removed while being looked up).
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeOpenDisplay(JNIEnv* env, jobject, jstring displayId)
{
  const std::string id = toString(env, displayId);
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised || id.empty()) return 0;
  for (auto& [slot, monitor] : g_monitors) {
    if (monitor->id != id) continue;
    std::lock_guard<std::mutex> monitorLock(monitor->mutex);
    if (!goneLocked(*monitor)) return slot;
  }
  const uint64_t removalsBefore = g_allRemovals.load();
  auto monitor = std::make_shared<Monitor>();
  forEachDisplayLocked([&](dlsdk_device_handle, const std::string& deviceId, dlsdk_display_handle display,
                           const std::string& foundId) {
    if (monitor->display != nullptr || foundId != id) return;
    monitor->display = display;
    monitor->deviceId = deviceId;
  });
  if (monitor->display == nullptr || g_allRemovals.load() != removalsBefore) return 0;
  monitor->id = id;
  monitor->removalsBefore = removalsFor(id, monitor->deviceId);
  // Removed between the look-up and reading the counts.
  if (g_allRemovals.load() != removalsBefore) return 0;
  const jint slot = g_nextSlot++;
  g_monitors[slot] = monitor;
  return slot;
}

// The display's EDID (its make, model, serial number and modes), or null if it is gone.
JNIEXPORT jbyteArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDisplayEdid(JNIEnv* env, jobject, jint slot)
{
  std::shared_ptr<Monitor> monitor = monitorFor(slot);
  if (monitor == nullptr) return nullptr;
  std::vector<uint8_t> edid;
  {
    std::lock_guard<std::mutex> lock(monitor->mutex);
    if (goneLocked(*monitor)) return nullptr;
    uint32_t length = 0;
    if (dlsdk_display_edid(monitor->display, nullptr, &length) != DLSDK_SUCCESS || length == 0) return nullptr;
    edid.resize(length);
    if (dlsdk_display_edid(monitor->display, edid.data(), &length) != DLSDK_SUCCESS) return nullptr;
    edid.resize(std::min<size_t>(length, edid.size()));
  }
  jbyteArray array = env->NewByteArray(static_cast<jsize>(edid.size()));
  if (array != nullptr) {
    env->SetByteArrayRegion(array, 0, static_cast<jsize>(edid.size()), reinterpret_cast<const jbyte*>(edid.data()));
  }
  return array;
}

// Powers the display off and forgets it; its slot is not valid afterwards.
JNIEXPORT void JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeCloseDisplay(JNIEnv*, jobject, jint slot)
{
  std::shared_ptr<Monitor> monitor;
  {
    std::lock_guard<std::mutex> lock(g_mutex);
    auto found = g_monitors.find(slot);
    if (found == g_monitors.end()) return;
    monitor = found->second;
    g_monitors.erase(found);
  }
  // Without g_mutex: powering off may wait for a frame, and the other monitors' frames must not.
  // Threads still holding the monitor see it gone. Detaching, which closes monitors under
  // g_mutex, runs on the same thread as this, so it never overlaps.
  std::lock_guard<std::mutex> monitorLock(monitor->mutex);
  closeLocked(*monitor);
}

// {preferredWidth, preferredHeight, preferredHz, width1, height1, hz1, ...}, or null if the display
// is gone.
JNIEXPORT jintArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDisplayModes(JNIEnv* env, jobject, jint slot)
{
  std::shared_ptr<Monitor> monitor = monitorFor(slot);
  if (monitor == nullptr) return nullptr;
  std::lock_guard<std::mutex> lock(monitor->mutex);
  if (goneLocked(*monitor)) return nullptr;

  dlsdk_display_mode preferred{};
  if (dlsdk_display_preferred_mode(monitor->display, &preferred) != DLSDK_SUCCESS) return nullptr;
  unsigned int count = 0;
  std::vector<dlsdk_display_mode> modes;
  if (dlsdk_display_modes(monitor->display, nullptr, &count) == DLSDK_SUCCESS && count > 0) {
    modes.resize(count);
    if (dlsdk_display_modes(monitor->display, modes.data(), &count) == DLSDK_SUCCESS) {
      modes.resize(count);
    } else {
      modes.clear();
    }
  }

  std::vector<jint> result;
  result.reserve(3 * (modes.size() + 1));
  auto append = [&result](const dlsdk_display_mode& mode) {
    result.push_back(static_cast<jint>(mode.resolution.width));
    result.push_back(static_cast<jint>(mode.resolution.height));
    result.push_back(static_cast<jint>(mode.refreshRateHz));
  };
  append(preferred);
  for (const dlsdk_display_mode& mode : modes) append(mode);
  return toIntArray(env, result);
}

// Powers the display on in the given mode, switching it if it is on already. Returns
// {width, height}, or null on failure.
JNIEXPORT jintArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativePowerOn(JNIEnv* env, jobject, jint slot, jint width,
                                                                     jint height, jint refreshHz)
{
  std::shared_ptr<Monitor> monitor = monitorFor(slot);
  if (monitor == nullptr) return nullptr;
  std::lock_guard<std::mutex> lock(monitor->mutex);
  powerOffLocked(*monitor);
  if (goneLocked(*monitor)) return nullptr;
  // The new mode starts blank: its first frame is sent whole.

  dlsdk_display_mode mode{};
  mode.resolution.width = static_cast<unsigned int>(width);
  mode.resolution.height = static_cast<unsigned int>(height);
  mode.refreshRateHz = static_cast<unsigned int>(refreshHz);
  dlsdk_display_power_on_options options;
  DLSDK_DISPLAY_POWER_ON_OPTIONS_INIT(&options);
  options.mode = &mode;
  const dlsdk_status status = dlsdk_display_power_on_with_options(monitor->display, &options);
  if (status != DLSDK_SUCCESS) {
    LOGW("Power on %s at %dx%d@%d failed: %d", monitor->id.c_str(), width, height, refreshHz, status);
    return nullptr;
  }
  monitor->poweredOn = true;
  monitor->size = dlsdk_display_size(monitor->display);
  LOGI("Display %s on at %ux%u", monitor->id.c_str(), monitor->size.width, monitor->size.height);
  return toIntArray(env, {static_cast<jint>(monitor->size.width), static_cast<jint>(monitor->size.height)});
}

// Sends one RGBA_8888 bitmap, which must match the display size. Only the parts that differ from
// the previous frame are sent; `forceWhole` sends everything. `changed`, if not null, holds
// (x, y, width, height) quads that cover every change, which limits the comparison to them.
// Returns the status of submitting this frame, or of the previous frame if that failed.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeShow(JNIEnv* env, jobject, jint slot, jobject bitmap,
                                                                  jintArray changed, jboolean forceWhole,
                                                                  jint timeoutMs)
{
  std::vector<linkdesk::Region> areas;
  if (changed != nullptr) {
    const jsize length = env->GetArrayLength(changed);
    if (length % 4 != 0) return DLSDK_INVALID_ARGS;
    std::vector<jint> values(static_cast<size_t>(length));
    env->GetIntArrayRegion(changed, 0, length, values.data());
    for (size_t i = 0; i < values.size(); i += 4) {
      if (values[i] < 0 || values[i + 1] < 0 || values[i + 2] <= 0 || values[i + 3] <= 0) continue;
      areas.push_back({static_cast<uint32_t>(values[i]), static_cast<uint32_t>(values[i + 1]),
                       static_cast<uint32_t>(values[i + 2]), static_cast<uint32_t>(values[i + 3])});
    }
    // Nothing valid changed; there is nothing to show.
    if (areas.empty() && !forceWhole) return DLSDK_SUCCESS;
  }

  AndroidBitmapInfo info;
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
    return DLSDK_INVALID_ARGS;
  }

  std::shared_ptr<Monitor> found = monitorFor(slot);
  if (found == nullptr) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  Monitor& monitor = *found;
  std::lock_guard<std::mutex> lock(monitor.mutex);
  if (goneLocked(monitor) || !monitor.poweredOn) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  if (info.width != monitor.size.width || info.height != monitor.size.height) return DLSDK_INVALID_ARGS;

  dlsdk_status status = finishPendingShowLocked(monitor, static_cast<uint32_t>(timeoutMs));
  if (status != DLSDK_SUCCESS) {
    // After a timeout the shadow still matches the frame in flight, so it stays valid.
    if (status != DLSDK_TIMEOUT) monitor.shadow.valid = false;
    return status;
  }
  if (!ensureShadow(monitor, info.width, info.height)) return DLSDK_UNSUCCESSFUL;
  Shadow& shadow = monitor.shadow;

  void* pixels = nullptr;
  if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
    return DLSDK_INVALID_ARGS;
  }
  const auto* frame = static_cast<const uint8_t*>(pixels);
  bool whole = forceWhole || !shadow.valid || monitor.resendWhole;
  if (whole) {
    const size_t rowBytes = info.width * linkdesk::TileDiff::kBytesPerPixel;
    for (uint32_t y = 0; y < info.height; ++y) {
      std::memcpy(shadow.pixels + y * shadow.stride, frame + y * info.stride, rowBytes);
    }
  } else {
    if (areas.empty()) areas.push_back({0, 0, info.width, info.height});
    for (const linkdesk::Region& area : areas) {
      monitor.tiles.compare(frame, info.stride, shadow.pixels, shadow.stride, area);
    }
    whole = !monitor.tiles.takeRegions(DLSDK_MAX_DIRTY_RECTS, monitor.regions);
  }
  AndroidBitmap_unlockPixels(env, bitmap);

  if (!whole && monitor.regions.empty()) {
    ++g_stats.unchanged;
    return DLSDK_SUCCESS;
  }

  std::vector<dlsdk_dirty_rect> dirty;
  if (!whole) {
    dirty.reserve(monitor.regions.size());
    for (const linkdesk::Region& region : monitor.regions) {
      dirty.push_back({region.x, region.y, region.width, region.height});
      g_stats.changedPixels += static_cast<int64_t>(region.width) * region.height;
    }
  } else {
    g_stats.changedPixels += static_cast<int64_t>(info.width) * info.height;
  }

  dlsdk_frame shown;
  // Android's RGBA_8888 is laid out in memory as R, G, B, A, which is DisplayLink's XBGR.
  DLSDK_FRAME_INIT(&shown, DLSDK_PIXEL_FORMAT_XBGR, shadow.pixels, static_cast<uint32_t>(shadow.stride * shadow.height));
  shown.stride = static_cast<uint32_t>(shadow.stride);
  if (!dirty.empty()) {
    shown.dirtyRects = dirty.data();
    shown.dirtyRectCount = static_cast<uint32_t>(dirty.size());
  }
  status = dlsdk_display_show(monitor.display, &shown);
  ++g_stats.submitted;
  if (status == DLSDK_SUCCESS) {
    monitor.showPending = true;
    shadow.valid = true;
    monitor.resendWhole = false;
    ++(whole ? g_stats.whole : g_stats.partial);
  } else {
    // The display no longer matches the shadow.
    shadow.valid = false;
  }
  return status;
}

// Waits for the display's last submitted frame and, if the adapter dropped it, sends the whole
// shadow again and waits for that too, a few times at most. Called when frames stop arriving, so
// a dropped last frame does not stay missing.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeSettle(JNIEnv*, jobject, jint slot, jint timeoutMs)
{
  constexpr int kMaxResends = 3;
  std::shared_ptr<Monitor> found = monitorFor(slot);
  if (found == nullptr) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  Monitor& monitor = *found;
  std::lock_guard<std::mutex> lock(monitor.mutex);
  if (goneLocked(monitor) || !monitor.poweredOn) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  Shadow& shadow = monitor.shadow;
  for (int resend = 0;; ++resend) {
    dlsdk_status status = finishPendingShowLocked(monitor, static_cast<uint32_t>(timeoutMs));
    if (status != DLSDK_SUCCESS) {
      if (status != DLSDK_TIMEOUT) shadow.valid = false;
      return status;
    }
    if (!monitor.resendWhole || !shadow.valid) return DLSDK_SUCCESS;
    // Still dropped after several tries; the next frame or settle sends it whole again.
    if (resend == kMaxResends) return DLSDK_BUSY;
    dlsdk_frame shown;
    DLSDK_FRAME_INIT(&shown, DLSDK_PIXEL_FORMAT_XBGR, shadow.pixels,
                     static_cast<uint32_t>(shadow.stride * shadow.height));
    shown.stride = static_cast<uint32_t>(shadow.stride);
    status = dlsdk_display_show(monitor.display, &shown);
    ++g_stats.submitted;
    if (status != DLSDK_SUCCESS) {
      shadow.valid = false;
      return status;
    }
    monitor.showPending = true;
    monitor.resendWhole = false;
    ++g_stats.whole;
    g_stats.changedPixels += static_cast<int64_t>(shadow.width) * shadow.height;
  }
}

// What the SDK sees, for diagnostics: each device's id, firmware version and monitors.
JNIEXPORT jstring JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDescribeDevices(JNIEnv* env, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return env->NewStringUTF("not initialised");
  std::string description;
  for (dlsdk_device_handle device : listHandles<dlsdk_device_handle>(dlsdk_get_devices)) {
    if (device == nullptr) continue;
    if (!description.empty()) description += "; ";
    description += orEmpty(dlsdk_device_id(device));
    description += " firmware ";
    const char* firmware = dlsdk_device_firmware_version(device);
    description += firmware != nullptr ? firmware : "unknown";
    description += ", monitors " + std::to_string(displaysOf(device).size());
  }
  return env->NewStringUTF(description.empty() ? "no devices" : description.c_str());
}

// {submitted, unchanged, whole, partial, changed pixels, dropped by the adapter}, for all monitors.
JNIEXPORT jlongArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeFrameStats(JNIEnv* env, jobject)
{
  const jlong values[] = {g_stats.submitted.load(), g_stats.unchanged.load(),     g_stats.whole.load(),
                          g_stats.partial.load(),   g_stats.changedPixels.load(), g_stats.dropped.load()};
  jlongArray array = env->NewLongArray(6);
  if (array != nullptr) env->SetLongArrayRegion(array, 0, 6, values);
  return array;
}

JNIEXPORT void JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeTeardown(JNIEnv*, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return;
  closeMonitorsLocked("");
  // Blocks until a running callback returns; the callback never takes g_mutex.
  if (g_hotplugHandle != nullptr) dlsdk_unregister_hotplug_callback(g_hotplugHandle);
  g_hotplugHandle = nullptr;
  dlsdk_teardown();
  g_initialised = false;
}

}  // extern "C"
