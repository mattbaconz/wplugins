plugins {
    id("com.gradleup.shadow") version "9.6.1" apply false
}

subprojects {
    apply(plugin = "java-library")
    group = rootProject.property("w.doctor.group") as String
    version = rootProject.property("w.doctor.version") as String

    dependencies {
        "testImplementation"(platform("org.junit:junit-bom:5.14.4"))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    // Every jar carries the licence, the bundled libraries' notices (THIRD-PARTY-NOTICES.md) and the KB data terms (KB-TERMS.md).
    tasks.withType<Jar>().configureEach {
        from(rootProject.files("LICENSE", "NOTICE", "THIRD-PARTY-NOTICES.md", "KB-TERMS.md")) { into("META-INF") }
        duplicatesStrategy = DuplicatesStrategy.EXCLUDE  // shadow jars also get them from the engine jar
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.add("-Xlint:deprecation,unchecked")
    }

    // Skipped is not passed (W Standard).
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        var skipped = 0L
        addTestListener(object : TestListener {
            override fun beforeSuite(suite: TestDescriptor) {}
            override fun beforeTest(test: TestDescriptor) {}
            override fun afterTest(test: TestDescriptor, result: TestResult) {}
            override fun afterSuite(suite: TestDescriptor, result: TestResult) {
                if (suite.parent == null) skipped = result.skippedTestCount
            }
        })
        doLast { if (skipped > 0) throw GradleException("$skipped skipped test(s); skipped is not passed") }
    }
}
