package dev.newpipemusic.player;

import com.sedmelluq.discord.lavaplayer.format.StandardAudioDataFormats;
import com.sedmelluq.discord.lavaplayer.player.AudioLoadResultHandler;
import com.sedmelluq.discord.lavaplayer.player.AudioPlayer;
import com.sedmelluq.discord.lavaplayer.player.DefaultAudioPlayerManager;
import com.sedmelluq.discord.lavaplayer.source.http.HttpAudioSourceManager;
import com.sedmelluq.discord.lavaplayer.tools.FriendlyException;
import com.sedmelluq.discord.lavaplayer.track.AudioPlaylist;
import com.sedmelluq.discord.lavaplayer.track.AudioReference;
import com.sedmelluq.discord.lavaplayer.track.AudioTrack;
import com.sedmelluq.discord.lavaplayer.track.playback.AudioFrame;
import dev.newpipemusic.NewPipeMusicMod;
import dev.newpipemusic.extractor.ExtractorService;

import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioSystem;
import javax.sound.sampled.DataLine;
import javax.sound.sampled.SourceDataLine;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Streaming playback: Lavaplayer demuxes/decodes the remote audio stream
 * (M4A/AAC or MP3, pure Java) into 48 kHz stereo PCM frames, which a small
 * daemon thread writes to a Java Sound {@link SourceDataLine}. Nothing is
 * downloaded to disk; Lavaplayer streams over HTTP with range requests.
 *
 * CPU cost is roughly one AAC/MP3 decode (~1-3% of a modern core) plus a
 * 20 ms frame copy loop - far lighter than running a browser or ffmpeg.
 */
public final class MusicPlayer {
    public enum State { IDLE, LOADING, PLAYING, PAUSED, ERROR }

    private static final MusicPlayer INSTANCE = new MusicPlayer();

    private final DefaultAudioPlayerManager manager;
    private final AudioPlayer player;
    private final AtomicReference<State> state = new AtomicReference<>(State.IDLE);
    private volatile String nowPlaying = "";
    private volatile String currentThumbnail = "";
    private volatile String currentSourceUrl = "";
    private final java.util.Map<String, String> coverOverrides =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile String pendingCover = "";
    private volatile ExtractorService.ResolvedTrack currentTrack;
    private volatile long pausedPositionMs = -1;
    private volatile String currentStreamUrl = "";
    private volatile String currentFormatInfo = "";
    private volatile String statusMessage = "";
    private volatile java.util.List<dev.newpipemusic.extractor.LyricsService.Line> lyrics = java.util.List.of();
    private volatile String lyricsState = "";
    private volatile long loadingSince; // "", "loading", "notfound"
    private volatile Thread outputThread;
    private volatile SourceDataLine line;
    /** Queue entry; restored entries resolve lazily when their turn comes. */
    private record Queued(String title, String sourceUrl,
                          ExtractorService.ResolvedTrack resolved) {}
    private final java.util.Deque<Queued> queue =
            new java.util.concurrent.ConcurrentLinkedDeque<>();
    private volatile boolean queueRestored;
    private final java.util.concurrent.atomic.AtomicBoolean importingPlaylist =
            new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.Set<String> reResolved =
            java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final java.util.concurrent.atomic.AtomicLong playGeneration =
            new java.util.concurrent.atomic.AtomicLong();

