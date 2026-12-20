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
                + "&artist_name=" + enc(artist);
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
        List<Line> synced = parse(extract(json, "syncedLyrics"));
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

    static List<Line> parse(String lrc) {
        List<Line> lines = new ArrayList<>();
        for (String raw : lrc.split("\n")) {
            Matcher m = LRC.matcher(raw.trim());
            if (m.matches()) {
                long ms = Long.parseLong(m.group(1)) * 60_000
                        + Long.parseLong(m.group(2)) * 1000
                        + (m.group(3) == null ? 0
                                : Long.parseLong((m.group(3) + "00").substring(0, 3)));
                String text = m.group(4).trim();
                if (!text.isEmpty()) lines.add(new Line(ms, text));
            }
        }
        lines.sort(java.util.Comparator.comparingLong(Line::atMs));
        return lines;
    }
}
