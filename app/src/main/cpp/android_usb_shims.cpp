// Adapted from the DisplayLink Direct Android sample (samples/android-video/app/src/main/cpp/
// dlsdk_session.cpp, v2.1.0), which carries the following notice:
//
// Copyright (c) 2026 Synaptics Incorporated
// SPDX-License-Identifier: MIT
//
// Permission is hereby granted, free of charge, to any person obtaining a copy of this software
// and associated documentation files (the "Software"), to deal in the Software without
// restriction, including without limitation the rights to use, copy, modify, merge, publish,
// distribute, sublicense, and/or sell copies of the Software, and to permit persons to whom the
// Software is furnished to do so, subject to the following conditions:
//
// The above copyright notice and this permission notice shall be included in all copies or
// substantial portions of the Software.
//
// THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR IMPLIED, INCLUDING
// BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
// NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM,
// DAMAGES OR OTHER LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
// OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE SOFTWARE.
//
// libdlsdk.so and libusb expect a rooted environment. These interposed libc calls let them run in
// an ordinary app process: paths under /data/local/tmp move to $HOME, mmap of USB device nodes
// (denied by SELinux) fails cleanly so libusb falls back to heap buffers, and USB interface
// claims that need root fall back to the unprivileged variants.

#include <android/log.h>
#include <cerrno>
#include <cstdarg>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <dlfcn.h>
#include <fcntl.h>
#include <linux/usbdevice_fs.h>
#include <string>
#include <sys/ioctl.h>
#include <sys/mman.h>
#include <sys/stat.h>
#include <unistd.h>

#define SHIM_LOGI(...) __android_log_print(ANDROID_LOG_INFO, "LinkDeskUsbShims", __VA_ARGS__)
#define SHIM_LOGW(...) __android_log_print(ANDROID_LOG_WARN, "LinkDeskUsbShims", __VA_ARGS__)

namespace {

std::string redirectPath(const char* path)
{
  if (path == nullptr) return "";
  std::string p = path;
  constexpr const char kRootedTmp[] = "/data/local/tmp/";
  if (p.rfind(kRootedTmp, 0) == 0) {
    const char* dir = getenv("HOME");
    if (dir == nullptr) dir = getenv("TMPDIR");
    if (dir != nullptr) {
      std::string redirected = std::string(dir) + "/" + p.substr(sizeof(kRootedTmp) - 1);
      SHIM_LOGI("Redirecting file access: %s -> %s", path, redirected.c_str());
      return redirected;
    }
  }
  return p;
}

}  // namespace

extern "C" {

__attribute__((visibility("default"))) FILE* fopen(const char* path, const char* mode)
{
  std::string redirected = redirectPath(path);
  using FopenFn = FILE* (*)(const char*, const char*);
  static auto real = reinterpret_cast<FopenFn>(dlsym(RTLD_NEXT, "fopen"));
  return real ? real(redirected.c_str(), mode) : nullptr;
}

__attribute__((visibility("default"))) int remove(const char* path)
{
  std::string redirected = redirectPath(path);
  using RemoveFn = int (*)(const char*);
  static auto real = reinterpret_cast<RemoveFn>(dlsym(RTLD_NEXT, "remove"));
  return real ? real(redirected.c_str()) : -1;
}

__attribute__((visibility("default"))) int access(const char* path, int mode)
{
  std::string redirected = redirectPath(path);
  using AccessFn = int (*)(const char*, int);
  static auto real = reinterpret_cast<AccessFn>(dlsym(RTLD_NEXT, "access"));
  return real ? real(redirected.c_str(), mode) : -1;
}

__attribute__((visibility("default"))) int open(const char* path, int flags, ...)
{
  std::string redirected = redirectPath(path);
  mode_t mode = 0;
  if (flags & O_CREAT) {
    va_list args;
    va_start(args, flags);
    mode = static_cast<mode_t>(va_arg(args, int));
    va_end(args);
  }
  using OpenFn = int (*)(const char*, int, mode_t);
  static auto real = reinterpret_cast<OpenFn>(dlsym(RTLD_NEXT, "open"));
  return real ? real(redirected.c_str(), flags, mode) : -1;
}

__attribute__((visibility("default"))) void* mmap(void* addr, size_t length, int prot, int flags, int fd,
                                                  off_t offset)
{
  if (fd >= 0) {
    struct stat st;
    if (fstat(fd, &st) == 0 && S_ISCHR(st.st_mode)) {
      errno = ENODEV;
      return MAP_FAILED;
    }
  }
  using MmapFn = void* (*)(void*, size_t, int, int, int, off_t);
  static auto real = reinterpret_cast<MmapFn>(dlsym(RTLD_NEXT, "mmap"));
  return real ? real(addr, length, prot, flags, fd, offset) : MAP_FAILED;
}

__attribute__((visibility("default"))) int ioctl(int fd, int request, ...)
{
  va_list args;
  va_start(args, request);
  void* arg = va_arg(args, void*);
  va_end(args);

  using IoctlFn = int (*)(int, int, void*);
  static auto real = reinterpret_cast<IoctlFn>(dlsym(RTLD_NEXT, "ioctl"));
  if (real == nullptr) return -1;

  const auto op = static_cast<unsigned int>(request);
  if (op == USBDEVFS_DISCONNECT_CLAIM) {
    int result = real(fd, request, arg);
    if (result < 0 && errno == EPERM && arg != nullptr) {
      unsigned int iface = static_cast<const usbdevfs_disconnect_claim*>(arg)->interface;
      result = real(fd, USBDEVFS_CLAIMINTERFACE, &iface);
      if (result != 0) {
        SHIM_LOGW("Claiming interface %u failed: %s", iface, strerror(errno));
      }
    }
    return result;
  }

  if (op == USBDEVFS_IOCTL && arg != nullptr) {
    auto* control = static_cast<usbdevfs_ioctl*>(arg);
    if (control->ioctl_code == USBDEVFS_DISCONNECT) {
      int result = real(fd, request, arg);
      // Detaching a kernel driver needs root; carry on without it.
      if (result < 0 && errno == EPERM) return 0;
      return result;
    }
  }

  return real(fd, request, arg);
}

}  // extern "C"
