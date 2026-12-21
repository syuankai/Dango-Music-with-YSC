package me.sorihiko.dango.musicui

import dev.newpipemusic.extractor.SpotifyAccount
import me.sorihiko.dango.DangoClient
import me.sorihiko.dango.i18n.I18n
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
            SpotifyAccount.isLoggedIn() -> I18n.text("Spotify is already logged in")
            SpotifyAccount.hasClientId() -> I18n.text("Client ID saved. Open the authorization page, then paste the redirect URL back.")
            else -> I18n.text("Paste your Spotify Client ID first")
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
            status = I18n.text("Please enter a Client ID first")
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
        status = if (opened) I18n.text("Authorization page opened. After approving, paste the redirect URL below.")
            else I18n.text("Authorization URL copied to the clipboard. Paste it into your browser.")
        focus = 1
    }

    private fun submit() {
        if (busy) return
        val id = clientIdText.trim()
        if (id.isNotEmpty()) SpotifyAccount.setClientId(id)
        val code = codeText.trim()
        if (code.isEmpty()) {
            status = I18n.text("Please paste the full redirect URL (or the code)")
            focus = 1
            return
        }
        busy = true
        status = I18n.text("Logging in…")
        SpotifyAccount.exchangeCode(code).whenComplete { _, error ->
            busy = false
            if (error != null) {
                var cause: Throwable = error
                while (cause.cause != null && cause.cause != cause) cause = cause.cause!!
                status = cause.message ?: I18n.text("Spotify login failed")
            } else {
                status = I18n.text("Spotify login succeeded")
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

        ui.text(I18n.text("Log in to Spotify"), box.x + 24f, box.y + 22f, 18f, Theme.TEXT_PRIMARY, Theme.FONT_SEMIBOLD)
        val closeB = LayoutBounds(box.right - 42f, box.y + 16f, 26f, 26f)
        ctx.drawShape(closeB, ShapeStyle(if (ui.hover(closeB)) Theme.CARD_HOVER else Theme.CARD, 13f))
        ui.text("x", closeB.x + 9.5f, closeB.y + 7f, 12f, Theme.TEXT_PRIMARY, Theme.FONT_MEDIUM)
        hits += closeB to { close() }

        var y = box.y + 58f
        ui.text(I18n.text("Playlists sync from Spotify; songs are matched to YouTube for playback."), box.x + 24f, y, 12f, Theme.TEXT_SECONDARY)
        y += 30f

        y = field(box, y, I18n.text("Client ID (create an app at developer.spotify.com)"),
            clientIdText, I18n.text("Paste Client ID"), 0) { clientIdText = it }
        y += 14f

        // 開啟授權頁
        val authB = LayoutBounds(box.x + 24f, y, w - 48f, 34f)
        ctx.drawShape(authB, ShapeStyle(if (ui.hover(authB)) Theme.CARD_HOVER else Theme.CARD, 17f))
        val authLabel = I18n.text("1. Open the Spotify authorization page")
        ui.text(authLabel, authB.x + (authB.width - ui.width(authLabel, 13f, Theme.FONT_MEDIUM)) / 2f,
            authB.y + 10f, 13f, Theme.TEXT_PRIMARY, Theme.FONT_MEDIUM)
        hits += authB to { openAuthorize() }
        y += 48f

        y = field(box, y, I18n.text("2. After approving, paste the redirect URL back (127.0.0.1:43821/callback?code=…)"),
            codeText, I18n.text("Paste the full URL or code"), 1) { codeText = it }
        y += 14f

        val loginB = LayoutBounds(box.x + 24f, y, w - 48f, 36f)
        ctx.drawShape(loginB, ShapeStyle(RED, 18f))
        val loginLabel = if (busy) I18n.text("Logging in…") else I18n.text("3. Log in")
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
