package dev.newpipemusic.extractor;

import org.schabi.newpipe.extractor.downloader.Downloader;
import org.schabi.newpipe.extractor.downloader.Request;
import org.schabi.newpipe.extractor.downloader.Response;
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException;
import org.schabi.newpipe.extractor.localization.Localization;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Minimal NewPipe {@link Downloader} backed by java.net.http (no extra HTTP
 * library needed). Follows the same contract as the OkHttp downloader in the
 * NewPipe app / extractor examples.
 */
public class HttpDownloader extends Downloader {
    private static final String USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private final Map<String, String> cookies = new ConcurrentHashMap<>();

    private final HttpClient client = HttpClient.newBuilder()
            .followRedirects(HttpClient.Redirect.NORMAL)
            .connectTimeout(Duration.ofSeconds(20))
            .build();

    @Override
    public Response execute(Request request) throws IOException, ReCaptchaException {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(URI.create(request.url()))
                .timeout(Duration.ofSeconds(30))
                .header("User-Agent", USER_AGENT);

        Localization localization = request.localization();
        if (localization != null) {
            builder.header("Accept-Language", localization.getLocalizationCode());
        }
        for (Map.Entry<String, List<String>> header : request.headers().entrySet()) {
            for (String value : header.getValue()) {
                try {
                    builder.header(header.getKey(), value);
                } catch (IllegalArgumentException ignored) {
                    // Restricted headers (Host, Content-Length, ...) are set by HttpClient itself.
                }
            }
        }

        String host = URI.create(request.url()).getHost();
        String cookie = host == null ? null : cookies.get(host);
        if (cookie != null && !cookie.isBlank()) {
            builder.header("Cookie", cookie);
        }

        byte[] data = request.dataToSend();
        HttpRequest.BodyPublisher publisher = data == null
                ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofByteArray(data);
        builder.method(request.httpMethod(), publisher);

        HttpResponse<String> response;
        try {
            response = client.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IOException("Request interrupted", e);
        }

        // Merge into the jar by cookie name: replacing the whole jar with
        // only this response's cookies dropped cookies set by earlier
        // responses (e.g. consent/session cookies from a previous hop).
        if (host != null) {
            java.util.Map<String, String> jar = new java.util.LinkedHashMap<>();
            String existing = cookies.get(host);
            if (existing != null) {
                for (String pair : existing.split("; ")) {
                    int eq = pair.indexOf('=');
                    if (eq > 0) jar.put(pair.substring(0, eq), pair);
                }
            }
            for (String v : response.headers().allValues("set-cookie")) {
                String pair = v.split(";", 2)[0].trim();
                int eq = pair.indexOf('=');
                if (eq > 0) jar.put(pair.substring(0, eq), pair);
            }
            if (!jar.isEmpty()) cookies.put(host, String.join("; ", jar.values()));
        }

        String body = response.body();
        if (response.statusCode() == 429
                || (body != null && body.contains("class=\"g-recaptcha\""))) {
            throw new ReCaptchaException("reCAPTCHA challenge encountered", request.url());
        }
        return new Response(response.statusCode(), "", response.headers().map(),
                body, response.uri().toString());
    }
}
