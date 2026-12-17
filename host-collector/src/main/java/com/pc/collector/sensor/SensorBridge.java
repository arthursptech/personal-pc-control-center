package com.pc.collector.sensor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

public final class SensorBridge implements AutoCloseable {
    public static final List<String> FIELDS = List.of(
            "cpu_temp_tctl_c", "cpu_util_pct", "cpu_max_core_util_pct", "cpu_boost_clock_mhz", "cpu_package_power_w",
            "gpu_temp_edge_c", "gpu_temp_hotspot_c", "gpu_util_pct", "gpu_vram_used_mb", "gpu_vram_total_mb",
            "gpu_core_clock_mhz", "gpu_mem_clock_mhz", "gpu_board_power_w", "gpu_fan_rpm", "ram_used_mb", "ram_total_mb");
    private static final HttpRequest REQUEST = HttpRequest.newBuilder(URI.create("http://127.0.0.1:9185/sensors"))
            .timeout(Duration.ofMillis(650)).GET().build();
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofMillis(300)).build();
    private final Path executable;
    private Process process;
    private long lastStart;

    public SensorBridge(Path executable) {
        this.executable = executable;
    }

    public JsonNode poll(ObjectMapper mapper) throws IOException, InterruptedException {
        long now = System.nanoTime();
        if (process == null || !process.isAlive()) {
            if (lastStart == 0 || now - lastStart >= TimeUnit.SECONDS.toNanos(5)) {
                lastStart = now;
                process = new ProcessBuilder(executable.toString()).inheritIO().start();
            } else {
                throw new IOException("Sensor bridge is waiting to restart");
            }
        }
        var response = client.send(REQUEST, HttpResponse.BodyHandlers.ofByteArray());
        if (response.statusCode() != 200) {
            throw new IOException("Sensor bridge returned HTTP " + response.statusCode());
        }
        var snapshot = mapper.readTree(response.body());
        if (snapshot == null || !snapshot.isObject()) {
            throw new IOException("Invalid bridge snapshot");
        }
        return snapshot;
    }

    @Override
    public void close() {
        if (process != null) {
            process.destroy();
        }
    }
}
