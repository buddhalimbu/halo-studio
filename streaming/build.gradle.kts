plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.streaming"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    implementation(project(":core"))
    implementation(libs.rootencoder.rtmp)
}
