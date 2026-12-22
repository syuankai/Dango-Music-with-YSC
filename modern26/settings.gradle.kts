pluginManagement {
    repositories {
        maven("https://maven.fabricmc.net/") { name = "Fabric" }
        maven("https://maven.neoforged.net/releases/") { name = "NeoForge" }
        gradlePluginPortal()
        mavenCentral()
        maven { url = uri("https://jitpack.io") }
    }
}
rootProject.name = "miusplayer-26"
includeBuild("../common")
val targets = listOf("26.1.2-fabric", "26.1.2-neoforge", "26.2-fabric", "26.2-neoforge", "26.3-fabric", "26.3-neoforge")
targets.forEach {
    include(it)
    project(":$it").projectDir = file("versions/$it")
}
