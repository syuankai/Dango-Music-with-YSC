package me.sorihiko.dango.music

/** Actual-stream label for display only; there is no quality selection anymore. */
object PlaybackQuality {
    fun describe(bytes: ByteArray, durationMs: Long): String {
        if (Mp3Probe.kind(bytes) == "flac") return "FLAC"
        if (durationMs <= 0) return ""
        val kbps = bytes.size * 8.0 / durationMs
        return when {
            kbps >= 280 -> "320K"
            kbps >= 170 -> "192K"
            kbps >= 100 -> "128K"
            else -> "${Math.round(kbps)}K"
        }
    }
}
