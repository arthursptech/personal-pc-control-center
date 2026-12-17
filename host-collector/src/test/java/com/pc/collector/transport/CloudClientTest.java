package com.pc.collector.transport;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.pc.collector.buffer.DiskQueue;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CloudClientTest {
    @TempDir Path directory;

    private record Request(String method, String apiKey, String encoding, JsonNode body) {}

    @Test
    void failedUploadRetriesSameUuidBeforeReplayingNewerBatches() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var requests = new LinkedBlockingQueue<Request>();
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        server.createContext("/api/v1/telemetry/ingest/batch", exchange -> {
            try (exchange; var body = new GZIPInputStream(exchange.getRequestBody())) {
                requests.add(new Request(exchange.getRequestMethod(),
                        exchange.getRequestHeaders().getFirst("X-API-Key"),
                        exchange.getRequestHeaders().getFirst("Content-Encoding"), mapper.readTree(body)));
                exchange.sendResponseHeaders(attempts.incrementAndGet() == 1 ? 503 : 204, -1);
            }
        });
        server.start();
        try (var queue = new DiskQueue(directory.resolve("queue.db"), 64 * 1024)) {
            UUID first = UUID.randomUUID();
            UUID second = UUID.randomUUID();
            for (UUID id : List.of(first, second)) {
                queue.append(CloudClient.gzip(mapper, Map.of("batchId", id, "activeDriver",
                        Map.of("adrenalinVer", "26.12.1", "driverBuild", "32.0.1"),
                        "samples", List.of(Map.of("recordedAt", "2026-12-16T20:00:00Z")))));
            }
            var cloud = new CloudClient(URI.create("http://127.0.0.1:" + server.getAddress().getPort()), "test-key");
            Thread upload = Thread.startVirtualThread(() -> cloud.upload(queue));
            try {
                for (UUID expected : List.of(first, first, second)) {
                    Request request = requests.poll(5, TimeUnit.SECONDS);
                    assertNotNull(request);
                    assertEquals("POST", request.method());
                    assertEquals("test-key", request.apiKey());
                    assertEquals("gzip", request.encoding());
                    assertEquals(expected.toString(), request.body().path("batchId").asText());
                    assertEquals("26.12.1", request.body().at("/activeDriver/adrenalinVer").asText());
                    assertTrue(request.body().path("samples").isArray());
                }
                assertTimeoutPreemptively(Duration.ofSeconds(2), () -> {
                    while (queue.head() != null) {
                        Thread.sleep(20);
                    }
                });
            } finally {
                upload.interrupt();
                upload.join(Duration.ofSeconds(2));
            }
        } finally {
            server.stop(0);
        }
    }
}
