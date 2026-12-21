plugins {
    id("com.android.application")
}

// Side-by-side copies: `-Pclone=2` builds com.wa.harness.c2, with its own data and sandbox.
val clone = providers.gradleProperty("clone").orNull
require(clone == null || clone.matches(Regex("[a-z0-9]+"))) { "-Pclone must be lowercase letters or digits" }

// Version from git: versionCode is the commit count. versionName is the latest vX.Y.Z tag: exactly
// X.Y.Z on the tagged commit, X.Y.Z-dev.<commits since tag>+<hash> after it, -dirty with local changes.
fun git(vararg args: String): String? = try {
    val p = ProcessBuilder(listOf("git") + args).directory(rootDir).redirectErrorStream(true).start()
    val out = p.inputStream.bufferedReader().readText().trim()
    if (p.waitFor() == 0 && out.isNotEmpty()) out else null
} catch (e: Exception) {
    null
}

val commitCount = git("rev-list", "--count", "HEAD")?.toIntOrNull() ?: 1
val shortHash = git("rev-parse", "--short", "HEAD") ?: "dev"
val dirty = git("status", "--porcelain") != null
val describe = git("describe", "--tags", "--match", "v[0-9]*", "--long")
    ?.let { Regex("""v(\d+\.\d+\.\d+)-(\d+)-g\w+""").matchEntire(it) }
val harnessVersionName = when {
    describe == null -> "0.0.0-dev.$commitCount+$shortHash"
    describe.groupValues[2] == "0" -> describe.groupValues[1]
    else -> "${describe.groupValues[1]}-dev.${describe.groupValues[2]}+$shortHash"
} + if (dirty) "-dirty" else ""

android {
    namespace = "com.wa.harness"
    compileSdk = 35

    defaultConfig {
        applicationId = if (clone == null) "com.wa.harness" else "com.wa.harness.c$clone"
        manifestPlaceholders["appLabel"] = if (clone == null) "WA Harness" else "WA Harness $clone"
        minSdk = 31
        targetSdk = 35
        versionCode = commitCount
        versionName = harnessVersionName

        // One universal APK carrying every ABI. ShadowHook ships only ARM, so method hooks run on
        // arm64-v8a and armeabi-v7a; the other ABIs load and trace but report hooks as unavailable.
        val abis = listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")
        ndk {
            abiFilters.addAll(abis)
        }

        externalNativeBuild {
            cmake {
                arguments("-DANDROID_STL=c++_static", "-DWA_HARNESS_VERSION=$harnessVersionName")
                abiFilters(*abis.toTypedArray())
            }
        }
    }

    // Release signing from the environment (CI secrets) or -P properties; absent, release stays
    // unsigned and is signed downstream. No key material lives in the repo.
    val releaseKeystore = System.getenv("WA_KEYSTORE") ?: providers.gradleProperty("waKeystore").orNull
    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = file(releaseKeystore)
                storePassword = System.getenv("WA_KEYSTORE_PASSWORD") ?: providers.gradleProperty("waKeystorePassword").orNull
                keyAlias = System.getenv("WA_KEY_ALIAS") ?: providers.gradleProperty("waKeyAlias").orNull
                keyPassword = System.getenv("WA_KEY_PASSWORD") ?: providers.gradleProperty("waKeyPassword").orNull
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            if (releaseKeystore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
        }
        create("perf") {
            initWith(getByName("release"))
            matchingFallbacks += listOf("release")
            signingConfig = signingConfigs.getByName(if (releaseKeystore != null) "release" else "debug")
            isDebuggable = false
            isJniDebuggable = false
            isMinifyEnabled = false
        }
        debug {
            // Same key as release, so debug and release builds install over each other.
            if (releaseKeystore != null) {
                signingConfig = signingConfigs.getByName("release")
            }
            isDebuggable = true
            isJniDebuggable = true
        }
    }

    externalNativeBuild {
        cmake {
            path = file("../CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    ndkVersion = "29.0.14206865"

    buildFeatures {
        prefab = true
    }

    // Vendored ShadowHook runtime library, packaged for the ABIs present (ARM only).
    sourceSets["main"].jniLibs.srcDir("../third_party/shadowhook/jni")

    lint {
        disable += listOf("BlockedPrivateApi", "DiscouragedPrivateApi", "PrivateApi", "SoonBlockedPrivateApi")
    }
}

dependencies {
    // ART method hooks. LSPlant is LGPL-3.0 (kept as its own shared library). ShadowHook (MIT) is
    // vendored under third_party/shadowhook and linked by CMake on ARM only; see that folder's README.
    implementation("org.lsposed.lsplant:lsplant-standalone:6.5.0-afa9007")
    // Signs the side-by-side copies on the device (Apache-2.0).
    implementation("com.android.tools.build:apksig:9.0.1")
    // Mod contract: shipped by the harness, compiled against by mods.
    implementation(project(":mod-api"))
}

// Debug and perf builds bundle the built-in mods (.wamod) for local testing. Release ships none:
// its mods are release assets listed in manifest.json and installed from the in-app store.
android.sourceSets["debug"].assets.srcDir("src/bundled/assets")
android.sourceSets["perf"].assets.srcDir("src/bundled/assets")
tasks.matching { it.name == "preDebugBuild" || it.name == "prePerfBuild" }.configureEach {
    dependsOn(":mods:theme:packageWamod", ":mods:inspector:packageWamod", ":mods:capture:packageWamod")
}
