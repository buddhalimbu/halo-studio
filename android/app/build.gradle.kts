plugins { id("com.android.application") }

android {
    namespace = "app.sajiloshare"
    compileSdk = 37
    defaultConfig {
        applicationId = "app.sajiloshare"
        minSdk = 23
        targetSdk = 36
        versionCode = 1
        versionName = "1.0.0"
    }
    signingConfigs {
        // The same fixed key as Sajilo Live, so every new APK installs over the one before.
        getByName("debug") { storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android" }
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    lint { abortOnError = false; checkReleaseBuilds = false; checkOnly += setOf("NewApi", "InlinedApi", "MissingPermission"); textReport = true }
    packaging { resources { excludes += setOf("META-INF/**", "DebugProbesKt.bin", "kotlin/**", "**.properties") } }
}

// Light on purpose: no interface library, only the QR reader.
dependencies {
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.9.0")
    implementation("com.google.zxing:core:3.3.3")
}
