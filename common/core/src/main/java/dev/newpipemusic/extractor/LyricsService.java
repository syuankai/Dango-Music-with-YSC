package dev.newpipemusic.extractor;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
* Synced lyrics from LRCLIB (lrclib.net, free, no API key).
*
* <p>Callers hand us YouTube-style metadata: the "artist" is often just the
* uploader/channel and the title carries the real artist, the song name and
* a pile of noise ("【歌手】歌名『...』(Official MV) 繁中字幕"). The old
* version only stripped ()/[] segments and split on " - ", then asked
* /api/get with the exact video duration and rejected synced lyrics more
* than 15s off -- so an MV with a longer intro, a CJK-quoted title or a
* channel-name artist reliably produced no lyrics at all.
*
* <p>Strategy now: clean title/artist aggressively (CJK brackets, noise
* phrases, feat. tails, "- Topic"/VEVO channels), derive several
* (track, artist) attempts (quoted title first, separator splits before
* full-title+uploader), query /api/get with AND without duration in
* parallel (exact-signature get misses when the MV duration differs from
* the album track), then /api/search by track+artist and by free text.
* Every returned candidate is scored on normalized title/artist match and
* duration closeness; an exact title+artist is accepted even when the
* duration is far off, a clearly wrong title never is. Synced lyrics are
* preferred, plain lyrics are spread over the duration as a fallback.
* Everything is bounded by a ~12s budget (caller waits ~15s).
*/
public final class LyricsService {
    public record Line(long atMs, String text) {}