    private MusicPlayer() {
        NativeSetup.ensure();
        manager = new DefaultAudioPlayerManager();
        manager.getConfiguration().setOutputFormat(StandardAudioDataFormats.COMMON_PCM_S16_LE);
        // Small frame buffer so pause/volume react immediately (default is seconds).
        manager.setFrameBufferDuration(200);
        manager.setUseSeekGhosting(false);
        manager.registerSourceManager(new HttpAudioSourceManager());
        player = manager.createPlayer();
        player.setVolume(dev.newpipemusic.client.MusicConfig.volume());
        player.addListener(new com.sedmelluq.discord.lavaplayer.player.event.AudioEventAdapter() {
            @Override
            public void onTrackEnd(AudioPlayer p, AudioTrack track,
                    com.sedmelluq.discord.lavaplayer.track.AudioTrackEndReason reason) {
                if (reason.mayStartNext) playNext();
            }

            @Override
            public void onTrackException(AudioPlayer p, AudioTrack track,
                    com.sedmelluq.discord.lavaplayer.tools.FriendlyException exception) {
                statusMessage = "播放中斷（" + exception.getMessage() + "），跳下一首";
                playNext();
            }

            @Override
            public void onTrackStuck(AudioPlayer p, AudioTrack track, long thresholdMs) {
                statusMessage = "串流卡住，跳下一首";
                playNext();
            }
        });
    }

    public static MusicPlayer get() {
        return INSTANCE;
    }

    public State state() {
        if (state.get() == State.PLAYING && player.isPaused()) {
            return State.PAUSED;
        }
        return state.get();
    }

    public String nowPlaying() {
        return nowPlaying;
    }

    public void reportStatus(String message) { statusMessage = message; }

    public String statusMessage() {
        // Watchdog: loading stuck >15s -> skip to next.
        if (state.get() == State.LOADING && loadingSince > 0
                && System.currentTimeMillis() - loadingSince > 15_000
                && player.getPlayingTrack() == null) {
            loadingSince = 0;
            statusMessage = "載入逾時，跳下一首";
            playNext();
        }
        // Self-heal: if audio is actually playing, don't stay stuck on "loading".
        if (statusMessage.startsWith("載入串流") && player.getPlayingTrack() != null
                && !player.isPaused()) {
            statusMessage = "播放中";
            state.set(State.PLAYING);
        }
        return statusMessage;
    }

    public int volume() {
        return targetVolume >= 0 ? targetVolume : player.getVolume();
    }

    private volatile int targetVolume = -1;

    public void setVolume(int volume) {
        targetVolume = Math.max(0, Math.min(100, volume));
        // Ramp in the output loop to avoid clicks/distortion on instant jumps.
        dev.newpipemusic.client.MusicConfig.setVolume(player.getVolume());
    }

    /** Resolve (search or URL) then stream. Safe to call from the client thread. */
    public void play(String rawInput) {
        if (rawInput != null && rawInput.contains("open.spotify.com/playlist/")) {
            enqueueSpotifyPlaylist(rawInput.trim());
            return;
        }
        if (ExtractorService.looksLikePlaylist(rawInput)) {
            if (rawInput.contains("list=RD")) {
                statusMessage = "這是 YouTube Mix（RD 清單），無法匯入，改播單首";
                // fall through to single-track play below
            } else {
                enqueuePlaylist(rawInput);
                return;
            }
        }
        String input = dev.newpipemusic.extractor.ExtractorService.normalizeYouTubeUrl(rawInput);
        long generation = playGeneration.incrementAndGet();
        state.set(State.LOADING);
        loadingSince = System.currentTimeMillis();
        statusMessage = "解析中：" + input;
        ExtractorService.resolve(input).whenComplete((track, error) -> {
            if (generation != playGeneration.get()) return; // superseded by a newer play()
            if (error != null) {
                fail(rootMessage(error));
                return;
            }
            nowPlaying = track.title()
                    + (track.uploader() == null || track.uploader().isBlank()
                            ? "" : " - " + track.uploader());
            statusMessage = "載入串流（" + track.format()
                    + (track.bitrate() > 1000 ? " " + track.bitrate() / 1000 + " kbps" : "") + "）…";
            fetchLyrics(track);
            loadStream(track);
        });
    }

