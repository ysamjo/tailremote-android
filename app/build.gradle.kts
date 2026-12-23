plugins {
    id("com.android.application")
}

android {
    namespace = "de.tailremote.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "de.tailremote.app"
        minSdk = 29
        targetSdk = 35
        versionCode = 2
        versionName = "2.0.0"
    }

    signingConfigs {
        getByName("debug") {
            // Nimmt den Debug-Keystore, damit das Release-APK direkt installierbar ist.
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation("io.getstream:stream-webrtc-android:1.3.9")
}

