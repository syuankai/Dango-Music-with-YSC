package me.sorihiko.dango.update

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import me.sorihiko.dango.DangoMusic

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets
import java.util.Properties
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 更新提醒：讀 GitHub 倉庫 main 的 version.properties（version=x.x.x），
 * 和這個 jar 的版本比對，有更新就提醒並引導前往倉庫 Releases 下載。
 * 每次啟動最多查一次（設定「檢查更新」開著時），結果快取 12 小時
 * （config/dangomusic/update_check.json）；查不到就不提醒，也不報錯。
 * 只提醒，不下載、不替換任何檔案。
 */
object UpdateChecker {

    /** 有更新時給介面用：新版本號、下載頁（倉庫 Releases） */
    class Info(val version: String, val download: String)

    const val VERSION_URL =
        "https://raw.githubusercontent.com/syuankai/Dango-Music-with-YSC/refs/heads/main/version.properties"
    const val DOWNLOAD_PAGE = "https://github.com/syuankai/Dango-Music-with-YSC/releases"
    private const val CACHE_MS = 12 * 60 * 60_000L
    /** 進遊戲後等多久再查（客戶端 tick，20 個一秒），別和啟動時的載入搶網路 */
    private const val START_DELAY_TICKS = 200
    private const val MAX_BYTES = 64 * 1024

    @Volatile var available: Info? = null
        private set

    private val started = AtomicBoolean(false)
    private var ticks = 0

    /** 這個 jar 的版本號和遊戲版本（建置時寫進 dangomusic-build.properties），讀不到時為空 */
    val currentVersion: String get() = build.first
    val target: String get() = build.second

    private val build: Pair<String, String> by lazy {
        try {
            val p = Properties()
            UpdateChecker::class.java.getResourceAsStream("/dangomusic-build.properties")?.use { p.load(it) }
            val v = p.getProperty("version", "").trim()
            val t = p.getProperty("target", "").trim()
            // 沒經過建置替換的佔位符也當作讀不到
            (if (v.startsWith("$")) "" else v) to (if (t.startsWith("$")) "" else t)
        } catch (_: Exception) {
            "" to ""
        }
    }

    private val cacheFile: File? get() = try {
        DangoMusic.instance.clientDir.resolve("update_check.json").toFile()
    } catch (_: Throwable) {
        null
    }

    /** 每個客戶端 tick 呼叫一次；設定開著時，啟動約 10 秒後在背景查一次 */
    fun tick(enabled: Boolean) {
        if (!enabled || started.get()) return
        if (++ticks < START_DELAY_TICKS) return
        if (!started.compareAndSet(false, true)) return
        Thread({
            try {
                check()
            } catch (e: Exception) {
                DangoLogger.warn("Update check failed: {}", e.toString())
            }
        }, "Dango-UpdateCheck").apply { isDaemon = true }.start()
    }

    private fun check() {
        val current = currentVersion
        if (current.isEmpty()) return
        val cache = readCache()
        val now = System.currentTimeMillis()
        val latest = if (cache != null && now - cache.first < CACHE_MS) {
            cache.second
        } else {
            fetchLatestVersion()?.also { writeCache(now, it) } ?: cache?.second
        } ?: return
        available = infoFor(latest, current)
        available?.let { DangoLogger.info("miusplayer {} is available (this is {})", it.version, current) }
    }

    /** [latest] 比 [current] 新就回傳提醒資訊，下載頁固定指向倉庫 Releases */
    @JvmStatic
    fun infoFor(latest: String, current: String): Info? {
        if (latest.isEmpty() || compareVersions(latest, current) <= 0) return null
        return Info(latest, DOWNLOAD_PAGE)
    }

    // ---------------------------------------------------------------- 提醒過沒有

    /** 靈動島只提醒一次：這個版本還沒提醒過才回傳 true */
    fun shouldNotify(): Boolean {
        val info = available ?: return false
        return readNotified() != info.version
    }

