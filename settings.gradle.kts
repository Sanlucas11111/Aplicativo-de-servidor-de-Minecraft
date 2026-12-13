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

rootProject.name = "MineHostAndroid"

include(":app")
include(":core:common")
include(":core:model")
include(":core:database")
include(":core:runtime")
include(":core:server")
include(":core:network")
include(":core:orchestrator")
