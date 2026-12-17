// GPL-3.0-only with the section 7 permission in LICENSE-EXCEPTION.md.
dependencies {
    compileOnly(libs.paper.api)
    compileOnly(project(":w-api"))

    testImplementation(libs.paper.api)
    testImplementation(libs.mockbukkit)
    testImplementation(project(":w-api"))
    testImplementation(project(":w-kernel"))
    testImplementation(project(":w-economy"))
    testImplementation(libs.hikari)
    testImplementation(libs.sqlite)
}

// The resource pack with the crate models, zipped the same way every time so that its hash only
// changes with its files: the copy on GitHub has to match the one in the jar.
val pack = tasks.register<Zip>("pack") {
    from("src/main/pack")
    archiveFileName.set("wplugins-pack.zip")
    destinationDirectory.set(layout.buildDirectory.dir("pack"))
    isPreserveFileTimestamps = false
    isReproducibleFileOrder = true
}

tasks.processResources {
    from(pack)
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") { expand(props) }
}
