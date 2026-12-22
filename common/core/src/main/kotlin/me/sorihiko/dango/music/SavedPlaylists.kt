package me.sorihiko.dango.music

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import me.sorihiko.dango.DangoMusic
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption

/**
 * 使用者用網址儲存的播放清單（Spotify 公開播放清單／專輯、YouTube 播放清單）。
 *
 * 只存連結身分（kind + refId）和顯示用的名稱／封面／首數，曲目每次開啟時
 * 再向來源讀，所以清單在外面更新了這裡也跟得上。存檔在
 * config/dangomusic/saved-playlists.json，重開遊戲還在。
 *
 * 讀檔時不信任檔案裡的 url：網址一律用 kind + refId 重新組，refId 也要
 * 通過格式檢查，改壞的檔案最多讓清單變空，不會變成任意網址抓取。
 */
object SavedPlaylists {
    const val KIND_SPOTIFY_PLAYLIST = "spotify-playlist"
    const val KIND_SPOTIFY_ALBUM = "spotify-album"
    const val KIND_YOUTUBE = "youtube"

    private const val MAX_ENTRIES = 200
    private val SPOTIFY_ID = Regex("[A-Za-z0-9]{10,30}")
    private val YOUTUBE_LIST_ID = Regex("[A-Za-z0-9_-]{10,64}")

    class Entry(
        val kind: String,
        val refId: String,
        var name: String,
        var coverUrl: String,
        var trackCount: Int,
        val savedAt: Long,
    ) {
        val source: MusicSource
            get() = if (kind == KIND_YOUTUBE) MusicSource.YOUTUBE else MusicSource.SPOTIFY
        /** 和其他歌單卡共用的數字 ID（stableId，和 session-only 的公開連結卡不同命名空間） */
        val id: Long get() = MusicSources.stableId(source, "saved:$kind:$refId")
        val album: Boolean get() = kind == KIND_SPOTIFY_ALBUM
        /** 正規化網址：由 kind + refId 組出來，不存使用者貼的原文 */
        val url: String
            get() = when (kind) {
                KIND_SPOTIFY_PLAYLIST -> "https://open.spotify.com/playlist/$refId"
                KIND_SPOTIFY_ALBUM -> "https://open.spotify.com/album/$refId"
                else -> "https://www.youtube.com/playlist?list=$refId"
            }

        fun card(): NeteasePlaylist =
            // owned = true：開啟時有快取也背景重拉（清單可能在外面改過），
            // 列表裡也用主要文字色，和自己建的歌單一樣。
            NeteasePlaylist(id, name.ifBlank { url }, trackCount, coverUrl, true, album = album)
    }

    private var loaded = false
    private val entries = mutableListOf<Entry>()   // 新的在前

    private fun file(): Path? = try {
        DangoMusic.instance.clientDir.resolve("saved-playlists.json")
    } catch (_: Exception) {
        null   // 核心還沒啟動（不該發生在 UI 路徑上）
    }

    @Synchronized
    private fun ensureLoaded() {
        if (loaded) return
        loaded = true
        val path = file() ?: return
        if (!Files.exists(path)) return
        try {
            val root = JsonParser().parse(String(Files.readAllBytes(path), StandardCharsets.UTF_8)).asJsonObject
            val array = root.get("playlists")?.takeIf { it.isJsonArray }?.asJsonArray ?: return
            for (el in array) {
                if (entries.size >= MAX_ENTRIES) break
                val obj = el.takeIf { it.isJsonObject }?.asJsonObject ?: continue
                parseEntry(obj)?.let { entry ->
                    if (entries.none { it.kind == entry.kind && it.refId == entry.refId }) entries.add(entry)
                }
            }
        } catch (e: Exception) {
            // 檔案壞了就當沒有儲存過；下次儲存會覆寫它
            DangoLogger.warn("Saved playlists load failed, starting empty. {}", e.toString())
            entries.clear()
        }
    }

    private fun parseEntry(obj: JsonObject): Entry? {
        fun str(name: String): String {
            val e = obj.get(name) ?: return ""
            return if (e.isJsonNull || !e.isJsonPrimitive) "" else e.asString
        }
        val kind = str("kind")
        val refId = str("refId")
        val valid = when (kind) {
            KIND_SPOTIFY_PLAYLIST, KIND_SPOTIFY_ALBUM -> SPOTIFY_ID.matches(refId)
            KIND_YOUTUBE -> YOUTUBE_LIST_ID.matches(refId)
            else -> false
        }
        if (!valid) return null
        val cover = str("coverUrl").takeIf {
            it.startsWith("https://") || it.startsWith("http://")
        } ?: ""
        val count = try { obj.get("trackCount")?.asInt ?: 0 } catch (_: Exception) { 0 }
        val savedAt = try { obj.get("savedAt")?.asLong ?: 0L } catch (_: Exception) { 0L }
        return Entry(kind, refId, str("name").take(200), cover.take(1000), count.coerceAtLeast(0), savedAt)
    }

