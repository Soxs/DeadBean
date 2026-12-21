description = "Desktop workbench"

dependencies {
    api(project(":deadbean-core"))
    implementation(project(":deadbean-mcp"))
    implementation(libs.flatlaf)
    implementation(libs.rsyntaxtextarea)
    implementation(libs.autocomplete)
    implementation(libs.jetbrains.mono)
    testImplementation(testFixtures(project(":deadbean-core")))
}

// Renders the pictures in the documentation from a real window:
// ./gradlew :deadbean-ui:screenshots --args="some.jar ../assets/screenshots dark"
tasks.register<JavaExec>("screenshots") {
    group = "documentation"
    description = "Renders pictures of the workbench"
    classpath = sourceSets.test.get().runtimeClasspath
    mainClass = "dev.deadbean.ui.Screenshots"
    // Text is measured for the size it is painted in.
    systemProperty("sun.java2d.uiScale", "2")
    javaLauncher = javaToolchains.launcherFor(java.toolchain)
}
