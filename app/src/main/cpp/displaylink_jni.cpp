// JNI bridge between dev.rajab.linkdesk.displaylink.DisplayLinkNative and DisplayLink Direct.
//
// All SDK calls are serialised by one mutex. The active display handle is cleared before its USB
// device is detached, so a frame is never shown on an invalidated handle.

#include <android/bitmap.h>
#include <android/log.h>
#include <cstdlib>
#include <dlsdk/dlsdk.h>
#include <jni.h>
#include <mutex>
#include <vector>

#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LinkDeskDisplayLink", __VA_ARGS__)
#define LOGW(...) __android_log_print(ANDROID_LOG_WARN, "LinkDeskDisplayLink", __VA_ARGS__)

namespace {

std::mutex g_mutex;
bool g_initialised = false;
// The display picked by findDisplay(); powered on and shown on once powerOn() succeeds.
dlsdk_display_handle g_display = nullptr;
bool g_poweredOn = false;
dlsdk_rect g_size{0, 0};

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

void releaseDisplayLocked()
{
  if (g_display != nullptr && g_poweredOn) dlsdk_display_power_off(g_display);
  g_display = nullptr;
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
  if (g_display == nullptr) g_display = firstDisplay();
  if (g_display == nullptr) return nullptr;

  dlsdk_display_mode preferred{};
  if (dlsdk_display_preferred_mode(g_display, &preferred) != DLSDK_SUCCESS) {
    g_display = nullptr;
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
  if (!g_initialised || g_display == nullptr) return nullptr;
  if (g_poweredOn) dlsdk_display_power_off(g_display);
  g_poweredOn = false;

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
    g_display = nullptr;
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

// Sends one RGBA_8888 bitmap, which must match the display size, and waits until it is shown.
// `changed` holds (x, y, width, height) quads of regions changed since the last shown frame, or is
// null to update the whole display.
JNIEXPORT jint JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeShow(JNIEnv* env, jobject, jobject bitmap,
                                                                  jintArray changed, jint timeoutMs)
{
  std::vector<dlsdk_dirty_rect> regions;
  if (changed != nullptr) {
    const jsize length = env->GetArrayLength(changed);
    if (length % 4 != 0 || length / 4 > DLSDK_MAX_DIRTY_RECTS) return DLSDK_INVALID_ARGS;
    std::vector<jint> values(static_cast<size_t>(length));
    env->GetIntArrayRegion(changed, 0, length, values.data());
    for (size_t i = 0; i < values.size(); i += 4) {
      if (values[i] < 0 || values[i + 1] < 0 || values[i + 2] <= 0 || values[i + 3] <= 0) continue;
      regions.push_back({static_cast<unsigned int>(values[i]), static_cast<unsigned int>(values[i + 1]),
                         static_cast<unsigned int>(values[i + 2]), static_cast<unsigned int>(values[i + 3])});
    }
    // Nothing valid changed; there is nothing to show.
    if (regions.empty()) return DLSDK_SUCCESS;
  }

  AndroidBitmapInfo info;
  if (AndroidBitmap_getInfo(env, bitmap, &info) != ANDROID_BITMAP_RESULT_SUCCESS ||
      info.format != ANDROID_BITMAP_FORMAT_RGBA_8888) {
    return DLSDK_INVALID_ARGS;
  }

  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised || g_display == nullptr || !g_poweredOn) return DLSDK_UNSUCCESSFUL_NO_MONITOR;
  if (info.width != g_size.width || info.height != g_size.height) return DLSDK_INVALID_ARGS;

  void* pixels = nullptr;
  if (AndroidBitmap_lockPixels(env, bitmap, &pixels) != ANDROID_BITMAP_RESULT_SUCCESS) {
    return DLSDK_INVALID_ARGS;
  }
  dlsdk_status status = DLSDK_UNSUCCESSFUL;
  // BUSY means the adapter dropped the frame under load; one resubmission retries it with
  // stronger compression.
  for (int attempt = 0; attempt < 2; ++attempt) {
    dlsdk_frame frame;
    // Android's RGBA_8888 is laid out in memory as R, G, B, A, which is DisplayLink's XBGR.
    DLSDK_FRAME_INIT(&frame, DLSDK_PIXEL_FORMAT_XBGR, pixels, info.stride * info.height);
    frame.stride = info.stride;
    if (!regions.empty()) {
      frame.dirtyRects = regions.data();
      frame.dirtyRectCount = static_cast<uint32_t>(regions.size());
    }
    status = dlsdk_display_show(g_display, &frame);
    if (status != DLSDK_SUCCESS) break;
    status = dlsdk_display_wait_on_show_for(g_display, static_cast<uint32_t>(timeoutMs));
    if (status != DLSDK_BUSY) break;
  }
  AndroidBitmap_unlockPixels(env, bitmap);
  return status;
}

JNIEXPORT void JNICALL
Java_dev_rajab_linkdesk_displaylink_DisplayLinkNative_nativeTeardown(JNIEnv*, jobject)
{
  std::lock_guard<std::mutex> lock(g_mutex);
  if (!g_initialised) return;
  releaseDisplayLocked();
  dlsdk_teardown();
  g_initialised = false;
}

}  // extern "C"
