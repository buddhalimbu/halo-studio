plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.core"
    compileSdk = 37
    defaultConfig { minSdk = 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.kotlinx.coroutines)
    api(libs.androidx.core.ktx)
}
