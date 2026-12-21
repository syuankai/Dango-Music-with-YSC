package me.sorihiko.dango.music

import me.sorihiko.dango.lyrics.Lyrics
import me.sorihiko.dango.lyrics.LyricsProvider
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Persistent provider names; never use a process-local counter as a song identifier. */
enum class MusicSource(val key: String, val label: String) {
    YOUTUBE("youtube", "YouTube"), SPOTIFY("spotify", "Spotify"), SOUNDCLOUD("soundcloud", "SoundCloud");
}

/** Only locally-authored public messages belong here; never include a token or request URL. */
class SourceAccessException(message: String) : IllegalStateException(message)

interface MusicSourceApi {
    val source: MusicSource
    val libraryWarning: String get() = ""
    fun search(query: String): List<NeteaseTrack>
    fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl?
    fun lyrics(track: NeteaseTrack): Lyrics?
    fun playlists(): List<NeteasePlaylist> = emptyList()
    fun recommend(): List<NeteasePlaylist> = emptyList()
    fun charts(): List<NeteasePlaylist> = emptyList()
    fun playlistTracks(id: Long): List<NeteaseTrack> = emptyList()

    /** 有没有歌手页 */
    val hasArtists: Boolean get() = false
    /** 歌手信息和热门歌曲；[id] 是音源自己的歌手 ID */
    fun artist(id: String): SourceArtist? = null
    /** 歌手的专辑，当成歌单列出来（点开走 [playlistTracks]） */
    fun artistAlbums(id: String): List<NeteasePlaylist> = emptyList()
    /** 按名字找歌手 ID，找不到返回 "" */
    fun findArtist(name: String): String = ""

    /** 这首歌所在的专辑，当成歌单（点开走 [playlistTracks]）；不知道是哪张专辑返回 null */
    fun albumOf(track: NeteaseTrack): NeteasePlaylist? = null
    /** 有没有"收藏的专辑"列表（这个音源支不支持；没登录时 [savedAlbums] 返回空列表） */
    val hasSavedAlbums: Boolean get() = false
    /** 收藏的专辑（要登录），当成歌单列出来 */
    fun savedAlbums(): List<NeteasePlaylist> = emptyList()

    /** 有没有红心（"我喜欢"）：登录了才有 */
    val canLike: Boolean get() = false
    /** 这首是不是红心（会联网，在后台调） */
    fun likedState(track: NeteaseTrack): Boolean = false
    /** 加 / 取消红心；失败抛 [SourceAccessException] */
    fun setLiked(track: NeteaseTrack, like: Boolean): Unit = throw SourceAccessException("This source has no liked songs.")

    /** 现在能不能往自建歌单里加歌（登录了才行） */
    val canAddToPlaylist: Boolean get() = false
    /** 自己建的、能往里加歌的歌单；不含"我喜欢"（那个用红心） */
    fun editablePlaylists(): List<NeteasePlaylist> = emptyList()
    /** 把 [track] 加进 [playlist]：true = 加上了，false = 本来就在里面。失败抛 [SourceAccessException] */
    fun addToPlaylist(playlist: NeteasePlaylist, track: NeteaseTrack): Boolean =
        throw SourceAccessException("This source cannot add songs to playlists.")
}

object MusicSources {
    @Volatile var selected = MusicSource.YOUTUBE

    fun api(source: MusicSource = selected): MusicSourceApi = when (source) {
        MusicSource.YOUTUBE -> MiusSources.youtube
        MusicSource.SPOTIFY -> MiusSources.spotify
        MusicSource.SOUNDCLOUD -> MiusSources.soundcloud
    }

    /** 专辑页的标题：歌里没带专辑名时写"未知专辑" */
    fun albumTitle(track: NeteaseTrack): String = track.albumName.ifBlank { me.sorihiko.dango.i18n.I18n.text("Unknown album") }

    /** Compatibility ID for existing numeric UI fields. Identity is always [NeteaseTrack.key]. */
    fun stableId(source: MusicSource, nativeId: String): Long {
        val digest = MessageDigest.getInstance("SHA-256").digest("${source.key}:$nativeId".toByteArray(Charsets.UTF_8))
        return ByteBuffer.wrap(digest).long or Long.MIN_VALUE
    }
}
