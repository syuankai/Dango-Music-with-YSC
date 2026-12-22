package dev.newpipemusic.extractor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Spotify public playlist / album / track links, no login.
 *
 * The embed page (open.spotify.com/embed/&lt;type&gt;/&lt;id&gt;) is public and
 * carries a __NEXT_DATA__ JSON blob with the entity and its trackList.
 * We only read metadata (title + artists + duration + cover); playback
 * is matched to YouTube later, exactly like the logged-in Spotify flow:
 * each hit's url is "spotify:&lt;trackId&gt;|&lt;title&gt; &lt;artists&gt;".
 *
 * The embed JSON shape is not a public API and may change, so parsing is
 * deliberately tolerant: recursive search for entity/trackList, several
 * field-name variants, and a fallback over other script JSON blobs.
 * Gson is the old MC-bundled one: new JsonParser().parse(...), and no
 * JsonArray.isEmpty().
 */
public final class SpotifyPublic {

    /** A detected Spotify entity link. type is playlist, album or track. */
    public record Ref(String type, String id) {}

    /** Parsed embed page: entity name/cover plus its tracks as search hits. */
    public record Result(String type, String id, String name, String coverUrl,
                         List<ExtractorService.SearchHit> tracks) {}

    private static final int MAX_TRACKS = 500;

    // open.spotify.com/(intl-xx/)?(embed/)?(playlist|album|track)/<id>
    // Also tolerates intl-xx after embed/, a missing scheme, and ?si=...
    private static final Pattern LINK = Pattern.compile(
            "(?i)open\\.spotify\\.com/(?:intl-[a-z]{2}(?:-[a-z]{2,4})?/)?(?:embed/)?"
                    + "(?:intl-[a-z]{2}(?:-[a-z]{2,4})?/)?(playlist|album|track)/([A-Za-z0-9]+)");
    // spotify:<type>:<id> URI form.
    private static final Pattern URI_FORM = Pattern.compile(
            "(?i)(?<![A-Za-z0-9])spotify:(playlist|album|track):([A-Za-z0-9]+)");
    // Recognisably a Spotify entity link but of a kind we do not support.
    private static final Pattern UNSUPPORTED = Pattern.compile(
            "(?i)open\\.spotify\\.com/(?:intl-[a-z-]+/)?(?:embed/)?"
                    + "(artist|episode|show|user|genre)/[A-Za-z0-9]+"
                    + "|(?<![A-Za-z0-9])spotify:(artist|episode|show):[A-Za-z0-9]+");
    private static final Pattern VALID_ID = Pattern.compile("[A-Za-z0-9]{10,30}");

    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    private SpotifyPublic() {}

    /**
     * Detect a Spotify playlist/album/track link anywhere in the input
     * (so a pasted link with surrounding text or ?si=... still works).
     * Returns null when the input is not a Spotify entity link at all;
     * throws with a clear message when it clearly is one but malformed
     * or of an unsupported kind, instead of silently searching for it.
     */
    public static Ref detect(String input) {
        if (input == null || input.isBlank()) return null;
        Matcher m = LINK.matcher(input.trim());
        if (!m.find()) {
            m = URI_FORM.matcher(input.trim());
            if (!m.find()) {
                if (UNSUPPORTED.matcher(input.trim()).find()) {
                    throw new RuntimeException(
                            "目前只支援 Spotify 的播放清單、專輯和單曲連結，不支援歌手／Podcast 連結");
                }
                return null;
            }
        }
        String type = m.group(1).toLowerCase(Locale.ROOT);
        String id = m.group(2);
        if (!VALID_ID.matcher(id).matches()) {
            throw new RuntimeException("Spotify 連結看起來不完整（ID 不正確），請複製完整的分享連結再試一次");
        }
        return new Ref(type, id);
    }

    public static boolean isSpotifyLink(String input) {
        try {
            return detect(input) != null;
        } catch (RuntimeException e) {
            return true; // recognisable but malformed/unsupported: still a Spotify link
        }
    }

    /** Fetch + parse the public embed page for a detected link. */
    public static CompletableFuture<Result> fetch(Ref ref) {
        return CompletableFuture.supplyAsync(() -> {
            if (ref == null) throw new RuntimeException("沒有 Spotify 連結可讀取");
            String html = httpGetEmbed(ref);
            return parseHtml(ref.type(), ref.id(), html);
        });
    }

    public static CompletableFuture<Result> fetch(String input) {
        Ref ref = detect(input);
        if (ref == null) {
            return CompletableFuture.failedFuture(
                    new RuntimeException("這不是 Spotify 播放清單／專輯／單曲連結"));
        }
        return fetch(ref);
    }

