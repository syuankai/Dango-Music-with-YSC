package me.sorihiko.dango.music

import dev.newpipemusic.extractor.ExtractorService
import dev.newpipemusic.extractor.SpotifyAccount
import me.sorihiko.dango.lyrics.Lyrics
import java.util.concurrent.ConcurrentHashMap

/**
 * miusplayer sources: YouTube + SoundCloud search/playback via
 * NewPipe Extractor, Spotify playlists synced and matched to YouTube.
 * UI is DangoMusic's (GPL-3.0); source logic is miusplayer's.
 *
 * There is no NetEase/QQ/Kugou content anywhere: recommend/charts are
 * YouTube search shelves, playlists are the user's Spotify playlists.
 */
object MiusSources {
    private fun toTrack(hit: ExtractorService.SearchHit, source: MusicSource): NeteaseTrack =
        NeteaseTrack(
            id = MusicSources.stableId(source, hit.url()),
            name = hit.title(),
            artists = listOf(hit.uploader()),
            durationMs = hit.durationSeconds() * 1000,
            coverUrl = hit.coverUrl(),
            source = source,
            nativeId = hit.url(),
        )

    /** Playlist-card id -> what to fetch when opened (YouTube query or Spotify playlist id). */
    private val shelfQueries = ConcurrentHashMap<Long, String>()
    private val spotifyPlaylists = ConcurrentHashMap<Long, String>()

    private fun shelf(source: MusicSource, name: String, query: String): NeteasePlaylist {
        val id = MusicSources.stableId(source, "shelf:$query")
        shelfQueries[id] = query
        return NeteasePlaylist(id, name, 0, "", false)
    }

    private fun shelfTracks(id: Long, source: MusicSource): List<NeteaseTrack> {
        val query = shelfQueries[id] ?: return emptyList()
        return ExtractorService.search(query).get().map { toTrack(it, source) }
    }

    private fun resolveUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        val resolved = ExtractorService.resolve(track.nativeId).get()
        if (track.durationMs <= 0 && resolved.durationSeconds() > 0) {
            track.durationMs = resolved.durationSeconds() * 1000
        }
        if (track.coverUrl.isEmpty() && !resolved.thumbnailUrl().isNullOrEmpty()) {
            track.coverUrl = resolved.thumbnailUrl()
        }
        return NeteaseApi.SongUrl(resolved.streamUrl(), false)
    }

    val youtube = object : MusicSourceApi {
        override val source = MusicSource.YOUTUBE
        override fun search(query: String): List<NeteaseTrack> =
            ExtractorService.search(query).get().map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
        override fun recommend(): List<NeteasePlaylist> = listOf(
            shelf(source, "熱門音樂", "熱門音樂 2026"),
            shelf(source, "台灣流行", "台灣流行音樂 熱門"),
            shelf(source, "日文歌曲", "J-POP 熱門歌曲"),
            shelf(source, "英文歌曲", "top hits english songs"),
            shelf(source, "動漫歌曲", "動漫主題曲 熱門"),
            shelf(source, "Lo-fi", "lofi hip hop beats"),
        )
        override fun charts(): List<NeteasePlaylist> = listOf(
            shelf(source, "YouTube 熱門", "熱門歌曲 排行榜"),
            shelf(source, "華語排行榜", "華語歌曲 排行榜 熱門"),
            shelf(source, "全球熱門", "global top songs chart"),
        )
        override fun playlistTracks(id: Long): List<NeteaseTrack> = shelfTracks(id, source)
    }

    val soundcloud = object : MusicSourceApi {
        override val source = MusicSource.SOUNDCLOUD
        override fun search(query: String): List<NeteaseTrack> =
            ExtractorService.soundCloudSearchHits(query).get().map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
        override fun recommend(): List<NeteasePlaylist> = emptyList()
        override fun charts(): List<NeteasePlaylist> = emptyList()
    }

    val spotify = object : MusicSourceApi {
        override val source = MusicSource.SPOTIFY
        // Spotify is metadata only: search/playback are matched on YouTube.
        override fun search(query: String): List<NeteaseTrack> =
            ExtractorService.search(query).get().map { toTrack(it, MusicSource.YOUTUBE) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
        override val libraryWarning: String
            get() = if (SpotifyAccount.isLoggedIn()) "" else "Spotify 尚未登入（點左上角登入）"
        override fun playlists(): List<NeteasePlaylist> {
            if (!SpotifyAccount.isLoggedIn()) return emptyList()
            return SpotifyAccount.myPlaylists().get().map { hit ->
                val id = MusicSources.stableId(source, "playlist:" + hit.url())
                spotifyPlaylists[id] = hit.url()
                NeteasePlaylist(id, hit.title(), 0, hit.coverUrl(), true)
            }
        }
        override fun playlistTracks(id: Long): List<NeteaseTrack> {
            val playlistId = spotifyPlaylists[id] ?: return shelfTracks(id, MusicSource.YOUTUBE)
            return SpotifyAccount.playlistTracks(playlistId).get().map { hit ->
                // nativeId is a "title artist" query; resolve() searches YouTube for it.
                toTrack(hit, source)
            }
        }
        override fun recommend(): List<NeteasePlaylist> = playlists()
        override fun charts(): List<NeteasePlaylist> = emptyList()
    }
}
