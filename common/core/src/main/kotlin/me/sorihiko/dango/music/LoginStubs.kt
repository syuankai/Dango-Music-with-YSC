package me.sorihiko.dango.music

import java.awt.image.BufferedImage

object NeteaseLogin {
    enum class State { IDLE, LOADING, WAITING, SCANNED, SUCCESS, EXPIRED, ERROR }
    @Volatile var state = State.IDLE
    @Volatile var qrImage: BufferedImage? = null
    @Volatile var qrVersion = 0
    fun start() {}
    fun cancel() { state = State.IDLE }
}

object NativeLogin {
    @Volatile var state = NeteaseLogin.State.IDLE
    @Volatile var qrImage: BufferedImage? = null
    @Volatile var qrVersion = 0
    @Volatile var message = ""
    @Volatile var liteImage: BufferedImage? = null
    @Volatile var liteVersion = 0
    @Volatile var liteState = NeteaseLogin.State.IDLE
    fun start(provider: MusicSource) {}
    fun cancel() { state = NeteaseLogin.State.IDLE }
}
