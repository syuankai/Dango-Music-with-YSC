// 核心：事件、模块、设置、网易云接口、播放器、一起听歌。不碰任何绘图。
dependencies {
    "implementation"("org.jcraft:jorbis:0.0.17")     // Ogg Vorbis 解码
    "implementation"("javazoom:jlayer:1.0.1")       // MP3 解码
    // YouTube WebM/Opus + M4A/AAC decoding (same version as native edition).
    // Natives are required: Opus/AAC decoding is native, not pure Java.
    // Minecraft ships slf4j; httpclient is NOT in vanilla/Fabric/NeoForge (only Forge),
    // so version projects shade+relocate it (see root/modern26 build.gradle.kts).
    "implementation"("dev.arbjerg:lavaplayer:2.2.7") {
        exclude(group = "org.slf4j")
        exclude(group = "org.apache.httpcomponents")
        exclude(group = "commons-logging")
        exclude(group = "commons-codec")
        exclude(group = "commons-io")
        exclude(group = "org.apache.commons", module = "commons-lang3")
    }
    "implementation"("dev.arbjerg:lava-common:2.2.7") { exclude(group = "org.slf4j") }
    "implementation"("dev.arbjerg:lavaplayer-natives:2.2.7")
}
