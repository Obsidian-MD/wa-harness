plugins {
    id("com.android.library")
}

// Pure-interface contract that mods compile against (compileOnly) and the harness ships (implementation).
// No dependencies on purpose: a mod sees only android.* and these types.
android {
    namespace = "com.wa.mods.api"
    compileSdk = 35

    defaultConfig {
        minSdk = 31
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
