plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "app.halostudio"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        // its own id, so it installs beside 0.6.0 instead of replacing it
        applicationId = "app.halostudio.beta"
        minSdk = (findProperty("halo.minSdk") as String?)?.toInt() ?: 23
        targetSdk = 36   // 37 blocks the local Wi-Fi on Android 17 until the user allows it
        versionCode = 17
        versionName = "0.7.6"
        buildConfigField("String", "CI_BUILD", "\"${System.getenv("GITHUB_RUN_NUMBER") ?: "local"}\"")
        // real phones only (x86_64 is for emulators): a smaller download
        ndk { abiFilters += ((findProperty("halo.abis") as String?)?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")) }
    }

    signingConfigs {
        // Fixed debug key kept in the repo so every CI build has the same signature and a new
        // APK installs over the previous one. It is the standard debug key, not a release key.
        getByName("debug") {
            storeFile = file("debug.keystore")
            storePassword = "android"
            keyAlias = "androiddebugkey"
            keyPassword = "android"
        }
    }

    buildTypes {
        // The shared build is the optimised release build: R8 strips unused code and resources
        // (smaller and noticeably faster than a debug build), signed with the same fixed key so it
        // installs over earlier builds.
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { compose = true; buildConfig = true }
    lint {
        // CI reads the report; it must not stop the APK from being built
        abortOnError = false
        checkReleaseBuilds = false
        checkDependencies = true
        checkOnly += setOf("NewApi", "InlinedApi", "MissingPermission")
        xmlReport = true
    }
    // native libraries stored compressed: smaller APK to download and share
    packaging { jniLibs { useLegacyPackaging = true } }
}

dependencies {
    implementation(project(":core"))
    implementation(project(":compositor"))
    implementation(project(":capture"))
    implementation(project(":audio"))
    implementation(project(":streaming"))
    implementation(project(":airplay"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime)
    implementation(libs.kotlinx.coroutines)
    implementation(libs.zxing.core)
    testImplementation("junit:junit:4.13.2")
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.material3)
    implementation(libs.compose.ui.tooling.preview)
    debugImplementation(libs.compose.ui.tooling)
}
