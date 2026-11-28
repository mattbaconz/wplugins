// Shared conventions for every W project. One place, no build-logic plugin until a second repo needs it.
val catalog = libs

subprojects {
    apply(plugin = "java-library")
    group = rootProject.property("w.group") as String
    version = rootProject.property("w.version") as String

    extensions.configure<JavaPluginExtension> { toolchain.languageVersion.set(JavaLanguageVersion.of(21)) }

    dependencies {
        "testImplementation"(platform(catalog.junit.bom))
        "testImplementation"("org.junit.jupiter:junit-jupiter")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    // Licence texts ride in every jar: w-api is Apache-2.0, the rest GPL-3.0-only with the section 7 permission.
    // The WPlugins bundle merges its modules' jars, so it carries all three.
    tasks.withType<Jar>().configureEach {
        from(rootProject.files(if (project.name == "w-api") listOf("LICENSE-APACHE") else listOf("LICENSE-GPL", "LICENSE-EXCEPTION.md"))) { into("META-INF") }
    }

    tasks.withType<JavaCompile>().configureEach {
        options.release.set(21)
        options.encoding = "UTF-8"
        options.compilerArgs.add("-Xlint:deprecation,unchecked")
    }

    // Skipped is not passed (BLUEPRINT §6.11): MockBukkit marks unimplemented calls as skipped.
    tasks.withType<Test>().configureEach {
        useJUnitPlatform()
        jvmArgs("--enable-native-access=ALL-UNNAMED")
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

    // Static rules (BLUEPRINT §6.11). Runtime rules (main-thread I/O, wrong-region access) are the debug guard's job.
    val staticRules = tasks.register("staticRules") {
        val src = fileTree("src/main")
        inputs.files(src)
        doLast {
            val rules = listOf(
                Regex("""\bChatColor\b""") to "legacy ChatColor; use MiniMessage",
                Regex("""§|\\u00[aA]7""") to "section-sign colour code; use MiniMessage",
                Regex("""import\s+net\.minecraft\.""") to "NMS import; Paper API only",
                Regex("""import\s+org\.bukkit\.craftbukkit\.""") to "CraftBukkit import; Paper API only",
                Regex("""getWorld\(\s*"""") to "world looked up by name; store the world key or UUID",
                Regex("[\u1D00-\u1D22\u0262\u026A\u0274\u0276\u0280\u0281\u028F\u0299\u029B\u029C\u029F\uA730\uA731\uA7AF]")
                    to "unicode small caps; screen readers can't read them, so use plain letters",
            )
            val hits = mutableListOf<String>()
            src.matching { include("**/plugin.yml") }.forEach { hits += "${it.relativeTo(projectDir)}: plugin.yml; use paper-plugin.yml and Brigadier" }
            src.matching { include("**/*.java", "**/lang/*.properties") }.forEach { f ->
                f.readLines().forEachIndexed { i, line ->
                    rules.forEach { (re, why) -> if (re.containsMatchIn(line)) hits += "${f.relativeTo(projectDir)}:${i + 1}: $why" }
                }
            }
            if (hits.isNotEmpty()) throw GradleException("static rules failed:\n" + hits.joinToString("\n"))
        }
    }
    tasks.named("check") { dependsOn(staticRules) }
}
