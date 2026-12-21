package dev.newpipemusic.extractor;


import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;

/**
 * BETA: Spotify account login + playlist sync, Spotube-style.
 * Playback never comes from Spotify: we only read track metadata
 * (title + artists) from the Spotify Web API, then find the song on
 * YouTube for actual streaming.
 *
 * Login uses OAuth Authorization Code + PKCE with the user's own
 * Spotify app client id (config/newpipemusic-spotify.txt, lines:
 * client_id=..., refresh_token=...). The authorize URL is shown in
 * chat/status; after approving in a browser the user pastes the
 * redirect code back via /music spotify code <code>.
 * Tokens are credentials: never logged, never committed.
 */
public final class SpotifyAccount {
    private static volatile String clientId = "";
    private static volatile String refreshToken = "";
    private static volatile String accessToken = "";
    private static volatile long accessTokenExpiry;
    private static volatile String codeVerifier = "";
    private static final String REDIRECT_URI = "http://127.0.0.1:43821/callback";
    private static final HttpClient HTTP = HttpClient.newBuilder()
            .connectTimeout(java.time.Duration.ofSeconds(10))
            .followRedirects(HttpClient.Redirect.NORMAL).build();

    private static final java.util.regex.Pattern PLAYLIST_PATTERN =
            java.util.regex.Pattern.compile("\"id\":\"([A-Za-z0-9]+)\"[^}]*?\"name\":\"([^\"]+)\"");
    private static final java.util.regex.Pattern TRACK_PATTERN =
            java.util.regex.Pattern.compile("\"name\":\"([^\"]+)\",\"artists\":\\[\\{\"name\":\"([^\"]+)\"");
    private static final java.util.regex.Pattern COVER_PATTERN =
            java.util.regex.Pattern.compile("\"url\":\"(https://i\\.scdn\\.co/image/[^\"]+)\"");
    private static final java.util.regex.Pattern CODE_PATTERN =
            java.util.regex.Pattern.compile("[?&]code=([^&\\s]+)");

    private SpotifyAccount() {}

    public static Path configFile() {
        return java.nio.file.Path.of("config", "newpipemusic-spotify.txt");
    }

    public static synchronized String reload() {
        clientId = "";
        refreshToken = "";
        try {
            if (Files.exists(configFile())) {
                for (String line : Files.readAllLines(configFile())) {
                    line = line.trim();
                    if (line.startsWith("client_id=")) clientId = line.substring(10).trim();
                    if (line.startsWith("refresh_token=")) refreshToken = line.substring(14).trim();
                }
            }
        } catch (Exception ignored) {}
        if (clientId.isBlank()) {
            return "Spotify：未設定（把 client_id 寫到 config/newpipemusic-spotify.txt）";
        }
        return refreshToken.isBlank()
                ? "Spotify：已設定 client_id，尚未登入"
                : "Spotify：已登入";
    }

    /** Save the user's own Spotify app Client ID (from the login dialog). */
    public static synchronized void setClientId(String id) {
        clientId = id == null ? "" : id.trim();
        try {
            java.nio.file.Files.createDirectories(configFile().getParent());
        } catch (Exception ignored) {}
        save();
    }

    public static boolean hasClientId() {
        if (clientId.isBlank()) reload();
        return !clientId.isBlank();
    }

    /** Forget tokens, keep the Client ID. */
    public static synchronized void logout() {
        refreshToken = "";
        accessToken = "";
        accessTokenExpiry = 0;
        save();
    }

    public static boolean isLoggedIn() {
        if (clientId.isBlank()) reload();
        return !refreshToken.isBlank();
    }

