package me.sorihiko.dango.musicui

import dev.newpipemusic.extractor.SpotifyAccount
import me.sorihiko.dango.DangoClient
import me.sorihiko.dango.music.MusicScreen
import me.sorihiko.dango.music.MusicSource
import me.sorihiko.dango.platform.Keys
import me.sorihiko.dango.ui.LayoutBounds
import me.sorihiko.dango.ui.ShapeStyle
import me.sorihiko.dango.ui.Theme
import me.sorihiko.dango.utils.Color

/**
 * Spotify 登入弹窗（PKCE，用使用者自己的 Client ID）：
 * 1. 貼上 Client ID → 2. 開啟授權頁（網址同時複製到剪貼簿）→
 * 3. 在瀏覽器同意後，把跳轉的完整網址貼回來 → 登入。
 * Spotify 只同步播放清單，播放是配對到 YouTube。
 */
internal class LoginDialog(private val screen: MusicScreen) {
    private val ui = screen.ui
    private val hits = mutableListOf<Hit>()

    companion object {
        private var showing = false
        private var clientIdText = ""
        private var codeText = ""
        private var status = ""
        private var busy = false
        private var focus = 0 // 0 = Client ID, 1 = redirect URL
    }

    val visible: Boolean get() = showing

    fun open() {
        showing = true
        status = when {
            SpotifyAccount.isLoggedIn() -> "Spotify 已登入"
            SpotifyAccount.hasClientId() -> "已設定 Client ID，開啟授權頁後貼回跳轉網址"
            else -> "先貼上你的 Spotify Client ID"
        }
        focus = if (SpotifyAccount.hasClientId()) 1 else 0
    }

    fun close() {
        showing = false
    }

    /** Kept for MusicScreen's per-frame call; no QR texture anymore. */
    fun uploadQr() {}

    private fun openAuthorize() {
        val id = clientIdText.trim()
        if (id.isNotEmpty()) SpotifyAccount.setClientId(id)
        val url = SpotifyAccount.authorizeUrl()
        if (url.isEmpty()) {
            status = "請先輸入 Client ID"
            focus = 0
            return
        }
        try { DangoClient.platform.clipboard = url } catch (_: Exception) {}
        val opened = try {
            if (java.awt.Desktop.isDesktopSupported()) {
                java.awt.Desktop.getDesktop().browse(java.net.URI(url))
                true
            } else false
        } catch (_: Exception) { false }
        status = if (opened) "已開啟授權頁，同意後把跳轉網址貼到下面"
            else "授權網址已複製到剪貼簿，貼到瀏覽器開啟"
        focus = 1
    }

    private fun submit() {
        if (busy) return
        val id = clientIdText.trim()
        if (id.isNotEmpty()) SpotifyAccount.setClientId(id)
        val code = codeText.trim()
        if (code.isEmpty()) {
            status = "請貼上跳轉後的完整網址（或 code）"
            focus = 1
            return
        }
        busy = true
        status = "登入中…"
        SpotifyAccount.exchangeCode(code).whenComplete { _, error ->
            busy = false
            if (error != null) {
                var cause: Throwable = error
                while (cause.cause != null && cause.cause != cause) cause = cause.cause!!
                status = cause.message ?: "Spotify 登入失敗"
            } else {
                status = "Spotify 登入成功"
                codeText = ""
                showing = false
                screen.selectSource(MusicSource.SPOTIFY)
                Library.refreshAll()
            }
        }
    }

