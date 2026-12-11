plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.openfilm.cam"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.openfilm.cam"
        minSdk = 24
        targetSdk = 34
        versionCode = 1
        versionName = "1.0"
        // no dependencies on purpose: platform APIs only, so the APK stays small
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    // come from ./looks via `make looks`
    aaptOptions { noCompress += listOf("png", "jpg") }
    androidResources { noCompress += listOf("png", "jpg") }
}

dependencies { }
