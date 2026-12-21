description = "Desktop workbench"

dependencies {
    api(project(":deadbean-core"))
    implementation(project(":deadbean-mcp"))
    implementation(libs.flatlaf)
    implementation(libs.rsyntaxtextarea)
    implementation(libs.autocomplete)
    implementation(libs.jetbrains.mono)
}
