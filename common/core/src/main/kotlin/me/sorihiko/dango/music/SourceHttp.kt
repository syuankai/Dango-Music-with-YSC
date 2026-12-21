package me.sorihiko.dango.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/** Guest-only HTTP transport. No browser cookies, login tokens, or third-party API services. */
internal object SourceHttp {
    fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    fun json(url: String, referer: String): JsonObject {
        val bytes = bytes(url, referer, 4 * 1024 * 1024) ?: throw IllegalStateException("Source request failed")
        val text = String(bytes, Charsets.UTF_8).trim()
        // Some web endpoints return JSONP even when format=json was requested.
        val json = if (text.startsWith("{")) text else text.substringAfter('(', "").substringBeforeLast(')', "")
        return JsonParser().parse(json).asJsonObject
    }

    fun bytes(url: String, referer: String, maxBytes: Int = 64 * 1024 * 1024, accept: String? = null, onProgress: (() -> Unit)? = null): ByteArray? {
        val deadline = System.currentTimeMillis() + 90_000
        var current = try { URL(url) } catch (_: Exception) { return null }
        repeat(6) {
            // A redirect (or a foreign party track) pointing at file:/jar:
            // etc. is a failed download, not a crash for the loader thread.
            if (current.protocol != "https" && current.protocol != "http") return null
            val conn = current.openConnection() as HttpURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 8000
                conn.readTimeout = 15000
                conn.setRequestProperty("User-Agent", "Mozilla/5.0")
                if (referer.isNotBlank()) conn.setRequestProperty("Referer", referer)
                conn.setRequestProperty("Accept-Encoding", "identity")
                if (accept != null) conn.setRequestProperty("Accept", accept)
                // googlevideo throttles/stalls plain full-file GETs; a ranged
                // request is what real players send and downloads at full speed.
                if (current.host?.contains("googlevideo") == true) {
                    conn.setRequestProperty("Range", "bytes=0-")
                }
                val code = conn.responseCode
                if (code in 300..399) {
                    current = URL(current, conn.getHeaderField("Location") ?: return null)
                } else {
                    if (code !in 200..299) return null
                    return conn.inputStream.use { input ->
                        val hint = conn.contentLengthLong
                        val output = ByteArrayOutputStream(
                            if (hint in 1..maxBytes.toLong()) hint.toInt() else 64 * 1024)
                        val buffer = ByteArray(16384)
                        while (true) {
                            // A trickling stream (a few bytes per read-timeout)
                            // could otherwise hang the loader indefinitely.
                            if (System.currentTimeMillis() > deadline) return null
                            val count = input.read(buffer)
                            if (count < 0) break
                            onProgress?.invoke()
                            if (output.size() + count > maxBytes) return null
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                }
            } finally { conn.disconnect() }
        }
        return null
    }
}

internal fun JsonObject.text(key: String): String = get(key)?.takeIf { it.isJsonPrimitive }?.asString ?: ""
internal fun JsonObject.number(key: String): Long = text(key).toLongOrNull() ?: 0L
internal fun cleanSourceText(value: String): String = value.replace(Regex("<[^>]*>"), "")
    .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'")
