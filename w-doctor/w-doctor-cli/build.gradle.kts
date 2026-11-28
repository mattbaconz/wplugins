plugins {
    id("com.gradleup.shadow")
}

java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

dependencies {
    implementation(project(":w-doctor-engine"))
    implementation("info.picocli:picocli:4.7.7")
}

// The CLI carries the plugin's signed KB, so `scan <server>/plugins` needs no target server.
tasks.processResources {
    from(project(":w-doctor-paper").file("src/main/resources/kb")) { into("kb") }
}

// CLI-only fix release; the plugin stays 0.1.0 because the WStacks templates pin its jar by name and hash.
version = "0.1.1"

tasks.shadowJar {
    archiveFileName.set("WDoctor-CLI-${project.version}.jar")
    manifest {
        attributes("Main-Class" to "dev.pluglabs.w.doctor.cli.Main")
    }
}

tasks.named("assemble") { dependsOn(tasks.shadowJar) }