    private void fetchLyrics(ExtractorService.ResolvedTrack track) {
        currentTrack = track;
        currentSourceUrl = track.sourceUrl() == null ? "" : track.sourceUrl();
        String spotifyCover = !pendingCover.isBlank() ? pendingCover
                : coverOverrides.get(track.title() + " - " + track.uploader());
        currentThumbnail = spotifyCover != null && !spotifyCover.isBlank()
                ? spotifyCover
                : track.thumbnailUrl() == null ? "" : track.thumbnailUrl();
        currentStreamUrl = track.streamUrl() == null ? "" : track.streamUrl();
        currentFormatInfo = track.format()
                + (track.bitrate() > 1000 ? " " + track.bitrate() / 1000 + " kbps" : "");
        lyrics = java.util.List.of();
        lyricsState = "loading";
        dev.newpipemusic.extractor.LyricsService.fetch(track.title(), track.uploader(), track.durationSeconds())
                .thenAccept(lines -> {
                    lyrics = lines;
                    lyricsState = lines.isEmpty() ? "notfound" : "";
                })
                .exceptionally(e -> { lyricsState = "notfound"; return null; });
    }

    /** Current synced lyric line for the playback position, or empty. */
    public String currentLyric() {
        if (lyrics.isEmpty()) return "";
        long pos = positionMs();
        String current = "";
        for (var line : lyrics) {
            if (line.atMs() <= pos) current = line.text();
            else break;
        }
        return current;
    }

    public String currentThumbnailUrl() { return currentThumbnail; }

    public String currentSourceUrl() { return currentSourceUrl; }

    /**
     * Spotube-style alternative source: replace the current song's link
     * everywhere (queue + history) with the chosen sibling, then play it.
     */
    public void switchSource(String newUrl) {
        String oldUrl = currentSourceUrl;
        if (!oldUrl.isBlank() && !oldUrl.equals(newUrl)) {
            restoreQueueOnce();
            java.util.List<Queued> updated = new java.util.ArrayList<>();
            for (Queued q : queue) {
                updated.add(q.sourceUrl().equals(oldUrl)
                        ? new Queued(q.title(), newUrl, null) : q);
            }
            queue.clear();
            queue.addAll(updated);
            saveQueue();
            synchronized (this) {
                loadHistoryOnce();
                for (String[] h : history) {
                    if (h[2].equals(oldUrl)) h[2] = newUrl;
                }
                try {
                    java.nio.file.Files.write(historyFile(),
                            history.stream().map(h -> String.join("\t", h)).toList());
                } catch (java.io.IOException ignored) {}
            }
        }
        play(newUrl);
    }

    public String currentStreamUrl() { return currentStreamUrl; }

    public String currentFormatInfo() { return currentFormatInfo; }

    public void seekToFraction(double fraction) {
        var track = player.getPlayingTrack();
        if (track != null && track.isSeekable() && track.getDuration() > 0) {
            track.setPosition((long) (track.getDuration()
                    * Math.max(0, Math.min(1, fraction))));
        }
    }

    public boolean hasLyrics() { return !lyrics.isEmpty(); }

    /** "", "loading" or "notfound" — for UI feedback. */
    public String lyricsState() { return lyricsState; }

    /** Resolve and append to the playlist; starts playing if idle. */
    public void enqueue(String rawInput) {
        if (rawInput != null && rawInput.contains("open.spotify.com/playlist/")) {
            enqueueSpotifyPlaylist(rawInput.trim());
            return;
        }
        if (ExtractorService.looksLikePlaylist(rawInput)) { enqueuePlaylist(rawInput); return; }
        String input = ExtractorService.normalizeYouTubeUrl(rawInput);
        statusMessage = "加入清單解析中：" + input;
        ExtractorService.resolve(input).whenComplete((track, error) -> {
            if (error != null) { fail(rootMessage(error)); return; }
            restoreQueueOnce();
            queue.addLast(new Queued(track.title(), track.sourceUrl(), track));
            saveQueue();
            statusMessage = "已加入播放清單（共 " + queue.size() + " 首）：" + track.title();
            if (player.getPlayingTrack() == null) playNext();
        });
    }

