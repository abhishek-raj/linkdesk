# Native DisplayLink output. Only built when scripts/fetch-displaylink-sdk.sh has installed the
# SDK and libusb into third_party/; app/build.gradle.kts passes their locations.
cmake_minimum_required(VERSION 3.22.1)
project(linkdesk_displaylink LANGUAGES C CXX)

set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)
set(CMAKE_CXX_EXTENSIONS OFF)

set(DLSDK_ROOT "" CACHE PATH "DisplayLink Direct SDK root (include/, libs/)")
set(LIBUSB_ROOT "" CACHE PATH "libusb source root")
if(NOT EXISTS "${DLSDK_ROOT}/include/dlsdk/dlsdk.h" OR NOT EXISTS "${LIBUSB_ROOT}/libusb/core.c")
    message(FATAL_ERROR "Run scripts/fetch-displaylink-sdk.sh first (DLSDK_ROOT=${DLSDK_ROOT}, LIBUSB_ROOT=${LIBUSB_ROOT})")
endif()

# libdlsdk.so depends on libusb-1.0.so, which DisplayLink does not ship. This mirrors libusb's
# own android/jni/libusb.mk.
add_library(usb-1.0 SHARED
    ${LIBUSB_ROOT}/libusb/core.c
    ${LIBUSB_ROOT}/libusb/descriptor.c
    ${LIBUSB_ROOT}/libusb/hotplug.c
    ${LIBUSB_ROOT}/libusb/io.c
    ${LIBUSB_ROOT}/libusb/sync.c
    ${LIBUSB_ROOT}/libusb/strerror.c
    ${LIBUSB_ROOT}/libusb/os/linux_usbfs.c
    ${LIBUSB_ROOT}/libusb/os/events_posix.c
    ${LIBUSB_ROOT}/libusb/os/threads_posix.c
    ${LIBUSB_ROOT}/libusb/os/linux_netlink.c
)
target_include_directories(usb-1.0 PRIVATE
    ${LIBUSB_ROOT}/android
    ${LIBUSB_ROOT}/libusb
    ${LIBUSB_ROOT}/libusb/os
)
target_compile_options(usb-1.0 PRIVATE -fvisibility=hidden -pthread -w)
target_link_libraries(usb-1.0 PRIVATE log)

# Prebuilt proprietary library; packaged into the APK through jniLibs.
add_library(dlsdk SHARED IMPORTED)
set_target_properties(dlsdk PROPERTIES
    IMPORTED_LOCATION "${DLSDK_ROOT}/libs/android-21/${ANDROID_ABI}/libdlsdk.so"
    INTERFACE_INCLUDE_DIRECTORIES "${DLSDK_ROOT}/include"
)

# The app loads only this library. Because it is the root of the load, its USB shims interpose
# the libc calls made by libdlsdk.so and libusb-1.0.so.
add_library(linkdesk_displaylink SHARED
    displaylink_jni.cpp
    android_usb_shims.cpp
)
target_compile_options(linkdesk_displaylink PRIVATE -Wall -Wextra -Werror)
target_link_libraries(linkdesk_displaylink PRIVATE dlsdk usb-1.0 jnigraphics log)