    fun markNotified() {
        val info = available ?: return
        try {
            val f = cacheFile ?: return
            val o = readJson(f) ?: JsonObject()
            o.addProperty("notified", info.version)
            f.parentFile.mkdirs()
            f.writeText(o.toString(), StandardCharsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    private fun readNotified(): String = try {
        cacheFile?.let { readJson(it) }?.get("notified")?.asString ?: ""
    } catch (_: Exception) {
        ""
    }

    // ---------------------------------------------------------------- 快取

    private fun readJson(f: File): JsonObject? = if (!f.isFile) null else
        JsonParser().parse(f.readText(StandardCharsets.UTF_8)) as? JsonObject

    private fun readCache(): Pair<Long, String>? = try {
        val o = cacheFile?.let { readJson(it) }
        val at = o?.get("checkedAt")?.asLong
        val v = o?.get("latestVersion")?.asString
        if (at == null || v.isNullOrEmpty()) null else at to v
    } catch (_: Exception) {
        null
    }

    private fun writeCache(at: Long, latest: String) {
        try {
            val f = cacheFile ?: return
            val o = readJson(f) ?: JsonObject()
            o.addProperty("checkedAt", at)
            o.addProperty("latestVersion", latest)
            f.parentFile.mkdirs()
            f.writeText(o.toString(), StandardCharsets.UTF_8)
        } catch (_: Exception) {
        }
    }

    // ---------------------------------------------------------------- 查詢

    /** 抓 version.properties 並解析 version=x.x.x；失敗回傳 null（靜默） */
    @JvmStatic
    fun fetchLatestVersion(): String? = try {
        get(VERSION_URL)?.let { parseVersion(it) }
    } catch (e: Exception) {
        DangoLogger.warn("Update check failed: {}", e.toString())
        null
    }

    /** 解析 properties 文字裡的 version=，格式不對回傳 null */
    @JvmStatic
    fun parseVersion(text: String): String? {
        val p = Properties()
        try {
            p.load(text.byteInputStream(StandardCharsets.UTF_8))
        } catch (_: Exception) {
            return null
        }
        val v = p.getProperty("version", "").trim().removePrefix("v")
        return if (v.matches(Regex("[0-9]+(\\.[0-9]+)*(-[0-9A-Za-z.]+)?"))) v else null
    }

    private fun get(url: String): String? {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 5000
            c.readTimeout = 10000
            c.setRequestProperty("Accept", "text/plain")
            c.setRequestProperty("User-Agent", "miusplayer/" + currentVersion.ifEmpty { "dev" })
            if (c.responseCode != 200) return null
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(8192)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > MAX_BYTES) throw IOException("update answer too large")
                }
            }
            return String(out.toByteArray(), StandardCharsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    /**
     * 比較版本號：1.6.0 > 1.6.0-beta.21 > 1.6.0-beta.3 > 1.5.0。
     * 數字部分逐段比；相同時沒有後綴的正式版較新；兩個都有後綴時按段比較，數字段按數值比。
     */
    @JvmStatic
    fun compareVersions(a: String, b: String): Int {
        val (am, ap) = split(a)
        val (bm, bp) = split(b)
        for (i in 0 until maxOf(am.size, bm.size)) {
            val d = (am.getOrNull(i) ?: 0).compareTo(bm.getOrNull(i) ?: 0)
            if (d != 0) return d
        }
        if (ap.isEmpty() || bp.isEmpty()) return bp.size.compareTo(0) - ap.size.compareTo(0)
        for (i in 0 until maxOf(ap.size, bp.size)) {
            val x = ap.getOrNull(i) ?: return -1
            val y = bp.getOrNull(i) ?: return 1
            val xn = x.toIntOrNull()
            val yn = y.toIntOrNull()
            val d = when {
                xn != null && yn != null -> xn.compareTo(yn)
                xn != null -> -1
                yn != null -> 1
                else -> x.compareTo(y)
            }
            if (d != 0) return d
        }
        return 0
    }

    private fun split(v: String): Pair<List<Int>, List<String>> {
        val main = v.substringBefore('-')
        val pre = if (v.contains('-')) v.substringAfter('-').split('.').filter { it.isNotEmpty() } else emptyList()
        return main.split('.').map { it.toIntOrNull() ?: 0 } to pre
    }
}
