package me.sorihiko.dango.music

import dev.newpipemusic.extractor.ExtractorService
import dev.newpipemusic.extractor.LyricsService
import dev.newpipemusic.extractor.SpotifyAccount
import dev.newpipemusic.extractor.SpotifyPublic
import me.sorihiko.dango.lyrics.LyricLine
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
    /**
     * Bounded wait with the real cause unwrapped. Plain .get() blocked
     * Library/player threads forever on a stuck extractor task and surfaced
     * "ExecutionException: ..." instead of the actual failure message.
     */
    private fun <T> await(
        future: java.util.concurrent.CompletableFuture<T>,
        seconds: Long,
        timeoutMessage: String = "請求逾時，換一首試試",
    ): T = try {
        future.get(seconds, java.util.concurrent.TimeUnit.SECONDS)
    } catch (e: java.util.concurrent.TimeoutException) {
        throw SourceAccessException(timeoutMessage)
    } catch (e: InterruptedException) {
        Thread.currentThread().interrupt()
        throw SourceAccessException("請求被中斷")
    } catch (e: java.util.concurrent.ExecutionException) {
        val cause = e.cause
        if (cause is SourceAccessException) throw cause
        throw SourceAccessException(cause?.message ?: e.message ?: "請求失敗")
    }

    private fun toTrack(hit: ExtractorService.SearchHit, source: MusicSource): NeteaseTrack =
        NeteaseTrack(
            id = MusicSources.stableId(source, hit.url()),
            name = hit.title(),
            artists = listOf(hit.uploader()).filter { it.isNotBlank() },
            durationMs = hit.durationSeconds() * 1000,
            coverUrl = hit.coverUrl(),
            source = source,
            nativeId = hit.url(),
        )

    /** Playlist-card id -> what to fetch when opened (YouTube query or Spotify playlist id). */
    private val shelfQueries = ConcurrentHashMap<Long, String>()
    private val spotifyPlaylists = ConcurrentHashMap<Long, String>()
    private val spotifyAlbums = ConcurrentHashMap<Long, String>()
    private fun spotifyId(track: NeteaseTrack): String =
        if (track.nativeId.startsWith("spotify:")) track.nativeId.removePrefix("spotify:").substringBefore('|') else ""

    /**
     * Public Spotify playlist/album links pasted into search, remembered
     * as playlist cards so they stay openable from the Spotify library
     * without login. Session-only (not persisted); newest first.
     */
    private class PublicPlaylist(
        val type: String,
        val spotifyId: String,
        val name: String,
        val coverUrl: String,
        val tracks: List<NeteaseTrack>,
    )
    private val publicPlaylists = ConcurrentHashMap<Long, PublicPlaylist>()
    private val publicPlaylistOrder = java.util.Collections.synchronizedList(mutableListOf<Long>())

    private fun rememberPublicPlaylist(result: SpotifyPublic.Result, tracks: List<NeteaseTrack>) {
        val id = MusicSources.stableId(MusicSource.SPOTIFY, "public:${result.type()}:${result.id()}")
        publicPlaylists[id] = PublicPlaylist(result.type(), result.id(), result.name(), result.coverUrl(), tracks)
        synchronized(publicPlaylistOrder) {
            publicPlaylistOrder.remove(id)
            publicPlaylistOrder.add(0, id)
        }
    }

    private fun publicPlaylistCards(): List<NeteasePlaylist> =
        synchronized(publicPlaylistOrder) { publicPlaylistOrder.toList() }.mapNotNull { id ->
            publicPlaylists[id]?.let {
                NeteasePlaylist(id, it.name, it.tracks.size, it.coverUrl, false, album = it.type == "album")
            }
        }

    /**
     * If [query] is a Spotify playlist/album/track link, fetch it via the
     * public embed page (no login) and return its tracks as Spotify
     * search results; playlist/album links are also remembered as cards.
     * Returns null for ordinary search text.
     */
    private fun spotifyLinkTracks(query: String): List<NeteaseTrack>? {
        val ref = try {
            SpotifyPublic.detect(query)
        } catch (e: RuntimeException) {
            throw SourceAccessException(e.message ?: "Spotify 連結不正確")
        } ?: return null
        val result = await(SpotifyPublic.fetch(ref), 30, "讀取 Spotify 連結逾時，稍後再試一次")
        val tracks = result.tracks().map { toTrack(it, MusicSource.SPOTIFY) }
        if (ref.type() != "track") rememberPublicPlaylist(result, tracks)
        return tracks
    }

    /** Shelf cover cache: query -> first result thumbnail (fetched once). */
    private val shelfCovers = ConcurrentHashMap<String, String>()

    private fun shelf(source: MusicSource, name: String, query: String): NeteasePlaylist {
        val id = MusicSources.stableId(source, "shelf:$query")
        shelfQueries[id] = query
        return NeteasePlaylist(id, name, 0, shelfCovers[query] ?: "", false)
    }

    /**
     * Build shelves with real covers: search each query in parallel and use
     * the first hit's thumbnail. Runs on Library's worker thread; results
     * are cached so later visits are instant. A failed search just leaves
     * that card blank instead of failing the whole page.
     */
    private fun shelves(source: MusicSource, vararg items: Pair<String, String>): List<NeteasePlaylist> {
        val pending = items.filter { !shelfCovers.containsKey(it.second) }
        if (pending.isNotEmpty()) {
            val futures = pending.map { (_, query) ->
                java.util.concurrent.CompletableFuture.supplyAsync {
                    val cover = try {
                        // Bounded: an unbounded .get() here pins a common-pool
                        // thread forever when the extractor stalls, and the
                        // caller's 20 s timeout cannot reclaim it.
                        val hits = when (source) {
                            MusicSource.SOUNDCLOUD -> await(ExtractorService.soundCloudSearchHits(query), 15)
                            MusicSource.SPOTIFY -> await(SpotifyAccount.searchTracks(query), 15)
                            else -> await(ExtractorService.search(query), 15)
                        }
                        hits.firstOrNull { !it.coverUrl().isNullOrEmpty() }?.coverUrl() ?: ""
                    } catch (_: Exception) { "" }
                    query to cover
                }
            }
            futures.forEach { f ->
                try {
                    val (query, cover) = f.get(20, java.util.concurrent.TimeUnit.SECONDS)
                    if (cover.isNotEmpty()) shelfCovers[query] = cover
                } catch (_: Exception) {}
            }
        }
        return items.map { (name, query) -> shelf(source, name, query) }
    }

    private fun shelfTracks(id: Long, source: MusicSource): List<NeteaseTrack> {
        val query = shelfQueries[id] ?: return emptyList()
        val hits = if (source == MusicSource.SOUNDCLOUD)
            await(ExtractorService.soundCloudSearchHits(query), 45)
        else await(ExtractorService.search(query), 45)
        return hits.map { toTrack(it, source) }
    }

    private fun resolveUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        val input = if (track.nativeId.startsWith("spotify:"))
            track.nativeId.substringAfter('|', track.name) else track.nativeId
        if (input.isBlank()) throw SourceAccessException("這首歌沒有可播放的連結")
        val resolved = await(ExtractorService.resolve(input), 30, "解析播放地址逾時，換一首試試")
        if (resolved.durationSeconds() > 0) {
            track.durationMs = resolved.durationSeconds() * 1000
        }
        if (track.coverUrl.isEmpty() && !resolved.thumbnailUrl().isNullOrEmpty()) {
            track.coverUrl = resolved.thumbnailUrl()
        }
        // Carry the alternate stream URLs + a cache-invalidation hook:
        // previously fallbacks were computed and dropped, and a dead cached
        // URL kept failing for the whole 10-minute cache window.
        return NeteaseApi.SongUrl(
            resolved.streamUrl(), false,
            fallbacks = resolved.fallbackUrls() ?: emptyList(),
            onFailure = { ExtractorService.invalidate(input) },
        )
    }

    /** Synced lyrics from LRCLIB (foreign, free) for every source. */
    private fun lrclib(track: NeteaseTrack): Lyrics? {
        val lines = LyricsService.fetch(
            track.name, track.artists.firstOrNull() ?: "",
            if (track.durationMs > 0) track.durationMs / 1000 else 0,
        ).let { try { it.get(15, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) { emptyList() } }
        if (lines.isEmpty()) return null
        return Lyrics(lines.map { LyricLine(it.atMs(), it.text()) }, "LRCLIB")
    }

    val youtube = object : MusicSourceApi {
        override val source = MusicSource.YOUTUBE
        override fun search(query: String): List<NeteaseTrack> =
            spotifyLinkTracks(query)
                ?: await(ExtractorService.search(query), 45).map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = lrclib(track)
        override fun recommend(): List<NeteasePlaylist> = shelves(source,
            "熱門音樂" to "熱門音樂 2026",
            "台灣流行" to "台灣流行音樂 熱門",
            "日文歌曲" to "J-POP 熱門歌曲",
            "英文歌曲" to "top hits english songs",
            "動漫歌曲" to "動漫主題曲 熱門",
            "Lo-fi" to "lofi hip hop beats",
        )
        override fun charts(): List<NeteasePlaylist> = shelves(source,
            "YouTube 熱門" to "熱門歌曲 排行榜",
            "華語排行榜" to "華語歌曲 排行榜 熱門",
            "全球熱門" to "global top songs chart",
        )
        override fun playlistTracks(id: Long): List<NeteaseTrack> = shelfTracks(id, source)
    }

    val soundcloud = object : MusicSourceApi {
        override val source = MusicSource.SOUNDCLOUD
        override fun search(query: String): List<NeteaseTrack> =
            spotifyLinkTracks(query)
                ?: await(ExtractorService.soundCloudSearchHits(query), 45).map { toTrack(it, source) }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = lrclib(track)
        override fun recommend(): List<NeteasePlaylist> = shelves(source,
            "SoundCloud 熱門" to "popular",
            "Lo-fi" to "lofi",
            "電子音樂" to "electronic dance",
            "獨立音樂" to "indie",
        )
        override fun charts(): List<NeteasePlaylist> = shelves(source,
            "SoundCloud 趨勢" to "trending",
            "Hip-Hop" to "hip hop",
        )
        override fun playlistTracks(id: Long): List<NeteaseTrack> = shelfTracks(id, source)
    }

    val spotify = object : MusicSourceApi {
        override val source = MusicSource.SPOTIFY
        // Search via Spotify Web API; playback matched to YouTube on play.
        override fun search(query: String): List<NeteaseTrack> = try {
            // Public playlist/album/track links work without login.
            spotifyLinkTracks(query)
                ?: await(SpotifyAccount.searchTracks(query), 30).map { toTrack(it, source) }
        } catch (e: Exception) {
            throw SourceAccessException(e.cause?.message ?: e.message ?: "Spotify 搜尋失敗")
        }
        override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = resolveUrl(track)
        override fun lyrics(track: NeteaseTrack): Lyrics? = lrclib(track)
        override val libraryWarning: String
            get() = if (SpotifyAccount.isLoggedIn()) ""
                else "Spotify 尚未登入（點左上角登入）；也可以在搜尋欄貼上公開播放清單／專輯連結，免登入播放"
        override fun playlists(): List<NeteasePlaylist> {
            // Remembered public-link cards show even when not logged in.
            val publicCards = publicPlaylistCards()
            if (!SpotifyAccount.isLoggedIn()) return publicCards
            val hits = try { await(SpotifyAccount.myPlaylists(), 30) } catch (e: Exception) {
                throw SourceAccessException(e.cause?.message ?: e.message ?: "Spotify 同步失敗")
            }
            me.sorihiko.dango.DangoLogger.info("Spotify playlists for UI: {}", hits.size)
            val rememberedPlaylistIds = publicPlaylists.values
                .filter { it.type == "playlist" }.map { it.spotifyId }.toSet()
            val synced = hits
                // A pasted public playlist that is also in the account
                // would otherwise appear twice; the remembered card wins.
                .filter { it.url() !in rememberedPlaylistIds }
                .map { hit ->
                    val id = MusicSources.stableId(source, "playlist:" + hit.url())
                    spotifyPlaylists[id] = hit.url()
                    // uploader marker from SpotifyAccount: "owned" = own playlist
                    NeteasePlaylist(id, hit.title(), 0, hit.coverUrl(), hit.uploader() == "owned")
                }
            return publicCards + synced
        }
        override fun playlistTracks(id: Long): List<NeteaseTrack> {
            publicPlaylists[id]?.let { return it.tracks }
            spotifyAlbums[id]?.let { albumId ->
                return await(SpotifyAccount.albumTracks(albumId), 30).map { toTrack(it, source) }
            }
            if (shelfQueries.containsKey(id)) {
                val q = shelfQueries[id]!!
                return search(q)
            }
            val playlistId = spotifyPlaylists[id] ?: return shelfTracks(id, MusicSource.YOUTUBE)
            val hits = try { await(SpotifyAccount.playlistTracks(playlistId), 30) } catch (e: Exception) {
                throw SourceAccessException(e.cause?.message ?: e.message ?: "Spotify 清單讀取失敗")
            }
            return hits.map { hit ->
                // nativeId is a "title artist" query; resolve() searches YouTube for it.
                toTrack(hit, source)
            }
        }
        override fun recommend(): List<NeteasePlaylist> = playlists()
        override fun charts(): List<NeteasePlaylist> = shelves(source,
            "Spotify 熱門搜尋" to "top hits",
            "華語流行" to "華語流行",
        )
        override val canLike: Boolean get() = SpotifyAccount.isLoggedIn()
        override fun likedState(track: NeteaseTrack): Boolean =
            try { await(SpotifyAccount.likedState(spotifyId(track)), 15) } catch (_: Exception) { false }
        override fun setLiked(track: NeteaseTrack, like: Boolean) {
            try { await(SpotifyAccount.setLiked(spotifyId(track), like), 15) }
            catch (e: Exception) { throw SourceAccessException(e.cause?.message ?: e.message ?: "Spotify 紅心失敗（可能需要重新登入授權）") }
        }
        override val canAddToPlaylist: Boolean get() = SpotifyAccount.isLoggedIn()
        override fun editablePlaylists(): List<NeteasePlaylist> = playlists().filter { it.owned }
        override fun addToPlaylist(playlist: NeteasePlaylist, track: NeteaseTrack): Boolean {
            val pid = spotifyPlaylists[playlist.id] ?: throw SourceAccessException("找不到 Spotify 播放清單")
            try { await(SpotifyAccount.addToPlaylist(pid, spotifyId(track)), 15) }
            catch (e: Exception) { throw SourceAccessException(e.cause?.message ?: e.message ?: "加入失敗（可能需要重新登入授權）") }
            return true
        }
        override val hasSavedAlbums: Boolean get() = true
        override fun savedAlbums(): List<NeteasePlaylist> {
            if (!SpotifyAccount.isLoggedIn()) return emptyList()
            val hits = try { await(SpotifyAccount.savedAlbums(), 30) } catch (e: Exception) {
                throw SourceAccessException(e.cause?.message ?: e.message ?: "Spotify 收藏專輯讀取失敗")
            }
            return hits.map { hit ->
                val id = MusicSources.stableId(source, "album:" + hit.url())
                spotifyAlbums[id] = hit.url()
                NeteasePlaylist(id, hit.title(), 0, hit.coverUrl(), false, album = true)
            }
        }
    }
}
