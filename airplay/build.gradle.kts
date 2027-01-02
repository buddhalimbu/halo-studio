// AirPlay receiver module.
// The native code (src/main/cpp) and the Kotlin packages under io.github.jqssun.airplay are taken
// from jqssun/android-airplay-server, which builds on UxPlay. Both are GPL-3.0, so any APK that
// includes this module must be distributed under GPL-3.0. See airplay/NOTICE.md.
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "app.halostudio.airplay"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        // AirPlay needs Android 8.0 (the app merges it with overrideLibrary and turns it off below that)
        minSdk = maxOf(26, (findProperty("halo.minSdk") as String?)?.toInt() ?: 26)
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        externalNativeBuild {
            cmake {
                arguments += "-DANDROID_STL=c++_shared"
                arguments += "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
            }
        }
        ndk { abiFilters += ((findProperty("halo.abis") as String?)?.split(",") ?: listOf("arm64-v8a", "armeabi-v7a")) }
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

// Applies upstream's fixes (src/main/cpp/patches/UxPlay) to the UxPlay checkout, same as upstream.
tasks.register("applyUxplayPatches") {
    doLast {
        val uxplay = file("src/main/cpp/third_party/UxPlay")
        check(uxplay.resolve("lib/raop.c").exists()) {
            "UxPlay sources are missing. Run scripts/setup_native.sh (or scripts\\setup_native.ps1) once first."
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
    api(project(":core"))
    implementation(libs.oboe)
    androidTestImplementation(project(":compositor"))
    androidTestImplementation(project(":streaming"))
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("junit:junit:4.13.2")
    androidTestImplementation(libs.kotlinx.coroutines)
}
