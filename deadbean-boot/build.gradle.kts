description = "Launcher and JVM attach agent, both compiled for Java 8 so they start on any JVM"

tasks.withType<JavaCompile>().configureEach {
    options.release = 8
    // Java 8 output is deprecated but exactly what these classes need.
    options.compilerArgs.add("-Xlint:-options")
}

val agentJar by tasks.registering(Jar::class) {
    archiveBaseName = "deadbean-agent"
    from(sourceSets.main.get().output) {
        include("dev/deadbean/agent/**")
    }
    manifest {
        attributes(
            "Agent-Class" to "dev.deadbean.agent.Agent",
            "Can-Redefine-Classes" to "true",
            "Can-Retransform-Classes" to "true",
        )
    }
}

val agent by configurations.creating {
    isCanBeConsumed = true
    isCanBeResolved = false
}

artifacts {
    add(agent.name, agentJar)
}