    private static final HttpClient HTTP = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(5)).build();

    private static final long BUDGET_MS = 12_000;
    private static final long REQUEST_MS = 6_000;
    private static final int MAX_ATTEMPTS = 8;

    private LyricsService() {}

    public static CompletableFuture<List<Line>> fetch(String title, String artist, long durationSeconds) {
        return CompletableFuture.supplyAsync(() -> {
            List<String[]> attempts = attempts(title, artist);
            if (attempts.isEmpty()) return List.of();
            long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(BUDGET_MS);

            // Phase 1: /api/get for the top attempts, with and without
            // duration, all in parallel. Empty artist is skipped: LRCLIB
            // answers 400 for it. Earlier attempts win near-ties via a
            // small priority penalty when choosing among the results.
            List<Query> gets = new ArrayList<>();
            for (int i = 0; i < Math.min(4, attempts.size()); i++) {
                String[] a = attempts.get(i);
                if (a[1].isBlank()) continue;
                if (durationSeconds > 0) {
                    gets.add(new Query(i, getUrl(a[0], a[1], durationSeconds), a[0], a[1]));
                }
                gets.add(new Query(i, getUrl(a[0], a[1], 0), a[0], a[1]));
            }
            Candidate best = runQueries(gets, durationSeconds, deadline);
            if (best != null) return best.lines();

            // Phase 2: /api/search by track+artist for the top attempts,
            // plus free-text fallbacks. Search tolerates a missing artist
            // and fuzzy titles that exact-signature get never will.
            List<Query> searches = new ArrayList<>();
            for (int i = 0; i < Math.min(3, attempts.size()); i++) {
                String[] a = attempts.get(i);
                searches.add(new Query(i, searchUrl(a[0], a[1]), a[0], a[1]));
            }
            String[] first = attempts.get(0);
            String q = (first[1] + " " + first[0]).trim();
            searches.add(new Query(3, "https://lrclib.net/api/search?q=" + enc(q), first[0], first[1]));
            String cleanedTitle = clean(title);
            if (!cleanedTitle.isBlank() && !cleanedTitle.equals(q) && !cleanedTitle.equals(first[0])) {
                searches.add(new Query(4, "https://lrclib.net/api/search?q=" + enc(cleanedTitle),
                    first[0], first[1]));
            }
            best = runQueries(searches, durationSeconds, deadline);
            return best == null ? List.of() : best.lines();
        });
    }

    private record Query(int priority, String url, String track, String artist) {}

    record Candidate(double score, List<Line> lines, boolean synced) {}

    /** Fire all queries in parallel, return the best acceptable candidate. */
    private static Candidate runQueries(List<Query> queries, long durationSeconds, long deadlineNanos) {
        if (queries.isEmpty()) return null;
        List<CompletableFuture<String>> futures = new ArrayList<>();
        for (Query query : queries) futures.add(requestAsync(query.url()));
        Candidate best = null;
        for (int i = 0; i < queries.size(); i++) {
            long remainingMs = TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
            if (remainingMs <= 0) break;
            String body;
            try {
                body = futures.get(i).get(remainingMs, TimeUnit.MILLISECONDS);
            } catch (Exception e) {
                continue; // timeout / failure of one query must not sink the rest
            }
            Query query = queries.get(i);
            Candidate candidate = bestCandidate(body, query.track(), query.artist(), durationSeconds);
            if (candidate == null) continue;
            // Prefer earlier attempts: each priority step costs a little
            // score, so a later attempt must be clearly better to win.
            double adjusted = candidate.score() - query.priority() * 1.5;
            if (best == null || adjusted > best.score()) {
                best = new Candidate(adjusted, candidate.lines(), candidate.synced());
            }
        }
        return best;
    }

    private static CompletableFuture<String> requestAsync(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                .header("User-Agent", "miusplayer (Minecraft mod)")
                .timeout(Duration.ofMillis(REQUEST_MS)).GET().build();
            return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .handle((response, error) ->
                error == null && response.statusCode() == 200? response.body(): "");
        } catch (Exception e) {
            return CompletableFuture.completedFuture("");
        }
    }

    private static String getUrl(String track, String artist, long durationSeconds) {
        return "https://lrclib.net/api/get?track_name=" + enc(track)
            + "&artist_name=" + enc(artist)
            + (durationSeconds > 0? "&duration=" + durationSeconds: "");
    }

    private static String searchUrl(String track, String artist) {
        return "https://lrclib.net/api/search?track_name=" + enc(track)
            + (artist == null || artist.isBlank()? "" : "&artist_name=" + enc(artist));
    }

    // ------------------------------------------------------------------
    // Candidate scoring
    // ------------------------------------------------------------------

    /**
    * Best acceptable candidate in an LRCLIB response (single object from
    * /api/get, array from /api/search), or null when nothing matches well
    * enough. Gson is the old 2.2.4 API: new JsonParser().parse(...), no
    * parseString / JsonObject.isEmpty.
    */
    static Candidate bestCandidate(String json, String wantTrack, String wantArtist, long durationSeconds) {
        if (json == null || json.isBlank()) return null;
        JsonElement root;
        try {
            root = new JsonParser().parse(json);
        } catch (Exception e) {
            return null;
        }
        if (root == null || root.isJsonNull()) return null;
        List<JsonObject> objects = new ArrayList<>();
        if (root.isJsonObject()) {
            objects.add(root.getAsJsonObject());
        } else if (root.isJsonArray()) {
            JsonArray array = root.getAsJsonArray();
            for (int i = 0; i < array.size(); i++) {
                JsonElement el = array.get(i);
                if (el != null && el.isJsonObject()) objects.add(el.getAsJsonObject());
            }
        }
        Candidate best = null;
        for (JsonObject obj : objects) {
            Candidate candidate = candidate(obj, wantTrack, wantArtist, durationSeconds);
            if (candidate != null && (best == null || candidate.score() > best.score())) {
                best = candidate;
            }
        }
        return best;
    }

    private static Candidate candidate(JsonObject obj, String wantTrack, String wantArtist,
        long durationSeconds) {
        String track = stringField(obj, "trackName");
        if (track.isBlank()) track = stringField(obj, "name");
        String artist = stringField(obj, "artistName");
        double candDuration = numberField(obj, "duration");

        double titleSim = similarity(wantTrack, track);
        // Clearly a different song: never show its lyrics, however close
        // the duration or artist is.
        if (titleSim < 0.6) return null;
        double artistSim = wantArtist == null || wantArtist.isBlank()
            ? 0.5: similarity(wantArtist, artist);
        // A merely similar title needs the artist to corroborate it.
        if (titleSim < 0.8 && wantArtist != null && !wantArtist.isBlank() && artistSim < 0.5) {
            return null;
        }
        double durationSim;
        if (durationSeconds <= 0 || candDuration <= 0) {
            durationSim = 0.5;
        } else {
            double diff = Math.abs(candDuration - durationSeconds);
            durationSim = diff <= 2? 1.0: diff <= 5? 0.9: diff <= 10? 0.75
                : diff <= 15? 0.55: diff <= 30? 0.35: 0.15;
        }
        // Exact title+artist stays acceptable even with a far-off duration
        // (MV intro/outro): 55 + 25 + small duration part still clears the
        // bar, where the old >15s hard reject returned nothing.
        double score = 100 * (0.55 * titleSim + 0.25 * artistSim + 0.20 * durationSim);
        if (score < 50) return null;

        List<Line> synced = parse(stringField(obj, "syncedLyrics"));
        // +20: synced beats an exact plain version even when its
        // duration is far off; plain is only a fallback.
        if (!synced.isEmpty()) return new Candidate(score + 20, synced, true);
        List<Line> plain = spreadPlain(stringField(obj, "plainLyrics"), durationSeconds);
        if (!plain.isEmpty()) return new Candidate(score, plain, false);
        return null;
    }

    /** Plain lyrics spread evenly over the track (4s/line if unknown). */
    private static List<Line> spreadPlain(String plain, long durationSeconds) {
        if (plain == null || plain.isBlank()) return List.of();
        List<String> texts = plain.lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (texts.isEmpty()) return List.of();
        long step = durationSeconds > 0? durationSeconds * 1000 / texts.size(): 4000;
        List<Line> lines = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) lines.add(new Line(i * step, texts.get(i)));
        return lines;
    }

    private static String stringField(JsonObject obj, String field) {
        JsonElement el = obj.get(field);
        if (el == null || el.isJsonNull() ||!el.isJsonPrimitive()) return "";
        try {
            return el.getAsString();
        } catch (Exception e) {
            return "";
        }
    }

    private static double numberField(JsonObject obj, String field) {
        JsonElement el = obj.get(field);
        if (el == null || el.isJsonNull() ||!el.isJsonPrimitive()) return -1;
        try {
            return el.getAsDouble();
        } catch (Exception e) {
            return -1;
        }
    }

    /**
    * 0..1 similarity of two track/artist names after cleaning and
    * normalization: exact 1, containment (junk suffixes, "A & B" vs "A")
    * ~0.88, otherwise the better of edit-distance ratio and token overlap.
    */
    static double similarity(String a, String b) {
        String na = normalize(a);
        String nb = normalize(b);
        if (na.isEmpty() || nb.isEmpty()) return 0;
        if (na.equals(nb)) return 1;
        String shorter = na.length() <= nb.length()? na: nb;
        String longer = shorter == na? nb: na;
        if (shorter.length() >= 2 && longer.contains(shorter)) return 0.88;
        double edit = 1.0 - (double) levenshtein(na, nb) / Math.max(na.length(), nb.length());
        Set<String> ta = tokens(a);
        Set<String> tb = tokens(b);
        double token = 0;
        if (!ta.isEmpty() && !tb.isEmpty()) {
            Set<String> common = new HashSet<>(ta);
            common.retainAll(tb);
            token = (double) common.size() / Math.min(ta.size(), tb.size());
            if (token == 1.0) token = 0.9; // subset, e.g. featured artist added
        }
        return Math.max(edit, token);
    }

    /** Lowercase, fullwidth folded, letters/digits only (CJK kept). */
    private static String normalize(String s) {
        String cleaned = clean(s).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < cleaned.length(); i++) {
            char c = cleaned.charAt(i);
            if (c >= '！' && c <= '～') c = (char) (c - 0xFEE0);
            if (Character.isLetterOrDigit(c)) out.append(c);
        }
        return out.toString();
    }

    private static Set<String> tokens(String s) {
        Set<String> out = new HashSet<>();
        for (String token : clean(s).toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (!token.isEmpty()) out.add(token);
        }
        return out;
    }

    private static int levenshtein(String a, String b) {
        if (a.length() > 200) a = a.substring(0, 200);
        if (b.length() > 200) b = b.substring(0, 200);
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) prev[j] = j;
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1)? 0: 1;
                cur[j] = Math.min(Math.min(cur[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost);
            }
            int[] tmp = prev;
            prev = cur;
            cur = tmp;
        }
        return prev[b.length()];
    }

    // ------------------------------------------------------------------
    // Title / artist cleaning and attempt derivation
    // ------------------------------------------------------------------

    private static final Pattern QUOTED_TITLE = Pattern.compile("[『「《〈](.+?)[』」》〉]");
    private static final Pattern BRACKET_PREFIX =
        Pattern.compile("^\\s*[【\\[〔](.+?)[】\\]〕]\\s*(.+)$", Pattern.DOTALL);
    private static final Pattern SEPARATOR =
        Pattern.compile("\\s+(?:-|–|—|\\||｜|/|·|•|~)\\s+|\\s*[|｜]\\s*|\\s*[:：]\\s*");

    /** Candidate (track, artist) pairs from messy YouTube titles, best first. */
    static List<String[]> attempts(String title, String artist) {
        List<String[]> out = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        String raw = title == null ? "" : title;
        String cleanedArtist = cleanArtist(artist);
        String cleaned = clean(raw);

        // 1. Quoted title: 歌手『歌名』, 『歌名』歌手, Artist「Title」...
        Matcher quoted = QUOTED_TITLE.matcher(raw);
        if (quoted.find()) {
            String track = clean(quoted.group(1));
            if (!track.isBlank() && !isNoiseSegment(quoted.group(1), true)) {
                String prefix = cleanArtist(clean(raw.substring(0, quoted.start())));
                String suffix = cleanArtist(clean(raw.substring(quoted.end())));
                if (!prefix.isBlank()) add(out, seen, track, prefix);
                add(out, seen, track, cleanedArtist);
                if (!suffix.isBlank() && suffix.length() <= 40
                    && !SEPARATOR.matcher(suffix).find()) {
                    add(out, seen, track, suffix);
                }
            }
        }

        // 2. Bracketed prefix: 【歌手】歌名 / [Artist] Title.
        Matcher bracket = BRACKET_PREFIX.matcher(raw.trim());
        if (bracket.matches() && !isNoiseSegment(bracket.group(1), false)) {
            String bracketArtist = cleanArtist(clean(bracket.group(1)));
            String rest = clean(bracket.group(2));
            if (!bracketArtist.isBlank() && !rest.isBlank()) {
                List<String> restParts = splitParts(rest);
                if (restParts.size() >= 2) {
                    add(out, seen, restParts.get(restParts.size() - 1), bracketArtist);
                }
                add(out, seen, rest, bracketArtist);
            }
        }

        // 3. Separator splits of the cleaned title. These come before
        // full-title+uploader: when the title itself carries
        // "Artist - Title", the uploader name is usually wrong.
        List<String> parts = splitParts(cleaned);
        if (parts.size() >= 2) {
            String first = parts.get(0);
            String last = parts.get(parts.size() - 1);
            add(out, seen, last, cleanArtist(first)); // Artist - Title
                add(out, seen, first, cleanArtist(last)); // Title - Artist
                add(out, seen, cleaned, cleanedArtist);
            add(out, seen, last, "");
            if (parts.size() >= 3) {
                add(out, seen, parts.get(1), cleanArtist(first));
                add(out, seen, last, cleanArtist(parts.get(1)));
            }
            add(out, seen, first, "");
        } else {
            add(out, seen, cleaned, cleanedArtist);
        }

        // 4. Title alone (search only; get needs an artist).
        add(out, seen, cleaned, "");

        return out.size() > MAX_ATTEMPTS? new ArrayList<>(out.subList(0, MAX_ATTEMPTS)): out;
    }

    private static List<String> splitParts(String cleaned) {
        List<String> parts = new ArrayList<>();
        for (String part : SEPARATOR.split(cleaned)) {
            String trimmed = part.trim();
            if (!trimmed.isBlank()) parts.add(trimmed);
        }
        return parts;
    }

    private static void add(List<String[]> out, Set<String> seen, String track, String artist) {
        if (track == null || track.isBlank()) return;
        String t = track.trim();
        String a = artist == null ? "" : artist.trim();
        String key = t.toLowerCase(Locale.ROOT) + "|" + a.toLowerCase(Locale.ROOT);
        if (seen.add(key)) out.add(new String[]{t, a});
    }

    // Bracket pairs handled by clean(): opening -> closing.
    private static final String BRACKET_OPEN = "([【《『「〔（［｛〈";
    private static final String BRACKET_CLOSE = ")]】》』」〕）］｝〉";
    // Quote brackets usually wrap the real title: only drop the segment
    // when it is nothing but noise, otherwise unwrap and keep the content.
    private static final String QUOTE_OPEN = "《『「〈";

    private static final Pattern NOISE_WORD = Pattern.compile(
        "(?i)\\b(official|music\\s*video|lyrics?\\s*video|lyrics?|audio|video|visualizer"
        + "|mv|hd|4k|8k|1080p|720p|feat\\.?|ft\\.?|featuring|live|remix|cover"
        + "|karaoke|instrumental|teaser|trailer|explicit|prod\\.?|produced\\s+by)\\b");
    // Hard noise: even inside 『』/「」 these mark a non-title segment.
    // Softer version markers (現場, 翻唱, 完整版...) only count in
    // non-quote brackets, where 『現場』 can still be a real title.
    private static final String[] NOISE_CJK_HARD = {
            "官方", "音樂錄影帶", "錄影帶", "歌詞", "中字", "字幕", "繁中", "簡中", "高清"
    };
    private static final String[] NOISE_CJK = {
        "官方", "音樂錄影帶", "錄影帶", "歌詞", "中字", "字幕", "繁中", "簡中",
            "高清", "現場", "翻唱", "伴奏", "純音樂", "完整版", "動態歌詞", "拼音版"
    };
    private static final Pattern FEAT_TAIL =
        Pattern.compile("(?i)[\\s\\-–—|｜/]*\\b(feat\\.?|ft\\.?|featuring)\\b.*$");
    private static final Pattern TRAILING_NOISE = Pattern.compile(
        "(?i)[\\s\\-–—|｜/：:·•~]*\\b(official\\s+)?(music\\s+video|lyrics?\\s+video"
        + "|audio\\s+video|visualizer|mv|audio|video|lyrics?|official|hd|4k|8k|1080p)\\b\\s*$"
        + "|[\\s\\-–—|｜/：:·•~]*(官方\\s*(mv|音樂錄影帶|版|頻道)?|音樂錄影帶|歌詞版|動態歌詞"
        + "|繁中字幕|簡中字幕|中文字幕|字幕版|中字|高清版|完整版|現場版)\\s*$");
    private static final Pattern LEADING_NOISE = Pattern.compile(
        "(?i)^\\s*(official\\s+(music\\s+video|mv|audio|video)|官方\\s*(mv|音樂錄影帶|版)?)"
        + "[\\s\\-–—|｜/：:·•~]+");
    private static final Pattern EDGE_SEPARATORS =
        Pattern.compile("^[\\s\\-–—|｜/：:·•~\"'“”‘’]+|[\\s\\-–—|｜/：:·•~\"'“”‘’]+$");

    /**
    * Strip YouTube title noise: noise bracket segments in (), [],,
    * 《》, 『』, 「」, 〔〕 etc. (non-noise segments are unwrapped, so
    * 『Title』 becomes Title), trailing noise phrases (Official Music
    * Video, 官方MV, 繁中字幕,...) and feat./ft./featuring tails.
    * Internal separators ("Artist - Title") are kept for attempts().
    */
    static String clean(String title) {
        if (title == null) return "";
        String s = stripBrackets(title);
        String noFeat = FEAT_TAIL.matcher(s).replaceFirst("");
        if (!noFeat.isBlank()) s = noFeat;
        s = LEADING_NOISE.matcher(s).replaceFirst("");
        for (int i = 0; i < 3; i++) {
            String stripped = TRAILING_NOISE.matcher(s).replaceFirst("");
            if (stripped.isBlank() || stripped.equals(s)) break;
            s = stripped;
        }
        s = s.replaceAll("\\s+", " ").trim();
        s = EDGE_SEPARATORS.matcher(s).replaceAll("").trim();
        return s;
    }

    private static String stripBrackets(String s) {
        StringBuilder out = new StringBuilder();
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            int open = BRACKET_OPEN.indexOf(c);
            if (open < 0) {
                if (BRACKET_CLOSE.indexOf(c) < 0) out.append(c);
                i++;
                continue;
            }
            char close = BRACKET_CLOSE.charAt(open);
            int end = s.indexOf(close, i + 1);
            if (end < 0) { // unmatched opener: drop it, keep the rest
                    i++;
                continue;
            }
            String inner = s.substring(i + 1, end);
            boolean quote = QUOTE_OPEN.indexOf(c) >= 0;
            if (isNoiseSegment(inner, quote)) {
                out.append(' ');
            } else {
                out.append(' ').append(stripBrackets(inner)).append(' ');
            }
            i = end + 1;
        }
        return out.toString();
    }

    /**
    * Is a bracket segment pure noise? For quote brackets the segment must
    * be noise-only (『現場』 is a title, 『官方MV』 is not); for other
    * brackets any noise keyword marks the whole segment.
    */
    static boolean isNoiseSegment(String inner, boolean quoteBracket) {
        String content = inner == null ? "" : inner.trim();
        if (content.isEmpty()) return true;
        if (content.matches("[\\d\\s./\\-]+")) return true; // year / date / number
            boolean hasNoise = NOISE_WORD.matcher(content).find();
        if (!hasNoise) {
            for (String keyword : quoteBracket ? NOISE_CJK_HARD : NOISE_CJK) {
                if (content.contains(keyword)) {
                    hasNoise = true;
                    break;
                }
            }
        }
        if (!hasNoise) return false;
        if (!quoteBracket) return true;
        // Quote bracket: noise only if nothing else remains after removing
        // noise words, CJK noise phrases and separators.
        String rest = NOISE_WORD.matcher(content).replaceAll(" ");
        for (String keyword : NOISE_CJK_HARD) rest = rest.replace(keyword, " ");
        rest = rest.replaceAll("[\\s\\-–—|｜/：:·•~()\\[\\]《》『』「」〔〕]", "");
        return rest.isEmpty();
    }

    private static final Pattern ARTIST_SUFFIX = Pattern.compile(
        "(?i)[\\s\\-–—]*(topic|vevo|official\\s+channel|official|channel)\\s*$"
        + "|[\\s\\-–—]*(官方頻道|官方|頻道)\\s*$");
    private static final Pattern ARTIST_PREFIX = Pattern.compile("(?i)^official\\s+|^官方\\s*");

    /** Channel name -> artist name: "- Topic", VEVO, Official, 官方頻道... */
    static String cleanArtist(String artist) {
        if (artist == null) return "";
        String s = clean(artist);
        s = ARTIST_PREFIX.matcher(s).replaceFirst("");
        for (int i = 0; i < 3; i++) {
            String stripped = ARTIST_SUFFIX.matcher(s).replaceFirst("");
            if (stripped.isBlank() || stripped.equals(s)) break;
            s = stripped.trim();
        }
        // Attached VEVO: "TaylorSwiftVEVO" -> "TaylorSwift".
        if (s.length() > 4 && s.regionMatches(true, s.length() - 4, "vevo", 0, 4)) {
            s = s.substring(0, s.length() - 4).trim();
        }
        return EDGE_SEPARATORS.matcher(s).replaceAll("").trim();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------
    // LRC parsing (unchanged semantics; unicode escapes now handled by Gson)
    // ------------------------------------------------------------------

    private static final Pattern OFFSET = Pattern.compile("\\[offset:([+-]?\\d+)]");
    private static final Pattern LRC_TAG = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))?]");

    static List<Line> parse(String lrc) {
        if (lrc == null) return List.of();
        // LRC [offset:+500] means show lyrics 500ms sooner.
        long offsetMs = 0;
        Matcher om = OFFSET.matcher(lrc);
        if (om.find()) {
            try { offsetMs = Long.parseLong(om.group(1));} catch (NumberFormatException ignored) {}
        }
        List<Line> lines = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            String line = raw.trim();
            // A line may carry several timestamps (repeated chorus):
            // [00:10.00][01:20.00]text -> one Line per timestamp.
            Matcher m = LRC_TAG.matcher(line);
            List<Long> stamps = new ArrayList<>();
            int pos = 0;
            while (m.find(pos) && m.start() == pos) {
                try {
                    stamps.add(Long.parseLong(m.group(1)) * 60_000
                        + Long.parseLong(m.group(2)) * 1000
                        + (m.group(3) == null ? 0
                        : Long.parseLong((m.group(3) + "00").substring(0, 3))));
                } catch (NumberFormatException ignored) {
                    // Absurd timestamp digits: skip this tag, keep the rest.
                }
                pos = m.end();
            }
            String text = line.substring(pos).trim();
            if (text.isEmpty()) continue;
            for (long ms : stamps) lines.add(new Line(Math.max(0, ms - offsetMs), text));
        }
        lines.sort(java.util.Comparator.comparingLong(Line::atMs));
        return lines;
    }
}
