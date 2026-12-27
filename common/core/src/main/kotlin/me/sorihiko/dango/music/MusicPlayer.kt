package me.sorihiko.dango.music

import me.sorihiko.dango.DangoLogger

import java.util.Random
import java.util.concurrent.Executors
import javax.sound.sampled.AudioFormat
import javax.sound.sampled.AudioSystem
import javax.sound.sampled.DataLine
import javax.sound.sampled.SourceDataLine
import kotlin.math.max

/**
 * 内置播放器（YouTube / Spotify / SoundCloud）：下载音频 → [AudioDecoder] 解码（MP3 / FLAC / Vorbis / Opus）→ Java Sound 输出（安卓等不带声音库的 Java 改用游戏的 OpenAL，见 [AudioOutput]）。
 * 播放进度 = 起始偏移 + 声卡实际已经播放的时长，所以歌词同步是精确的，拖动进度条也没问题。
 */
object MusicPlayer {

    enum class State { STOPPED, LOADING, PLAYING, PAUSED, ERROR }

    @Volatile var state = State.STOPPED
        private set
    @Volatile var current: NeteaseTrack? = null
        private set
    @Volatile var message: String = ""
    /** 正在放的这首实际拿到的音质（"FLAC"、"320K"…；还没加载好是 ""） */
    @Volatile var playingQuality: String = ""
        private set

    @Volatile var queue: List<NeteaseTrack> = emptyList()
        private set
    @Volatile var index = -1
        private set
    /** 右键"下一首播放"排上、还没放到的歌（歌曲 key，最近排的在前）：随机播放时也先放它们 */
    private val upNext = java.util.concurrent.CopyOnWriteArrayList<String>()

    @Volatile var shuffle = false
    /**
     * 循环模式（和 [repeatOne] 二选一，都关 = 不循环）：队列自然播到最后一首后绕回第一首继续。
     * 不循环时播完最后一首就停（回到开头暂停）；手动按下一首仍会绕回，随机 / 电台队列不受影响、照常一直放。
     */
    @Volatile var repeatAll = false
    /** 歌曲自然播完时重播当前曲目；手动切歌仍按队列 / Shuffle 工作。加载 / 播放失败时不重播这首，照常自动跳过（见 fail）。 */
    @Volatile var repeatOne = false
    /** 0..1 */
    @Volatile var volume = 0.2f
        set(v) { field = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f }

    /** 声音从哪里放：0 自动（安卓用游戏的 OpenAL，电脑用 Java Sound），1 Java Sound，2 游戏的 OpenAL。换了就从当前位置重新开始放 */
    @Volatile var outputMode = OUTPUT_AUTO
        set(v) {
            if (field == v) return
            field = v
            // PAUSED too: otherwise resume keeps playing through the old
            // output and the setting appears to do nothing.
            if (state == State.PLAYING || state == State.PAUSED) seekLocal(positionMs)
        }

    // Cached pool, not single-thread: one load stuck in resolve/download used to
    // queue every later play behind it forever ("playback completely frozen").
    // Stale loads are discarded by the generation check in load().
    private val loader = Executors.newCachedThreadPool { r -> Thread(r, "Dango-MusicLoader").apply { isDaemon = true } }
    private val closer = Executors.newSingleThreadExecutor { r -> Thread(r, "Dango-MusicCloser").apply { isDaemon = true } }
    private val radioWorker = Executors.newSingleThreadExecutor { r -> Thread(r, "Dango-MusicRadio").apply { isDaemon = true } }

    /** 电台式的队列（私人 FM）：快放完时用它再要几首接在后面；普通歌单是 null */
    @Volatile var radio: (() -> List<NeteaseTrack>)? = null
        private set
    private val random = Random()

    /** 每次换歌 / 拖动都 +1，旧的解码线程看到代数变了就自己退出 */
    @Volatile private var generation = 0

    // Watchdog heartbeat: load/decode report progress; if the current
    // generation makes no progress for too long (stuck resolve, stalled
    // download, native decoder hang, output write never returning), fail()
    // auto-skips instead of leaving playback frozen forever.
    @Volatile private var progressGen = -1
    @Volatile private var progressAt = 0L
    @Volatile private var progressStage = ""

    private fun progress(gen: Int, stage: String) {
        if (gen != generation) return
        progressGen = gen
        progressStage = stage
        progressAt = System.currentTimeMillis()
    }

