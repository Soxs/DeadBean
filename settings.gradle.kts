pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral()
    }
}

plugins {
    // Lets Gradle download JDK 21 when the machine does not already have one.
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

dependencyResolutionManagement {
    repositoriesMode = RepositoriesMode.FAIL_ON_PROJECT_REPOS
    repositories {
        mavenCentral()
    }
}

rootProject.name = "DeadBean"

include(
    "deadbean-boot",
    "deadbean-core",
    "deadbean-mcp",
    "deadbean-cli",
    "deadbean-ui",
    "deadbean-app",
)
