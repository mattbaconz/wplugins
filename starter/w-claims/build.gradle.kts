// GPL-3.0-only with the section 7 permission in LICENSE-EXCEPTION.md.
dependencies {
    compileOnly(libs.paper.api)
    // The Kernel jar ships the w-api classes at runtime.
    compileOnly(project(":w-api"))
    // Web maps, used only when the server has them installed.
    compileOnly(libs.bluemap.api)
    compileOnly(libs.squaremap.api) { isTransitive = false }
    compileOnly(libs.dynmap.api)
    // WorldGuard, used only when the server has it installed.
    compileOnly(libs.worldguard.core) { isTransitive = false }
    compileOnly(libs.worldguard.bukkit) { isTransitive = false }
    compileOnly(libs.worldedit.core) { isTransitive = false }
    compileOnly(libs.worldedit.bukkit) { isTransitive = false }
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
