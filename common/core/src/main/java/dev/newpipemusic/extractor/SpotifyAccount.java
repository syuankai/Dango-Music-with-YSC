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
        String next = id == null ? "" : id.trim();
        if (!next.equals(clientId)) {
            // Refresh tokens are bound to the app that issued them; keeping
            // the old one made isLoggedIn() lie and every refresh fail.
            // (LoginDialog re-saves the same id before authorize/exchange:
            // that path keeps the token.)
            refreshToken = "";
            accessToken = "";
            accessTokenExpiry = 0;
            myId = "";
            profileName = "";
            profileAvatar = "";
            profileTried = false;
        }
        clientId = next;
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
        myId = "";
        profileName = "";
        profileAvatar = "";
        profileTried = false;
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
                    + "&scope=" + enc("playlist-read-private playlist-read-collaborative user-library-read user-library-modify playlist-modify-public playlist-modify-private")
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
                if (code == null || code.isBlank()) throw new RuntimeException("Spotify 登入失敗：沒有授權碼");
                if (clientId.isBlank()) reload();
                if (clientId.isBlank() || codeVerifier.isBlank()) {
                    throw new RuntimeException("Spotify 登入失敗：請先開啟授權頁再貼回跳轉網址");
                }
                String extracted = code.trim();
                var codeMatcher = CODE_PATTERN.matcher(extracted);
                if (codeMatcher.find()) {
                    extracted = java.net.URLDecoder.decode(codeMatcher.group(1), StandardCharsets.UTF_8);
                }
                String verifier = codeVerifier;
                codeVerifier = ""; // PKCE verifier is single-use
                String body = "grant_type=authorization_code&code=" + enc(extracted)
                        + "&redirect_uri=" + enc(REDIRECT_URI)
                        + "&client_id=" + enc(clientId)
                        + "&code_verifier=" + enc(verifier);
                String json = postForm("https://accounts.spotify.com/api/token", body);
                String access = jsonField(json, "access_token");
                String refresh = jsonField(json, "refresh_token");
                if (access.isBlank()) {
                    String detail = jsonField(json, "error_description");
                    throw new RuntimeException("Spotify 登入失敗（code 可能已過期）"
                            + (detail.isBlank() ? "" : "：" + detail));
                }
                accessToken = access;
                myId = "";
                profileName = "";
                profileAvatar = "";
                profileTried = false;
                accessTokenExpiry = System.currentTimeMillis() + expiresInMs(json);
                me.sorihiko.dango.DangoLogger.info(
                        "Spotify login ok, refresh token {}", refresh.isBlank() ? "missing" : "saved");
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
        } catch (Exception e) {
            me.sorihiko.dango.DangoLogger.warn("Spotify config save failed ({}): {}",
                    configFile().toAbsolutePath(), e.toString());
        }
    }

    // Synchronized: profile/playlists/search refresh concurrently, and
    // unsynchronized refreshes raced on refreshToken rotation + save(),
    // occasionally persisting a superseded refresh token.
    private static synchronized String validAccessToken() throws Exception {
        if (!accessToken.isBlank() && System.currentTimeMillis() < accessTokenExpiry) {
            return accessToken;
        }
        if (clientId.isBlank()) reload();
        if (refreshToken.isBlank()) throw new RuntimeException("Spotify 尚未登入");
        String body = "grant_type=refresh_token&refresh_token=" + enc(refreshToken)
                + "&client_id=" + enc(clientId);
        String json = postForm("https://accounts.spotify.com/api/token", body);
        String access = jsonField(json, "access_token");
        if (access.isBlank()) {
            String detail = jsonField(json, "error_description");
            throw new RuntimeException("Spotify token 更新失敗，請重新登入"
                    + (detail.isBlank() ? "" : "：" + detail));
        }
        accessToken = access;
        String refresh = jsonField(json, "refresh_token");
        if (!refresh.isBlank()) { refreshToken = refresh; save(); }
        accessTokenExpiry = System.currentTimeMillis() + expiresInMs(json);
        return accessToken;
    }

    /** expires_in (seconds) minus a safety margin; default ~1 h. */
    private static long expiresInMs(String json) {
        var m = java.util.regex.Pattern.compile("\"expires_in\":(\\d+)").matcher(json);
        if (m.find()) {
            try {
                long sec = Long.parseLong(m.group(1));
                if (sec > 120) return (sec - 60) * 1000L;
            } catch (NumberFormatException ignored) {}
        }
        return 3_500_000L;
    }

    private static boolean validId(String id) {
        return id != null && id.matches("[A-Za-z0-9]+");
    }

    private static volatile String myId = "";
    private static volatile String profileName = "";
    private static volatile String profileAvatar = "";
    private static volatile boolean profileTried = false;

    public static String profileName() { ensureProfile(); return profileName; }
    public static String profileAvatar() { ensureProfile(); return profileAvatar; }

    /** Fetch /me display name + avatar once (async, non-blocking for UI). */
    public static void ensureProfile() {
        if (profileTried || !isLoggedIn()) return;
        profileTried = true;
        final String tokenAtStart = refreshToken;
        CompletableFuture.runAsync(() -> {
            try {
                String json = getApi("https://api.spotify.com/v1/me");
                if (!tokenAtStart.equals(refreshToken)) return;
                var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                if (root.has("id") && !root.get("id").isJsonNull()) myId = root.get("id").getAsString();
                if (root.has("display_name") && !root.get("display_name").isJsonNull())
                    profileName = root.get("display_name").getAsString();
                var imgs = root.has("images") && root.get("images").isJsonArray()
                        ? root.getAsJsonArray("images") : null;
                if (imgs != null && imgs.size() > 0) {
                    // smallest image is last; avatar slot is 24px, prefer it
                    var img = imgs.get(imgs.size() - 1).getAsJsonObject();
                    if (img.has("url")) profileAvatar = img.get("url").getAsString();
                }
                if (!tokenAtStart.equals(refreshToken)) return; // logged out / switched meanwhile
                me.sorihiko.dango.DangoLogger.info("Spotify profile: name={}, avatar={}",
                        profileName, profileAvatar.isBlank() ? "none" : "ok");
            } catch (Exception e) {
                profileTried = false; // retry next time UI asks
                me.sorihiko.dango.DangoLogger.warn("Spotify profile failed: {}", e.toString());
            }
        });
    }

    /** Current user's Spotify id (cached), "" if unknown. */
    private static String myId() {
        if (!myId.isBlank()) return myId;
        try {
            String json = getApi("https://api.spotify.com/v1/me");
            myId = jsonField(json, "id");
        } catch (Exception e) {
            me.sorihiko.dango.DangoLogger.warn("Spotify /me failed: {}", e.toString());
        }
        return myId;
    }

    /**
     * List the user's playlists as title + playlist-id hits.
     * uploader = "owned" for own playlists, else the owner's name.
     * (Gson parse: the old regex never matched playlists with a cover
     * image, because images:[{...}] contains a '}' between id and name.)
     */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> myPlaylists() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!isLoggedIn()) throw new RuntimeException("Spotify 尚未登入");
                String myIdValue = myId();
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                String url = "https://api.spotify.com/v1/me/playlists?limit=50";
                while (url != null && hits.size() < 200) {
                    String json = getApi(url);
                    var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                    var items = root.has("items") && root.get("items").isJsonArray()
                            ? root.getAsJsonArray("items") : null;
                    if (items == null) break;
                    for (var el : items) {
                        if (el == null || el.isJsonNull()) continue;
                        var pl = el.getAsJsonObject();
                        if (!pl.has("id") || pl.get("id").isJsonNull()) continue;
                        String name = pl.has("name") && !pl.get("name").isJsonNull()
                                ? pl.get("name").getAsString() : "(未命名)";
                        String cover = "";
                        try {
                            var imgs = pl.getAsJsonArray("images");
                            if (imgs != null && imgs.size() > 0 && !imgs.get(0).isJsonNull())
                                cover = imgs.get(0).getAsJsonObject().get("url").getAsString();
                        } catch (Exception ignored) {}
                        String owner = "Spotify";
                        try {
                            var ow = pl.getAsJsonObject("owner");
                            String ownerId = ow.has("id") && !ow.get("id").isJsonNull()
                                    ? ow.get("id").getAsString() : "";
                            owner = !myIdValue.isBlank() && myIdValue.equals(ownerId) ? "owned"
                                    : (ow.has("display_name") && !ow.get("display_name").isJsonNull()
                                            ? ow.get("display_name").getAsString() : "Spotify");
                        } catch (Exception ignored) {}
                        hits.add(new ExtractorService.SearchHit(name, owner,
                                pl.get("id").getAsString(), cover));
                    }
                    String next = jsonField(json, "next");
                    url = next.isBlank() || "null".equals(next) ? null : next;
                }
                me.sorihiko.dango.DangoLogger.info(
                        "Spotify playlists synced: {} (me={})", hits.size(), myIdValue.isBlank() ? "?" : "ok");
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 同步失敗：" + e.getMessage(), e); }
        });
    }

    /** Tracks of one playlist; playback matched to YouTube via title+artist query. */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> playlistTracks(String playlistId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!validId(playlistId)) throw new RuntimeException("Spotify 播放清單 ID 不正確");
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                String url = "https://api.spotify.com/v1/playlists/" + playlistId
                        + "/tracks?limit=100&fields=items(track(id,name,duration_ms,artists(name),album(images))),next";
                while (url != null && hits.size() < 200) {
                    String json = getApi(url);
                    var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                    var items = root.has("items") && root.get("items").isJsonArray()
                            ? root.getAsJsonArray("items") : null;
                    if (items == null) break;
                    for (var el : items) {
                        if (hits.size() >= 200) break;
                        if (el == null || !el.isJsonObject()) continue;
                        var trEl = el.getAsJsonObject().get("track");
                        if (trEl == null || trEl.isJsonNull() || !trEl.isJsonObject()) continue;
                        var tr = trEl.getAsJsonObject();
                        if (!tr.has("name") || tr.get("name").isJsonNull()) continue;
                        String name = tr.get("name").getAsString();
                        String artists = artistNames(tr);
                        String cover = "";
                        try {
                            var imgs = tr.getAsJsonObject("album").getAsJsonArray("images");
                            if (imgs != null && imgs.size() > 0) cover = imgs.get(0).getAsJsonObject().get("url").getAsString();
                        } catch (Exception ignored) {}
                        long dur = tr.has("duration_ms") && !tr.get("duration_ms").isJsonNull()
                                ? tr.get("duration_ms").getAsLong() / 1000 : 0;
                        String id = tr.has("id") && !tr.get("id").isJsonNull() ? tr.get("id").getAsString() : "";
                        hits.add(new ExtractorService.SearchHit(name, artists.toString(),
                                "spotify:" + id + "|" + name + " " + artists, cover, dur));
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

    /** Search tracks via Spotify Web API. Playback is matched to YouTube later. */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> searchTracks(String query) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!isLoggedIn()) throw new RuntimeException("Spotify 尚未登入，無法使用 Spotify 搜尋（點左上角登入）");
                String url = "https://api.spotify.com/v1/search?type=track&limit=20&q=" + enc(query);
                String json = getApi(url);
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                var tracksObj = root.has("tracks") && root.get("tracks").isJsonObject()
                        ? root.getAsJsonObject("tracks") : null;
                var items = tracksObj != null && tracksObj.has("items")
                        && tracksObj.get("items").isJsonArray()
                        ? tracksObj.getAsJsonArray("items") : null;
                if (items == null) return hits;
                for (var el : items) {
                    if (el == null || !el.isJsonObject()) continue;
                    var tr = el.getAsJsonObject();
                    if (!tr.has("name") || tr.get("name").isJsonNull()) continue;
                    String name = tr.get("name").getAsString();
                    String artists = artistNames(tr);
                    long durSec = tr.has("duration_ms") && !tr.get("duration_ms").isJsonNull()
                            ? tr.get("duration_ms").getAsLong() / 1000 : 0;
                    String cover = "";
                    try {
                        var imgs = tr.getAsJsonObject("album").getAsJsonArray("images");
                        if (imgs != null && imgs.size() > 0) cover = imgs.get(0).getAsJsonObject().get("url").getAsString();
                    } catch (Exception ignored) {}
                    // url field = YouTube match query, resolved on play
                    String id = tr.has("id") && !tr.get("id").isJsonNull() ? tr.get("id").getAsString() : "";
                    hits.add(new ExtractorService.SearchHit(name, artists.toString(),
                            "spotify:" + id + "|" + name + " " + artists, cover, durSec));
                }
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 搜尋失敗：" + e.getMessage(), e); }
        });
    }

    private static String artistNames(com.google.gson.JsonObject tr) {
        StringBuilder artists = new StringBuilder();
        try {
            if (tr.has("artists") && tr.get("artists").isJsonArray()) {
                for (var a : tr.getAsJsonArray("artists")) {
                    if (a == null || !a.isJsonObject()) continue;
                    var nameEl = a.getAsJsonObject().get("name");
                    if (nameEl == null || nameEl.isJsonNull()) continue;
                    if (artists.length() > 0) artists.append(", ");
                    artists.append(nameEl.getAsString());
                }
            }
        } catch (Exception ignored) {}
        return artists.toString();
    }

    private static String apiCall(String method, String url, String jsonBody) throws Exception {
        var b = HttpRequest.newBuilder(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + validAccessToken())
                .header("Accept", "application/json");
        if (jsonBody != null) b.header("Content-Type", "application/json");
        b.method(method, jsonBody == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(jsonBody));
        var request = b.build();
        var r = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (r.statusCode() == 401) {
            // Access token expired/revoked ahead of our cached expiry:
            // drop it, refresh, and retry once instead of failing every
            // call until the cached expiry passes.
            synchronized (SpotifyAccount.class) { accessToken = ""; accessTokenExpiry = 0; }
            var retry = HttpRequest.newBuilder(request.uri())
                    .timeout(java.time.Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + validAccessToken())
                    .header("Accept", "application/json");
            if (jsonBody != null) retry.header("Content-Type", "application/json");
            retry.method(method, jsonBody == null ? HttpRequest.BodyPublishers.noBody()
                    : HttpRequest.BodyPublishers.ofString(jsonBody));
            r = HTTP.send(retry.build(), HttpResponse.BodyHandlers.ofString());
        }
        if (r.statusCode() >= 400) throw new RuntimeException(apiError(r.statusCode(), r.body()));
        return r.body() == null ? "" : r.body();
    }

    public static CompletableFuture<Boolean> likedState(String trackId) {
        return CompletableFuture.supplyAsync(() -> {
            if (!validId(trackId) || !isLoggedIn()) return false;
            try {
                String j = getApi("https://api.spotify.com/v1/me/tracks/contains?ids=" + enc(trackId));
                return j.trim().startsWith("[true");
            } catch (Exception e) { return false; }
        });
    }

    public static CompletableFuture<Void> setLiked(String trackId, boolean like) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!validId(trackId)) throw new RuntimeException("這首歌沒有 Spotify ID");
                apiCall(like ? "PUT" : "DELETE",
                        "https://api.spotify.com/v1/me/tracks?ids=" + enc(trackId), null);
                return null;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 紅心失敗：" + e.getMessage(), e); }
        });
    }

    public static CompletableFuture<Void> addToPlaylist(String playlistId, String trackId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                // IDs go into a URL path and a JSON body verbatim: validate
                // instead of trusting nativeId (party tracks carry foreign IDs).
                if (!validId(trackId) || !validId(playlistId)) throw new RuntimeException("這首歌沒有 Spotify ID");
                apiCall("POST", "https://api.spotify.com/v1/playlists/" + playlistId + "/tracks",
                        "{\"uris\":[\"spotify:track:" + trackId + "\"]}");
                return null;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("加入 Spotify 播放清單失敗：" + e.getMessage(), e); }
        });
    }

    /** Saved albums as hits (title, artist, albumId, cover). */
    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> savedAlbums() {
        return CompletableFuture.supplyAsync(() -> {
            try {
                String json = getApi("https://api.spotify.com/v1/me/albums?limit=50");
                var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                var items = root.has("items") && root.get("items").isJsonArray()
                        ? root.getAsJsonArray("items") : null;
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                if (items == null) return hits;
                for (var el : items) {
                    if (el == null || !el.isJsonObject()) continue;
                    var al = el.getAsJsonObject().has("album")
                            && el.getAsJsonObject().get("album").isJsonObject()
                            ? el.getAsJsonObject().getAsJsonObject("album") : null;
                    if (al == null || !al.has("name") || al.get("name").isJsonNull()
                            || !al.has("id") || al.get("id").isJsonNull()) continue;
                    String cover = "";
                    var imgs = al.getAsJsonArray("images");
                    if (imgs != null && imgs.size()>0) cover = imgs.get(0).getAsJsonObject().get("url").getAsString();
                    String artist = "";
                    var ars = al.getAsJsonArray("artists");
                    if (ars != null && ars.size()>0) artist = ars.get(0).getAsJsonObject().get("name").getAsString();
                    hits.add(new ExtractorService.SearchHit(al.get("name").getAsString(), artist,
                            al.get("id").getAsString(), cover));
                }
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 收藏專輯讀取失敗：" + e.getMessage(), e); }
        });
    }

    public static CompletableFuture<java.util.List<ExtractorService.SearchHit>> albumTracks(String albumId) {
        return CompletableFuture.supplyAsync(() -> {
            try {
                if (!validId(albumId)) throw new RuntimeException("Spotify 專輯 ID 不正確");
                String json = getApi("https://api.spotify.com/v1/albums/" + albumId + "/tracks?limit=50");
                var root = new com.google.gson.JsonParser().parse(json).getAsJsonObject();
                var items = root.has("items") && root.get("items").isJsonArray()
                        ? root.getAsJsonArray("items") : null;
                java.util.List<ExtractorService.SearchHit> hits = new java.util.ArrayList<>();
                if (items == null) return hits;
                for (var el : items) {
                    if (el == null || !el.isJsonObject()) continue;
                    var tr = el.getAsJsonObject();
                    if (!tr.has("name") || tr.get("name").isJsonNull()) continue;
                    String name = tr.get("name").getAsString();
                    String artists = artistNames(tr);
                    long dur = tr.has("duration_ms") && !tr.get("duration_ms").isJsonNull()
                            ? tr.get("duration_ms").getAsLong() / 1000 : 0;
                    String id = tr.has("id") && !tr.get("id").isJsonNull() ? tr.get("id").getAsString() : "";
                    hits.add(new ExtractorService.SearchHit(name, artists.toString(),
                            "spotify:" + id + "|" + name + " " + artists, "", dur));
                }
                return hits;
            } catch (RuntimeException e) { throw e; }
            catch (Exception e) { throw new RuntimeException("Spotify 專輯讀取失敗：" + e.getMessage(), e); }
        });
    }

    private static String getApi(String url) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url))
                .timeout(java.time.Duration.ofSeconds(15))
                .header("Authorization", "Bearer " + validAccessToken())
                .header("Accept", "application/json").GET().build();
        var response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() == 401) {
            synchronized (SpotifyAccount.class) { accessToken = ""; accessTokenExpiry = 0; }
            var retry = HttpRequest.newBuilder(URI.create(url))
                    .timeout(java.time.Duration.ofSeconds(15))
                    .header("Authorization", "Bearer " + validAccessToken())
                    .header("Accept", "application/json").GET().build();
            response = HTTP.send(retry, HttpResponse.BodyHandlers.ofString());
        }
        if (response.statusCode() >= 400) {
            throw new RuntimeException(apiError(response.statusCode(), response.body()));
        }
        return response.body() == null ? "" : response.body();
    }

    /** "Spotify API 403: <message>" — message only, never tokens/URLs with codes. */
    private static String apiError(int status, String body) {
        String msg = jsonField(body == null ? "" : body, "message");
        me.sorihiko.dango.DangoLogger.warn("Spotify API {} {}", status, msg);
        return "Spotify API " + status + (msg.isBlank() ? "" : "：" + msg)
                + (status == 403 ? "（App 可能還在 Development Mode，需把帳號加進 User Management）" : "");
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
