description = "Command line"

dependencies {
    api(project(":deadbean-core"))
    implementation(project(":deadbean-mcp"))
    implementation(libs.picocli)
}
