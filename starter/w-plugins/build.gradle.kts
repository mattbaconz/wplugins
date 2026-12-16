// GPL-3.0-only with the section 7 permission in LICENSE-EXCEPTION.md.
// All-in-one modular WPlugins jar: drop one jar into plugins/ and toggle modules in config.yml.
val bundledModules = listOf("w-api", "w-kernel", "w-economy", "w-claims", "w-rules", "w-essentials", "w-rewards")
val langModules = listOf("w-kernel", "w-economy", "w-claims", "w-rules", "w-essentials", "w-rewards")

dependencies {
    compileOnly(libs.paper.api)
    compileOnly(libs.hikari)
    compileOnly(libs.sqlite)
    compileOnly(libs.placeholderapi) { isTransitive = false }
    compileOnly(libs.miniplaceholders.api) { isTransitive = false }
    compileOnly(libs.vault.api) { isTransitive = false }
    compileOnly(libs.vaultunlocked.api) { isTransitive = false }
    compileOnly(libs.bluemap.api)
    compileOnly(libs.squaremap.api) { isTransitive = false }
    compileOnly(libs.dynmap.api)
    compileOnly(libs.worldguard.core) { isTransitive = false }
    compileOnly(libs.worldguard.bukkit) { isTransitive = false }
    compileOnly(libs.worldedit.core) { isTransitive = false }
    compileOnly(libs.worldedit.bukkit) { isTransitive = false }

    implementation(project(":w-api"))
    implementation(project(":w-kernel"))
    implementation(project(":w-economy"))
    implementation(project(":w-claims"))
    implementation(project(":w-rules"))
    implementation(project(":w-essentials"))
    implementation(project(":w-rewards"))

    testImplementation(libs.paper.api)
    testImplementation(libs.mockbukkit)
    testImplementation(libs.hikari)
    testImplementation(libs.sqlite)
    testImplementation(libs.placeholderapi) { isTransitive = false }
    testImplementation(libs.miniplaceholders.api) { isTransitive = false }
    testImplementation(libs.vault.api) { isTransitive = false }
    testImplementation(libs.vaultunlocked.api) { isTransitive = false }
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
    // Copy each bundled module's lang files under lang/<module>/ so they never collide inside one jar or test classpath.
    for (mod in langModules) {
        from(project(":$mod").file("src/main/resources/lang")) {
            into("lang/$mod")
        }
    }
    from(project(":w-kernel").file("src/main/resources/w-kernel-libraries.txt"))
    filesMatching(listOf("paper-plugin.yml", "w-kernel-libraries.txt")) { expand(props) }
}

tasks.jar {
    archiveBaseName.set("WPlugins")
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    for (mod in bundledModules) {
        val modJar = project(":$mod").tasks.named<Jar>("jar")
        dependsOn(modJar)
        from(modJar.map { zipTree(it.archiveFile) }) {
            exclude("META-INF/MANIFEST.MF", "paper-plugin.yml", "w-kernel-libraries.txt", "lang/**")
        }
    }
}
