package me.sorihiko.dango.music

import java.io.ByteArrayInputStream
import java.io.Closeable
import javazoom.jl.decoder.Bitstream
import javazoom.jl.decoder.Decoder
import javazoom.jl.decoder.SampleBuffer
import com.jcraft.jorbis.DangoVorbis

/** 分块解码，MP3、Vorbis 和 FLAC 共用后面的音量、鼓点、混响和音频输出。 */
internal interface AudioDecoder : Closeable {
    class Frame(val samples: ShortArray, val length: Int, val rate: Int, val channels: Int) {
        val durationMs: Float get() = length * 1000f / (rate * channels)
    }
    fun read(): Frame?
    fun skipTo(ms: Long, active: () -> Boolean): Float {
        var skipped = 0f
        while (skipped < ms && active()) skipped += read()?.durationMs ?: break
        return skipped
    }

    class Started(val decoder: AudioDecoder, val skippedMs: Float, val first: Frame?)

    companion object {
        /** A bad catalog duration must not turn a valid seek into an undecodable-file error. */
        fun start(bytes: ByteArray, startMs: Long, active: () -> Boolean): Started {
            var decoder = open(bytes)
            try {
                var skipped = decoder.skipTo(startMs, active)
                if (!active()) throw java.util.concurrent.CancellationException()
                var first = decoder.read()
                if (first == null && startMs > 0 && skipped > 0) {
                    decoder.close()
                    decoder = open(bytes)
                    skipped = decoder.skipTo((skipped.toLong() - 1000L).coerceAtLeast(0L), active)
                    if (!active()) throw java.util.concurrent.CancellationException()
                    first = decoder.read()
                }
                return Started(decoder, skipped, first)
            } catch (e: Throwable) {
                try { decoder.close() } catch (_: Exception) {}
                throw e
            }
        }

        fun open(bytes: ByteArray): AudioDecoder = when (Mp3Probe.kind(bytes)) {
            "flac" -> Flac(bytes)
            "ogg-vorbis" -> Vorbis(bytes)
            // YouTube streams are WebM/Opus (or M4A/AAC): Lavaplayer demuxes + decodes them.
            "webm", "mp4", "ogg-opus", "ogg" -> Lava(bytes)
            "id3", "mpeg-like" -> Mp3(bytes)
            else -> Lava(bytes)
        }
    }
}

private class Mp3(bytes: ByteArray) : AudioDecoder {
    private val stream = Bitstream(ByteArrayInputStream(bytes))
    private val decoder = Decoder()
    override fun read(): AudioDecoder.Frame? {
        // 容忍少量损坏帧，但损坏数据不能无限占用解码线程。
        repeat(128) {
            val header = stream.readFrame() ?: return null
            try {
                val pcm = decoder.decodeFrame(header, stream) as SampleBuffer
                // A corrupt header can report rate 0 / absurd channels, which
                // turned Frame.durationMs into Infinity/NaN downstream.
                if (header.frequency() !in 8000..192000 || pcm.channelCount !in 1..2) {
                    throw IllegalStateException("Unsupported MP3 frame format")
                }
                return AudioDecoder.Frame(pcm.buffer, pcm.bufferLength, header.frequency(), pcm.channelCount)
            } catch (_: Exception) { } finally { stream.closeFrame() }
        }
        throw IllegalStateException("Too many damaged audio frames")
    }
    override fun skipTo(ms: Long, active: () -> Boolean): Float {
        var skipped = 0f
        while (skipped < ms && active()) {
            val header = stream.readFrame() ?: break
            try {
                skipped += header.ms_per_frame()
            } finally {
                stream.closeFrame()
            }
        }
        return skipped
    }
    override fun close() { stream.close() }
}

