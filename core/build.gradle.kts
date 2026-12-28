plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.core"
    compileSdk = 37
    defaultConfig { minSdk = (findProperty("halo.minSdk") as String?)?.toInt() ?: 23 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(libs.kotlinx.coroutines)
    testImplementation("junit:junit:4.13.2")
}