    fun draw() {
        val ctx = ui.ctx
        hits.clear()
        ctx.drawShape(LayoutBounds(0f, 0f, ui.lw, ui.lh), ShapeStyle(Color(0f, 0f, 0f, 0.45f)))
        val w = 460f
        val h = 330f
        val box = LayoutBounds((ui.lw - w) / 2f, (ui.lh - h) / 2f, w, h)
        Theme.drawPanel(ctx, box, Theme.WINDOW_RADIUS, shadow = Theme.DIALOG_SHADOW)

        ui.text("登入 Spotify", box.x + 24f, box.y + 22f, 18f, Theme.TEXT_PRIMARY, Theme.FONT_SEMIBOLD)
        val closeB = LayoutBounds(box.right - 42f, box.y + 16f, 26f, 26f)
        ctx.drawShape(closeB, ShapeStyle(if (ui.hover(closeB)) Theme.CARD_HOVER else Theme.CARD, 13f))
        ui.text("x", closeB.x + 9.5f, closeB.y + 7f, 12f, Theme.TEXT_PRIMARY, Theme.FONT_MEDIUM)
        hits += closeB to { close() }

        var y = box.y + 58f
        ui.text("播放清單同步用，歌曲會配對到 YouTube 播放。", box.x + 24f, y, 12f, Theme.TEXT_SECONDARY)
        y += 30f

        y = field(box, y, "Client ID（在 developer.spotify.com 建立 App 取得）",
            clientIdText, "貼上 Client ID", 0) { clientIdText = it }
        y += 14f

        // 開啟授權頁
        val authB = LayoutBounds(box.x + 24f, y, w - 48f, 34f)
        ctx.drawShape(authB, ShapeStyle(if (ui.hover(authB)) Theme.CARD_HOVER else Theme.CARD, 17f))
        val authLabel = "1. 開啟 Spotify 授權頁"
        ui.text(authLabel, authB.x + (authB.width - ui.width(authLabel, 13f, Theme.FONT_MEDIUM)) / 2f,
            authB.y + 10f, 13f, Theme.TEXT_PRIMARY, Theme.FONT_MEDIUM)
        hits += authB to { openAuthorize() }
        y += 48f

        y = field(box, y, "2. 同意後把跳轉網址貼回來（127.0.0.1:43821/callback?code=…）",
            codeText, "貼上完整網址或 code", 1) { codeText = it }
        y += 14f

        val loginB = LayoutBounds(box.x + 24f, y, w - 48f, 36f)
        ctx.drawShape(loginB, ShapeStyle(RED, 18f))
        val loginLabel = if (busy) "登入中…" else "3. 登入"
        ui.text(loginLabel, loginB.x + (loginB.width - ui.width(loginLabel, 13f, Theme.FONT_SEMIBOLD)) / 2f,
            loginB.y + 11f, 13f, Theme.TEXT_PRIMARY, Theme.FONT_SEMIBOLD)
        hits += loginB to { submit() }
        y += 48f

        if (status.isNotEmpty()) {
            val lines = ui.wrap2(status, w - 48f, 12f)
            lines.forEachIndexed { i, line ->
                ui.text(line, box.x + (w - ui.width(line, 12f)) / 2f, y + i * 15f, 12f, Theme.TEXT_SECONDARY)
            }
        }
    }

    private fun field(
        box: LayoutBounds, y: Float, label: String, value: String,
        placeholder: String, index: Int, set: (String) -> Unit,
    ): Float {
        val ctx = ui.ctx
        ui.text(label, box.x + 24f, y, 11f, Theme.TEXT_SECONDARY)
        val b = LayoutBounds(box.x + 24f, y + 18f, box.width - 48f, 34f)
        ctx.drawShape(b, ShapeStyle(Theme.CARD, 10f, 1f,
            if (focus == index) RED.copy(a = 0.7f) else Theme.PANEL_BORDER))
        val shown = when {
            value.isNotEmpty() -> ui.trim(value, b.width - 24f, 12f)
            else -> placeholder
        }
        val caret = if (focus == index && caretVisible()) "|" else ""
        ui.text(shown + caret, b.x + 12f, b.y + 11f, 12f,
            if (value.isEmpty()) Theme.TEXT_TERTIARY else Theme.TEXT_PRIMARY)
        hits += b to { focus = index }
        return b.bottom
    }

    fun mouseClicked(mx: Int, my: Int, button: Int) {
        if (button == 0) hits.firstOrNull { it.first.contains(mx, my) }?.second?.invoke()
    }

    fun keyTyped(typedChar: Char, keyCode: Int) {
        when {
            keyCode == Keys.ESCAPE -> close()
            keyCode == Keys.RETURN || keyCode == Keys.NUMPADENTER -> submit()
            keyCode == Keys.BACK -> {
                if (focus == 0) clientIdText = clientIdText.dropLast(1)
                else codeText = codeText.dropLast(1)
            }
            DangoClient.platform.ctrlDown && keyCode == Keys.V -> {
                val clip = try { DangoClient.platform.clipboard } catch (_: Exception) { "" }
                    .replace(Regex("[\\r\\n]"), "").trim()
                if (focus == 0) clientIdText = (clientIdText + clip).take(200)
                else codeText = (codeText + clip).take(2000)
            }
            DangoClient.platform.ctrlDown && keyCode == Keys.A -> {
                if (focus == 0) clientIdText = "" else codeText = ""
            }
            Keys.isAllowedChar(typedChar) -> {
                if (focus == 0) clientIdText = (clientIdText + typedChar).take(200)
                else codeText = (codeText + typedChar).take(2000)
            }
        }
    }
}
