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

tasks.shadowJar {
    archiveFileName.set("WDoctor-CLI-${project.version}.jar")
    manifest {
        attributes("Main-Class" to "dev.pluglabs.w.doctor.cli.Main")
    }
}

tasks.named("assemble") { dependsOn(tasks.shadowJar) }
