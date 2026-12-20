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
        google()
        mavenCentral()
        // Espressif BLE Wi-Fi provisioning is only published on JitPack; restrict it to that group.
        maven("https://jitpack.io") {
            content {
                includeGroup("com.github.espressif")
                includeGroup("com.github.yuriy-budiyev") // code-scanner, transitive of the above
            }
        }
    }
}

rootProject.name = "leafyApp"
include(":app")
 