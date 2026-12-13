#!/usr/bin/env bash
# Sets up Termux on an arm64 phone to build LinkDesk:
#   bash scripts/setup-termux.sh [--accept-displaylink-license]
# Installs missing Termux packages, the Android SDK command-line tools, the SDK packages the
# build needs, and an arm64 build of the NDK (Google ships the SDK tools and NDK for x86_64
# only). Downloads are checked against pinned checksums. Safe to re-run: finished steps are
# skipped. Uses $ANDROID_HOME if set, otherwise ~/android-sdk.
set -euo pipefail

PLATFORM="platforms;android-37.2"
BUILD_TOOLS_VERSION="36.0.0" # the Android Gradle plugin's default
CMAKE_VERSION="3.22.1"
NDK_VERSION="27.2.12479018" # r27c

# Command-line tools 22.0, the last pure-Java release: from 24.0, sdkmanager runs a native
# x86_64 binary. SHA-1 as published in Google's repository2-3.xml.
CMDLINE_TOOLS_URL="https://dl.google.com/android/repository/commandlinetools-linux-15859902_latest.zip"
CMDLINE_TOOLS_SHA1="040d3996a65543d22ec4bf73e4c37aa37a8d4af4"

# NDK r27c built for arm64 Linux/Android hosts by https://github.com/HomuHomu833/android-ndk-custom
# (a third-party build; checksum as published on its GitHub release).
NDK_URL="https://github.com/HomuHomu833/android-ndk-custom/releases/download/r27/android-ndk-r27c-aarch64-linux-android.tar.xz"
NDK_SHA256="ae1bb1bd184d222ed787e8e1a9308aab9be3cddce983342aa539353e2bf5a01b"

PACKAGES=(openjdk-21 aapt2 cmake ninja curl unzip tar xz-utils git clang android-tools)

info() { printf '\033[1;34m==>\033[0m %s\n' "$*"; }
fail() { printf '\033[1;31mError:\033[0m %s\n' "$*" >&2; exit 1; }

usage() {
    cat <<EOF
Usage: bash $0 [--accept-displaylink-license]

  --accept-displaylink-license  also fetch the DisplayLink Direct SDK and libusb into
                                third_party/ (see scripts/fetch-displaylink-sdk.sh). Read the
                                SDK license first; without the SDK, the app builds without
                                DisplayLink output.
EOF
}

displaylink=false
for arg in "$@"; do
    case "$arg" in
        --accept-displaylink-license) displaylink=true ;;
        -h | --help) usage; exit 0 ;;
        *) usage >&2; exit 1 ;;
    esac
done

[[ "${PREFIX:-}" == */com.termux/files/usr && -d "$PREFIX" ]] \
    || fail "Run this inside Termux. On a computer, any normal Android SDK setup works."
[[ "$(uname -m)" == aarch64 ]] || fail "Needs an arm64 (aarch64) phone; found $(uname -m)."

root="$(cd "$(dirname "$0")/.." && pwd)"
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/android-sdk}}"
work="$(mktemp -d "${TMPDIR:-$PREFIX/tmp}/linkdesk-setup.XXXXXX")"
staging=""
trap 'rm -rf "$work" "$staging"' EXIT

fetch() {
    local url="$1" algorithm="$2" sum="$3" target="$4"
    info "Downloading $(basename "$url")"
    curl -fL --retry 3 --progress-bar -o "$target" "$url"
    echo "$sum  $target" | "${algorithm}sum" -c --quiet - || fail "Checksum mismatch for $url"
}

missing=()
for package in "${PACKAGES[@]}"; do
    dpkg -s "$package" >/dev/null 2>&1 || missing+=("$package")