    private val watchdog = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "Dango-MusicWatchdog").apply { isDaemon = true }
    }.also { exec ->
        exec.scheduleWithFixedDelay({
            try {
                val gen = generation
                val st = state
                if ((st == State.LOADING || st == State.PLAYING) && progressGen == gen && progressAt > 0) {
                    val limit = when (progressStage) {
                        "playing" -> 12_000L
                        "decode-open" -> 30_000L
                        else -> 45_000L   // resolve/download; download reports progress per chunk
                    }
                    val idle = System.currentTimeMillis() - progressAt
                    if (idle > limit) {
                        // Recheck under the lock: the user may have paused or
                        // switched tracks between the check above and now.
                        synchronized(this@MusicPlayer) {
                            if (gen == generation && progressGen == gen &&
                                (state == State.LOADING || state == State.PLAYING) &&
                                System.currentTimeMillis() - progressAt > limit) {
                                DangoLogger.warn("miusplayer watchdog: no progress for {} ms (stage={}, state={}, track={}), skipping",
                                    idle, progressStage, state, current?.name ?: "?")
                                fail(gen, "播放卡住了，自動跳下一首")
                            }
                        }
                    }
                }
            } catch (_: Throwable) {}
        }, 2, 2, java.util.concurrent.TimeUnit.SECONDS)
    }
    @Volatile private var audio: ByteArray? = null
    @Volatile private var line: AudioOutput? = null
    @Volatile private var seekBaseMs = 0L
    @Volatile private var pausedAtMs = 0L

    val durationMs: Long get() = current?.durationMs ?: 0L

    // ---------------------------------------------------------------- 鼓点检测（文闪用）

    /** (歌曲内时间 ms, 强度 0..1)，解码时根据低频能量突增检测出来 */
    private class Beat(val timeMs: Long, val strength: Float)
    private val beats = ArrayDeque<Beat>()

    /**
     * 当前的"鼓点冲击"强度：最近一个鼓点之后迅速衰减，0..1。
     * posMs 用歌曲内时间（和歌词同一条时间线）。
     */
    fun beatPulse(posMs: Long): Float {
        var best = 0f
        synchronized(beats) {
            for (b in beats) {
                val dt = posMs - b.timeMs
                if (dt < 0 || dt > 600) continue
                best = max(best, b.strength * kotlin.math.exp(-dt / 110f))
            }
        }
        return best
    }

    private fun clearBeats() {
        synchronized(beats) { beats.clear() }
        Spectrum.clear()
    }

    /** 最近检测到的鼓点：[0] 时间（歌曲内 ms），[1] 强度 0..1，从早到晚 */
    fun beatSnapshot(): Array<FloatArray> = synchronized(beats) {
        Array(beats.size) { val b = beats.elementAt(it); floatArrayOf(b.timeMs.toFloat(), b.strength) }
    }

    // ---------------------------------------------------------------- 声卡时间 ↔ 歌曲时间（变速时进度靠它）

    /** 写到声卡第 [outUs] 微秒的地方，对应歌里第 [songMs] 毫秒，之后每放 1ms 歌走 [speed] ms */
    private class Anchor(val outUs: Long, val songMs: Double, val speed: Float)
    private val anchors = ArrayDeque<Anchor>()

    private fun clearAnchors() = synchronized(anchors) { anchors.clear() }

    private fun anchor(outUs: Long, songMs: Double, speed: Float) = synchronized(anchors) {
        anchors.addLast(Anchor(outUs, songMs, speed))
        while (anchors.size > 160) anchors.removeFirst()   // 每块 20~30ms，声卡缓冲才 0.25 秒，留几秒足够
    }

    /** 声卡已经放到 [playedUs]：找它之前最近的一笔往后推 */
    private fun songAt(playedUs: Long): Long? = synchronized(anchors) {
        if (anchors.isEmpty()) return null
        var a = anchors.first()
        for (i in anchors.indices.reversed()) if (anchors[i].outUs <= playedUs) { a = anchors[i]; break }
        (a.songMs + (playedUs - a.outUs) / 1000.0 * a.speed).toLong()
    }

    val positionMs: Long
        get() = when (state) {
            State.PLAYING -> { val us = line?.positionMicros ?: 0L; songAt(us) ?: (seekBaseMs + us / 1000) }
            State.PAUSED -> pausedAtMs
            else -> 0L
        }

    val active: Boolean get() = current != null && (state == State.PLAYING || state == State.PAUSED || state == State.LOADING)

    // ---------------------------------------------------------------- 别的播放器（系统媒体）

    /** 自己没在放、别的播放器在放（设置里打开了"显示其它播放器"）：界面和 HUD 显示它，按钮也转给它 */
    val external: Boolean get() = !active && SystemMedia.track != null
    val shownTrack: NeteaseTrack? get() = if (external) SystemMedia.track else current
    val shownState: State get() = if (external) (if (SystemMedia.playing) State.PLAYING else State.PAUSED) else state
    val shownPositionMs: Long get() = if (external) SystemMedia.positionMs else positionMs
    val shownDurationMs: Long get() = if (external) SystemMedia.durationMs else durationMs
    val shownActive: Boolean get() = active || SystemMedia.track != null

    // ---------------------------------------------------------------- 队列控制

    private val party get() = me.sorihiko.dango.party.ListenParty

    /** 一起听：房主关了"允许成员控制"时被拦下的时间（界面据此提示一下） */
    @Volatile var blockedNotice = 0L
        private set

    /**
     * 一起听的成员、房主没开"允许成员控制"：不能自己切歌 / 暂停 / 拖进度（只跟着房主听），拦下来并提示。
     * 跟随房主用的是 [playTrackAt] / [syncTo]，不经过这里
     */
    private fun lockedByHost(): Boolean {
        if (party.role != me.sorihiko.dango.party.ListenParty.Role.MEMBER || party.canControl) return false
        blockedNotice = System.nanoTime()
        return true
    }

    @Synchronized @JvmOverloads fun playQueue(tracks: List<NeteaseTrack>, startIndex: Int, radio: (() -> List<NeteaseTrack>)? = null) {
        DangoLogger.info("miusplayer playQueue: {} tracks, start={}, partyRole={}", tracks.size, startIndex, party.role)
        if (lockedByHost()) { DangoLogger.warn("miusplayer playQueue blocked by party host lock"); return }
        if (tracks.isEmpty()) return
        if (!canPlay(tracks[Math.floorMod(startIndex, tracks.size)])) return
        // 一起听的成员：整个列表交给房主去放（房主换成这个列表，从这首开始）
        if (party.canControl) {
            party.requestPlayList(tracks, Math.floorMod(startIndex, tracks.size))
            return
        }
        queue = tracks
        upNext.clear()
        this.radio = radio
        playIndex(startIndex)
    }

    /** 往队列里插歌 / 加歌的结果 */
    enum class QueueAdd { ADDED, ALREADY, STARTED, REFUSED }

    /** 能不能改本地的播放队列：放别的播放器的歌时没有队列；一起听的成员跟着房主的队列走 */
    val canEditQueue: Boolean
        get() = !external && party.role != me.sorihiko.dango.party.ListenParty.Role.MEMBER

    /** 现在没在放歌（或者队列是空的）：直接从这首开始放，队列就是这一首 */
    private fun startWith(track: NeteaseTrack): QueueAdd {
        queue = listOf(track)
        upNext.clear()
        radio = null
        playIndex(0)
        return QueueAdd.STARTED
    }

    /**
     * 下一首播放：插在当前这首后面，不打断正在放的。已经在队列里的先挪过来（不会出现两遍）；
     * 就是正在放的这首时不动
     */
    @Synchronized fun insertNext(track: NeteaseTrack): QueueAdd {
        if (!canEditQueue || !canPlay(track)) return QueueAdd.REFUSED
        val q = queue
        if (!active || index !in q.indices) return startWith(track)
        if (q[index].key == track.key) return QueueAdd.ALREADY
        // 去掉队列里别处的同一首（当前这首保留），算出当前这首挪动后的位置
        val cur = (0 until index).count { q[it].key != track.key }
        val rest = q.filterIndexed { i, t -> i == index || t.key != track.key }
        queue = rest.subList(0, cur + 1) + track + rest.subList(cur + 1, rest.size)
        index = cur
        upNext.remove(track.key)
        upNext.add(0, track.key)
        return QueueAdd.ADDED
    }

    /** 加到播放列表：接在队列最后，不打断正在放的；已经在队列里就不再加 */
    @Synchronized fun enqueue(track: NeteaseTrack): QueueAdd {
        if (!canEditQueue || !canPlay(track)) return QueueAdd.REFUSED
        val q = queue
        if (!active || index !in q.indices) return startWith(track)
        if (q.any { it.key == track.key }) return QueueAdd.ALREADY
        queue = q + track
        return QueueAdd.ADDED
    }

    private val failedTracks = HashSet<String>()
    private val failureTimer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "Dango-Skip").apply { isDaemon = true } }
    @Volatile var skipNotice = 0L
        private set

    @Synchronized fun playIndex(i: Int) {
        if (lockedByHost()) return
        failedTracks.clear()
        playIndexInternal(i)
    }

    private fun playIndexInternal(i: Int) {
        val q = queue
        if (q.isEmpty()) return
        val idx = ((i % q.size) + q.size) % q.size
        val track = q[idx]
        if (!canPlay(track)) return
        if (party.canControl) return party.requestPlay(track)
        index = idx
        upNext.remove(track.key)
        DangoLogger.info("miusplayer play: [{}] {} - {} (source={}, durationMs={})",
            idx, track.name, track.artists.joinToString("/"), track.source.key, track.durationMs)
        val gen = ++generation
        stopLine()
        audio = null
        current = track
        state = State.LOADING
        message = "加载中…"
        playingQuality = ""
        progress(gen, "load")
        loader.execute { load(gen, track) }
        if (radio != null && idx >= q.size - 2) extendRadio(null)
    }

    /** 电台：再要几首接到队列后面（去掉已经在队列里的），然后执行 [then] */
    private fun extendRadio(then: (() -> Unit)?) {
        val fetch = radio ?: return
        val queueAtStart = queue
        radioWorker.execute {
            if (radio !== fetch) return@execute
            // 已经有好几首没放的就不用再要了（连续调用时只要一次）
            if (queue.size - index <= 2) {
                val more = try { fetch() } catch (e: Exception) {
                    DangoLogger.warn("Radio fetch failed: {}", e.toString())
                    emptyList()
                }
                if (radio !== fetch) return@execute
                // Queue was replaced while fetching (user opened another
                // playlist): do not append radio tracks to their queue.
                // Insert-next/enqueue also swap the list; the next
                // near-end playIndex re-triggers extension then.
                synchronized(this@MusicPlayer) {
                    if (queue === queueAtStart) {
                        val have = queue.mapTo(HashSet()) { it.key }
                        val fresh = more.filter { have.add(it.key) }
                        if (fresh.isNotEmpty()) queue = queue + fresh
                    }
                }
            }
            then?.invoke()
        }
    }

    /**
     * 歌单还在加载时就开始放了：加载出更多后把队列换成更长的版本。
     * 只在队列还是 [from] 本身、并且 [to] 以它为开头时才换，当前这首和播放位置都不变。
     */
    @Synchronized fun growQueue(from: List<NeteaseTrack>, to: List<NeteaseTrack>) {
        if (queue !== from || radio != null || to.size <= from.size) return
        for (i in from.indices) if (from[i].key != to[i].key) return
        queue = to
    }

    /** 一起听：正在跟随房主（歌放完不自动下一首，等房主切） */
    @Volatile var followMode = false

    private fun canPlay(track: NeteaseTrack): Boolean {
        if (party.role != me.sorihiko.dango.party.ListenParty.Role.NONE && CloudDrives.privateTrack(track)) {
            message = "Private tracks cannot be shared in Listen Together. Leave the room to play them."
            return false
        }
        if (me.sorihiko.dango.party.ListenParty.role == me.sorihiko.dango.party.ListenParty.Role.NONE || me.sorihiko.dango.party.ListenParty.supportsSource(track.source)) return true
        message = "This source is unavailable in this room. Create a new room with the updated mod."
        return false
    }

    /**
     * 一起听：跟随房主播放某首歌。
     * 起始位置在下载完成、真正开始播放前才计算（下载要好几秒，提前算会落后）。
     */
    @Synchronized fun playTrackAt(track: NeteaseTrack, startAt: () -> Long, paused: Boolean) {
        if (!canPlay(track)) return
        queue = listOf(track)
        upNext.clear()
        radio = null
        index = 0
        val gen = ++generation
        stopLine()
        audio = null
        current = track
        state = State.LOADING
        message = "加载中…"
        playingQuality = ""
        progress(gen, "load")
        loader.execute { load(gen, track, startAt, paused) }
    }

    /** 一起听：房主放成员点的歌，插在当前这首后面，放完接着原来的队列 */
    @Synchronized fun playNext(track: NeteaseTrack) {
        val q = queue
        if (q.isEmpty() || index !in q.indices) {
            queue = listOf(track)
            playIndex(0)
            return
        }
        queue = q.subList(0, index + 1) + track + q.subList(index + 1, q.size)
        playIndex(index + 1)
    }

    /** 一起听：跳到 ms 并设成播放 / 暂停（当前这首已经下载好时用） */
    @Synchronized fun syncTo(ms: Long, play: Boolean) {
        val bytes = audio ?: return
        val target = ms.coerceIn(0L, max(0L, durationMs - 500))
        pausedAtMs = target
        state = if (play) State.PLAYING else State.PAUSED   // 解码线程据此决定声卡是开着还是停着
        val gen = ++generation
        progress(gen, "decode-open")
        stopLine()
        startDecode(gen, bytes, target)
    }

    @Synchronized fun next() {
        if (external) return SystemMedia.next()
        if (lockedByHost()) return
        if (party.canControl) return party.requestNext()
        val q = queue
        if (q.isEmpty()) return
        // 电台按顺序往下放；放到最后一首时先要几首新的再切
        if (radio != null) {
            if (index + 1 < q.size) playIndex(index + 1)
            else {
                val from = index
                // Index alone is not identity: a new queue can coincidentally
                // sit at the same index by the time the fetch returns.
                extendRadio { synchronized(this@MusicPlayer) { if (queue === q && index == from) playIndex(from + 1) } }
            }
            return
        }
        // 随机播放时，"下一首播放"排上的歌先放（最近排的先放）
        if (shuffle && q.size > 1) {
            val cur = index
            val forced = upNext.asSequence().map { k -> q.indexOfFirst { it.key == k } }.firstOrNull { it >= 0 && it != cur }
            if (forced != null) return playIndex(forced)
        }
        playIndex(if (shuffle && q.size > 1) pickRandom(q.size) else index + 1)
    }

    @Synchronized fun prev() {
        if (external) return SystemMedia.prev()
        if (lockedByHost()) return
        if (party.canControl) return party.requestPrev()
        if (positionMs > 3000) {
            seek(0)
            return
        }
        playIndex(index - 1)
    }

    private fun pickRandom(size: Int): Int {
        var r: Int
        do { r = random.nextInt(size) } while (r == index)
        return r
    }

    @Synchronized fun togglePause() {
        if (external) return SystemMedia.togglePause()
        if (lockedByHost()) return
        // 一起听的成员：本地先生效，再告诉房主
        if (party.canControl && (state == State.PLAYING || state == State.PAUSED)) {
            party.requestState(if (state == State.PLAYING) me.sorihiko.dango.party.PartyRequest.PAUSE
                else me.sorihiko.dango.party.PartyRequest.RESUME, positionMs)
        }
        when (state) {
            State.PLAYING -> {
                pausedAtMs = positionMs
                state = State.PAUSED
                line?.stop()
            }
            State.PAUSED -> {
                val l = line
                if (l != null) {
                    // 声卡输出只是停住了，接着放就行；解码线程看到状态变回 PLAYING 会继续写数据
                    state = State.PLAYING
                    l.start()
                } else {
                    state = State.PLAYING
                    seekLocal(pausedAtMs)
                }
            }
            else -> {}
        }
    }

    @Synchronized fun seek(ms: Long) {
        if (external) return SystemMedia.seek(ms)
        if (audio == null) return
        if (lockedByHost()) return
        if (party.canControl) party.requestState(me.sorihiko.dango.party.PartyRequest.SEEK, ms.coerceIn(0L, max(0L, durationMs - 500)))
        seekLocal(ms)
    }

    @Synchronized private fun seekLocal(ms: Long) {
        val bytes = audio ?: return
        val target = ms.coerceIn(0L, max(0L, durationMs - 500))
        // 暂停时拖动：停在新位置，仍保持暂停
        if (state == State.PAUSED) pausedAtMs = target
        val gen = ++generation
        progress(gen, "decode-open")
        stopLine()
        startDecode(gen, bytes, target)
    }

    @Synchronized fun stop() {
        ++generation
        stopLine()
        audio = null
        current = null
        state = State.STOPPED
        message = ""
    }

    // ---------------------------------------------------------------- 加载 / 解码

    private fun load(gen: Int, track: NeteaseTrack, startAt: (() -> Long)? = null, paused: Boolean = false) {
        if (gen != generation) return // stale queued load: skip resolve+download entirely
        val t0 = System.currentTimeMillis()
        try {
            DangoLogger.info("miusplayer load start: {} (source={})", track.name, track.source.key)
            val url = MusicSources.api(track.source).songUrl(track)
            DangoLogger.info("miusplayer songUrl: {} ({} ms)", if (url == null) "null" else
                try { java.net.URI(url.url).host ?: "?" } catch (_: Exception) { "?" },
                System.currentTimeMillis() - t0)
            if (gen != generation) return
            if (url == null) return fail(gen, "拿不到播放地址")
            progress(gen, "download")
            // Try the alternate stream URLs before giving up: the best
            // format's URL is often the expired/403 one. Each attempt is
            // bounded by SourceHttp's own deadline/read timeout.
            val candidates = (listOf(url.url) + url.fallbacks).distinct().take(3)
            var bytes: ByteArray? = null
            for (candidate in candidates) {
                if (gen != generation) return
                progress(gen, "download")
                val got = try {
                    SourceHttp.bytes(candidate, "") { progress(gen, "download") }
                } catch (e: Exception) {
                    DangoLogger.warn("miusplayer download attempt failed: {}", e.toString())
                    null
                }
                if (got != null && got.isNotEmpty() && (track.cloud || got.size >= 10_000)) {
                    bytes = got
                    break
                }
            }
            DangoLogger.info("miusplayer download: {} bytes ({} ms total)",
                bytes?.size ?: -1, System.currentTimeMillis() - t0)
            if (gen != generation) return
            if (bytes == null) {
                // Drop the cached resolve so a replay re-resolves instead of
                // retrying the same dead URLs for the cache window.
                try { url.onFailure?.invoke() } catch (_: Exception) {}
                return fail(gen, "串流下載失敗，換一首試試")
            }
            // Cloud list duration units are not reliable. Use compressed audio timing before enabling seeking.
            val measuredDuration = if (track.cloud) AudioAnalysis.duration(bytes) { gen == generation } else 0L
            // Gain analysis opens a second decoder and reads 15 s before playback
            // may start. For Lavaplayer containers (YouTube WebM/Opus, M4A) that
            // meant a native decode on the loader thread first — and if it
            // stalled, playback never started and nothing was logged. Skip it;
            // loudnessGain() still applies any source-provided gain.
            val kind = Mp3Probe.kind(bytes)
            val measuredGain = if (normalize && kind in setOf("flac", "ogg-vorbis", "id3", "mpeg-like"))
                AudioAnalysis.gain(bytes) { gen == generation } else null
            DangoLogger.info("miusplayer load ready: kind={}, gain={}, starting decode ({} ms total)",
                kind, measuredGain.toString(), System.currentTimeMillis() - t0)
            if (gen != generation) return
            if (measuredDuration > 0) track.durationMs = measuredDuration
            val start = (startAt?.invoke() ?: 0L).coerceIn(0L, max(0L, track.durationMs - 1000))
            // Commit atomically under the player lock: without this, a track
            // switch landing between the gen check and startDecode let this
            // stale load overwrite the new track's message/quality/gain --
            // and with paused=true, flip its state to PAUSED.
            synchronized(this) {
                if (gen != generation) return
                audio = bytes
                playingQuality = PlaybackQuality.describe(bytes, track.durationMs)
                message = when {
                    url.trialOnly -> "Preview only: membership is needed for the full song"
                    url.replaced -> "The original was unavailable, playing another version"
                    else -> ""
                }
                trackGain = if (normalize) measuredGain ?: loudnessGain(url) else 1f
                if (paused) {
                    pausedAtMs = start
                    state = State.PAUSED
                }
                startDecode(gen, bytes, start)
            }
            DangoLogger.info("Audio analysis: source={} cloud={} durationMs={} localGain={} appliedGain={}",
                track.source.key, track.cloud, measuredDuration, measuredGain != null, trackGain)
        } catch (e: Throwable) {
            // 包括 NoClassDefFoundError 之类的 Error：不接住的话线程会悄悄退出，界面一直停在"加载中"
            DangoLogger.warn("miusplayer load failed for {}: {}", track.name, e.toString())
            DangoLogger.warn("miusplayer load stacktrace", e)
            if (track.source == MusicSource.YOUTUBE) {
                fail(gen, if (e is SourceAccessException) e.message.orEmpty() else "加载失败：" + describe(e))
            } else {
                fail(gen, if (e is SourceAccessException) e.message.orEmpty() else "Playback request failed. Check your connection or log in again.")
            }
        }
    }

    /** 失败跳过独立计时，不占用加载线程；旧请求不能切掉用户新选的歌。 */
    @Synchronized private fun fail(gen: Int, msg: String) {
        if (gen != generation) return
        state = State.ERROR
        message = msg
        if (followMode || party.role == me.sorihiko.dango.party.ListenParty.Role.MEMBER) return
        current?.let { failedTracks.add(it.key) }
        if (failedTracks.size >= 10 || queue.none { it.key !in failedTracks }) {
            message = msg + " · " + "Auto-skip stopped after repeated playback failures."
            return
        }
        failureTimer.schedule({
            synchronized(this) {
                if (gen == generation && state == State.ERROR && failedTracks.size < 10 && !followMode && party.role != me.sorihiko.dango.party.ListenParty.Role.MEMBER) {
                    val candidates = queue.indices.filter { queue[it].key !in failedTracks }
                    if (candidates.isNotEmpty()) {
                        // 失败的这首已经在 failedTracks 里，单曲循环也不会重播它；不循环时最后一首失败就停，
                        // 不绕回第一首（随机 / 全部循环 / 电台才绕）。没有可跳的就停在错误状态
                        val next = if (shuffle || repeatAll || radio != null) {
                            if (shuffle) candidates[random.nextInt(candidates.size)]
                            else candidates.firstOrNull { it > index } ?: candidates.first()
                        } else candidates.firstOrNull { it > index }
                        if (next != null) {
                            skipNotice = System.nanoTime()
                            playIndexInternal(next)
                        }
                    }
                }
            }
        }, 3, java.util.concurrent.TimeUnit.SECONDS)
    }

    private fun describe(e: Throwable): String {
        val m = e.message?.take(60)
        return e.javaClass.simpleName + if (m.isNullOrBlank()) "" else ": $m"
    }

    /** 测试用：-Ddangomusic.openal=true 时电脑上也用游戏的 OpenAL 放歌 */
    private val forceOpenAl = java.lang.Boolean.getBoolean("dangomusic.openal")
    private var loggedOutput = ""

    /** 这次该先试游戏的 OpenAL 吗 */
    private fun preferGameAudio(): Boolean = when (outputMode) {
        OUTPUT_JAVA_SOUND -> false
        OUTPUT_GAME -> true
        // 安卓上 Java Sound 是模拟出来的，放歌会掉帧；电脑上 Java Sound 不占游戏的声音通道，更稳
        else -> forceOpenAl || AndroidRuntime.detected || !AudioOutput.javaSoundNative
    }

    /**
     * 打开声音输出：按 [outputMode] 先试游戏的 OpenAL 或 Java Sound，打不开再换另一个。
     */
    private fun openOutput(format: AudioFormat, bufferBytes: Int): AudioOutput {
        if (preferGameAudio()) platformOutput(format)?.let { return it }
        return try {
            JavaSoundOutput(openLine(format, bufferBytes)).also { logOutput("Java Sound") }
        } catch (e: Throwable) {
            platformOutput(format) ?: throw e
        }
    }

    /**
     * 声音系统重启后重新打开输出。游戏要一会儿才能把声音系统开回来，最多等几秒；
     * 原来用的是游戏的 OpenAL 就继续等它，等不到再按平常的顺序打开。
     */
    private fun reopenOutput(gen: Int, old: AudioOutput, rate: Int, channels: Int): AudioOutput? {
        // Java Sound 线路卡住（换了默认设备，#55）：不用等游戏的声音系统，直接按平常的顺序在新的默认设备上重开
        val javaSound = old is JavaSoundOutput
        DangoLogger.info(if (javaSound) "Dango Music: audio device changed, reopening output" else "Dango Music: game audio restarted, reopening output")
        try { old.close() } catch (_: Exception) {}
        val format = AudioFormat(rate.toFloat(), 16, channels, true, false)
        var out: AudioOutput? = null
        val deadline = System.currentTimeMillis() + if (javaSound) 0L else 5000L
        while (out == null && gen == generation && System.currentTimeMillis() < deadline) {
            out = platformOutput(format)
            if (out == null) Thread.sleep(100)
        }
        if (gen != generation) {
            try { out?.close() } catch (_: Exception) {}
            return null
        }
        if (out == null) out = openOutput(format, rate * channels * 2 / 4)
        synchronized(this) {
            if (gen != generation) {
                try { out.close() } catch (_: Exception) {}
                return null
            }
            line = out
            if (state == State.PAUSED) out.stop() else out.start()
        }
        return out
    }

    private fun platformOutput(format: AudioFormat): AudioOutput? = try {
        me.sorihiko.dango.DangoMusic.instance.platform.openAudioOutput(format.sampleRate.toInt(), format.channels)
            ?.also { logOutput("game OpenAL") }
    } catch (e: Throwable) {
        DangoLogger.warn("Game audio output failed: {}", e.toString())
        null
    }

    private fun logOutput(name: String) {
        if (loggedOutput == name) return
        loggedOutput = name
        DangoLogger.info("Dango Music: playing through {}", name)
    }

    /**
     * 打开声卡输出。默认设备打不开时（被别的程序独占、格式不支持等），
     * 依次试系统里其它能输出这个格式的设备。
     */
    private fun openLine(format: AudioFormat, bufferBytes: Int): SourceDataLine {
        var last: Throwable? = null
        try {
            val l = AudioSystem.getSourceDataLine(format)
            try {
                l.open(format, bufferBytes)
            } catch (e: Exception) {
                l.open(format)
            }
            return l
        } catch (e: Throwable) {
            last = e
            DangoLogger.warn("Default audio line failed: {}", e.toString())
        }
        val info = DataLine.Info(SourceDataLine::class.java, format)
        for (mi in AudioSystem.getMixerInfo()) {
            try {
                val mixer = AudioSystem.getMixer(mi)
                if (!mixer.isLineSupported(info)) continue
                val l = mixer.getLine(info) as SourceDataLine
                l.open(format)
                DangoLogger.info("Using audio device: {}", mi.name)
                return l
            } catch (e: Throwable) {
                last = e
            }
        }
        throw last ?: IllegalStateException("没有可用的声音输出设备")
    }

    /** 音量均衡（设置里开关）：按音源给的响度把每首歌调到差不多响 */
    @Volatile var normalize = true
    /** 这首歌要乘的倍数（1 = 原样） */
    @Volatile private var trackGain = 1f

    private fun loudnessGain(url: NeteaseApi.SongUrl): Float {
        if (!normalize || url.gainDb == 0f) return 1f
        var gain = Math.pow(10.0, url.gainDb / 20.0).toFloat()
        // 有峰值就别把峰值推过 1（会破音）
        if (url.peak > 0f) gain = minOf(gain, 0.98f / url.peak)
        return gain.coerceIn(0.25f, 2f)
    }

    private fun startDecode(gen: Int, bytes: ByteArray, startMs: Long) {
        Thread({ decodeLoop(gen, bytes, startMs) }, "Dango-MusicDecode").apply {
            isDaemon = true
            start()
        }
    }

    private fun decodeLoop(gen: Int, bytes: ByteArray, startMs: Long) {
        var out: AudioOutput? = null
        var finished = false
        var source: AudioDecoder? = null
        try {
            progress(gen, "decode-open")
            DangoLogger.info("miusplayer decode start: {} bytes, startMs={}", bytes.size, startMs)
            val started = AudioDecoder.start(bytes, startMs) { gen == generation }
            DangoLogger.info("miusplayer decoder open: firstFrame={}", started.first?.let { "${it.rate}Hz/${it.channels}ch" } ?: "null")
            val decoder = started.decoder
            source = decoder
            val skipped = started.skippedMs
            val first = started.first
            if (gen != generation) return
            seekBaseMs = skipped.toLong()
            clearBeats()
            EnvironmentAudio.reset()
            var decodedMs = skipped
            // 变速变调：写进声卡的每一块都记一笔"声卡时间 ↔ 歌曲时间"，进度按它算
            val trackKey = current?.key
            var stretcher: SoundStretcher? = null
            var equalizer: Equalizer? = null
            var outUs = 0L
            var songOutMs = skipped.toDouble()
            clearAnchors()
            var lowPass = 0f
            var avgEnergy = 0f
            var lastBeatMs = -1000f

            var appliedVolume = -1f
            var pending = first
            while (gen == generation) {
                val frame = pending ?: decoder.read()
                pending = null
                if (frame == null) {
                    finished = true
                    break
                }
                if (out == null) {
                    val format = AudioFormat(frame.rate.toFloat(), 16, frame.channels, true, false)
                    val opened = openOutput(format, frame.rate * frame.channels * 2 / 4)   // 约 0.25 秒缓冲
                    out = opened
                    // openOutput can block; a track switch meanwhile must not
                    // let this stale decode steal `line`/state from the new
                    // track (its stopLine would then close the wrong output).
                    val stale = synchronized(this) {
                        if (gen != generation) true else {
                            line = opened
                            if (state == State.PAUSED) {
                                opened.stop()
                            } else {
                                opened.start()
                                state = State.PLAYING
                            }
                            false
                        }
                    }
                    if (stale) {
                        try { opened.close() } catch (_: Exception) {}
                        return
                    }
                    DangoLogger.info("miusplayer first frame written, state={}", state)
                }
                // 暂停：不再往声卡写数据，原地等待。
                // （Java Sound 在输出停止时被写数据会自动重新开始或直接返回，
                //   不这样等的话会一口气把整首歌"读完"，然后误以为放完了跳下一首）
                while (state == State.PAUSED && gen == generation) {
                    if (out.isRunning) out.stop()   // 写数据时可能被自动重新开始，确保停住
                    Thread.sleep(15)
                }
                if (gen != generation) break
                if (volume != appliedVolume) {
                    out.setVolume(volume)
                    appliedVolume = volume
                }
                val len = frame.length
                val pcm = frame.samples

                // 鼓点：低频（底鼓）能量比最近一秒的平均值突然高出很多
                val frameMs = frame.durationMs
                val ch = frame.channels.coerceAtLeast(1)
                var energy = 0f
                var k = 0
                while (k + ch - 1 < len) {
                    var mono = 0f
                    for (c in 0 until ch) mono += pcm[k + c].toFloat()
                    mono /= ch * 32768f
                    lowPass += (mono - lowPass) * 0.04f
                    energy += lowPass * lowPass
                    k += ch
                }
                energy /= (len / ch).coerceAtLeast(1)
                if (avgEnergy > 0f && energy > avgEnergy * 1.7f && energy > 2e-4f && decodedMs - lastBeatMs > 170f) {
                    val strength = ((energy / avgEnergy - 1.7f) / 2f + 0.45f).coerceIn(0f, 1f)
                    synchronized(beats) {
                        beats.addLast(Beat(decodedMs.toLong(), strength))
                        while (beats.size > 48) beats.removeFirst()
                    }
                    lastBeatMs = decodedMs
                }
                // 频谱（播放器界面的可视化）
                Spectrum.push(decodedMs.toLong(), pcm, len, ch, frame.rate)
                avgEnergy = if (avgEnergy == 0f) energy else avgEnergy + (energy - avgEnergy) * (frameMs / 1000f).coerceAtMost(1f)
                decodedMs += frameMs
                // 音量均衡、环境音效（水下变闷、洞穴回声……）在鼓点检测之后加，不影响节奏判断
                val gain = trackGain
                if (gain != 1f) for (idx in 0 until len) pcm[idx] = (pcm[idx] * gain).toInt().coerceIn(-32768, 32767).toShort()
                // 变速变调：都是 1 就不经过它（没有延迟）；从 1 调开时新建，调回 1 时扔掉，歌曲时间直接对回解码位置
                val tune = SoundTuning.effective(trackKey)
                var outPcm = pcm
                var outLen = len
                if (tune.bypass) {
                    if (stretcher != null) stretcher = null
                    songOutMs = (decodedMs - frameMs).toDouble()
                } else {
                    val st = stretcher ?: SoundStretcher(ch, frame.rate).also { stretcher = it }
                    st.speed = tune.speed
                    st.pitch = tune.pitch
                    outPcm = st.process(pcm, len)
                    outLen = st.lastLength
                }
                val outFrames = outLen / ch
                val outMs = outFrames * 1000f / frame.rate
                val chunkSongMs = songOutMs
                anchor(outUs, chunkSongMs, tune.speed)
                outUs += outFrames * 1_000_000L / frame.rate
                songOutMs += outMs * tune.speed
                if (outLen == 0) continue
                // 均衡器：关着就不经过（再开时滤波器从静止开始）
                val eqGains = tune.eq
                if (eqGains == null) equalizer = null
                else (equalizer ?: Equalizer(ch, frame.rate).also { equalizer = it }).process(outPcm, outLen, eqGains)
                EnvironmentAudio.process(outPcm, outLen, ch, frame.rate, outMs)
                val data = ByteArray(outLen * 2)
                for (k in 0 until outLen) {
                    val v = outPcm[k].toInt()
                    data[k * 2] = (v and 0xFF).toByte()
                    data[k * 2 + 1] = ((v shr 8) and 0xFF).toByte()
                }
                try {
                    out.write(data, 0, data.size)
                    progress(gen, "playing")
                } catch (e: Throwable) {
                    if (!out.lost || gen != generation) throw e
                    // 游戏重启了声音系统：换一个新的输出，从这一块接着放（缓冲里没放完的零点几秒丢掉）
                    val reopened = reopenOutput(gen, out, frame.rate, frame.channels) ?: throw e
                    out = reopened
                    seekBaseMs = (decodedMs - frameMs).toLong()
                    // 新的输出从 0 开始计时
                    clearAnchors()
                    anchor(0L, chunkSongMs, tune.speed)
                    outUs = outFrames * 1_000_000L / frame.rate
                    appliedVolume = -1f
                    if (reopened.lost) throw e
                    reopened.setVolume(volume)
                    appliedVolume = volume
                    reopened.write(data, 0, data.size)
                }
            }
            if (finished && out == null && gen == generation) {
                finished = false
                fail(gen, "No decodable audio was found.")
            }
            if (finished && gen == generation) {
                // 最后一点正在放的时候声音系统重启了：就当放完了
                try { out?.drain() } catch (e: Throwable) { if (out?.lost != true) throw e }
                synchronized(this) { if (gen == generation) failedTracks.clear() }
            }
        } catch (e: Throwable) {
            finished = false
            DangoLogger.warn("Music decode failed: {}", e.toString())
            DangoLogger.warn("miusplayer decode stacktrace", e)
            if (gen == generation) {
                fail(gen, "播放失败：" + describe(e))
            }
        } finally {
            try { source?.close() } catch (_: Exception) {}
            if (line === out) line = null
            try {
                out?.stop()
                out?.close()
            } catch (_: Exception) {
            }
        }
        if (finished && gen == generation) {
            if (followMode) {
                // 跟随房主时放完就停在结尾，等房主切下一首
                pausedAtMs = durationMs
                state = State.PAUSED
            } else if (repeatOne) {
                // 复用已下载的音频，从头解码，不重新请求播放地址或下载。
                seek(0L)
            } else if (!repeatAll && !shuffle && radio == null && queue.isNotEmpty() && index >= queue.lastIndex) {
                // 不循环、顺序播放到最后一首：停在这里并回到开头暂停，按播放键从头放这首
                // （手动按下一首仍会绕回第一首；随机和电台队列没有"最后一首"，照常一直放）
                pausedAtMs = 0L
                message = ""
                state = State.PAUSED
            } else {
                next()
            }
        }
    }

    private fun stopLine() {
        val l = line
        line = null
        if (l == null) return
        // Called from @Synchronized entry points, often on the render thread.
        // stop/flush are quick; close() on a wedged Java Sound line can block
        // for a long time (device gone), which froze the whole game while
        // holding the MusicPlayer lock. Close on a daemon thread instead.
        try { l.stop() } catch (_: Exception) {}
        try { l.flush() } catch (_: Exception) {}
        closer.execute { try { l.close() } catch (_: Exception) {} }
    }

    const val OUTPUT_AUTO = 0
    const val OUTPUT_JAVA_SOUND = 1
    const val OUTPUT_GAME = 2

}
