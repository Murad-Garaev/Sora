pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        mavenLocal {
            content { includeGroup("io.github.sadami3066.sora.sdk") }
        }
        maven("https://sadami3066.github.io/Sora-Maven") {
            content { includeGroup("io.github.sadami3066.sora.sdk") }
        }
        google()
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "sora"

val hostOnly = providers.gradleProperty("sora.hostOnly").orNull == "true" ||
    providers.gradleProperty("sora.pcOnly").orNull == "true" ||
    System.getenv("SORA_HOST_ONLY") == "1" ||
    System.getenv("SORA_PC_ONLY") == "1"

val hasAndroidSdk = !hostOnly && (
    !System.getenv("ANDROID_HOME").isNullOrBlank() ||
        !System.getenv("ANDROID_SDK_ROOT").isNullOrBlank() ||
        file("local.properties").isFile ||
        file("${System.getProperty("user.home")}/Android/Sdk").isDirectory ||
        file("${System.getProperty("user.home")}/Library/Android/sdk").isDirectory ||
        file("/usr/local/lib/android/sdk").isDirectory ||
        file("/opt/android-sdk").isDirectory
)

include(
    ":core:runtime-api",
    ":core:runtime",
    ":core:relay",
    ":apps:host",
)

if (hasAndroidSdk) {
    include(
        ":apps:android:app",
        ":apps:android:shell",
        ":apps:android:design",
        ":apps:android:plugin-api",
    )
}

val useLocalSdk = providers.gradleProperty("sora.localSdk").orNull == "true" ||
    System.getenv("SORA_LOCAL_SDK") == "1"
if (useLocalSdk) {
    val sdkDir = file("../Sora-KotlinSDK")
    if (sdkDir.isDirectory) {
        includeBuild(sdkDir) {
            dependencySubstitution {
                for (module in listOf("pi-ai", "pi-agent", "pi-coding-agent", "pi-mcp")) {
                    substitute(module("io.github.sadami3066.sora.sdk:$module"))
                        .using(project(":$module"))
                    substitute(module("io.github.sadami3066.sora.sdk:$module-jvm"))
                        .using(project(":$module"))
                    substitute(module("io.github.sadami3066.sora.sdk:$module-android"))
                        .using(project(":$module"))
                }
            }
        }
    }
}
