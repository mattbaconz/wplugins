rootProject.name = "w-doctor"

dependencyResolutionManagement {
    repositories {
        mavenCentral()
        maven("https://repo.papermc.io/repository/maven-public/")
    }
}

include("w-doctor-engine", "w-doctor-cli", "w-doctor-paper")
