// AirPlay receiver module. Native code and the Kotlin bridge are derived from
// jqssun/android-airplay-server and UxPlay, both GPL-3.0. See airplay/NOTICE.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.airplay"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 29
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
        ndk { abiFilters += listOf("arm64-v8a", "armeabi-v7a") }
    }

    externalNativeBuild {
        cmake { path = file("src/main/cpp/CMakeLists.txt") }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures { prefab = true }
}

// Applies the upstream fixes from jqssun/android-airplay-server to the UxPlay checkout.
tasks.register("applyUxplayPatches") {
    doLast {
        val uxplay = file("src/main/cpp/third_party/UxPlay")
        check(uxplay.resolve("lib/raop.c").exists()) {
            "UxPlay sources missing. Run ./scripts/setup_native.sh (or setup_native.ps1) first."
        }
        fun git(vararg args: String): String {
            val proc = ProcessBuilder("git", "-C", uxplay.path, *args).redirectErrorStream(true).start()
            val out = proc.inputStream.bufferedReader().readText()
            check(proc.waitFor() == 0) { "git ${args.joinToString(" ")} failed:\n$out" }
            return out
        }
        val patches = file("src/main/cpp/patches/UxPlay").listFiles { f -> f.extension == "patch" }!!.sorted()
        val touched = patches.flatMap { git("apply", "--numstat", it.path).trim().lines() }
            .map { it.substringAfterLast("\t") }.distinct()
        git("checkout", "--", *touched.toTypedArray())
        patches.forEach { git("apply", "--unidiff-zero", it.path) }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake")) dependsOn("applyUxplayPatches")
}

dependencies {
    implementation(project(":core"))
    implementation(libs.oboe)
    implementation(libs.kotlinx.coroutines)
}
