plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.compositor"
    compileSdk = 37
    defaultConfig { minSdk = (findProperty("halo.minSdk") as String?)?.toInt() ?: 29 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
}