done
if ((${#missing[@]})); then
    info "Installing Termux packages: ${missing[*]}"
    apt-get update
    DEBIAN_FRONTEND=noninteractive apt-get install -y -o Dpkg::Options::=--force-confnew "${missing[@]}"
fi

sdkmanager="$sdk/cmdline-tools/latest/bin/sdkmanager"
if [[ ! -f "$sdkmanager" ]]; then
    fetch "$CMDLINE_TOOLS_URL" sha1 "$CMDLINE_TOOLS_SHA1" "$work/cmdline-tools.zip"
    unzip -q "$work/cmdline-tools.zip" -d "$work"
    mkdir -p "$sdk/cmdline-tools"
    rm -rf "$sdk/cmdline-tools/latest"
    mv "$work/cmdline-tools" "$sdk/cmdline-tools/latest"
fi
# Termux has no /usr/bin/env outside termux-exec, which the SDK scripts' shebangs use.
sed -i "1s|^#!/usr/bin/env sh|#!$PREFIX/bin/sh|" "$sdk"/cmdline-tools/latest/bin/*

if [[ ! -f "$sdk/licenses/android-sdk-license" ]]; then
    info "Accept the Android SDK licenses to continue"
    "$sdkmanager" --sdk_root="$sdk" --licenses
fi

info "Installing SDK packages: $PLATFORM, build-tools $BUILD_TOOLS_VERSION, CMake $CMAKE_VERSION"
"$sdkmanager" --sdk_root="$sdk" "$PLATFORM" "build-tools;$BUILD_TOOLS_VERSION" "cmake;$CMAKE_VERSION" \
    | grep -v '^\[' || true
[[ -d "$sdk/${PLATFORM/;//}" && -d "$sdk/build-tools/$BUILD_TOOLS_VERSION" && -d "$sdk/cmake/$CMAKE_VERSION" ]] \
    || fail "sdkmanager did not install the SDK packages."

# Google's aapt2, cmake and ninja are x86_64 binaries; use Termux's native builds instead.
ln -sf "$PREFIX/bin/aapt2" "$sdk/build-tools/$BUILD_TOOLS_VERSION/aapt2"
for tool in cmake ctest cpack ninja; do
    ln -sf "$PREFIX/bin/$tool" "$sdk/cmake/$CMAKE_VERSION/bin/$tool"
done

ndk="$sdk/ndk/$NDK_VERSION"
host_bin="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"
if [[ -x "$host_bin/clang" ]] && "$host_bin/clang" --version >/dev/null 2>&1; then
    info "NDK $NDK_VERSION already installed"
else
    fetch "$NDK_URL" sha256 "$NDK_SHA256" "$work/ndk.tar.xz"
    info "Unpacking the NDK"
    mkdir -p "$sdk/ndk"
    rm -rf "$sdk"/ndk/.unpack.* # left by an interrupted earlier run
    staging="$(mktemp -d "$sdk/ndk/.unpack.XXXXXX")"
    tar -xJf "$work/ndk.tar.xz" -C "$staging"
    rm "$work/ndk.tar.xz"
    unpacked="$staging/android-ndk-r27c"
    grep -q "^Pkg.Revision = $NDK_VERSION$" "$unpacked/source.properties" \
        || { rm -rf "$staging"; fail "Unexpected NDK archive contents."; }
    # The Android Gradle plugin looks for the toolchain under the x86_64 Linux host name.
    prebuilt="$unpacked/toolchains/llvm/prebuilt"
    [[ -e "$prebuilt/linux-x86_64" ]] || ln -s linux-arm64 "$prebuilt/linux-x86_64"
    rm -rf "$ndk"
    mv "$unpacked" "$ndk"
    rm -rf "$staging"
    staging=""
    "$host_bin/clang" --version >/dev/null || fail "The installed NDK's clang does not run."
fi

info "Pointing Gradle at Termux's aapt2 (~/.gradle/gradle.properties)"
gradle_props="$HOME/.gradle/gradle.properties"
mkdir -p "$(dirname "$gradle_props")"
touch "$gradle_props"
sed -i '/^android.aapt2FromMavenOverride=/d' "$gradle_props"
echo "android.aapt2FromMavenOverride=$PREFIX/bin/aapt2" >>"$gradle_props"

local_props="$root/local.properties"
touch "$local_props"
sed -i '/^sdk.dir=/d' "$local_props"
echo "sdk.dir=$sdk" >>"$local_props"

if $displaylink; then
    if [[ -f "$root/third_party/displaylink-direct/include/dlsdk/dlsdk.h" && -d "$root/third_party/libusb" ]]; then
        info "DisplayLink SDK already in third_party/"
    else
        bash "$root/scripts/fetch-displaylink-sdk.sh" --accept-license
    fi
fi

info "Done. Build with:"
cat <<EOF
  cd $root
  ./gradlew --no-daemon assembleDebug
  termux-open app/build/outputs/apk/debug/app-debug.apk   # opens the package installer
EOF
$displaylink || [[ -d "$root/third_party/displaylink-direct" ]] \
    || echo "Without --accept-displaylink-license, the app builds without DisplayLink output."
