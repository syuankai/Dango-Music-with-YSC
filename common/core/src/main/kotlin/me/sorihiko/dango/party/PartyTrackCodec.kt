package me.sorihiko.dango.party

import com.google.gson.JsonObject
import me.sorihiko.dango.music.*

/** Only public song metadata goes into rooms. Each member resolves URLs with their own login. */
internal object PartyTrackCodec {
    fun write(track: NeteaseTrack): JsonObject = JsonObject().apply {
        addProperty("trackId", if (track.source == MusicSource.YOUTUBE) track.id else 0L)
        addProperty("source", track.source.key); addProperty("nativeId", track.nativeId)
        addProperty("mediaId", track.mediaId); addProperty("albumId", track.albumId)
        if (track.albumName.isNotEmpty()) addProperty("albumName", track.albumName)
        addProperty("name", track.name); addProperty("artists", track.artists.joinToString(" / "))
        addProperty("cover", track.coverUrl); addProperty("duration", track.durationMs)
    }
    fun read(data: JsonObject): NeteaseTrack? {
        val key = data.text("source").ifEmpty { "youtube" }
        val source = MusicSource.values().firstOrNull { it.key == key } ?: return null
        val nativeRaw = data.text("nativeId").ifEmpty { data.text("trackId") }
        val native = nativeRaw.take(2048)
        if (native.isEmpty()) return null
        val id = MusicSources.stableId(source, native)
        val media = data.text("mediaId").ifEmpty { native }
        val album = data.text("albumId")
        return NeteaseTrack(id, data.text("name").take(1024), data.text("artists").take(2048).split(" / ").filter { it.isNotEmpty() },
            data.number("duration").coerceIn(0,24*60*60*1000L), data.text("cover").take(4096), source,native,media,album)
            .apply { if (album.isNotEmpty()) albumName = data.text("albumName").take(1024) }
    }
    private fun validMid(value: String) = value.matches(Regex("[A-Za-z0-9]{1,64}"))
}
