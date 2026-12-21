description = "Plugin: finds passwords, API keys and tokens left in programs"
version = "1.0.0"

base.archivesName = "deadbean-secrets"

dependencies {
    // DeadBean provides these classes when the plugin runs.
    compileOnly(project(":deadbean-core"))
    testImplementation(project(":deadbean-core"))
}

// The finished jar is installed in a test.
tasks.test {
    val jar = tasks.jar.flatMap { it.archiveFile }
    inputs.file(jar)
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dplugin.jar=${jar.get().asFile}") }
}

// For the catalog in registry/plugins.json.
val pluginJar by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(pluginJar.name, tasks.jar)
