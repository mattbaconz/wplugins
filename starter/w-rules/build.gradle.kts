// GPL-3.0-only with the section 7 permission in LICENSE-EXCEPTION.md.
dependencies {
    compileOnly(libs.paper.api)
    // The Kernel jar ships the w-api classes at runtime.
    compileOnly(project(":w-api"))
    testImplementation(libs.paper.api)
    testImplementation(libs.mockbukkit)
    testImplementation(project(":w-api"))
    testImplementation(project(":w-kernel"))
    testImplementation(project(":w-economy"))
    testImplementation(libs.hikari)
    testImplementation(libs.sqlite)
}

tasks.processResources {
    val props = mapOf("version" to version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") { expand(props) }
}
