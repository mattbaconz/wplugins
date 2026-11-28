plugins {
    id("com.gradleup.shadow")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(21)
}

dependencies {
    compileOnly("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
    implementation(project(":w-doctor-engine"))

    testImplementation("io.papermc.paper:paper-api:1.21.4-R0.1-SNAPSHOT")
}

tasks.processResources {
    val props = mapOf("version" to project.version.toString())
    inputs.properties(props)
    filesMatching("paper-plugin.yml") { expand(props) }
}

tasks.shadowJar {
    archiveFileName.set("WDoctor-${project.version}.jar")
    relocate("org.objectweb.asm", "dev.pluglabs.w.doctor.libs.asm")
    relocate("org.yaml.snakeyaml", "dev.pluglabs.w.doctor.libs.snakeyaml")
    relocate("com.google.gson", "dev.pluglabs.w.doctor.libs.gson")
    exclude("META-INF/*.SF", "META-INF/*.DSA", "META-INF/*.RSA")
}

tasks.named("assemble") { dependsOn(tasks.shadowJar) }
