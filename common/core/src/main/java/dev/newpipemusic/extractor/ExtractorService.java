package dev.newpipemusic.extractor;

import org.schabi.newpipe.extractor.InfoItem;
import org.schabi.newpipe.extractor.MediaFormat;
import org.schabi.newpipe.extractor.NewPipe;
import org.schabi.newpipe.extractor.ServiceList;
import org.schabi.newpipe.extractor.localization.ContentCountry;
import org.schabi.newpipe.extractor.localization.Localization;
import org.schabi.newpipe.extractor.search.SearchInfo;
import org.schabi.newpipe.extractor.stream.AudioStream;
import org.schabi.newpipe.extractor.stream.DeliveryMethod;
import org.schabi.newpipe.extractor.stream.StreamInfo;
import org.schabi.newpipe.extractor.playlist.PlaylistInfo;
import org.schabi.newpipe.extractor.stream.StreamInfoItem;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Wraps NewPipe Extractor: resolves a URL or a search query into a direct
 * audio stream URL that the player can stream.
 *
 * Stream choice: we deliberately prefer M4A (AAC) and MP3 because Lavaplayer
 * decodes those in pure Java. WebM/Opus would need Lavaplayer's 27 MB native
 * library, which we do not bundle (see README).
 */
public final class ExtractorService {
    public record ResolvedTrack(String title, String uploader, long durationSeconds,
                                String streamUrl, String format, int bitrate, String sourceUrl, String thumbnailUrl,
                                java.util.List<String> fallbackUrls) {
    }

