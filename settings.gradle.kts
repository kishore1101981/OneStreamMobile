pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    maven { url = uri("https://maven.mozilla.org/maven2/") }
    repositories {
        google()
        mavenCentral()
    }
}
rootProject.name = "OneStreamMobile"
include(":app")
