// GPL-3.0-only with the section 7 permission in LICENSE-EXCEPTION.md.
dependencies {
    compileOnly(libs.paper.api)
    // Never shaded: WKernelLoader gets them at startup through Paper's Maven Central mirror.
    compileOnly(libs.hikari)
    compileOnly(libs.sqlite)
    // Optional: the Kernel serves W placeholders through them when they are installed.
    compileOnly(libs.placeholderapi) { isTransitive = false }
    compileOnly(libs.miniplaceholders.api) { isTransitive = false }
    implementation(project(":w-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.mockbukkit)
    testImplementation(libs.hikari)
    testImplementation(libs.sqlite)
    testImplementation(libs.placeholderapi) { isTransitive = false }
    testImplementation(libs.miniplaceholders.api) { isTransitive = false }
}

tasks.processResources {
    fun coords(lib: Provider<MinimalExternalModuleDependency>) =
        lib.get().let { "${it.module}:${it.versionConstraint.requiredVersion}" }
    val props = mapOf(
        "version" to version.toString(),
        "hikari" to coords(libs.hikari),
        "sqlite" to coords(libs.sqlite),
    )
    inputs.properties(props)
    filesMatching(listOf("paper-plugin.yml", "w-kernel-libraries.txt")) { expand(props) }
}

// The Kernel ships the w-api classes (BLUEPRINT §6.2).
tasks.jar {
    val api = project(":w-api").tasks.named<Jar>("jar")
    dependsOn(api)
    from(api.map { zipTree(it.archiveFile) }) { exclude("META-INF/MANIFEST.MF") }
}
