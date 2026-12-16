rootProject.name = "w-starter"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
        // Vault's API is only on JitPack. The local Maven cache comes first, so a machine that has it never refetches.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://jitpack.io"))
            filter { includeGroup("com.github.MilkBowl") }
        }
        // VaultUnlocked's API is only on its author's CodeMC repository.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://repo.codemc.io/repository/creatorfromhell/"))
            filter { includeModule("net.milkbowl.vault", "VaultUnlockedAPI") }
        }
        // PlaceholderAPI is only on HelpChat's repository.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://repo.extendedclip.com/releases/"))
            filter { includeGroup("me.clip") }
        }
        // BlueMap's API is only on its own repository.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://repo.bluecolored.de/releases"))
            filter { includeGroup("de.bluecolored") }
        }
        // Dynmap's API is only on its author's repository.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://repo.mikeprimm.com/"))
            filter { includeGroup("us.dynmap") }
        }
        // WorldGuard and WorldEdit are only on EngineHub's repository.
        exclusiveContent {
            forRepositories(mavenLocal(), maven("https://maven.enginehub.org/repo/"))
            filter {
                includeGroup("com.sk89q.worldguard")
                includeGroup("com.sk89q.worldedit")
                // WorldEdit's POM imports this BOM, so Gradle needs it to read the POM.
                includeGroup("org.enginehub.lin-bus")
            }
        }
    }
}

include("w-api", "w-kernel", "w-economy", "w-claims", "w-rules", "w-essentials", "w-rewards", "w-plugins")
