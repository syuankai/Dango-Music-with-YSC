package me.sorihiko.dango.music

/**
 * Stub replacing the NetEase API: miusplayer sources are
 * YouTube / Spotify / SoundCloud (see MiusSources).
 * Kept only for SongUrl + login-state fields the UI reads.
 */
object NeteaseApi {
    class SongUrl(
        val url: String,
        val trialOnly: Boolean,
        val gainDb: Float = 0f,
        val peak: Float = 0f,
        val replaced: Boolean = false,
        /** Alternate stream URLs to try when [url] fails to download. */
        val fallbacks: List<String> = emptyList(),
        /** Called when every URL failed (e.g. drop the cached resolve). */
        val onFailure: (() -> Unit)? = null,
    )

    const val CLOUD_ID = -9001L
    const val FM_ID = -9002L
    const val DAILY_ID = -9003L

    @Volatile var loggedIn: Boolean = false
    @Volatile var nickname: String = ""
    @Volatile var avatarUrl: String = ""
    @Volatile var userId: Long = 0
    @Volatile var lastSearchError: String = ""

    fun ensureCookieFile() {}
    fun saveCookie(cookie: String) {}
    fun logout() { loggedIn = false; nickname = ""; avatarUrl = ""; userId = 0 }
    fun request(path: String): String = ""
    fun request(url: String, accept: String): ByteArray? =
        me.sorihiko.dango.music.SourceHttp.bytes(url, "", accept = accept)
    fun personalFm(): List<NeteaseTrack> = emptyList()
}

class NeteasePlaylist(
    val id: Long,
    val name: String,
    val trackCount: Int,
    val coverUrl: String,
    val owned: Boolean,
    val album: Boolean = false,
)

object CloudDrives {
    fun id(source: MusicSource): Long = NeteaseApi.CLOUD_ID
    fun entry(source: MusicSource): NeteasePlaylist? = null
    fun note(source: MusicSource): String = ""
    fun isCloudId(id: Long): Boolean = false
    fun privateTrack(track: NeteaseTrack): Boolean = false
}