private class Vorbis(bytes: ByteArray) : AudioDecoder {
    private val stream = DangoVorbis(ByteArrayInputStream(bytes))
    private val buffer = ByteArray(8192)
    override fun read(): AudioDecoder.Frame? {
        val count = stream.readPcm(buffer)
        if (count == 0) return null
        check(count > 0) { "Damaged Ogg Vorbis audio" }
        val info = stream.getInfo(-1)
        check(info != null && info.rate in 8000..192000 && info.channels in 1..2 && count % (info.channels * 2) == 0) { "Unsupported Vorbis audio format" }
        val pcm = ShortArray(count / 2)
        for (i in pcm.indices) pcm[i] = ((buffer[i * 2].toInt() and 255) or (buffer[i * 2 + 1].toInt() shl 8)).toShort()
        return AudioDecoder.Frame(pcm, pcm.size, info.rate, info.channels)
    }
    override fun close() = stream.close()
}

/** 原生 FLAC 只解码当前帧，输出继续交给共用的音效和声卡链路。 */
private class Flac(bytes: ByteArray) : AudioDecoder {
    private val reader = FlacReader(bytes)
    override fun read(): AudioDecoder.Frame? = reader.readFrame()?.let { AudioDecoder.Frame(it.samples, it.samples.size, it.rate, it.channels) }
    override fun close() = reader.close()
}

/**
 * Lavaplayer path for containers the pure-Java decoders cannot handle
 * (WebM/Opus from YouTube, M4A/AAC, Ogg Opus). The downloaded bytes are
 * written to a temp file and loaded through LocalAudioSourceManager;
 * output is COMMON_PCM_S16_LE (44.1 kHz stereo s16le), converted to the
 * shared Frame shape. Native connector is extracted once (see [LavaNatives]).
 */
private class Lava(bytes: ByteArray) : AudioDecoder {
    private val manager: com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager
    private val player: com.sedmelluq.discord.lavaplayer.player.AudioPlayer
    private val track: com.sedmelluq.discord.lavaplayer.track.AudioTrack
    private val tempFile: java.io.File
    @Volatile private var ended = false
    @Volatile private var failure: String? = null

    init {
        LavaNatives.ensure()
        tempFile = java.io.File.createTempFile("miusplayer-", ".audio")
        tempFile.deleteOnExit()
        try {
            java.nio.file.Files.write(tempFile.toPath(), bytes)
        } catch (e: Throwable) {
            // Otherwise every failed write leaks a temp file until exit.
            try { tempFile.delete() } catch (_: Exception) {}
            throw e
        }
        manager = LavaNatives.manager()
        player = manager.createPlayer()
        player.addListener(object : com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter() {
            override fun onTrackEnd(p: com.sedmelluq.discord.lavaplayer.player.AudioPlayer,
                                    t: com.sedmelluq.discord.lavaplayer.track.AudioTrack,
                                    reason: com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason) {
                ended = true
            }
            override fun onTrackException(p: com.sedmelluq.discord.lavaplayer.player.AudioPlayer,
                                          t: com.sedmelluq.discord.lavaplayer.track.AudioTrack,
                                          e: com.sedmelluq.discord.lavaplayer.tools.FriendlyException) {
                failure = e.message ?: "decode failed"
                ended = true
            }
        })
        val latch = java.util.concurrent.CountDownLatch(1)
        var loaded: com.sedmelluq.discord.lavaplayer.track.AudioTrack? = null
        var loadError: String? = null
        try {
            manager.loadItem(com.sedmelluq.discord.lavaplayer.track.AudioReference(tempFile.absolutePath, null),
                object : com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler {
                    override fun trackLoaded(t: com.sedmelluq.discord.lavaplayer.track.AudioTrack) { loaded = t; latch.countDown() }
                    override fun playlistLoaded(pl: com.sedmelluq.discord.lavaplayer.track.AudioPlaylist) {
                        loaded = pl.tracks.firstOrNull(); latch.countDown()
                    }
                    override fun noMatches() { loadError = "No decodable audio was found."; latch.countDown() }
                    override fun loadFailed(e: com.sedmelluq.discord.lavaplayer.tools.FriendlyException) {
                        loadError = e.message ?: "load failed"; latch.countDown()
                    }
                })
            if (!latch.await(30, java.util.concurrent.TimeUnit.SECONDS)) {
                cleanup()
                throw SourceAccessException("Audio decode timed out.")
            }
        } catch (e: Throwable) {
            if (e is SourceAccessException) throw e
            cleanup()
            throw e
        }
        track = loaded ?: run {
            cleanup()
            throw SourceAccessException(loadError ?: "No decodable audio was found.")
        }
        player.playTrack(track)
    }

