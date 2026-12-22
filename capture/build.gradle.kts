plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.capture"
    compileSdk = 37
    defaultConfig { minSdk = (findProperty("halo.minSdk") as String?)?.toInt() ?: 23 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    api(project(":core"))
    implementation(libs.uvcandroid)
    testImplementation("junit:junit:4.13.2")
}
