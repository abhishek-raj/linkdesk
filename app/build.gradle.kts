plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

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
        minSdk = 34
        targetSdk = 36
        versionCode = 1
        versionName = "0.1.0"
    }

    buildTypes {
        release {
            optimization {
                enable = false
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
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
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.kotlinx.coroutines.android)

    implementation(libs.sshj)
    // sshj marks Bouncy Castle optional, but Android's bundled "BC" provider lacks Ed25519/X25519.
    implementation(libs.bouncycastle.prov)
    implementation(libs.termux.terminal.emulator)
    implementation(libs.termux.terminal.view)

    testImplementation(libs.junit)
}
