package dev.newpipemusic.extractor;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Synced lyrics from LRCLIB (lrclib.net, free, no API key).
 * Tries several title/artist splits, then the search endpoint, then
 * falls back to plain lyrics spread evenly over the track duration.
 */
public final class LyricsService {
    public record Line(long atMs, String text) {}

    private static final Pattern LRC = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))?](.*)");
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build();

    private LyricsService() {}

    public static CompletableFuture<List<Line>> fetch(String title, String artist, long durationSeconds) {
        return CompletableFuture.supplyAsync(() -> {
            for (String[] attempt : attempts(title, artist)) {
                List<Line> lines = get(attempt[0], attempt[1], durationSeconds);
                if (!lines.isEmpty()) return lines;
            }
            List<Line> searched = search(clean(title), durationSeconds);
            if (!searched.isEmpty()) return searched;
            String[] parts = clean(title).split(" - ");
            if (parts.length > 1) return search(parts[parts.length - 1], durationSeconds);
            return List.of();
        });
    }

    /** Candidate (track, artist) pairs from messy YouTube titles. */
    static List<String[]> attempts(String title, String artist) {
        Set<String> seen = new LinkedHashSet<>();
        List<String[]> out = new ArrayList<>();
        String cleaned = clean(title);
        add(out, seen, cleaned, artist == null ? "" : artist);
        String[] parts = cleaned.split(" - ");
        if (parts.length >= 2) {
            add(out, seen, parts[parts.length - 1], parts[0]);
            add(out, seen, parts[0], parts[parts.length - 1]);
            if (parts.length >= 3) {
                add(out, seen, parts[1], parts[0]);
                add(out, seen, parts[parts.length - 1], parts[1]);
            }
        }
        return out;
    }

    private static void add(List<String[]> out, Set<String> seen, String track, String artist) {
        if (track == null || track.isBlank()) return;
        String key = track + "|" + artist;
        if (seen.add(key)) out.add(new String[]{track.trim(), artist == null ? "" : artist.trim()});
    }

    private static List<Line> get(String track, String artist, long durationSeconds) {
        String url = "https://lrclib.net/api/get?track_name=" + enc(track)
                + "&artist_name=" + enc(artist)
                + (durationSeconds > 0 ? "&duration=" + durationSeconds : "");
        return parseResponse(request(url), durationSeconds);
    }

    private static List<Line> search(String query, long durationSeconds) {
        if (query == null || query.isBlank()) return List.of();
        String body = request("https://lrclib.net/api/search?q=" + enc(query));
        // Response is a JSON array; parseResponse scans for the first synced/plain block.
        return parseResponse(body, durationSeconds);
    }

    private static String request(String url) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .header("User-Agent", "miusplayer (Minecraft mod)")
                    .timeout(Duration.ofSeconds(8)).GET().build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            return response.statusCode() == 200 ? response.body() : "";
        } catch (Exception e) {
            return "";
        }
    }

    private static List<Line> parseResponse(String json, long durationSeconds) {
        if (json == null || json.isEmpty()) return List.of();
        // Search returns many versions (live/remix/different intro). Picking
        // the first synced block is the main "lyrics don't line up" cause:
        // choose the candidate whose duration is closest to the track.
        List<Line> synced = bestSynced(json, durationSeconds);
        if (!synced.isEmpty()) return synced;
        String plain = extract(json, "plainLyrics");
        if (plain.isBlank() || durationSeconds <= 0) return List.of();
        List<String> texts = plain.lines().map(String::trim).filter(s -> !s.isEmpty()).toList();
        if (texts.isEmpty()) return List.of();
        List<Line> lines = new ArrayList<>();
        long step = durationSeconds * 1000 / texts.size();
        for (int i = 0; i < texts.size(); i++) lines.add(new Line(i * step, texts.get(i)));
        return lines;
    }

    private static final Pattern DURATION = Pattern.compile("\"duration\":([0-9.]+)");

    private static List<Line> bestSynced(String json, long durationSeconds) {
        List<Line> best = List.of();
        double bestDiff = Double.MAX_VALUE;
        int from = 0;
        while (true) {
            int start = json.indexOf("\"syncedLyrics\":\"", from);
            if (start < 0) break;
            // duration field precedes syncedLyrics in LRCLIB objects
            double dur = -1;
            Matcher dm = DURATION.matcher(json.substring(Math.max(0, start - 600), start));
            while (dm.find()) dur = Double.parseDouble(dm.group(1));
            List<Line> lines = parse(extractAt(json, start));
            if (!lines.isEmpty()) {
                double diff = (durationSeconds > 0 && dur > 0)
                        ? Math.abs(dur - durationSeconds) : 9999;
                if (diff < bestDiff) { bestDiff = diff; best = lines; }
                if (durationSeconds <= 0) break; // no reference: first is fine
            }
            from = start + 16;
        }
        // Reject a badly mismatched version (>15s off): its timestamps
        // belong to another recording and will drift all song.
        if (durationSeconds > 0 && bestDiff > 15 && bestDiff != 9999) return List.of();
        return best;
    }

    private static String extractAt(String json, int keyStart) {
        String key = "\"syncedLyrics\":\"";
        StringBuilder out = new StringBuilder();
        for (int i = keyStart + key.length(); i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                out.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    default -> next;
                });
            } else if (c == '"') break;
            else out.append(c);
        }
        return out.toString();
    }

    /** Strip common YouTube title noise: (Official Video), [MV], feat. etc. */
    static String clean(String title) {
        if (title == null) return "";
        return title.replaceAll("[\\(\\[][^)\\]]*[\\)\\]]", " ")
                .replaceAll("(?i)\\b(official|music video|mv|lyrics?|audio|hd|4k)\\b", "")
                .replaceAll("\\s+", " ").trim();
    }

    private static String enc(String s) {
        return URLEncoder.encode(s == null ? "" : s, StandardCharsets.UTF_8);
    }

    private static String extract(String json, String field) {
        String key = "\"" + field + "\":\"";
        int start = json.indexOf(key);
        if (start < 0) return "";
        StringBuilder out = new StringBuilder();
        for (int i = start + key.length(); i < json.length(); i++) {
            char c = json.charAt(i);
            if (c == '\\' && i + 1 < json.length()) {
                char next = json.charAt(++i);
                out.append(switch (next) {
                    case 'n' -> '\n';
                    case 't' -> '\t';
                    case 'r' -> '\r';
                    default -> next;
                });
            } else if (c == '"') {
                break;
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    private static final Pattern OFFSET = Pattern.compile("\\[offset:([+-]?\\d+)]");

    static List<Line> parse(String lrc) {
        // LRC [offset:+500] means show lyrics 500ms sooner.
        long offsetMs = 0;
        Matcher om = OFFSET.matcher(lrc);
        if (om.find()) offsetMs = Long.parseLong(om.group(1));
        List<Line> lines = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            Matcher m = LRC.matcher(raw.trim());
            if (m.matches()) {
                long ms = Long.parseLong(m.group(1)) * 60_000
                        + Long.parseLong(m.group(2)) * 1000
                        + (m.group(3) == null ? 0
                                : Long.parseLong((m.group(3) + "00").substring(0, 3)));
                String text = m.group(4).trim();
                if (!text.isEmpty()) lines.add(new Line(Math.max(0, ms - offsetMs), text));
            }
        }
        lines.sort(java.util.Comparator.comparingLong(Line::atMs));
        return lines;
    }
}