    private static String httpGetEmbed(Ref ref) {
        String url = "https://open.spotify.com/embed/" + ref.type() + "/" + ref.id();
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(15))
                    .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) "
                            + "AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Safari/537.36")
                    .header("Accept", "text/html,application/xhtml+xml")
                    .header("Accept-Language", "zh-TW,zh;q=0.9,en;q=0.8")
                    .GET().build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            int status = response.statusCode();
            if (status == 404) {
                throw new RuntimeException("找不到這個 Spotify " + typeLabel(ref.type())
                        + "，可能已被刪除，或不是公開的");
            }
            if (status == 403 || status == 429) {
                throw new RuntimeException("Spotify 暫時拒絕讀取這個連結（HTTP " + status + "），稍後再試一次");
            }
            if (status >= 400) {
                throw new RuntimeException("讀取 Spotify 連結失敗（HTTP " + status + "）");
            }
            String body = response.body();
            if (body == null || body.isBlank()) {
                throw new RuntimeException("Spotify 回傳了空白頁面，稍後再試一次");
            }
            return body;
        } catch (RuntimeException e) {
            throw e;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeException("讀取 Spotify 連結被中斷");
        } catch (Exception e) {
            throw new RuntimeException("連不上 Spotify，請檢查網路後再試一次"
                    + (e.getMessage() == null || e.getMessage().isBlank() ? "" : "（" + e.getMessage() + "）"), e);
        }
    }

    private static String typeLabel(String type) {
        return switch (type) {
            case "playlist" -> "播放清單";
            case "album" -> "專輯";
            default -> "單曲";
        };
    }

    // ------------------------------------------------------------------
    // Embed HTML / JSON parsing
    // ------------------------------------------------------------------

    /**
     * Parse an embed page's HTML into a Result. Public (and network-free)
     * so it can be unit-tested against synthetic fixtures.
     */
    public static Result parseHtml(String type, String id, String html) {
        if (html == null || html.isBlank()) {
            throw new RuntimeException("Spotify 頁面是空的，讀不到曲目");
        }
        JsonObject entity = null;
        for (String blob : scriptJsonBlobs(html)) {
            JsonElement root = tryParseJson(blob);
            if (root == null) continue;
            JsonObject found = findEntity(root);
            if (found == null) continue;
            // Prefer an entity that actually carries tracks; keep the
            // first plausible one as a fallback (single-track pages).
            if (entity == null) entity = found;
            if (trackListOf(found) != null && trackListOf(found).size() > 0) {
                entity = found;
                break;
            }
        }
        if (entity == null) {
            throw new RuntimeException("讀不到這個 Spotify " + typeLabel(type)
                    + "的曲目：可能不是公開的，或 Spotify 改了頁面格式");
        }

        String entityName = firstString(entity, "name", "title");
        String entityCover = coverOf(entity);
        // Album/track pages carry the artist in the entity subtitle; a
        // playlist's subtitle is the owner/description, never an artist.
        String entityArtist = "playlist".equals(type) ? "" : artistOf(entity);

        List<ExtractorService.SearchHit> tracks = new ArrayList<>();
        JsonArray trackList = trackListOf(entity);
        if (trackList != null) {
            for (JsonElement el : trackList) {
                if (tracks.size() >= MAX_TRACKS) break;
                ExtractorService.SearchHit hit = toHit(el, entityCover, entityArtist);
                if (hit != null) tracks.add(hit);
            }
        }
        if (tracks.isEmpty() && ("track".equals(type)
                || firstString(entity, "uri").startsWith("spotify:track:"))) {
            // Single-track embed: the entity itself is the track (its
            // trackList may be absent or empty in some shapes). Guarded
            // so a playlist entity without tracks errors instead of
            // becoming a fake track named after the playlist.
            ExtractorService.SearchHit hit = toHit(entity, entityCover, "");
            if (hit != null) tracks.add(hit);
        }
        if (tracks.isEmpty()) {
            throw new RuntimeException("這個 Spotify " + typeLabel(type)
                    + "裡讀不到任何曲目：可能不是公開的，或裡面沒有可播放的歌曲");
        }

        if (entityName.isBlank()) {
            entityName = "track".equals(type)
                    ? tracks.get(0).title()
                    : "Spotify " + typeLabel(type);
        }
        if (entityCover.isBlank()) entityCover = tracks.get(0).coverUrl();
        return new Result(type, id, entityName, entityCover, List.copyOf(tracks));
    }

    /** __NEXT_DATA__ first, then every other script body that looks like JSON. */
    private static List<String> scriptJsonBlobs(String html) {
        List<String> blobs = new ArrayList<>();
        Matcher next = Pattern.compile(
                "(?is)<script[^>]*\\bid\\s*=\\s*[\"']__NEXT_DATA__[\"'][^>]*>(.*?)</script>")
                .matcher(html);
        if (next.find()) blobs.add(next.group(1));
        Matcher scripts = Pattern.compile("(?is)<script[^>]*>(.*?)</script>").matcher(html);
        while (scripts.find()) {
            String body = scripts.group(1).trim();
            if (body.isEmpty() || blobs.contains(body)) continue;
            if (body.startsWith("{") || body.startsWith("[")) {
                blobs.add(body);
            } else {
                // e.g. window.__STATE__ = {...}; — take the outermost braces.
                int open = body.indexOf('{');
                int close = body.lastIndexOf('}');
                if (open >= 0 && close > open) blobs.add(body.substring(open, close + 1));
            }
        }
        return blobs;
    }

    private static JsonElement tryParseJson(String text) {
        String trimmed = text == null ? "" : text.trim();
        if (trimmed.isEmpty()) return null;
        try {
            return new JsonParser().parse(trimmed);
        } catch (Exception ignored) {
            // Some pages HTML-escape the JSON inside the script tag.
            try {
                return new JsonParser().parse(unescapeHtml(trimmed));
            } catch (Exception ignoredAgain) {
                return null;
            }
        }
    }

    private static String unescapeHtml(String s) {
        return s.replace("&quot;", "\"")
                .replace("&#34;", "\"")
                .replace("&#x22;", "\"")
                .replace("&apos;", "'")
                .replace("&#39;", "'")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&amp;", "&");
    }

    /**
     * Recursively find the entity object: an object holding a trackList
     * array wins (largest one); otherwise an "entity" object, or any
     * object that itself looks like a track. Depth-capped so a hostile
     * or pathological blob cannot blow the stack.
     */
    private static JsonObject findEntity(JsonElement root) {
        JsonObject[] bestWithTracks = new JsonObject[1];
        JsonObject[] firstEntity = new JsonObject[1];
        findEntity(root, 0, bestWithTracks, firstEntity);
        // The object actually named "entity" is authoritative when it
        // carries tracks; the largest-trackList heuristic is only the
        // fallback for shapes without an entity key (it could otherwise
        // pick a bigger "related playlists" list elsewhere in the blob).
        if (firstEntity[0] != null && trackListOf(firstEntity[0]) != null
                && trackListOf(firstEntity[0]).size() > 0) {
            return firstEntity[0];
        }
        return bestWithTracks[0] != null ? bestWithTracks[0] : firstEntity[0];
    }

    private static void findEntity(JsonElement el, int depth,
                                   JsonObject[] bestWithTracks, JsonObject[] firstEntity) {
        if (el == null || el.isJsonNull() || depth > 40) return;
        if (el.isJsonArray()) {
            for (JsonElement child : el.getAsJsonArray()) {
                findEntity(child, depth + 1, bestWithTracks, firstEntity);
            }
            return;
        }
        if (!el.isJsonObject()) return;
        JsonObject obj = el.getAsJsonObject();

        JsonArray trackList = trackListOf(obj);
        if (trackList != null && trackList.size() > 0) {
            if (bestWithTracks[0] == null
                    || trackList.size() > trackListOf(bestWithTracks[0]).size()) {
                bestWithTracks[0] = obj;
            }
        }
        JsonElement entityEl = obj.get("entity");
        if (entityEl != null && entityEl.isJsonObject() && firstEntity[0] == null) {
            firstEntity[0] = entityEl.getAsJsonObject();
        }
        if (firstEntity[0] == null && looksLikeTrack(obj)) {
            firstEntity[0] = obj;
        }
        for (java.util.Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            findEntity(entry.getValue(), depth + 1, bestWithTracks, firstEntity);
        }
    }

    private static JsonArray trackListOf(JsonObject obj) {
        if (obj == null) return null;
        for (String key : new String[] {"trackList", "tracks", "items"}) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonArray()) {
                // "tracks"/"items" also appear in unrelated shapes; only
                // accept them when entries look like tracks.
                if ("trackList".equals(key) || arrayLooksLikeTracks(el.getAsJsonArray())) {
                    return el.getAsJsonArray();
                }
            }
            // API-style nesting: {"tracks": {"items": [...]}}
            if (el != null && el.isJsonObject()) {
                JsonElement items = el.getAsJsonObject().get("items");
                if (items != null && items.isJsonArray()
                        && arrayLooksLikeTracks(items.getAsJsonArray())) {
                    return items.getAsJsonArray();
                }
            }
        }
        return null;
    }

    private static boolean arrayLooksLikeTracks(JsonArray arr) {
        for (JsonElement el : arr) {
            if (el != null && el.isJsonObject()) {
                JsonObject obj = unwrapTrack(el.getAsJsonObject());
                if (obj != null && looksLikeTrack(obj)) return true;
            }
        }
        return false;
    }

    private static boolean looksLikeTrack(JsonObject obj) {
        boolean hasTitle = !firstString(obj, "title", "name").isBlank();
        if (!hasTitle) return false;
        String uri = firstString(obj, "uri");
        return uri.startsWith("spotify:track:")
                || obj.has("duration") || obj.has("durationMs") || obj.has("duration_ms")
                || obj.has("artists") || obj.has("subtitle");
    }

    /** Playlist-API items wrap the track: {"track": {...}}. */
    private static JsonObject unwrapTrack(JsonObject obj) {
        if (obj == null) return null;
        JsonElement inner = obj.get("track");
        if (inner != null && inner.isJsonObject()
                && firstString(obj, "title", "name").isBlank()) {
            return inner.getAsJsonObject();
        }
        return obj;
    }

    private static ExtractorService.SearchHit toHit(JsonElement el, String fallbackCover,
                                                    String fallbackArtist) {
        if (el == null || !el.isJsonObject()) return null;
        JsonObject tr = unwrapTrack(el.getAsJsonObject());
        if (tr == null) return null;

        String title = firstString(tr, "title", "name");
        if (title.isBlank()) return null;

        String trackId = "";
        String uri = firstString(tr, "uri");
        if (!uri.isBlank()) {
            // Skip podcast episodes / local files mixed into playlists.
            if (!uri.startsWith("spotify:track:")) return null;
            trackId = uri.substring("spotify:track:".length());
        }
        if (trackId.isBlank()) trackId = firstString(tr, "id");
        if (!trackId.isBlank() && !VALID_ID.matcher(trackId).matches()) trackId = "";

        String artists = artistOf(tr);
        if (artists.isBlank()) artists = fallbackArtist == null ? "" : fallbackArtist;

        String cover = coverOf(tr);
        if (cover.isBlank()) cover = fallbackCover == null ? "" : fallbackCover;

        // Existing playback matching: resolve() searches YouTube for the
        // part after '|'; the id before it drives like/add-to-playlist.
        String query = artists.isBlank() ? title : title + " " + artists;
        return new ExtractorService.SearchHit(title, artists,
                "spotify:" + trackId + "|" + query, cover, durationSecondsOf(tr));
    }

    /** subtitle, or artists[{name}] / artists["name"], or artist. */
    private static String artistOf(JsonObject obj) {
        JsonElement artistsEl = obj.get("artists");
        if (artistsEl != null && artistsEl.isJsonArray()) {
            List<String> names = new ArrayList<>();
            for (JsonElement a : artistsEl.getAsJsonArray()) {
                if (a == null || a.isJsonNull()) continue;
                if (a.isJsonObject()) {
                    String name = firstString(a.getAsJsonObject(), "name", "title");
                    if (!name.isBlank()) names.add(name);
                } else if (a.isJsonPrimitive() && a.getAsJsonPrimitive().isString()) {
                    String name = a.getAsString().trim();
                    if (!name.isEmpty()) names.add(name);
                }
            }
            if (!names.isEmpty()) return String.join(", ", names);
        }
        JsonElement artistEl = obj.get("artist");
        if (artistEl != null && artistEl.isJsonObject()) {
            String name = firstString(artistEl.getAsJsonObject(), "name", "title");
            if (!name.isBlank()) return name;
        }
        String artist = firstString(obj, "artist");
        if (!artist.isBlank()) return artist;
        return firstString(obj, "subtitle");
    }

    /**
     * duration / durationMs / duration_ms, milliseconds or seconds.
     * Explicit *_ms fields are trusted as ms (unless implausibly small,
     * i.e. really seconds); a bare "duration" over 10000 must be ms,
     * since no song is 10000 seconds long. Also accepts "3:45" strings
     * and {totalMilliseconds: ...} objects.
     */
    private static long durationSecondsOf(JsonObject obj) {
        for (String key : new String[] {"durationMs", "duration_ms"}) {
            Long v = longField(obj, key);
            if (v != null && v > 0) return v >= 1000 ? v / 1000 : v;
        }
        for (String key : new String[] {"durationSeconds", "duration_seconds"}) {
            Long v = longField(obj, key);
            if (v != null && v > 0) return v > 10000 ? v / 1000 : v;
        }
        JsonElement dur = obj.get("duration");
        if (dur == null || dur.isJsonNull()) dur = obj.get("length");
        if (dur == null || dur.isJsonNull()) return 0;
        if (dur.isJsonObject()) {
            JsonObject d = dur.getAsJsonObject();
            for (String key : new String[] {"totalMilliseconds", "milliseconds", "ms"}) {
                Long v = longField(d, key);
                if (v != null && v > 0) return v >= 1000 ? v / 1000 : v;
            }
            Long sec = longField(d, "seconds");
            return sec != null && sec > 0 ? sec : 0;
        }
        if (dur.isJsonPrimitive() && dur.getAsJsonPrimitive().isString()) {
            return parseClockDuration(dur.getAsString());
        }
        Long v = longField(obj, "duration");
        if (v == null) v = longField(obj, "length");
        if (v == null || v <= 0) return 0;
        return v > 10000 ? v / 1000 : v;
    }

    private static long parseClockDuration(String s) {
        if (s == null) return 0;
        String[] parts = s.trim().split(":");
        if (parts.length < 2 || parts.length > 3) return 0;
        try {
            long total = 0;
            for (String part : parts) total = total * 60 + Long.parseLong(part.trim());
            return Math.max(0, total);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /**
     * Cover from coverArt.sources / visualIdentity.image / image(s) /
     * album.images. Picks the widest source (cards render it small, and
     * the logged-in flow likewise uses the largest image).
     */
    private static String coverOf(JsonObject obj) {
        if (obj == null) return "";
        String cover = coverFrom(obj.get("coverArt"));
        if (!cover.isBlank()) return cover;
        JsonElement visual = obj.get("visualIdentity");
        if (visual != null && visual.isJsonObject()) {
            cover = coverFrom(visual.getAsJsonObject().get("image"));
            if (!cover.isBlank()) return cover;
        }
        cover = coverFrom(obj.get("image"));
        if (!cover.isBlank()) return cover;
        cover = coverFrom(obj.get("images"));
        if (!cover.isBlank()) return cover;
        JsonElement album = obj.get("album");
        if (album != null && album.isJsonObject()) {
            return coverOf(album.getAsJsonObject());
        }
        return "";
    }

    /** A cover node: url string, {url}, {sources:[{url,width}]}, or [{url,width}]. */
    private static String coverFrom(JsonElement el) {
        if (el == null || el.isJsonNull()) return "";
        if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            String url = el.getAsString().trim();
            return url.startsWith("http") ? url : "";
        }
        if (el.isJsonArray()) {
            String best = "";
            long bestWidth = -1;
            for (JsonElement item : el.getAsJsonArray()) {
                if (item == null || !item.isJsonObject()) continue;
                JsonObject img = item.getAsJsonObject();
                String url = firstString(img, "url", "src");
                if (!url.startsWith("http")) continue;
                long width = widthOf(img);
                if (width >= bestWidth) {
                    bestWidth = width;
                    best = url;
                }
            }
            return best;
        }
        if (el.isJsonObject()) {
            JsonObject obj = el.getAsJsonObject();
            String fromSources = coverFrom(obj.get("sources"));
            if (!fromSources.isBlank()) return fromSources;
            String url = firstString(obj, "url", "src");
            return url.startsWith("http") ? url : "";
        }
        return "";
    }

    private static long widthOf(JsonObject img) {
        for (String key : new String[] {"width", "maxWidth", "height", "maxHeight"}) {
            Long v = longField(img, key);
            if (v != null && v > 0) return v;
        }
        return 0;
    }

    private static String firstString(JsonObject obj, String... keys) {
        if (obj == null) return "";
        for (String key : keys) {
            JsonElement el = obj.get(key);
            if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                String value = el.getAsString().trim();
                if (!value.isEmpty()) return value;
            }
        }
        return "";
    }

    private static Long longField(JsonObject obj, String key) {
        if (obj == null) return null;
        JsonElement el = obj.get(key);
        if (el == null || el.isJsonNull() || !el.isJsonPrimitive()) return null;
        try {
            if (el.getAsJsonPrimitive().isNumber()) return el.getAsLong();
            if (el.getAsJsonPrimitive().isString()) {
                return Long.parseLong(el.getAsString().trim());
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }
}
