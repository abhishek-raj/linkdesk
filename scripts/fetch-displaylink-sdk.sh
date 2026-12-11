#!/usr/bin/env bash
# Downloads the optional DisplayLink output dependencies into third_party/ (git-ignored):
#   - DisplayLink Direct SDK (proprietary, Synaptics): headers and libdlsdk.so for arm64
#   - libusb (LGPL-2.1), built from source by the app's CMake build
# Every archive is checked against a pinned SHA-256. Neither is part of this repository.
set -euo pipefail

SDK_VERSION="2.1.0"
SDK_SOURCE_URL="https://github.com/DisplayLink/displaylink-direct/archive/refs/tags/v${SDK_VERSION}.tar.gz"
SDK_SOURCE_SHA256="9d9af9d0cb1013f30ccd17b243d71c8f48aaf521caa6cbdc5874530c818cb26a"
SDK_BINARIES_URL="https://github.com/DisplayLink/displaylink-direct/releases/download/v${SDK_VERSION}/binaries.tar.gz"
SDK_BINARIES_SHA256="116ed2c905786def7157ee5d7f9e7cca1790b2cf1000a7464916f2eeb84c4954"
SDK_LICENSE_URL="https://github.com/DisplayLink/displaylink-direct/blob/v${SDK_VERSION}/LICENSE"

LIBUSB_VERSION="1.0.30"
LIBUSB_URL="https://github.com/libusb/libusb/releases/download/v${LIBUSB_VERSION}/libusb-${LIBUSB_VERSION}.tar.bz2"
# Matches the release signed by libusb release manager key C68187379B23DE9EFC46651E2C80FF56C6830A0E.
LIBUSB_SHA256="fea36f34f9156400209595e300840767ab1a385ede1dc7ee893015aea9c6dbaf"

usage() {
    cat <<EOF
Usage: $0 --accept-license

DisplayLink output needs the DisplayLink Direct SDK by Synaptics, which is proprietary and
licensed separately from this project. Read its license before continuing:

    ${SDK_LICENSE_URL}

Among other terms, it limits use to Synaptics-based products, forbids redistributing the
SDK except as object code for use with Synaptics chips, and forbids reverse engineering it.
Run again with --accept-license if you accept those terms.
EOF
}

if [[ "${1:-}" != "--accept-license" ]]; then
    usage >&2
    exit 1
fi

root="$(cd "$(dirname "$0")/.." && pwd)"
third_party="$root/third_party"
work="$(mktemp -d "${TMPDIR:-/tmp}/linkdesk-fetch.XXXXXX")"
trap 'rm -rf "$work"' EXIT

fetch() {
    local url="$1" sha256="$2" target="$3"
    echo "Downloading $url"
    curl -fsSL --retry 3 -o "$target" "$url"
    echo "$sha256  $target" | sha256sum -c --quiet - || {
        echo "Checksum mismatch for $url" >&2
        exit 1
    }
}

fetch "$SDK_SOURCE_URL" "$SDK_SOURCE_SHA256" "$work/sdk-source.tar.gz"
fetch "$SDK_BINARIES_URL" "$SDK_BINARIES_SHA256" "$work/sdk-binaries.tar.gz"
fetch "$LIBUSB_URL" "$LIBUSB_SHA256" "$work/libusb.tar.bz2"

mkdir -p "$work/displaylink-direct" "$work/libusb"
tar -xzf "$work/sdk-source.tar.gz" -C "$work/displaylink-direct" --strip-components=1
tar -xzf "$work/sdk-binaries.tar.gz" -C "$work/displaylink-direct/libs"
tar -xjf "$work/libusb.tar.bz2" -C "$work/libusb" --strip-components=1

for required in \
    "$work/displaylink-direct/include/dlsdk/dlsdk.h" \
    "$work/displaylink-direct/libs/android-21/arm64-v8a/libdlsdk.so" \
    "$work/libusb/libusb/core.c"; do
    [[ -f "$required" ]] || { echo "Unexpected archive layout: missing $required" >&2; exit 1; }
done

mkdir -p "$third_party"
rm -rf "$third_party/displaylink-direct" "$third_party/libusb"
mv "$work/displaylink-direct" "$work/libusb" "$third_party/"

echo "Installed DisplayLink Direct ${SDK_VERSION} and libusb ${LIBUSB_VERSION} into third_party/."
echo "Rebuild the app (./gradlew assembleDebug) to include DisplayLink output."