    /** 寫檔（呼叫端已持有鎖）；先寫暫存再換，避免寫一半壞掉 */
    private fun persist() {
        val path = file() ?: return
        try {
            val array = JsonArray()
            for (entry in entries) {
                val obj = JsonObject()
                obj.addProperty("kind", entry.kind)
                obj.addProperty("refId", entry.refId)
                obj.addProperty("url", entry.url)
                obj.addProperty("name", entry.name)
                obj.addProperty("coverUrl", entry.coverUrl)
                obj.addProperty("trackCount", entry.trackCount)
                obj.addProperty("savedAt", entry.savedAt)
                array.add(obj)
            }
            val root = JsonObject()
            root.addProperty("version", 1)
            root.add("playlists", array)
            val text = GsonBuilder().setPrettyPrinting().create().toJson(root)
            Files.createDirectories(path.parent)
            val tmp = path.resolveSibling(path.fileName.toString() + ".tmp")
            Files.write(tmp, text.toByteArray(StandardCharsets.UTF_8))
            Files.move(tmp, path, StandardCopyOption.REPLACE_EXISTING)
        } catch (e: Exception) {
            DangoLogger.error("Saved playlists save failed. {}", e)
            throw SourceAccessException("儲存播放清單失敗（寫不進設定資料夾）")
        }
    }

    @Synchronized
    fun all(): List<Entry> {
        ensureLoaded()
        return entries.toList()
    }

    @Synchronized
    fun cards(): List<NeteasePlaylist> = all().map { it.card() }

    @Synchronized
    fun find(id: Long): Entry? {
        ensureLoaded()
        return entries.firstOrNull { it.id == id }
    }

    @Synchronized
    fun isSaved(id: Long): Boolean = find(id) != null

    /** 已儲存的 Spotify 播放清單／專輯 ID（給公開連結卡去重用） */
    @Synchronized
    fun spotifyRefIds(): Set<String> {
        ensureLoaded()
        return entries.filter { it.kind != KIND_YOUTUBE }.map { it.refId }.toSet()
    }

    /**
     * 新增或更新一筆（同 kind + refId 視為同一張，移到最前並更新顯示資訊）。
     * 回傳 true = 新儲存的，false = 本來就有了（已更新）。
     */
    @Synchronized
    fun put(kind: String, refId: String, name: String, coverUrl: String, trackCount: Int): Pair<Entry, Boolean> {
        ensureLoaded()
        val existing = entries.firstOrNull { it.kind == kind && it.refId == refId }
        val entry = existing ?: Entry(kind, refId, "", "", 0, System.currentTimeMillis())
        if (name.isNotBlank()) entry.name = name.take(200)
        if (coverUrl.isNotBlank()) entry.coverUrl = coverUrl.take(1000)
        if (trackCount > 0) entry.trackCount = trackCount
        entries.remove(entry)
        entries.add(0, entry)
        while (entries.size > MAX_ENTRIES) entries.removeAt(entries.size - 1)
        persist()
        return entry to (existing == null)
    }

    /** 開啟清單時順便把最新名稱／封面／首數寫回（有變才寫檔，不動排序） */
    @Synchronized
    fun refreshMeta(id: Long, name: String, coverUrl: String, trackCount: Int) {
        ensureLoaded()
        val entry = entries.firstOrNull { it.id == id } ?: return
        var changed = false
        if (name.isNotBlank() && entry.name != name) { entry.name = name.take(200); changed = true }
        if (coverUrl.isNotBlank() && entry.coverUrl != coverUrl) { entry.coverUrl = coverUrl.take(1000); changed = true }
        if (trackCount > 0 && entry.trackCount != trackCount) { entry.trackCount = trackCount; changed = true }
        if (changed) try { persist() } catch (_: Exception) { /* 顯示資訊更新失敗不擋播放 */ }
    }

    @Synchronized
    fun remove(id: Long): Boolean {
        ensureLoaded()
        val entry = entries.firstOrNull { it.id == id } ?: return false
        entries.remove(entry)
        persist()
        return true
    }
}
