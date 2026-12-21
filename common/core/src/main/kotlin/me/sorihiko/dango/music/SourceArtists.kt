package me.sorihiko.dango.music

class SourceArtist(
    val source: MusicSource,
    val id: String,
    val name: String,
    val picUrl: String,
    val alias: List<String>,
    val brief: String,
    val songCount: Int,
    val albumCount: Int,
    val hotSongs: List<NeteaseTrack>,
)
