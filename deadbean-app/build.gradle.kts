import org.gradle.internal.os.OperatingSystem

plugins {
    alias(libs.plugins.shadow)
}

description = "The complete application in one jar"

dependencies {
    implementation(project(":deadbean-boot"))
    implementation(project(":deadbean-cli"))
    implementation(project(":deadbean-ui"))
    // Only for the annotations on the command classes.
    compileOnly(libs.picocli)
}

tasks.shadowJar {
    archiveBaseName = "deadbean"
    archiveClassifier = ""
    manifest {
        attributes(
            "Main-Class" to "dev.deadbean.boot.Boot",
            "Implementation-Title" to "DeadBean",
            "Implementation-Version" to project.version,
            "Multi-Release" to "true",
            // The look and feel loads a small native library. Newer versions of Java want to be told.
            "Enable-Native-Access" to "ALL-UNNAMED",
        )
    }
    filesMatching("META-INF/services/**") {
        duplicatesStrategy = DuplicatesStrategy.INCLUDE
    }
    mergeServiceFiles()
    // Signatures and module descriptors describe the original jars, not this one.
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA", "module-info.class", "META-INF/versions/*/module-info.class")
    exclude("META-INF/maven/**", "about.html", "about_files/**")
    from(rootProject.files("LICENSE", "THIRD_PARTY.md")) {
        into("META-INF/deadbean")
    }
    from(rootProject.file("licenses")) {
        into("META-INF/deadbean/licenses")
    }
}

/** Everything in the application has to be listed with its licence. */
val checkNotices by tasks.registering {
    val notices = rootProject.file("THIRD_PARTY.md")
    val libraries = configurations.runtimeClasspath.get().incoming.artifacts.resolvedArtifacts.map { artifacts ->
        artifacts.mapNotNull { (it.id.componentIdentifier as? ModuleComponentIdentifier)?.run { "$group:$module" } }.sorted()
    }
    inputs.property("libraries", libraries)
    inputs.file(notices)
    outputs.upToDateWhen { true }
    doLast {
        val text = notices.readText()
        val missing = libraries.get().filter { "`$it`" !in text && "`${it.substringBefore(':')}`" !in text }
        check(missing.isEmpty()) { "THIRD_PARTY.md does not mention " + missing.joinToString() }
    }
}

tasks.check {
    dependsOn(checkNotices)
}

// Plugins are compiled against the application, so these are the sources an IDE looks for.
val sourcesJar by tasks.registering(Jar::class) {
    archiveBaseName = "deadbean"
    archiveClassifier = "sources"
    for (module in listOf("deadbean-core", "deadbean-mcp")) {
        from(project(":$module").layout.projectDirectory.dir("src/main/java"))
    }
}

tasks.jar {
    archiveClassifier = "thin"
}

// ---- a folder that runs on every system with Java

val portable by tasks.registering(Zip::class) {
    group = "distribution"
    description = "Packs the jar with start scripts"
    archiveBaseName = "deadbean"
    destinationDirectory = layout.buildDirectory.dir("dist")
    into("deadbean-$version") {
        from(rootProject.files("LICENSE", "THIRD_PARTY.md"))
        into("licenses") {
            from(rootProject.file("licenses"))
        }
        into("docs") {
            from(rootProject.file("docs")) { include("*.md") }
        }
        into("bin") {
            from("src/dist/bin")
            filePermissions { unix("rwxr-xr-x") }
        }
        into("lib") {
            from(tasks.shadowJar) { rename { "deadbean.jar" } }
        }
    }
}

// ---- programs and installers that bring their own Java

val packagingInput by tasks.registering(Sync::class) {
    from(tasks.shadowJar) { rename { "deadbean.jar" } }
    into(layout.buildDirectory.dir("packaging/input"))
}

/** @param type what jpackage makes: app-image, msi, dmg, deb and so on */
fun registerPackage(name: String, type: String) = tasks.register<Exec>(name) {
    group = "distribution"
    description = "Builds DeadBean as $type with jpackage"
    val system = OperatingSystem.current()
    val target = layout.buildDirectory.dir("packaging/$type")
    val packaging = layout.projectDirectory.dir("src/packaging")
    val jdk = javaToolchains.launcherFor(java.toolchain).get().metadata.installationPath
    inputs.dir(layout.buildDirectory.dir("packaging/input"))
    inputs.dir(packaging)
    outputs.dir(target)
    dependsOn(packagingInput)
    doFirst { target.get().asFile.deleteRecursively() }
    val icon = when {
        system.isWindows -> "deadbean.ico"
        system.isMacOsX -> "deadbean.icns"
        else -> "deadbean.png"
    }
    commandLine(
        jdk.file("bin/jpackage").asFile.path,
        "--type", type, "--dest", target.get().asFile.path,
        "--name", if (system.isLinux) "deadbean" else "DeadBean",
        "--app-version", project.version.toString(), "--vendor", "DeadBean",
        "--description", "Takes compiled Java apart and puts it back together",
        "--copyright", "MIT License",
        "--input", layout.buildDirectory.dir("packaging/input").get().asFile.path,
        "--main-jar", "deadbean.jar", "--main-class", "dev.deadbean.app.Main",
        "--icon", packaging.file(icon).asFile.path,
        "--java-options", "--enable-native-access=ALL-UNNAMED",
        // The platform's classes are what programs are analysed against, so all of java.* comes along.
        "--add-modules", "java.se,jdk.accessibility,jdk.attach,jdk.charsets,jdk.compiler,jdk.crypto.ec,jdk.httpserver,jdk.localedata,jdk.unsupported,jdk.zipfs",
        "--jlink-options", "--strip-debug --no-header-files --no-man-pages --strip-native-commands --compress=zip-6",
    )
    if (system.isWindows) {
        args("--add-launcher", "deadbean-cli=" + packaging.file("deadbean-cli.properties").asFile.path)
    }
    if (system.isMacOsX) {
        args("--mac-package-identifier", "dev.deadbean", "--mac-app-category", "developer-tools")
    }
    if (type != "app-image") {
        args("--about-url", "https://github.com/Soxs/DeadBean", "--file-associations", packaging.file("project-file.properties").asFile.path)
        if (!system.isMacOsX) {
            args("--license-file", rootProject.file("LICENSE").path)
        }
        if (system.isWindows) {
            args("--win-menu", "--win-shortcut-prompt", "--win-dir-chooser", "--win-per-user-install", "--win-upgrade-uuid", "6d1f2c38-52c7-4a5e-9d3b-0d0e8bea4001")
        }
        if (system.isLinux) {
            args("--linux-shortcut", "--linux-menu-group", "Development", "--linux-app-category", "devel")
            args("--linux-deb-maintainer", "Soxs@users.noreply.github.com", "--resource-dir", packaging.dir("linux").asFile.path)
        }
    }
}

registerPackage("appImage", "app-image")
for (type in listOf("msi", "exe", "dmg", "pkg", "deb", "rpm")) {
    registerPackage("package${type.replaceFirstChar(Char::uppercase)}", type)
}

tasks.assemble {
    dependsOn(tasks.shadowJar, sourcesJar, portable)
}
