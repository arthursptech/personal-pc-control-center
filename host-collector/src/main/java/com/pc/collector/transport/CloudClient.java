package com.pc.collector.transport;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pc.collector.buffer.DiskQueue;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.SQLException;
import java.time.Duration;
import java.util.zip.GZIPOutputStream;

public final class CloudClient {
    private static final System.Logger LOG = System.getLogger(CloudClient.class.getName());
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    private final URI baseUrl;
    private final String apiKey;

    public CloudClient(URI baseUrl, String apiKey) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
    }

    public JsonNode games(ObjectMapper mapper) throws IOException, InterruptedException {
        var response = client.send(request("/api/v1/games").GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        requireSuccess(response);
        return mapper.readTree(response.body());
    }

    public void cover(long id, String image, ObjectMapper mapper) throws IOException, InterruptedException {
        byte[] json = mapper.writeValueAsBytes(java.util.Map.of("coverImage", image));
        var upload = request("/api/v1/games/" + id + "/steam-cover")
                .header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofByteArray(json)).build();
        requireSuccess(client.send(upload, HttpResponse.BodyHandlers.discarding()));
    }

    public JsonNode shutdownPoll(ObjectMapper mapper, JsonNode report, String key, UUID nonce)
            throws IOException, InterruptedException {
        try {
            var mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key.getBytes(StandardCharsets.UTF_8),"HmacSHA256"));
            byte[] data = mapper.writeValueAsBytes(report);
            mac.update("poll:".getBytes(StandardCharsets.UTF_8));
            var poll = request("/api/v1/shutdown/poll").timeout(Duration.ofSeconds(4))
                    .header("Content-Type","application/json")
                    .header("X-Agent-Mac", HexFormat.of().formatHex(mac.doFinal(data)))
                    .POST(HttpRequest.BodyPublishers.ofByteArray(data)).build();
            var response = client.send(poll,HttpResponse.BodyHandlers.ofByteArray());
            requireSuccess(response);
            mac.update(("reply:" + nonce + ":").getBytes(StandardCharsets.UTF_8));
            byte[] received = HexFormat.of().parseHex(response.headers().firstValue("X-Agent-Mac").orElse(""));
            if (!MessageDigest.isEqual(mac.doFinal(response.body()),received)) throw new IOException("Invalid response");
            return mapper.readTree(response.body());
        } catch (java.security.GeneralSecurityException e) { throw new IOException(e); }
    }

    public static byte[] gzip(ObjectMapper mapper, Object batch) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var stream = new GZIPOutputStream(bytes)) {
            mapper.writeValue(stream, batch);
        }
        return bytes.toByteArray();
    }

    public void upload(DiskQueue queue) {
        long backoffSeconds = 1;
        while (!Thread.currentThread().isInterrupted()) {
            try {
                var entry = queue.head();
                if (entry == null) {
                    Thread.sleep(250);
                    continue;
                }
                var request = request("/api/v1/telemetry/ingest/batch")
                        .header("Content-Type", "application/json")
                        .header("Content-Encoding", "gzip")
                        .POST(HttpRequest.BodyPublishers.ofByteArray(entry.gzip())).build();
                requireSuccess(client.send(request, HttpResponse.BodyHandlers.discarding()));
                queue.acknowledge(entry.sequence());
                backoffSeconds = 1;
            } catch (IOException | SQLException failure) {
                LOG.log(System.Logger.Level.WARNING, "Upload deferred ({0}); retry in {1}s",
                        failure.getMessage(), backoffSeconds);
                try {
                    Thread.sleep(Duration.ofSeconds(backoffSeconds));
                } catch (InterruptedException stopping) {
                    Thread.currentThread().interrupt();
                }
                backoffSeconds = Math.min(60, backoffSeconds * 2);
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(baseUrl.resolve(path)).timeout(Duration.ofSeconds(8))
                .header("X-API-Key", apiKey);
    }

    private static void requireSuccess(HttpResponse<?> response) throws IOException {
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw new IOException("Cloud API returned HTTP " + response.statusCode());
        }
    }
}