    /** Import a whole YouTube playlist into the queue (lazy resolve per song). */
    public void enqueuePlaylist(String url) {
        if (!importingPlaylist.compareAndSet(false, true)) {
            statusMessage = "播放清單匯入中，請稍候…（不要重複按）";
            return;
        }
        statusMessage = "讀取 YouTube 播放清單中…";
        ExtractorService.playlist(url).whenComplete((hits, error) -> {
            importingPlaylist.set(false);
            if (error != null) { fail(rootMessage(error)); return; }
            restoreQueueOnce();
            java.util.Set<String> existing = new java.util.HashSet<>();
            for (Queued q : queue) existing.add(q.sourceUrl());
            int added = 0;
            for (var hit : hits) {
                if (existing.add(hit.url())) {
                    queue.addLast(new Queued(hit.title(), hit.url(), null));
                    added++;
                }
            }
            saveQueue();
            statusMessage = "已匯入播放清單 " + added + " 首"
                    + (added < hits.size() ? "（跳過重複 " + (hits.size() - added) + " 首）" : "")
                    + "，清單共 " + queue.size() + " 首";
            if (player.getPlayingTrack() == null) playNext();
        });
    }

    public void playNext() {
        restoreQueueOnce();
        Queued next = queue.pollFirst();
        saveQueue();
        if (next == null) {
            state.set(State.IDLE);
            nowPlaying = "";
            statusMessage = "播放清單播完了";
            return;
        }
        pendingCover = coverOverrides.getOrDefault(next.title(), "");
        if (next.resolved() != null) {
            startResolved(next.resolved());
        } else {
            state.set(State.LOADING);
        loadingSince = System.currentTimeMillis();
            statusMessage = "解析清單歌曲：" + next.title();
            ExtractorService.resolve(next.sourceUrl()).whenComplete((track, error) -> {
                if (error != null) { fail(rootMessage(error)); playNext(); }
                else startResolved(track);
            });
        }
    }

    /** Warm the resolve cache for the next queued song so transitions are gapless. */
    private void prefetchNext() {
        Queued n = queue.peekFirst();
        if (n != null && n.resolved() == null) {
            ExtractorService.resolve(n.sourceUrl()).thenAccept(track -> {
                // Swap in the resolved entry if it is still at the head.
                Queued head = queue.peekFirst();
                if (head == n) {
                    queue.pollFirst();
                    queue.addFirst(new Queued(track.title(), track.sourceUrl(), track));
                }
            }).exceptionally(e -> null);
        }
    }

    private void startResolved(ExtractorService.ResolvedTrack next) {
        prefetchNext();
        nowPlaying = next.title()
                + (next.uploader() == null || next.uploader().isBlank() ? "" : " - " + next.uploader());
        state.set(State.LOADING);
        loadingSince = System.currentTimeMillis();
        fetchLyrics(next);
        loadStream(next);
    }

    private java.nio.file.Path playlistFile() {
        return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                .resolve("newpipemusic-playlist.txt");
    }

    private synchronized void restoreQueueOnce() {
        if (queueRestored) return;
        queueRestored = true;
        try {
            for (String line : java.nio.file.Files.readAllLines(playlistFile())) {
                int tab = line.indexOf('\t');
                if (tab > 0) queue.addLast(new Queued(line.substring(0, tab),
                        ExtractorService.normalizeYouTubeUrl(line.substring(tab + 1)), null));
            }
            if (!queue.isEmpty()) statusMessage = "已還原播放清單（" + queue.size() + " 首），/music next 開始";
        } catch (java.io.IOException ignored) {}
    }

    private void saveQueue() {
        try {
            java.util.List<String> lines = queue.stream()
                    .map(q -> q.title().replace('\t', ' ') + "\t" + q.sourceUrl()).toList();
            java.nio.file.Files.write(playlistFile(), lines);
        } catch (java.io.IOException ignored) {}
    }

    // ---- Play history (local, newest first, capped) ----
    private static final int HISTORY_CAP = 200;
    private final java.util.List<String[]> history = new java.util.ArrayList<>();
    private boolean historyLoaded;

