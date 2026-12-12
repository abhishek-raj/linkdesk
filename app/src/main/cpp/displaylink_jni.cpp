// JNI bridge between dev.rajab.linkdesk.displaylink.DisplayLinkNative and DisplayLink Direct.
//
// All SDK calls are serialised by one mutex. The active display handle is cleared before its USB
// device is detached, so a frame is never shown on an invalidated handle.
//
// Frames are sent from a private copy of the last frame (the shadow). Each new frame is compared
// with it tile by tile; only changed tiles are copied in and sent. Because the SDK reads from
// the shadow, a frame is not waited for when it is submitted, but just before the next one
// changes the shadow, so the adapter transmits while the app prepares the next frame.

#include <android/bitmap.h>
#include <atomic>
#include <android/log.h>
#include <cstdlib>
#include <cstring>
#include <dlsdk/dlsdk.h>
#include <jni.h>
#include <mutex>
#include <string>
#include <vector>

#include "tile_diff.h"

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LinkDeskDisplayLink", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "LinkDeskDisplayLink", __VA_ARGS__)

namespace {

std::mutex g_mutex;
bool g_initialised = false;
// The display picked by findDisplay(); powered on and shown on once powerOn() succeeds.
dlsdk_display_handle g_display = nullptr;
bool g_poweredOn = false;
dlsdk_rect g_size{0, 0};

// Hotplug events go to DisplayLinkNative.onHotplug(event). The callback runs on an SDK thread and
// must not take g_mutex (SDK calls made under it may wait for the callback), so it only counts
// removals that may concern the current display. Each display remembers the count from before
// it was looked up; if the count has moved on, locked functions forget the display without
// using its handle again. An unrelated removal at worst makes LinkDesk look the display up again.
JavaVM* g_vm = nullptr;
jclass g_nativeClass = nullptr;
jmethodID g_onHotplug = nullptr;
dlsdk_hotplug_callback_handle g_hotplugHandle = nullptr;
std::atomic<dlsdk_display_handle> g_currentDisplay{nullptr};
std::atomic<uint64_t> g_removals{0};
uint64_t g_removalsBeforeDisplay = 0;

// Must run under g_mutex; the only place g_display changes. `removalsBefore` is g_removals as
// read before the display was looked up.
void setDisplayLocked(dlsdk_display_handle display, uint64_t removalsBefore = 0)
{
  g_display = display;
  g_currentDisplay.store(display);
  g_removalsBeforeDisplay = removalsBefore;
}

struct Shadow {
  uint8_t* pixels = nullptr;
  size_t stride = 0;
  uint32_t width = 0;
  uint32_t height = 0;
  // False until it holds a frame that the display also shows.
  bool valid = false;
};
Shadow g_shadow;
linkdesk::TileDiff g_tiles;
std::vector<linkdesk::Region> g_regions;
// A shown frame has not been waited for yet.
bool g_showPending = false;
// The adapter dropped the last frame, so the next one must be sent whole.
bool g_resendWhole = false;

// Counters for diagnostics.
struct FrameStats {
  int64_t submitted = 0;
  int64_t unchanged = 0;
  int64_t whole = 0;
  int64_t partial = 0;
  int64_t changedPixels = 0;
  int64_t dropped = 0;
} g_stats;

constexpr size_t kShadowAlignment = 64;

void freeShadow()
{
  std::free(g_shadow.pixels);
  g_shadow = Shadow{};
}

bool ensureShadow(uint32_t width, uint32_t height)
{
  if (g_shadow.pixels != nullptr && g_shadow.width == width && g_shadow.height == height) return true;
  freeShadow();
  // 64-byte aligned rows, as the SDK prefers.
  const size_t stride = (width * linkdesk::TileDiff::kBytesPerPixel + kShadowAlignment - 1) /
                        kShadowAlignment * kShadowAlignment;
  void* pixels = std::aligned_alloc(kShadowAlignment, stride * height);
  if (pixels == nullptr) return false;
  g_shadow.pixels = static_cast<uint8_t*>(pixels);
  g_shadow.stride = stride;
  g_shadow.width = width;
  g_shadow.height = height;
  g_tiles.reset(width, height);
  return true;
}

// Waits for the previously shown frame. A dropped frame is not an error: the next one is sent
// whole from the shadow, which already holds everything it contained. After a timeout the SDK
// may still be reading the shadow, so the frame stays pending and the shadow must not change.
dlsdk_status finishPendingShowLocked(uint32_t timeoutMs)
{
  if (!g_showPending) return DLSDK_SUCCESS;
  const dlsdk_status status = dlsdk_display_wait_on_show_for(g_display, timeoutMs);
  if (status == DLSDK_TIMEOUT) return status;
  g_showPending = false;
  if (status == DLSDK_BUSY) {
    ++g_stats.dropped;
    g_resendWhole = true;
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

dlsdk_display_handle firstDisplay()
{
  for (dlsdk_device_handle device : listHandles<dlsdk_device_handle>(dlsdk_get_devices)) {
    auto displays = listHandles<dlsdk_display_handle>(
        [device](dlsdk_display_handle* out, unsigned int* count) {
          return dlsdk_device_get_displays(device, out, count);
        });
    for (dlsdk_display_handle display : displays) {
      if (display != nullptr) return display;
    }
  }
  return nullptr;
}

// Must run under g_mutex before g_display is used.
void forgetRemovedDisplayLocked()
{
  if (g_display == nullptr || g_removals.load() == g_removalsBeforeDisplay) return;
  // The handle must not be used again, not even to power off or wait; a frame still pending on
  // it is abandoned with the display.
  setDisplayLocked(nullptr);
  g_poweredOn = false;
  g_showPending = false;
  g_resendWhole = false;
  g_shadow.valid = false;
  g_size = {0, 0};
}

void onHotplug(dlsdk_hotplug_event_data* data, void*)
{
  if (data == nullptr) return;
  const dlsdk_display_handle current = g_currentDisplay.load();
  // Removing a device invalidates its displays without a removal event for each. While a display
  // is being looked up, `current` is still null, so every display removal counts.
  if (data->event == DLSDK_HOTPLUG_EVENT_DEVICE_REMOVED ||
      (data->event == DLSDK_HOTPLUG_EVENT_DISPLAY_REMOVED && (current == nullptr || data->display == current))) {
    g_removals.fetch_add(1);
  }
  if (g_vm == nullptr || g_onHotplug == nullptr) return;
  JNIEnv* env = nullptr;
  if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK &&
      g_vm->AttachCurrentThreadAsDaemon(&env, nullptr) != JNI_OK) {
    return;
  }
  env->CallStaticVoidMethod(g_nativeClass, g_onHotplug, static_cast<jint>(data->event));
  if (env->ExceptionCheck()) env->ExceptionClear();
}

void releaseDisplayLocked()
{
  forgetRemovedDisplayLocked();
  if (g_display != nullptr && g_poweredOn) {
    // The SDK may still be reading the shadow; powering off ends that before it is freed.
    if (g_showPending) dlsdk_display_wait_on_show_for(g_display, 1000);
    dlsdk_display_power_off(g_display);
  }
  g_showPending = false;
  g_resendWhole = false;
  freeShadow();
  setDisplayLocked(nullptr);
  g_poweredOn = false;
  g_size = {0, 0};
}

jintArray toIntArray(JNIEnv* env, const std::vector<jint>& values)
{
  jintArray array = env->NewIntArray(static_cast<jsize>(values.size()));
  if (array != nullptr) env->SetIntArrayRegion(array, 0, static_cast<jsize>(values.size()), values.data());
  return array;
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
  g_onHotplug = env->GetStaticMethodID(nativeClass, "onHotplug", "(I)V");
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
  const char* homePath = env->GetStringUTFChars(home, nullptr);
  if (homePath == nullptr) return DLSDK_INVALID_ARGS;
  setenv("HOME", homePath, 1);
  setenv("TMPDIR", homePath, 0);
  env->ReleaseStringUTFChars(home, homePath);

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

JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDetach(JNIEnv*, jobject, jint bus, jint address)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return DLSDK_UNSUCCESSFUL;
  // Detaching invalidates every handle of the device; only one adapter is used, so drop it all.
  releaseDisplayLocked();
  const dlsdk_status status = dlsdk_usb_detach_device(static_cast<uint16_t>(bus), static_cast<uint16_t>(address));
  LOGI("Detach bus %d address %d -> %d", bus, address, status);
  return status;
}

// Picks the first connected display without powering it on. Returns
// {preferredWidth, preferredHeight, preferredHz, width1, height1, hz1, ...}, or null if none.
JNIEXPORT jintArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeFindDisplay(JNIEnv* env, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return nullptr;
  forgetRemovedDisplayLocked();
  if (g_display == nullptr) {
    const uint64_t removalsBefore = g_removals.load();
    setDisplayLocked(firstDisplay(), removalsBefore);
    // Removed while it was being looked up.
    forgetRemovedDisplayLocked();
  }
  if (g_display == nullptr) return nullptr;

  dlsdk_display_mode preferred{};
  if (dlsdk_display_preferred_mode(g_display, &preferred) != DLSDK_SUCCESS) {
    setDisplayLocked(nullptr);
    return nullptr;
  }
  unsigned int count = 0;
  std::vector<dlsdk_display_mode> modes;
  if (dlsdk_display_modes(g_display, nullptr, &count) == DLSDK_SUCCESS && count > 0) {
    modes.resize(count);
    if (dlsdk_display_modes(g_display, modes.data(), &count) == DLSDK_SUCCESS) {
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

// Powers on the display picked by findDisplay() in the given mode. Returns {width, height}.
JNIEXPORT jintArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativePowerOn(JNIEnv* env, jobject, jint width,
                                                                     jint height, jint refreshHz)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  forgetRemovedDisplayLocked();
  if (!g_initialised || g_display == nullptr) return nullptr;
  if (g_poweredOn) {
    if (g_showPending) dlsdk_display_wait_on_show_for(g_display, 1000);
    dlsdk_display_power_off(g_display);
  }
  g_poweredOn = false;
  g_showPending = false;
  // The new mode starts blank: its first frame is sent whole.
  g_shadow.valid = false;

  dlsdk_display_mode mode{};
  mode.resolution.width = static_cast<unsigned int>(width);
  mode.resolution.height = static_cast<unsigned int>(height);
  mode.refreshRateHz = static_cast<unsigned int>(refreshHz);
  dlsdk_display_power_on_options options;
  DLSDK_DISPLAY_POWER_ON_OPTIONS_INIT(&options);
  options.mode = &mode;
  const dlsdk_status status = dlsdk_display_power_on_with_options(g_display, &options);
  if (status != DLSDK_SUCCESS) {
    LOGW("Power on %dx%d@%d failed: %d", width, height, refreshHz, status);
    setDisplayLocked(nullptr);
    return nullptr;
  }
  g_poweredOn = true;
  g_size = dlsdk_display_size(g_display);
  LOGI("Display on at %ux%u", g_size.width, g_size.height);
  return toIntArray(env, {static_cast<jint>(g_size.width), static_cast<jint>(g_size.height)});
}

JNIEXPORT void JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeReleaseDisplay(JNIEnv*, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  releaseDisplayLocked();
}

// Sends one RGBA_8888 bitmap, which must match the display size. Only the parts that differ from
// the previous frame are sent; `forceWhole` sends everything. `changed`, if not null, holds
// (x, y, width, height) quads that cover every change, which limits the comparison to them.
// Returns the status of submitting this frame, or of the previous frame if that failed.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeShow(JNIEnv* env, jobject, jobject bitmap,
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

  std::lock_guard<std::mutex> lock(g_mutex);
  forgetRemovedDisplayLocked();
  if (!g_initialised || g_display == nullptr || !g_poweredOn) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  if (info.width != g_size.width || info.height != g_size.height) return DLSDK_INVALID_ARGS;

  dlsdk_status status = finishPendingShowLocked(static_cast<uint32_t>(timeoutMs));
  if (status != DLSDK_SUCCESS) {
    // After a timeout the shadow still matches the frame in flight, so it stays valid.
    if (status != DLSDK_TIMEOUT) g_shadow.valid = false;
    return status;
  }
  if (!ensureShadow(info.width, info.height)) return DLSDK_UNSUCCESSFUL;

  void* pixels = nullptr;
  if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
    return DLSDK_INVALID_ARGS;
  }
  const auto* frame = static_cast<const uint8_t*>(pixels);
  bool whole = forceWhole || !g_shadow.valid || g_resendWhole;
  if (whole) {
    const size_t rowBytes = info.width * linkdesk::TileDiff::kBytesPerPixel;
    for (uint32_t y = 0; y < info.height; ++y) {
      std::memcpy(g_shadow.pixels + y * g_shadow.stride, frame + y * info.stride, rowBytes);
    }
  } else {
    if (areas.empty()) areas.push_back({0, 0, info.width, info.height});
    for (const linkdesk::Region& area : areas) {
      g_tiles.compare(frame, info.stride, g_shadow.pixels, g_shadow.stride, area);
    }
    whole = !g_tiles.takeRegions(DLSDK_MAX_DIRTY_RECTS, g_regions);
  }
  AndroidBitmap_unlockPixels(env, bitmap);

  if (!whole && g_regions.empty()) {
    ++g_stats.unchanged;
    return DLSDK_SUCCESS;
  }

  std::vector<dlsdk_dirty_rect> dirty;
  if (!whole) {
    dirty.reserve(g_regions.size());
    for (const linkdesk::Region& region : g_regions) {
      dirty.push_back({region.x, region.y, region.width, region.height});
      g_stats.changedPixels += static_cast<int64_t>(region.width) * region.height;
    }
  } else {
    g_stats.changedPixels += static_cast<int64_t>(info.width) * info.height;
  }

  dlsdk_frame shown;
  // Android's RGBA_8888 is laid out in memory as R, G, B, A, which is DisplayLink's XBGR.
  DLSDK_FRAME_INIT(&shown, DLSDK_PIXEL_FORMAT_XBGR, g_shadow.pixels,
                   static_cast<uint32_t>(g_shadow.stride * g_shadow.height));
  shown.stride = static_cast<uint32_t>(g_shadow.stride);
  if (!dirty.empty()) {
    shown.dirtyRects = dirty.data();
    shown.dirtyRectCount = static_cast<uint32_t>(dirty.size());
  }
  status = dlsdk_display_show(g_display, &shown);
  ++g_stats.submitted;
  if (status == DLSDK_SUCCESS) {
    g_showPending = true;
    g_shadow.valid = true;
    g_resendWhole = false;
    ++(whole ? g_stats.whole : g_stats.partial);
  } else {
    // The display no longer matches the shadow.
    g_shadow.valid = false;
  }
  return status;
}

// Waits for the last submitted frame and, if the adapter dropped it, sends the whole shadow
// again and waits for that too, a few times at most. Called when frames stop arriving, so a
// dropped last frame does not stay missing.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeSettle(JNIEnv*, jobject, jint timeoutMs)
{
  constexpr int kMaxResends = 3;
  std::lock_guard<std::mutex> lock(g_mutex);
  forgetRemovedDisplayLocked();
  if (!g_initialised || g_display == nullptr || !g_poweredOn) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  for (int resend = 0;; ++resend) {
    dlsdk_status status = finishPendingShowLocked(static_cast<uint32_t>(timeoutMs));
    if (status != DLSDK_SUCCESS) {
      if (status != DLSDK_TIMEOUT) g_shadow.valid = false;
      return status;
    }
    if (!g_resendWhole || !g_shadow.valid) return DLSDK_SUCCESS;
    // Still dropped after several tries; the next frame or settle sends it whole again.
    if (resend == kMaxResends) return DLSDK_BUSY;
    dlsdk_frame shown;
    DLSDK_FRAME_INIT(&shown, DLSDK_PIXEL_FORMAT_XBGR, g_shadow.pixels,
                     static_cast<uint32_t>(g_shadow.stride * g_shadow.height));
    shown.stride = static_cast<uint32_t>(g_shadow.stride);
    status = dlsdk_display_show(g_display, &shown);
    ++g_stats.submitted;
    if (status != DLSDK_SUCCESS) {
      g_shadow.valid = false;
      return status;
    }
    g_showPending = true;
    g_resendWhole = false;
    ++g_stats.whole;
    g_stats.changedPixels += static_cast<int64_t>(g_shadow.width) * g_shadow.height;
  }
}

// What the SDK sees, for diagnostics: each device's firmware version and number of monitors.
JNIEXPORT jstring JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeDescribeDevices(JNIEnv* env, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return env->NewStringUTF("not initialised");
  std::string description;
  for (dlsdk_device_handle device : listHandles<dlsdk_device_handle>(dlsdk_get_devices)) {
    if (device == nullptr) continue;
    const char* firmware = dlsdk_device_firmware_version(device);
    const size_t displays = listHandles<dlsdk_display_handle>(
        [device](dlsdk_display_handle* out, unsigned int* count) {
          return dlsdk_device_get_displays(device, out, count);
        }).size();
    if (!description.empty()) description += "; ";
    description += "device firmware ";
    description += firmware != nullptr ? firmware : "unknown";
    description += ", monitors " + std::to_string(displays);
  }
  return env->NewStringUTF(description.empty() ? "no devices" : description.c_str());
}

// {submitted, unchanged, whole, partial, changed pixels, dropped by the adapter}
JNIEXPORT jlongArray JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeFrameStats(JNIEnv* env, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  const jlong values[] = {g_stats.submitted, g_stats.unchanged, g_stats.whole,
                          g_stats.partial,   g_stats.changedPixels, g_stats.dropped};
  jlongArray array = env->NewLongArray(6);
  if (array != nullptr) env->SetLongArrayRegion(array, 0, 6, values);
  return array;
}

JNIEXPORT void JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeTeardown(JNIEnv*, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return;
  releaseDisplayLocked();
  // Blocks until a running callback returns; the callback never takes g_mutex.
  if (g_hotplugHandle != nullptr) dlsdk_unregister_hotplug_callback(g_hotplugHandle);
  g_hotplugHandle = nullptr;
  dlsdk_teardown();
  g_initialised = false;
}

}  // extern "C"
