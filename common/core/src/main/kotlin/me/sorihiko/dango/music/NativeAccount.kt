package me.sorihiko.dango.music

import java.net.CookieManager

class NativeAccount @JvmOverloads constructor(
    val source: MusicSource,
    val userId: String,
    val nickname: String,
    internal val token: String = "",
    internal val deviceId: String = "",
    internal val cookies: CookieManager = CookieManager(),
    val loginType: Int = 2,
    val avatarUrl: String = "",
    val concept: Boolean = false,
)

object NativeAccounts {
    fun get(source: MusicSource): NativeAccount? = null
    fun refreshProfile(source: MusicSource) {}
    fun logout(source: MusicSource) {}
}