    override fun read(): AudioDecoder.Frame? {
        // Never wait forever for a frame: a stalled native decode used to
        // hang the loader/decode thread silently (no log, no playback).
        val deadline = System.currentTimeMillis() + 15_000
        while (true) {
            if (System.currentTimeMillis() > deadline) {
                throw SourceAccessException("Audio decode produced no frames (timed out).")
            }
            val frame = player.provide(500, java.util.concurrent.TimeUnit.MILLISECONDS)
            if (frame != null) {
                if (frame.isTerminator) return null
                val data = frame.data
                val len = minOf(frame.dataLength, data.size) / 2
                if (len <= 0) continue
                val pcm = ShortArray(len)
                for (i in 0 until len) {
                    pcm[i] = ((data[i * 2].toInt() and 255) or (data[i * 2 + 1].toInt() shl 8)).toShort()
                }
                // COMMON_PCM_S16_LE: 44.1 kHz, stereo
                return AudioDecoder.Frame(pcm, len, 44100, 2)
            }
            failure?.let { throw SourceAccessException(it) }
            if (ended || player.playingTrack == null) return null
        }
    }

    override fun skipTo(ms: Long, active: () -> Boolean): Float {
        if (ms <= 0) return 0f
        if (track.isSeekable) {
            track.position = ms
            return ms.toFloat()
        }
        return super.skipTo(ms, active)
    }

    private fun cleanup() {
        try { player.destroy() } catch (_: Exception) {}
        try { tempFile.delete() } catch (_: Exception) {}
    }

    override fun close() {
        try { player.stopTrack() } catch (_: Exception) {}
        cleanup()
    }
}

/** Shared Lavaplayer manager + one-time native connector extraction. */
private object LavaNatives {
    @Volatile private var done = false
    private var shared: com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager? = null

    @Synchronized fun manager(): com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager {
        shared?.let { return it }
        val m = com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager()
        m.configuration.outputFormat = com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats.COMMON_PCM_S16_LE
        m.setFrameBufferDuration(200)
        m.setUseSeekGhosting(false)
        m.registerSourceManager(com.sedmelluq.discord.lavaplayer.source.local.LocalAudioSourceManager())
        shared = m
        return m
    }

    @Synchronized fun ensure() {
        if (done) return
        done = true
        try {
            val os = System.getProperty("os.name", "").lowercase(java.util.Locale.ROOT)
            val arch = System.getProperty("os.arch", "").lowercase(java.util.Locale.ROOT)
            val arm = arch.contains("aarch64") || arch.contains("arm64")
            val system: String
            val connectorFile: String
            when {
                os.contains("win") -> { system = "win-x86-64"; connectorFile = "connector.dll" }
                os.contains("mac") || os.contains("darwin") -> { system = "darwin"; connectorFile = "libconnector.dylib" }
                else -> { system = if (arm) "linux-aarch64" else "linux-x86-64"; connectorFile = "libconnector.so" }
            }
            val dir = java.nio.file.Path.of("config", "miusplayer-natives", system)
            java.nio.file.Files.createDirectories(dir)
            if (system.startsWith("win")) {
                extract(system, "libmpg123-0.dll", dir)?.let {
                    System.setProperty("lava.native.libmpg123-0.path", it.toString())
                }
            }
            extract(system, connectorFile, dir)?.let {
                System.setProperty("lava.native.connector.path", it.toString())
            }
        } catch (_: Exception) {
            // Lavaplayer's own resource loader may still succeed; decode errors surface per-track.
        }
    }

    private fun extract(system: String, file: String, dir: java.nio.file.Path): java.nio.file.Path? {
        val resource = "/natives/$system/$file"
        val input = LavaNatives::class.java.getResourceAsStream(resource) ?: return null
        val out = dir.resolve(file)
        input.use { java.nio.file.Files.copy(it, out, java.nio.file.StandardCopyOption.REPLACE_EXISTING) }
        return out
    }
}
