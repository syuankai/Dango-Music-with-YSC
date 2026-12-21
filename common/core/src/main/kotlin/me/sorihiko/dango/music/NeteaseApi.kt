package me.sorihiko.dango.music

/**
 * Stub replacing the NetEase API: miusplayer sources are
 * YouTube / Spotify / SoundCloud (see MiusSources).
 * Kept only for SongUrl + login-state fields the UI reads.
 */
object NeteaseApi {
    class SongUrl(val url: String, val trialOnly: Boolean, val gainDb: Float = 0f, val peak: Float = 0f, val replaced: Boolean = false)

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
}