    /** Build the PKCE authorize URL for the user to open in a browser. */
    public static String authorizeUrl() {
        if (clientId.isBlank()) reload();
        if (clientId.isBlank()) return "";
        byte[] random = new byte[48];
        new SecureRandom().nextBytes(random);
        codeVerifier = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256")
                    .digest(codeVerifier.getBytes(StandardCharsets.US_ASCII));
            String challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(hash);
            return "https://accounts.spotify.com/authorize?response_type=code"
                    + "&client_id=" + enc(clientId)
                    + "&scope=" + enc("playlist-read-private playlist-read-collaborative user-library-read")
                    + "&redirect_uri=" + enc(REDIRECT_URI)
                    + "&code_challenge_method=S256&code_challenge=" + challenge;
        } catch (Exception e) {
            return "";
        }
    }

    /** Exchange the pasted authorization code for tokens and persist refresh token. */
    public static CompletableFuture<String> exchangeCode(String code) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String extracted = code.trim();
                var codeMatcher = CODE_PATTERN.matcher(extracted);
                if (codeMatcher.find()) extracted = codeMatcher.group(1);
                String body = "grant_type=authorization_code&code=" + enc(extracted)
                        + "&redirect_uri=" + enc(REDIRECT_URI)
                        + "&client_id=" + enc(clientId)
                        + "&code_verifier=" + enc(codeVerifier);
                String json = postForm("https://accounts.spotify.com/api/token", body);
                String access = jsonField(json, "access_token");
                String refresh = jsonField(json, "refresh_token");
                if (access.isBlank()) throw new RuntimeException("Spotify 登入失敗（code 可能已過期）");
                accessToken = access;
                accessTokenExpiry = System.currentTimeMillis() + 3_500_000L;
                if (!refresh.isBlank()) {
                    refreshToken = refresh;
                    save();
                }
                return "Spotify 登入成功";
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 登入失敗：" + e.getMessage(), e); }
        });
    }

    private static synchronized void save() {
        try {
            java.nio.file.Files.createDirectories(configFile().getParent());
            Files.writeString(configFile(),
                    "client_id=" + clientId + "\nrefresh_token=" + refreshToken + "\n");
        } catch (Exception ignored) {}
    }

    private static String validAccessToken() throws Exception {
        if (!accessToken.isBlank() && System.currentTimeMillis() < accessTokenExpiry) {
            return accessToken;
        }
        if (refreshToken.isBlank()) throw new RuntimeException("Spotify 尚未登入");
        String body = "grant_type=refresh_token&refresh_token=" + enc(refreshToken)
                + "&client_id=" + enc(clientId);
        String json = postForm("https://accounts.spotify.com/api/token", body);
        accessToken = jsonField(json, "access_token");
        String refresh = jsonField(json, "refresh_token");
        if (!refresh.isBlank()) { refreshToken = refresh; save(); }
        accessTokenExpiry = System.currentTimeMillis() + 3_500_000L;
        if (accessToken.isBlank()) throw new RuntimeException("Spotify token 更新失敗，請重新登入");
        return accessToken;
    }

    /** List the user's playlists as title + playlist-id hits. */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> myPlaylists() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String json = getApi("https://api.spotify.com/v1/me/playlists?limit=50");
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                var m = PLAYLIST_PATTERN.matcher(json);
                java.util.Set<String> seen = new java.util.HashSet<>();
                while (m.find() && hits.size() < 50) {
                    if (seen.add(m.group(1))) {
                        hits.add(new ExtractorService.SearchHit(m.group(2), "Spotify", m.group(1)));
                    }
                }
                if (hits.isEmpty()) throw new RuntimeException("Spotify 帳號裡找不到播放清單");
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 同步失敗：" + e.getMessage(), e); }
        });
    }

    /** Tracks of one playlist as YouTube search queries (title + artist). */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> playlistTracks(String playlistId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                String url = "https://api.spotify.com/v1/playlists/" + playlistId
                        + "/tracks?limit=100&fields=items(track(name,artists(name),album(images))),next";
                while (url != null && hits.size() < 200) {
                    String json = getApi(url);
                    var m = java.util.regex.Pattern
                            .compile("\"name\":\"([^\"]+)\",\"artists\":\\[\\{\"name\":\"([^\"]+)\"")
                            .matcher(json);
                    while (m.find() && hits.size() < 200) {
                        // Album cover (first image after this track's artists)
                        String cover = "";
                        var img = COVER_PATTERN.matcher(json.substring(m.end()));
                        if (img.find()) cover = img.group(1);
                        hits.add(new ExtractorService.SearchHit(
                                m.group(1), m.group(2), m.group(1) + " " + m.group(2), cover));
                    }
                    String next = jsonField(json, "next");
                    url = next.isBlank() || "null".equals(next) ? null : next;
                }
                if (hits.isEmpty()) throw new RuntimeException("Spotify 播放清單是空的");
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 清單讀取失敗：" + e.getMessage(), e); }
        });
    }

    private static String getApi(String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + validAccessToken())
                .header("Accept", "application/json").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() >= 400) {
            throw new RuntimeException("Spotify API " + response.statusCode());
        }
        return response.body();
    }

    private static String postForm(String url, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString()).body();
    }

    private static String jsonField(String json, String field) {
        var m = java.util.regex.Pattern
                .compile("\"" + field + "\":\"([^\"]*)\"").matcher(json);
        return m.find() ? m.group(1) : "";
    }

    private static String enc(String s) {
        return URLEncoder.encode(s, StandardCharsets.UTF_8);
    }
}
