package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

record TelemetryBatch(UUID id, Driver driver, List<Sample> samples) {
    static final List<String> SENSOR_FIELDS = List.of(
            "cpu_temp_tctl_c", "cpu_util_pct", "cpu_max_core_util_pct", "cpu_boost_clock_mhz",
            "cpu_package_power_w", "gpu_temp_edge_c", "gpu_temp_hotspot_c", "gpu_util_pct",
            "gpu_vram_used_mb", "gpu_vram_total_mb", "gpu_core_clock_mhz", "gpu_mem_clock_mhz",
            "gpu_board_power_w", "gpu_fan_rpm", "ram_used_mb", "ram_total_mb");
    record Driver(String adrenalinVer, String driverBuild) {}

    record Game(String title, String executableName, String installPath, long pid) {}

    record Sample(Instant recordedAt, Game game, JsonNode data) {
        Double number(String name) {
            JsonNode field = data.path(name);
            return field.isNumber() ? field.doubleValue() : null;
        }
    }

    static TelemetryBatch parse(JsonNode body) {
        require(body != null && body.isObject(), "Expected a JSON batch object");
        UUID id;
        try {
            String batchId = text(body, "batchId");
            id = UUID.fromString(batchId);
            require(id.toString().equalsIgnoreCase(batchId), "Invalid batchId");
        } catch (IllegalArgumentException e) {
            throw invalid("Invalid batchId");
        }
        var driver = body.path("activeDriver");
        var activeDriver = new Driver(text(driver, "adrenalinVer"), text(driver, "driverBuild"));
        var sampleNodes = body.path("samples");
        require(sampleNodes.isArray(), "samples must be an array");
        var samples = new ArrayList<Sample>(sampleNodes.size());
        for (JsonNode sample : sampleNodes) {
            samples.add(parseSample(sample));
        }
        samples.sort(Comparator.comparing(Sample::recordedAt));
        return new TelemetryBatch(id, activeDriver, List.copyOf(samples));
    }

    private static Sample parseSample(JsonNode node) {
        require(node.isObject(), "Each sample must be an object");
        Instant recordedAt;
        try {
            recordedAt = Instant.parse(text(node, "recordedAt")).truncatedTo(ChronoUnit.MICROS);
        } catch (DateTimeParseException e) {
            throw invalid("Invalid recordedAt");
        }
        require(recordedAt.isAfter(Instant.EPOCH) && recordedAt.isBefore(Instant.parse("9999-01-01T00:00:00Z")),
                "recordedAt is outside the supported range");

        Game game = null;
        var gameNode = node.path("game");
        if (!gameNode.isMissingNode() && !gameNode.isNull()) {
            require(gameNode.isObject(), "game must be an object");
            game = new Game(text(gameNode, "title"), text(gameNode, "executableName"),
                    optionalText(gameNode, "installPath"), pid(gameNode));
        }
        var processes = node.path("topProcesses");
        require(processes.isArray(), "topProcesses must be an array");
        for (JsonNode process : processes) {
            require(process.isObject(), "Each top process must be an object");
            text(process, "name");
            pid(process);
            optionalText(process, "path");
            for (String field : List.of("cpuPct", "ramMb", "gpuPct", "vramMb")) {
                validateNumber(process, field);
            }
        }
        var frameTimes = node.path("frameTimesMs");
        require(frameTimes.isArray() || (game == null && frameTimes.isMissingNode()),
                "frameTimesMs must be an array");
        for (JsonNode time : frameTimes) {
            require(time.isNumber() && Double.isFinite(time.doubleValue()) && time.doubleValue() > 0,
                    "frameTimesMs must contain positive numbers");
        }
        validateNumber(node, "current_fps");
        validateNumber(node, "frametime_p99_ms");
        SENSOR_FIELDS.forEach(field -> validateNumber(node, field));
        return new Sample(recordedAt, game, node);
    }

    private static long pid(JsonNode node) {
        JsonNode field = node.path("pid");
        require(field.isIntegralNumber() && field.canConvertToLong() && field.longValue() >= 0,
                "pid must be a nonnegative integer");
        return field.longValue();
    }

    private static String text(JsonNode node, String field) {
        String value = optionalText(node, field);
        require(value != null && !value.isBlank(), field + " must be a nonempty string");
        return value;
    }

    private static String optionalText(JsonNode node, String field) {
        JsonNode value = node.path(field);
        require(value.isMissingNode() || value.isNull() || value.isTextual(), field + " must be a string");
        return value.textValue();
    }

    private static void validateNumber(JsonNode node, String field) {
        JsonNode value = node.path(field);
        require(value.isMissingNode() || value.isNull() || (value.isNumber() && Double.isFinite(value.doubleValue())),
                field + " must be a finite number or null");
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw invalid(message);
        }
    }

    private static ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}
