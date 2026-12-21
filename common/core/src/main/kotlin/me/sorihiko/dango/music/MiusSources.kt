package me.sorihiko.dango.music

import dev.newpipemusic.extractor.ExtractorService
import me.sorihiko.dango.lyrics.Lyrics

/**
 * miusplayer sources: YouTube + SoundCloud search/playback via
 * NewPipe Extractor, Spotify playlists synced and matched to YouTube.
 * UI is DangoMusic's (GPL-3.0); source logic is miusplayer's.
 */
object MiusSources {
    private fun toTrack(hit: ExtractorService.SearchHit, source: MusicSource): NeteaseTrack =
        NeteaseTrack(
            id = MusicSources.stableId(source, hit.url()),
            name = hit.title(),
            artists = listOf(hit.uploader()),
            durationMs = 0,
            coverUrl = hit.coverUrl(),
            source = source,
            nativeId = hit.url(),
        )

    val youtube = object : MusicSourceApi {
        override val source = MusicSource.YOUTUBE
        override fun search(query: String): List<NeteaseTrack> =
            ExtractorService.search(query).get().map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
            val resolved = ExtractorService.resolve(track.nativeId).get()
            return NeteaseApi.SongUrl(resolved.streamUrl(), false)
        }
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
    }

    val soundcloud = object : MusicSourceApi {
        override val source = MusicSource.SOUNDCLOUD
        override fun search(query: String): List<NeteaseTrack> =
            listOf(ExtractorService.soundCloudSearch(query).get()).map { r -> ExtractorService.SearchHit(r.title(), r.uploader(), r.sourceUrl(), "") }.map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
            val resolved = ExtractorService.resolve(track.nativeId).get()
            return NeteaseApi.SongUrl(resolved.streamUrl(), false)
        }
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
    }

    val spotify = object : MusicSourceApi {
        override val source = MusicSource.SPOTIFY
        override fun search(query: String): List<NeteaseTrack> =
            ExtractorService.search(query).get().map { toTrack(it, MusicSource.YOUTUBE) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? =
            youtube.songUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = null
    }
}
