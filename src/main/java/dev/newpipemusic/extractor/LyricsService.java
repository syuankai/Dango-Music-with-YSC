package dev.newpipemusic.extractor;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
* Synced lyrics from LRCLIB (lrclib.net, free, no API key).
* Returns timestamped lines parsed from LRC format; empty list if not found.
*/
public final class LyricsService {
public record Line(long atMs, String text) {}

private static final Pattern LRC = Pattern.compile("\\[(\\d+):(\\d+)(?:\\.(\\d+))?](.*)");
private static final HttpClient HTTP = HttpClient.newBuilder()
.connectTimeout(Duration.ofSeconds(5)).build();

private LyricsService() {}

public static CompletableFuture<List<Line>> fetch(String title, String artist) {
String cleanTitle = clean(title);
String url = "https://lrclib.net/api/get?track_name="
+ URLEncoder.encode(cleanTitle, StandardCharsets.UTF_8)
+ "&artist_name=" + URLEncoder.encode(artist == null? "": artist, StandardCharsets.UTF_8);
HttpRequest request = HttpRequest.newBuilder(URI.create(url))
.header("User-Agent", "miusplayer (Minecraft mod)")
.timeout(Duration.ofSeconds(8)).GET().build();
return HTTP.sendAsync(request, HttpResponse.BodyHandlers.ofString())
.thenApply(response -> response.statusCode() == 200
? parse(extractSynced(response.body())): List.<Line>of())
.exceptionally(e -> List.of());
}

/** Strip common YouTube title noise: (Official Video), [MV], feat. etc. */
static String clean(String title) {
if (title == null) return "";
return title.replaceAll("[\\(\\[]", "")
.replaceAll("(?i)\\b(official|music video|mv|lyrics?|audio|hd|4k)\\b", "")
.replaceAll("\\s+", " ").trim();
}

private static String extractSynced(String json) {
String key = "\"syncedLyrics\":\"";
int start = json.indexOf(key);
if (start < 0) return "";
StringBuilder out = new StringBuilder();
for (int i = start + key.length(); i < json.length(); i++) {
char c = json.charAt(i);
if (c == '\\' && i + 1 < json.length()) {
char next = json.charAt(++i);
out.append(next == 'n'? '\n': next);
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
for (String raw: lrc.split("\n")) {
Matcher m = LRC.matcher(raw.trim());
if (m.matches()) {
long ms = Long.parseLong(m.group(1)) * 60_000
+ Long.parseLong(m.group(2)) * 1000
+ (m.group(3) == null? 0
: Long.parseLong((m.group(3) + "00").substring(0, 3)));
String text = m.group(4).trim();
if (!text.isEmpty()) lines.add(new Line(ms, text));
}
}
lines.sort(java.util.Comparator.comparingLong(Line::atMs));
return lines;
}
}
