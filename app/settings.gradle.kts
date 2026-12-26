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
    }
}

rootProject.name = "eam-app"
include(":app")
include(":core:core-network")
include(":core:core-db")
include(":core:core-sync")
include(":core:core-security")
include(":core:core-device")
include(":core:core-ui")
include(":feature:feature-login")
