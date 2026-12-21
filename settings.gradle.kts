pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        // LSPlant built from source (6.4 on Maven Central does not support Android 17).
        exclusiveContent {
            forRepository {
                maven {
                    name = "lsplantFromSource"
                    url = uri("third_party/maven")
                }
            }
            filter { includeGroup("org.lsposed.lsplant") }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "WA-Harness"
include(":app")
include(":mod-api")
include(":mods:theme")
include(":mods:inspector")
include(":mods:capture")
