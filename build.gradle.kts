import groovy.json.JsonOutput
import groovy.json.JsonSlurper
import java.security.MessageDigest
import java.util.zip.ZipFile

plugins {
    base
}

subprojects {
    apply(plugin = "java-library")

    extensions.configure<JavaPluginExtension> {
        toolchain.languageVersion = JavaLanguageVersion.of(21)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-Xlint:deprecation,unchecked,rawtypes", "-parameters"))
    }

    tasks.withType<Javadoc>().configureEach {
        (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:none", "-quiet")
    }

    // Byte-for-byte repeatable archives, so published checksums can be reproduced.
    tasks.withType<AbstractArchiveTask>().configureEach {
        isPreserveFileTimestamps = false
        isReproducibleFileOrder = true
    }

    val libs = rootProject.extensions.getByType<VersionCatalogsExtension>().named("libs")
    dependencies {
        "testImplementation"(libs.findLibrary("junit").get())
        "testRuntimeOnly"(libs.findLibrary("junit-launcher").get())
    }

    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        maxHeapSize = "2g"
        // Test classes spread over a few JVMs, without taking over the whole machine.
        maxParallelForks = (Runtime.getRuntime().availableProcessors() / 4).coerceIn(1, 4)
        systemProperty("junit.jupiter.execution.parallel.enabled", "true")
        systemProperty("junit.jupiter.execution.parallel.mode.default", "concurrent")
        systemProperty("junit.jupiter.execution.parallel.config.strategy", "dynamic")
        systemProperty("junit.jupiter.execution.parallel.config.dynamic.factor", "0.5")
        testLogging {
            events("failed", "skipped")
            exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
    }
}

// ---- the plugin catalog

val catalogJars by configurations.creating {
    isCanBeConsumed = false
}

dependencies {
    for (name in listOf("secrets", "android")) {
        catalogJars(project(path = ":plugin-$name", configuration = "pluginJar"))
    }
}

/** Describes the plugins from this repository in registry/plugins.json. Entries of other people stay as they are. */
val updateCatalog by tasks.registering {
    group = "publishing"
    description = "Writes versions and checksums of DeadBean's own plugins into registry/plugins.json"
    val jars: FileCollection = catalogJars
    val catalog = layout.projectDirectory.file("registry/plugins.json").asFile
    val release = "https://github.com/Soxs/DeadBean/releases/download/v$version"
    inputs.files(jars)
    outputs.file(catalog)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val before = if (catalog.exists()) (JsonSlurper().parse(catalog) as Map<String, Any>)["plugins"] as List<Map<String, Any>> else listOf()
        val own = jars.files.sortedBy { it.name }.map { jar ->
            val info = ZipFile(jar).use { zip -> JsonSlurper().parse(zip.getInputStream(zip.getEntry("deadbean-plugin.json"))) as Map<*, *> }
            val checksum = MessageDigest.getInstance("SHA-256").digest(jar.readBytes()).joinToString("") { "%02x".format(it) }
            val known = before.find { it["id"] == info["id"] }
            linkedMapOf(
                "id" to info["id"], "name" to info["name"], "description" to info["description"], "author" to info["author"],
                "version" to info["version"], "api" to info["api"], "url" to "$release/${jar.name}", "sha256" to checksum,
                "homepage" to info["homepage"], "tags" to (known?.get("tags") ?: listOf<String>()),
            )
        }
        val others = before.filter { entry -> own.none { it["id"] == entry["id"] } }
        catalog.writeText(JsonOutput.prettyPrint(JsonOutput.toJson(mapOf("plugins" to own + others))) + "\n")
    }
}

/** Everything that belongs to a release, in one folder. */
val release by tasks.registering(Sync::class) {
    group = "distribution"
    description = "Collects the application and the plugins in build/release"
    from(catalogJars)
    from(project(":deadbean-app").layout.buildDirectory.dir("libs")) { include("deadbean-$version.jar", "deadbean-$version-sources.jar") }
    from(project(":deadbean-app").layout.buildDirectory.dir("dist"))
    into(layout.buildDirectory.dir("release"))
    dependsOn(":deadbean-app:assemble")
}