    private java.nio.file.Path historyFile() {
        return net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
                .resolve("newpipemusic-history.txt");
    }

    private synchronized void loadHistoryOnce() {
        if (historyLoaded) return;
        historyLoaded = true;
        try {
            for (String line : java.nio.file.Files.readAllLines(historyFile())) {
                String[] parts = line.split("\t", 3);
                if (parts.length == 3) history.add(parts);
            }
        } catch (java.io.IOException ignored) {}
    }

    private synchronized void recordHistory(ExtractorService.ResolvedTrack track) {
        loadHistoryOnce();
        String title = track.title() == null ? "" : track.title().replace('\t', ' ');
        history.removeIf(h -> h[2].equals(track.sourceUrl()));
        history.add(0, new String[]{String.valueOf(System.currentTimeMillis() / 1000),
                title, track.sourceUrl()});
        while (history.size() > HISTORY_CAP) history.remove(history.size() - 1);
        try {
            java.nio.file.Files.write(historyFile(),
                    history.stream().map(h -> String.join("\t", h)).toList());
        } catch (java.io.IOException ignored) {}
    }

    /** History entries as [epochSeconds, title, sourceUrl], newest first. */
    public synchronized java.util.List<String[]> playHistory() {
        loadHistoryOnce();
        return new java.util.ArrayList<>(history);
    }

    public synchronized void clearHistory() {
        loadHistoryOnce();
        history.clear();
        try { java.nio.file.Files.deleteIfExists(historyFile()); }
        catch (java.io.IOException ignored) {}
        statusMessage = "播放歷史已清空";
    }

    public java.util.List<String> queueTitles() {
        restoreQueueOnce(); return queue.stream().map(Queued::title).toList();
    }

    public String nextTitle() {
        var n = queue.peekFirst();
        return n == null ? "" : n.title();
    }

    public int queueSize() { return queue.size(); }

    public void removeFromQueue(int index) {
        restoreQueueOnce();
        int i = 0;
        for (var it = queue.iterator(); it.hasNext(); i++) {
            it.next();
            if (i == index) { it.remove(); break; }
        }
        saveQueue();
    }

    public void clearQueue() { restoreQueueOnce(); queue.clear(); saveQueue(); statusMessage = "播放清單已清空"; }

    private void loadStream(ExtractorService.ResolvedTrack track) {
        loadStream(track, 0);
    }

    private void loadStream(ExtractorService.ResolvedTrack track, int attempt) {
        loadStream(track, attempt, -1);
    }

    private void loadStream(ExtractorService.ResolvedTrack track, int attempt, long seekMs) {
        String url = attempt == 0 ? track.streamUrl()
                : track.fallbackUrls().get(attempt - 1);
        currentStreamUrl = url;
        manager.loadItem(new AudioReference(url, null), new AudioLoadResultHandler() {
            @Override
            public void trackLoaded(AudioTrack audioTrack) {
                reResolved.remove(track.sourceUrl());
                recordHistory(track);
                if (seekMs > 0 && audioTrack.isSeekable()) audioTrack.setPosition(seekMs);
                player.playTrack(audioTrack);
                player.setPaused(false);
                prefetchNext();
                state.set(State.PLAYING);
                statusMessage = "播放中";
                ensureOutputThread();
            }

            @Override
            public void playlistLoaded(AudioPlaylist playlist) {
                if (playlist.getTracks().isEmpty()) {
                    fail("串流清單是空的");
                } else {
                    trackLoaded(playlist.getTracks().get(0));
                }
            }

            @Override
            public void noMatches() {
                if (!retryFallback(track, attempt)) {
                    fail("所有串流格式都無法播放（" + track.format() + " 等 "
                            + (track.fallbackUrls().size() + 1) + " 種都試過了）");
                }
            }

            @Override
            public void loadFailed(FriendlyException exception) {
                if (!retryFallback(track, attempt)) {
                    fail("串流載入失敗（已試 " + (attempt + 1) + " 種格式）："
                            + exception.getMessage());
                }
            }
        });
    }

