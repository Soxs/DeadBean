plugins {
    alias(libs.plugins.shadow)
}

description = "Plugin: opens Android apps"
version = "1.0.0"

base.archivesName = "deadbean-android"

dependencies {
    // DeadBean provides these classes when the plugin runs.
    compileOnly(project(":deadbean-core"))
    implementation(libs.dex2jar)
    testImplementation(project(":deadbean-core"))
}

// Everything the converter needs goes into the plugin. Its ASM gets a package of its own, because the converter
// uses parts of it that are not meant to be used from outside, which only works within one class loader.
tasks.shadowJar {
    archiveClassifier = ""
    relocate("org.objectweb.asm", "dev.deadbean.android.lib.asm")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "META-INF/maven/**", "module-info.class", "META-INF/versions/**", "res/**")
    // Only needed to turn classes into Android code.
    exclude("com/android/dx/**", "com/android/dex/**", "com/android/multidex/**")
    from("NOTICE")
}

// The finished jar is installed in a test.
tasks.test {
    val jar = tasks.shadowJar.flatMap { it.archiveFile }
    inputs.file(jar)
    jvmArgumentProviders += CommandLineArgumentProvider { listOf("-Dplugin.jar=${jar.get().asFile}") }
}

tasks.jar {
    archiveClassifier = "thin"
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

// For the catalog in registry/plugins.json.
val pluginJar by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}
artifacts.add(pluginJar.name, tasks.shadowJar)
