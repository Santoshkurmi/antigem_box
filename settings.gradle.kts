pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google {
            content {
                includeGroupByRegex("androidx.*")
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
            }
        }
        mavenCentral()
        maven("https://jitpack.io")
    }
}

rootProject.name = "AntiGemBox"
include(":app")
include(":xposed-lsplant")
include(":xposed-bridge")
include(":black-reflection")
include(":compiler")
include(":Bcore")
include(":mcp-bridge")
include(":samples:test-target-app")
include(":samples:test-module-api82")
include(":samples:test-module-api102")
