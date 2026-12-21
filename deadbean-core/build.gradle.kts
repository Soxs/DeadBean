description = "DeadBean engine: workspace, bytecode, assembler, decompilers, analysis and the plugin API"

val agent by configurations.creating {
    isCanBeConsumed = false
    isCanBeResolved = true
}

dependencies {
    api(libs.bundles.asm)
    api(libs.gson)
    implementation(libs.cfr)
    implementation(libs.vineflower)
    implementation(libs.procyon)
    implementation(libs.ecj)
    agent(project(path = ":deadbean-boot", configuration = "agent"))
}

tasks.processResources {
    val version = project.version.toString()
    inputs.property("version", version)
    filesMatching("dev/deadbean/version.txt") {
        expand("version" to version)
    }
    from(agent) {
        into("dev/deadbean/attach")
        rename { "agent.jar" }
    }
}
