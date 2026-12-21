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

// Plugins that are developed together with DeadBean. They only use what every other plugin can use, too.
for (name in listOf("secrets", "android")) {
    include("plugin-$name")
    project(":plugin-$name").projectDir = file("plugins/$name")
}
