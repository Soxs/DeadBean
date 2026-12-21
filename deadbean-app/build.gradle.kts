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
}

tasks.assemble {
    dependsOn(tasks.shadowJar)
}

tasks.jar {
    archiveClassifier = "thin"
}
