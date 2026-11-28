java {
    toolchain.languageVersion.set(JavaLanguageVersion.of(21))
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

dependencies {
    api("org.ow2.asm:asm:9.11.1")
    api("org.ow2.asm:asm-commons:9.11.1")
    api("org.yaml:snakeyaml:2.7")
    // error_prone_annotations is compile-time only (optional in Gson's own manifest); keep it out of the shadow jars.
    api("com.google.code.gson:gson:2.15.0") { exclude(group = "com.google.errorprone") }
}
