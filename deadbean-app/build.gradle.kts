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

tasks.jar {
    archiveClassifier = "thin"
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}