    private boolean retryFallback(ExtractorService.ResolvedTrack track, int attempt) {
        if (attempt >= track.fallbackUrls().size() && attempt >= 0
                && !track.sourceUrl().isBlank()
                && reResolved.add(track.sourceUrl())) {
            // All cached stream URLs failed: they may have expired. Re-resolve fresh.
            ExtractorService.invalidate(track.sourceUrl());
            statusMessage = "串流可能已過期，重新解析中…";
            ExtractorService.resolve(track.sourceUrl()).whenComplete((fresh, error) -> {
                if (error != null) { fail(rootMessage(error)); return; }
                fetchLyrics(fresh);
                loadStream(fresh, 0);
            });
            return true;
        }
        if (attempt < track.fallbackUrls().size()) {
            statusMessage = "串流失敗，換備援格式重試（" + (attempt + 2) + "/"
                    + (track.fallbackUrls().size() + 1) + "）…";
            loadStream(track, attempt + 1);
            return true;
        }
        return false;
    }

    public long positionMs() {
        if (pausedPositionMs >= 0) return pausedPositionMs;
        var track = player.getPlayingTrack();
        return track == null ? 0 : track.getPosition();
    }

    public long durationMs() {
        var track = player.getPlayingTrack();
        if (track != null) return track.getDuration();
        return currentTrack == null ? 0 : currentTrack.durationSeconds() * 1000;
    }

    public void seekBy(long deltaMs) {
        var track = player.getPlayingTrack();
        if (track != null && track.isSeekable()) {
            track.setPosition(Math.max(0, track.getPosition() + deltaMs));
        }
    }

    /**
     * Pause by stopping the sound line only (reference principle):
     * decoder/output naturally blocks, resume is instant, no reload/seek,
     * no buffered-audio distortion.
     */
    public void togglePause() {
        var track = player.getPlayingTrack();
        if (track == null) return;
        boolean pause = !player.isPaused();
        player.setPaused(pause);
        SourceDataLine current = line;
        if (current != null) {
            if (pause) current.stop();
            else current.start();
        }
        pausedPositionMs = pause ? track.getPosition() : -1;
        state.set(pause ? State.PAUSED : State.PLAYING);
        statusMessage = pause ? "已暫停" : "播放中";
    }

    public boolean isHardPaused() { return player.isPaused(); }

    /** Drop already-buffered audio so pause/volume/stop feel instant. */
    private void flushLine() {
        SourceDataLine current = line;
        if (current != null) {
            try { current.flush(); } catch (Exception ignored) {}
        }
    }

    /** BETA: import a Spotify playlist as YouTube searches. */
    public void enqueueSpotifyPlaylist(String url) {
        statusMessage = "讀取 Spotify 播放清單中…";
        ExtractorService.spotifyPlaylist(url).whenComplete((hits, error) -> {
            if (error != null) { fail(rootMessage(error)); return; }
            restoreQueueOnce();
            for (var hit : hits) {
                queue.addLast(new Queued(hit.title() + " - " + hit.uploader(), hit.url(), null));
            }
            saveQueue();
            statusMessage = "已匯入 Spotify 清單 " + hits.size() + " 首，清單共 " + queue.size() + " 首";
            if (player.getPlayingTrack() == null) playNext();
        });
    }

