plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// DisplayLink output is optional: its native code is built only after
// scripts/fetch-displaylink-sdk.sh has put the proprietary SDK and libusb into third_party/.
val displayLinkSdk: File = rootProject.file("third_party/displaylink-direct")
val libusbSource: File = rootProject.file("third_party/libusb")
val displayLinkEnabled: Boolean =
    displayLinkSdk.resolve("include/dlsdk/dlsdk.h").isFile && libusbSource.resolve("libusb/core.c").isFile

android {
    namespace = "dev.rajab.linkdesk"
    compileSdk {
        version = release(37) {
            minorApiLevel = 2
        }
    }

    defaultConfig {
        applicationId = "dev.rajab.linkdesk"
        // AccessibilityServiceInfo.setMotionEventSources (mouse interception) is API 34.
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "0.1.1"

        // Builds without the accessibility service (see the noAccessibility build type) say so.
        buildConfigField("boolean", "ACCESSIBILITY_SERVICE", "true")

        // GeckoView is used in its arm64-only build.
        ndk { abiFilters += "arm64-v8a" }

        if (displayLinkEnabled) {
            externalNativeBuild {
                cmake {
                    arguments += listOf(
                        "-DDLSDK_ROOT=${displayLinkSdk.absolutePath}",
                        "-DLIBUSB_ROOT=${libusbSource.absolutePath}",
                        // Load at 16 KB alignment, for devices with 16 KB memory pages (Android 15+).
                        "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON",
                    )
                }
            }
        }
    }

    // Matches the toolchain that termux-android-dev sets up for building on the phone.
    ndkVersion = "27.2.12479018"

    // Termux's terminal library ships libtermux.so (4 KB pages) for starting local shells
    // through TerminalSession, which LinkDesk never uses: it only uses the emulator.
    packaging.jniLibs.excludes += "**/libtermux.so"

    if (displayLinkEnabled) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "3.22.1"
            }
        }
        // libdlsdk.so is prebuilt, so CMake does not package it.
        sourceSets.getByName("main").jniLibs.directories.add(displayLinkSdk.resolve("libs/android-21").absolutePath)
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
        // A debug build without the accessibility service in its manifest
        // (src/noAccessibility/AndroidManifest.xml), so Play Protect does not block installing it
        // from a file. Keyboard and mouse then reach LinkDesk only through its touchpad screen.
        create("noAccessibility") {
            initWith(getByName("debug"))
            matchingFallbacks += "debug"
            versionNameSuffix = "-no-accessibility"
            buildConfigField("boolean", "ACCESSIBILITY_SERVICE", "false")
        }
        // The same for releases (.github/workflows/release.yml).
        create("releaseNoAccessibility") {
            initWith(getByName("release"))
            matchingFallbacks += "release"
            versionNameSuffix = "-no-accessibility"
            buildConfigField("boolean", "ACCESSIBILITY_SERVICE", "false")
        }
    }
    sourceSets.getByName("releaseNoAccessibility").manifest.srcFile("src/noAccessibility/AndroidManifest.xml")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        // Termux's emulator touches android.util.* from plain JVM unit tests.
        unitTests.isReturnDefaultValues = true
        unitTests.all { test ->
            // Opt-in SSH integration test, configured by scripts/ssh-integration-test.sh.
            for (name in listOf("linkdesk.test.sshPort", "linkdesk.test.authorizedKeys")) {
                providers.gradleProperty(name).orNull?.let { test.systemProperty(name, it) }
            }
        }
    }
}

dependencies {
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.sshj)
    // sshj marks Bouncy Castle optional, but Android's bundled "BC" provider lacks Ed25519/X25519.
    implementation(libs.bouncycastle.prov)
    implementation(libs.termux.terminal.emulator)
    implementation(libs.termux.terminal.view)
    implementation(libs.geckoview)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
