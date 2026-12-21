description = "DeadBean engine: workspace, bytecode, assembler, decompilers, analysis and the plugin API"

dependencies {
    api(libs.bundles.asm)
    api(libs.gson)
    implementation(libs.cfr)
    implementation(libs.vineflower)
    implementation(libs.procyon)
    implementation(libs.ecj)
}