    /** BETA: sync all Spotify account playlists into the queue (YouTube playback). */
    public void syncSpotifyPlaylists() {
        statusMessage = "同步 Spotify 播放清單中…";
        dev.newpipemusic.extractor.SpotifyAccount.myPlaylists().whenComplete((playlists, error) -> {
            if (error != null) { fail(rootMessage(error)); return; }
            statusMessage = "找到 " + playlists.size() + " 個 Spotify 清單，匯入曲目中…";
            for (var playlist : playlists) {
                dev.newpipemusic.extractor.SpotifyAccount.playlistTracks(playlist.url())
                        .whenComplete((tracks, err) -> {
                            if (err != null) { fail(rootMessage(err)); return; }
                            restoreQueueOnce();
                            java.util.Set<String> existing = new java.util.HashSet<>();
                            for (Queued q : queue) existing.add(q.sourceUrl());
                            int added = 0;
                            for (var track : tracks) {
                                if (existing.add(track.url())) {
                                    queue.addLast(new Queued(
                                            track.title() + " - " + track.uploader(), track.url(), null));
                                    added++;
                                }
                                if (track.coverUrl() != null && !track.coverUrl().isBlank()) {
                                    coverOverrides.put(track.title() + " - " + track.uploader(),
                                            track.coverUrl());
                                }
                            }
                            saveQueue();
                            statusMessage = "已同步 Spotify 清單「" + playlist.title()
                                    + "」新增 " + added + " 首，清單共 " + queue.size() + " 首";
                            if (player.getPlayingTrack() == null) playNext();
                        });
            }
        });
    }

    public void skip() { playNext(); }

    public void stop() {
        player.stopTrack();
        flushLine();
        state.set(State.IDLE);
        nowPlaying = "";
        statusMessage = "已停止";
    }

    private void fail(String message) {
        state.set(State.ERROR);
        statusMessage = message;
        // Log ASCII-only: some launchers mangle UTF-8 Chinese in log views.
        NewPipeMusicMod.LOGGER.warn("Music player error: {}",
                message.replaceAll("[^\\x20-\\x7E]", "?"));
    }

    private static String rootMessage(Throwable t) {
        Throwable cause = t;
        while (cause.getCause() != null && cause.getCause() != cause) {
            cause = cause.getCause();
        }
        return cause.getMessage() == null ? cause.toString() : cause.getMessage();
    }

    private synchronized void ensureOutputThread() {
        if (outputThread != null && outputThread.isAlive()) {
            return;
        }
        outputThread = new Thread(this::outputLoop, "newpipemusic-output");
        outputThread.setDaemon(true);
        outputThread.start();
    }

    private void outputLoop() {
        // COMMON_PCM_S16_LE = 44.1 kHz, stereo, signed 16-bit little-endian.
        AudioFormat format = new AudioFormat(44100f, 16, 2, true, false);
        try {
            DataLine.Info info = new DataLine.Info(SourceDataLine.class, format);
            line = (SourceDataLine) AudioSystem.getLine(info);
            line.open(format, 11025); // ~62ms buffer: snappy pause/volume, no flush distortion
            line.start();
            while (!Thread.currentThread().isInterrupted()) {
                if (targetVolume >= 0 && player.getVolume() != targetVolume) {
                    int current = player.getVolume();
                    int step = Math.max(1, Math.abs(targetVolume - current) / 4);
                    player.setVolume(current + (targetVolume > current ? step : -step));
                }
                if (player.isPaused()) {
                    Thread.sleep(30);
                    continue;
                }
                AudioFrame frame = player.provide(20, java.util.concurrent.TimeUnit.MILLISECONDS);
                if (frame == null) {
                    if (state.get() == State.PLAYING && player.getPlayingTrack() == null) {
                        state.set(State.IDLE);
                        statusMessage = "播放完畢";
                        nowPlaying = "";
                    }
                    continue;
                }
                if (frame.isTerminator()) {
                    state.set(State.IDLE);
                    statusMessage = "播放完畢";
                    nowPlaying = "";
                    continue;
                }
                byte[] data = frame.getData();
                line.write(data, 0, Math.min(data.length, frame.getDataLength()));
            }
        } catch (Exception e) {
            NewPipeMusicMod.LOGGER.error("Audio output thread failed, restarting", e);
            // Self-heal: restart the output thread once after a short pause.
            try { Thread.sleep(500); } catch (InterruptedException ignored) {}
            outputThread = null;
            if (player.getPlayingTrack() != null) ensureOutputThread();
        } finally {
            if (line != null) {
                line.drain();
                line.close();
                line = null;
            }
        }
    }
}