    private static final ExecutorService EXECUTOR = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "newpipemusic-extractor");
        t.setDaemon(true);
        return t;
    });

    private static volatile boolean initialized;
    private static final java.net.http.HttpClient HTTP = java.net.http.HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(java.net.http.HttpClient.Redirect.NORMAL).build();

    private static final java.util.regex.Pattern YOUTUBE_ID = java.util.regex.Pattern.compile(
            "(?:youtube\\.com/(?:watch\\?[^\\s]*v=|shorts/|live/|embed/|v/)|youtu\\.be/|music\\.youtube\\.com/watch\\?[^\\s]*v=)([A-Za-z0-9_-]{11})");

    // Stream URLs expire after a few hours; cache briefly for replay/pause-resume.
    private record Cached(ResolvedTrack track, long at) {}
    private static final java.util.Map<String, Cached> CACHE = new java.util.concurrent.ConcurrentHashMap<>();
    private static final long CACHE_MS = 10 * 60 * 1000L;

    private ExtractorService() {
    }

    private static synchronized void ensureInit() {
        if (!initialized) {
            NewPipe.init(new HttpDownloader(),
                    Localization.fromLocale(Locale.TRADITIONAL_CHINESE),
                    new ContentCountry("TW"));
            initialized = true;
        }
    }

    public static boolean looksLikeUrl(String input) {
        if (input == null) return false;
        String s = input.trim().toLowerCase(Locale.ROOT);
        return s.startsWith("http://") || s.startsWith("https://")
                || s.contains("youtube.com/") || s.contains("youtu.be/")
                || s.contains("soundcloud.com/") || s.contains("on.soundcloud.com/")
                || s.contains("bandcamp.com/");
    }

    /** Resolve a page URL (YouTube/SoundCloud/Bandcamp/PeerTube/MediaCCC) to an audio stream. */
    public static CompletableFuture<ResolvedTrack> resolveUrl(String url) {
        return CompletableFuture.supplyAsync(() -> {
            ensureInit();
            try {
                String normalized = url.trim();
                if (!normalized.startsWith("http")) {
                    normalized = "https://" + normalized;
                }
                StreamInfo info = StreamInfo.getInfo(normalized);
                return pickAudio(info);
            } catch (Exception e) {
                throw new RuntimeException(friendly(e), e);
            }
        }, EXECUTOR);
    }

    /** Search YouTube and resolve the first playable video result. */
    public static CompletableFuture<ResolvedTrack> searchAndResolve(String query) {
        return CompletableFuture.supplyAsync(() -> searchAndResolveSync(query), EXECUTOR);
    }

    // Synchronous core so callers already on EXECUTOR (spotifyTrack) do not
    // join() a task queued on the same fixed pool: with all 4 threads waiting
    // that deadlocks forever. Also tries several results: the first hit is
    // often a live stream / premiere / region-locked video with no audio.
    private static ResolvedTrack searchAndResolveSync(String query) {
        ensureInit();
        try {
            SearchInfo search = SearchInfo.getInfo(ServiceList.YouTube,
                    ServiceList.YouTube.getSearchQHFactory().fromQuery(query));
            RuntimeException last = null;
            int tried = 0;
            for (InfoItem item : search.getRelatedItems()) {
                if (item instanceof StreamInfoItem stream && tried < 5) {
                    tried++;
                    try {
                        return pickAudio(StreamInfo.getInfo(stream.getUrl()));
                    } catch (Exception e) {
                        last = new RuntimeException(friendly(e), e);
                    }
                }
            }
            if (last != null) throw last;
            throw new RuntimeException("找不到搜尋結果：" + query);
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new RuntimeException(friendly(e), e);
        }
    }

    public record SearchHit(String title, String uploader, String url, String coverUrl, long durationSeconds) {
        // NewPipe/Spotify fields are nullable; Kotlin consumers treat these
        // as non-null, so normalize once here instead of NPE-ing in the UI.
        public SearchHit {
            title = title == null ? "" : title;
            uploader = uploader == null ? "" : uploader;
            url = url == null ? "" : url;
            coverUrl = coverUrl == null ? "" : coverUrl;
            durationSeconds = Math.max(0, durationSeconds);
        }
        public SearchHit(String title, String uploader, String url, String coverUrl) {
            this(title, uploader, url, coverUrl, 0);
        }
        public SearchHit(String title, String uploader, String url) {
            this(title, uploader, url, "", 0);
        }
    }

    private static String thumbOf(StreamInfoItem s) {
        try {
            var thumbs = s.getThumbnails();
            if (thumbs == null || thumbs.isEmpty()) return "";
            return thumbs.stream()
                    .filter(i -> i.getUrl() != null && !i.getUrl().isBlank())
                    .min(java.util.Comparator.comparingInt(i -> {
                        int w = i.getWidth();
                        return w <= 0 ? 9999 : Math.abs(w - 320);
                    }))
                    .map(org.schabi.newpipe.extractor.Image::getUrl).orElse("");
        } catch (Exception e) {
            return "";
        }
    }

    private static final java.util.Map<String, java.util.List<SearchHit>> SEARCH_CACHE =
            new java.util.concurrent.ConcurrentHashMap<>();

    public static CompletableFuture<java.util.List<SearchHit>> search(String query) {
        if (query == null || query.isBlank()) {
            return CompletableFuture.completedFuture(java.util.List.of());
        }
        final String q = query.trim();
        var cached = SEARCH_CACHE.get(q);
        if (cached != null) return CompletableFuture.completedFuture(cached);
        return CompletableFuture.supplyAsync(() -> {
            ensureInit();
            try {
                SearchInfo search = SearchInfo.getInfo(ServiceList.YouTube,
                        ServiceList.YouTube.getSearchQHFactory().fromQuery(q));
                java.util.List<SearchHit> hits = new java.util.ArrayList<>();
                for (InfoItem item : search.getRelatedItems()) {
                    if (item instanceof StreamInfoItem s && hits.size() < 20) {
                        hits.add(new SearchHit(s.getName(), s.getUploaderName(),
                                normalizeYouTubeUrl(s.getUrl()), thumbOf(s), Math.max(0, s.getDuration())));
                    }
                }
                java.util.List<SearchHit> result = java.util.List.copyOf(hits);
                if (SEARCH_CACHE.size() > 32) SEARCH_CACHE.clear();
                SEARCH_CACHE.put(q, result);
                return result;
            } catch (Exception e) {
                throw new RuntimeException(friendly(e), e);
            }
        }, EXECUTOR);
    }

    public static boolean looksLikePlaylist(String input) {
        return input != null && (input.contains("list=") || input.contains("/playlist"));
    }

    /** Canonical playlist URL from any shape carrying list=...; empty if none. */
    static String normalizePlaylistUrl(String input) {
        if (input == null) return "";
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("[?&]list=([A-Za-z0-9_-]+)").matcher(input.trim());
        if (m.find()) return "https://www.youtube.com/playlist?list=" + m.group(1);
        return input.trim();
    }

    /** A YouTube playlist's display info plus its items (paginated, cap 100). */
    public record PlaylistResult(String name, String coverUrl,
                                 java.util.List<SearchHit> tracks, long streamCount) {
        public PlaylistResult {
            name = name == null ? "" : name;
            coverUrl = coverUrl == null ? "" : coverUrl;
            tracks = tracks == null ? java.util.List.of() : tracks;
        }
    }

    /** Fetch a YouTube playlist's items (paginated, cap 100) as title+url hits. */
    public static CompletableFuture<java.util.List<SearchHit>> playlist(String url) {
        return playlistInfo(url).thenApply(PlaylistResult::tracks);
    }

    /** Fetch a YouTube playlist with its name/cover (for saved-playlist cards). */
    public static CompletableFuture<PlaylistResult> playlistInfo(String url) {
        return CompletableFuture.supplyAsync(() -> {
            ensureInit();
            try {
                String normalized = normalizePlaylistUrl(url);
                PlaylistInfo info = PlaylistInfo.getInfo(normalized);
                java.util.List<SearchHit> hits = new java.util.ArrayList<>();
                java.util.Set<String> seen = new java.util.HashSet<>();
                collectPlaylistItems(info.getRelatedItems(), hits, seen);
                org.schabi.newpipe.extractor.Page page = info.getNextPage();
                int pages = 0;
                // Cap pages too: a playlist of only private/deleted/duplicate
                // items never reaches 100 hits and would page forever,
                // pinning an extractor thread.
                while (hits.size() < 100 && page != null && pages++ < 10) {
                    var more = PlaylistInfo.getMoreItems(
                            org.schabi.newpipe.extractor.NewPipe.getServiceByUrl(normalized),
                            normalized, page);
                    collectPlaylistItems(more.getItems(), hits, seen);
                    page = more.getNextPage();
                }
                if (hits.isEmpty()) throw new RuntimeException("播放清單是空的或無法讀取（私人清單讀不到）");
                String cover = "";
                try {
                    var thumbs = info.getThumbnails();
                    if (thumbs != null) {
                        cover = thumbs.stream()
                                .filter(i -> i.getUrl() != null && !i.getUrl().isBlank())
                                .min(java.util.Comparator.comparingInt(i -> {
                                    int w = i.getWidth();
                                    return w <= 0 ? 9999 : Math.abs(w - 320);
                                }))
                                .map(org.schabi.newpipe.extractor.Image::getUrl).orElse("");
                    }
                } catch (Exception ignored) { }
                if (cover.isEmpty() && !hits.isEmpty()) cover = hits.get(0).coverUrl();
                long count = info.getStreamCount() > 0 ? info.getStreamCount() : hits.size();
                return new PlaylistResult(info.getName(), cover, hits, count);
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException(friendly(e), e); }
        }, EXECUTOR);
    }

    private static void collectPlaylistItems(java.util.List<StreamInfoItem> items,
            java.util.List<SearchHit> hits, java.util.Set<String> seen) {
        if (items == null) return;
        for (StreamInfoItem item : items) {
            if (hits.size() >= 100) break;
            String name = item.getName();
            if (name == null || name.isBlank()
                    || name.startsWith("[Private") || name.startsWith("[Deleted")) continue;
            String songUrl = normalizeYouTubeUrl(item.getUrl() == null ? "" : item.getUrl());
            if (!songUrl.contains("watch?v=") || !seen.add(songUrl)) continue;
            hits.add(new SearchHit(name, item.getUploaderName(), songUrl,
                    thumbOf(item), Math.max(0, item.getDuration())));
        }
    }

    /** Drop a cached resolve (e.g. its stream URLs expired / failed). */
    public static void invalidate(String input) {
        CACHE.remove(normalizeYouTubeUrl(input));
    }

    public static CompletableFuture<ResolvedTrack> resolve(String input) {
        if (input == null || input.isBlank()) {
            return CompletableFuture.failedFuture(
                    new RuntimeException("沒有可播放的曲目連結或搜尋字串"));
        }
        if (input.contains("open.spotify.com/track/")) {
            return spotifyTrack(input.trim());
        }
        if (input.trim().toLowerCase(Locale.ROOT).startsWith("sc:")) {
            return soundCloudSearch(input.trim().substring(3).trim());
        }
        String normalized = normalizeYouTubeUrl(input);
        Cached hit = CACHE.get(normalized);
        if (hit != null && System.currentTimeMillis() - hit.at() < CACHE_MS) {
            return CompletableFuture.completedFuture(hit.track());
        }
        CompletableFuture<ResolvedTrack> future = looksLikeUrl(normalized)
                ? resolveUrl(normalized) : searchAndResolve(normalized);
        return future.thenApply(track -> {
            if (CACHE.size() > 64) CACHE.clear();
            CACHE.put(normalized, new Cached(track, System.currentTimeMillis()));
            return track;
        });
    }

    /** Extract a canonical https://youtube.com/watch?v=XXXXX from any YouTube link shape. */
    public static String normalizeYouTubeUrl(String input) {
        if (input == null) {
            return "";
        }
        java.util.regex.Matcher m = YOUTUBE_ID.matcher(input.trim());
        if (m.find()) {
            return "https://youtube.com/watch?v=" + m.group(1);
        }
        return input.trim();
    }

    /** BETA: Spotify track -> oEmbed title -> YouTube search resolve. */
    public static CompletableFuture<ResolvedTrack> spotifyTrack(String url) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String title = spotifyTitle(url);
                return searchAndResolveSync(title);
            } catch (Exception e) {
                throw new RuntimeException("Spotify 曲目解析失敗：" + friendly(e), e);
            }
        }, EXECUTOR);
    }

    /** BETA: Spotify playlist -> track titles via embed page -> search hits. */
    public static CompletableFuture<java.util.List<SearchHit>> spotifyPlaylist(String url) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                java.util.regex.Matcher idm = java.util.regex.Pattern
                        .compile("/playlist/([A-Za-z0-9]+)").matcher(url == null ? "" : url);
                if (!idm.find()) throw new RuntimeException("Spotify 播放清單連結不正確");
                String id = idm.group(1);
                String html = httpGet("https://open.spotify.com/embed/playlist/" + id);
                java.util.List<SearchHit> hits = new java.util.ArrayList<>();
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("\"name\":\"([^\"]+)\",\"artists\":\\[\\{\"name\":\"([^\"]+)\"")
                        .matcher(html);
                java.util.Set<String> seen = new java.util.HashSet<>();
                while (m.find() && hits.size() < 50) {
                    String query = m.group(1) + " " + m.group(2);
                    if (seen.add(query)) hits.add(new SearchHit(m.group(1), m.group(2), query));
                }
                if (hits.isEmpty()) throw new RuntimeException("Spotify 播放清單讀取不到曲目");
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException(friendly(e), e); }
        }, EXECUTOR);
    }

    private static String spotifyTitle(String url) throws Exception {
        String json = httpGet("https://open.spotify.com/oembed?url="
                + java.net.URLEncoder.encode(url, java.nio.charset.StandardCharsets.UTF_8));
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"title\":\"([^\"]+)\"").matcher(json);
        if (!m.find()) throw new RuntimeException("Spotify oEmbed 無標題");
        return m.group(1);
    }

    private static String httpGet(String url) throws Exception {
        var request = java.net.http.HttpRequest.newBuilder(java.net.URI.create(url))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("User-Agent", "Mozilla/5.0").GET().build();
        var response = HTTP.send(request,
                java.net.http.HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            throw new RuntimeException("HTTP " + response.statusCode());
        }
        return response.body() == null ? "" : response.body();
    }

    /** BETA: SoundCloud search (prefix input with sc:). */
    public static CompletableFuture<ResolvedTrack> soundCloudSearch(String query) {
        return CompletableFuture.supplyAsync(() -> {
            ensureInit();
            try {
                SearchInfo search = SearchInfo.getInfo(ServiceList.SoundCloud,
                        ServiceList.SoundCloud.getSearchQHFactory().fromQuery(query));
                RuntimeException last = null;
                int tried = 0;
                for (InfoItem item : search.getRelatedItems()) {
                    if (item instanceof StreamInfoItem stream && tried < 5) {
                        tried++;
                        try {
                            return pickAudio(StreamInfo.getInfo(stream.getUrl()));
                        } catch (Exception e) {
                            last = new RuntimeException(friendly(e), e);
                        }
                    }
                }
                if (last != null) throw last;
                throw new RuntimeException("SoundCloud 找不到：" + query);
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException(friendly(e), e); }
        }, EXECUTOR);
    }

    /** SoundCloud search results as hits (not just the first resolved track). */
    public static CompletableFuture<java.util.List<SearchHit>> soundCloudSearchHits(String query) {
        if (query == null || query.isBlank()) {
            return CompletableFuture.completedFuture(java.util.List.of());
        }
        return CompletableFuture.supplyAsync(() -> {
            ensureInit();
            try {
                SearchInfo search = SearchInfo.getInfo(ServiceList.SoundCloud,
                        ServiceList.SoundCloud.getSearchQHFactory().fromQuery(query));
                java.util.List<SearchHit> hits = new java.util.ArrayList<>();
                for (InfoItem item : search.getRelatedItems()) {
                    if (item instanceof StreamInfoItem s && hits.size() < 20) {
                        hits.add(new SearchHit(s.getName(), s.getUploaderName(), s.getUrl(),
                                thumbOf(s), Math.max(0, s.getDuration())));
                    }
                }
                return hits;
            } catch (Exception e) {
                throw new RuntimeException(friendly(e), e);
            }
        }, EXECUTOR);
    }

    private static ResolvedTrack pickAudio(StreamInfo info) {
        if (info == null) throw new RuntimeException("解析不到曲目資訊");
        List<AudioStream> streams = info.getAudioStreams();
        if (streams == null || streams.isEmpty()) {
            throw new RuntimeException("這個連結沒有可播放的音訊串流（可能是直播或受限制內容）");
        }
        java.util.List<AudioStream> ranked = streams.stream()
                .filter(s -> s.getUrl() != null && !s.getUrl().isBlank() && s.isUrl())
                .filter(s -> s.getDeliveryMethod() == DeliveryMethod.PROGRESSIVE_HTTP
                        || s.getDeliveryMethod() == null)
                .sorted(Comparator.comparingInt(ExtractorService::score).reversed())
                .toList();
        if (ranked.isEmpty()) {
            // SoundCloud frequently only exposes HLS; Lavaplayer can stream it.
            ranked = streams.stream()
                    .filter(s -> s.getUrl() != null && !s.getUrl().isBlank() && s.isUrl())
                    .sorted(Comparator.comparingInt(ExtractorService::score).reversed())
                    .toList();
        }
        if (ranked.isEmpty()) throw new RuntimeException("沒有可用的音訊串流網址");
        AudioStream best = ranked.get(0);
        // Fallbacks: other formats first (a format that fails usually fails
        // for every bitrate of it), then remaining streams.
        java.util.List<String> fallbacks = new java.util.ArrayList<>();
        java.util.Set<String> seenFormats = new java.util.HashSet<>();
        seenFormats.add(String.valueOf(best.getFormat()));
        for (AudioStream s : ranked) {
            if (fallbacks.size() >= 4) break;
            if (seenFormats.add(String.valueOf(s.getFormat()))) fallbacks.add(s.getUrl());
        }
        for (AudioStream s : ranked) {
            if (fallbacks.size() >= 4) break;
            if (!s.getUrl().equals(best.getUrl()) && !fallbacks.contains(s.getUrl())) {
                fallbacks.add(s.getUrl());
            }
        }
        MediaFormat format = best.getFormat();
        return new ResolvedTrack(info.getName() == null ? "" : info.getName(),
                info.getUploaderName() == null ? "" : info.getUploaderName(), info.getDuration(),
                best.getUrl(), format == null ? "?" : format.name,
                best.getAverageBitrate() > 0 ? best.getAverageBitrate() : best.getBitrate(),
                info.getUrl() != null && info.getUrl().contains("youtube")
                        ? normalizeYouTubeUrl(info.getUrl()) : String.valueOf(info.getUrl()),
                pickThumbnail(info), fallbacks);
    }

    private static String pickThumbnail(StreamInfo info) {
        try {
            var thumbs = info.getThumbnails();
            if (thumbs == null || thumbs.isEmpty()) return "";
            return thumbs.stream()
                    .filter(i -> i.getUrl() != null && !i.getUrl().isBlank())
                    .min(java.util.Comparator.comparingInt(i -> {
                        int w = i.getWidth();
                        return w <= 0 ? 9999 : Math.abs(w - 180);
                    }))
                    .map(org.schabi.newpipe.extractor.Image::getUrl).orElse("");
        } catch (Exception e) {
            return "";
        }
    }

    /** Higher is better. Format suitability dominates, then bitrate (capped). */
    private static int score(AudioStream s) {
        int formatScore;
        MediaFormat f = s.getFormat();
        if (f == MediaFormat.WEBMA_OPUS || f == MediaFormat.OPUS) {
            // Lavaplayer's AAC decoder chokes on YouTube's fragmented M4A;
            // Opus in WebM decodes cleanly with the bundled natives.
            formatScore = 500_000;
        } else if (f == MediaFormat.M4A) {
            formatScore = 400_000;
        } else if (f == MediaFormat.MP3) {
            formatScore = 300_000;
        } else if (f == MediaFormat.MPEG_4) {
            formatScore = 200_000;
        } else {
            // WEBMA / OPUS / OGG etc. need native codecs we do not bundle;
            // still listed last so the error message can explain.
            formatScore = 0;
        }
        int bitrate = s.getAverageBitrate() > 0 ? s.getAverageBitrate() : s.getBitrate();
        return formatScore + Math.min(bitrate, 256_000) / 1000;
    }

    private static String friendly(Exception e) {
        String msg = e.getMessage();
        return "解析失敗：" + e.getClass().getSimpleName()
                + (msg == null || msg.isBlank() ? "" : " - " + msg);
    }
}
