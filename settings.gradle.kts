pluginManagement {
    repositories {
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

rootProject.name = "M0"

include(":app")
include(":core:design")
include(":core:domain")
include(":core:data")
include(":extract")
include(":ingest")
include(":intelligence")
include(":llama-runtime")
include(":billing")
include(":feature:chat")
include(":feature:memory")
include(":feature:search")
include(":eval")
