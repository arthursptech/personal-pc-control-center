package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
final class ProcessMonitor {
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    private final Anomalies anomalies;

    private final Preferences settings;

    ProcessMonitor(JdbcTemplate jdbc, ObjectMapper mapper, Anomalies anomalies, Preferences settings) {
        this.settings = settings;
        this.jdbc = jdbc;
        this.mapper = mapper;
        this.anomalies = anomalies;
    }

    Window load(Instant before) {
        List<Observation> history = jdbc.query("""
                SELECT recorded_at, top_processes::text, tracking_game,
                       cpu_max_core_util_pct, cpu_boost_clock_mhz, cpu_temp_c,
                       gpu_util_pct, gpu_core_clock_mhz, gpu_temp_c, gpu_hotspot_c
                FROM telemetry_samples WHERE recorded_at >= ? AND recorded_at < ?
                ORDER BY recorded_at
                """, (row, index) -> {
                    try {
                        return new Observation(SqlRows.instant(row, 1), mapper.readTree(row.getString(2)),
                                row.getBoolean(3),
                                new Chip(row.getObject(4, Double.class), row.getObject(5, Double.class),
                                        hot(row.getObject(6, Double.class), 88)),
                                new Chip(row.getObject(7, Double.class), row.getObject(8, Double.class),
                                        hot(row.getObject(9, Double.class), 85) || hot(row.getObject(10, Double.class), 100)));
                    } catch (IOException e) {
                        throw new SQLException("Invalid stored process observation", e);
                    }
                }, SqlRows.timestamp(before.minusSeconds(62)), SqlRows.timestamp(before));
        return new Window(history, settings.limits());
    }

    void observe(Window window, TelemetryBatch.Sample sample, Long sessionId, boolean gaming) {
        Instant now = sample.recordedAt();
        JsonNode processes = sample.data().path("topProcesses");
        var cpu = new Chip(sample.number("cpu_max_core_util_pct"), sample.number("cpu_boost_clock_mhz"),
                hot(sample.number("cpu_temp_tctl_c"), 88));
        var gpu = new Chip(sample.number("gpu_util_pct"), sample.number("gpu_core_clock_mhz"),
                hot(sample.number("gpu_temp_edge_c"), 85) || hot(sample.number("gpu_temp_hotspot_c"), 100));
        window.add(new Observation(now, processes, gaming, cpu, gpu));
        if (cpu.hot || gpu.hot) {
            for (var signal : window.throttling()) {
                anomalies.record(signal.type(), "WARNING", now, sessionId, null, signal.message(), signal.details(), true);
            }
        }
        long gamePid = sample.game() == null ? -1 : sample.game().pid();
        for (JsonNode process : processes) {
            if (process.path("pid").longValue() != gamePid) {
                for (var signal : window.signals(process)) {
                    anomalies.record(signal.type(), "WARNING", now, sessionId, process, signal.message(),
                            signal.details(), true);
                }
            }
        }

        var thermal = new LinkedHashMap<String, Double>();
        above(thermal, "cpuTempC", sample.number("cpu_temp_tctl_c"), window.limits.cpu());
        above(thermal, "gpuTempC", sample.number("gpu_temp_edge_c"), window.limits.gpu());
        above(thermal, "gpuHotspotC", sample.number("gpu_temp_hotspot_c"), window.limits.hotspot());
        if (!thermal.isEmpty()) {
            anomalies.record("THERMAL", "CRITICAL", now, sessionId, null,
                    "CPU or GPU temperature exceeded its threshold", thermal, true);
        }
    }

    private static void above(Map<String, Double> values, String field, Double value, double limit) {
        if (value != null && value > limit) {
            values.put(field, value);
        }
    }

    private static boolean hot(Double value, int threshold) { return value != null && value >= threshold; }

    record Chip(Double load, Double clock, boolean hot) {}
    record Observation(Instant time, JsonNode processes, boolean gaming, Chip cpu, Chip gpu) {
        Observation(Instant time, JsonNode processes, boolean gaming) {
            this(time, processes, gaming, null, null);
        }
    }

    record Signal(String type, String message, Map<String, Double> details) {}

    static final class Window {
        private final ArrayDeque<Observation> history;

        private final Preferences.Limits limits;

        Window(List<Observation> history) {
            this(history, new Preferences.Limits(90, 85, 100));
        }

        Window(List<Observation> history, Preferences.Limits limits) {
            this.limits = limits;
            this.history = new ArrayDeque<>(history);
        }

        void add(Observation observation) {
            Instant floor = observation.time().minusSeconds(62);
            while (!history.isEmpty() && history.getFirst().time().isBefore(floor)) {
                history.removeFirst();
            }
            history.addLast(observation);
        }

        List<Signal> throttling() {
            var signals = new java.util.ArrayList<Signal>();
            checkChip("CPU", Observation::cpu, signals);
            checkChip("GPU", Observation::gpu, signals);
            return signals;
        }

        // Five consecutive hot readings must all be below a prior loaded baseline.
        private void checkChip(String name, java.util.function.Function<Observation, Chip> sensor, List<Signal> out) {
            var iterator = history.descendingIterator();
            Instant now = history.getLast().time(), previous = now;
            double maxHot = 0, baseline = 0;
            int n = 0;
            while (iterator.hasNext() && n < 15) {
                var point = iterator.next();
                var chip = sensor.apply(point);
                if (chip == null || chip.load == null || chip.load < 85 || chip.clock == null || chip.clock <= 0
                        || point.time().isBefore(previous.minusSeconds(2))) return;
                previous = point.time();
                if (n < 5) {
                    if (!chip.hot || (n == 4 && previous.isAfter(now.minusMillis(3500)))) return;
                    maxHot = Math.max(maxHot, chip.clock);
                } else baseline += chip.clock;
                n++;
            }
            baseline /= 10;
            if (n == 15 && maxHot <= baseline * .85) {
                out.add(new Signal(name + "_THROTTLE", "Possible " + name + " thermal throttling under load",
                        Map.of("baselineMhz", baseline, "hotMhz", maxHot)));
            }
        }

        List<Signal> signals(JsonNode latest) {
            var current = history.getLast();
            Instant floor = current.time().minusSeconds(30);
            Instant growthCutoff = current.time().minusSeconds(59);
            long pid = latest.path("pid").longValue();
            String name = latest.path("name").asText();
            var cpu = new Average();
            var ram = new Average();
            var gpu = new Average();
            var vram = new Average();
            JsonNode growthBaseline = null;
            for (var observation : history) {
                var process = find(observation.processes(), pid, name);
                if (process == null) {
                    continue;
                }
                if (!observation.time().isAfter(growthCutoff) && process.path("ramMb").isNumber()) {
                    growthBaseline = process;
                }
                if (observation.time().isBefore(floor)) {
                    continue;
                }
                ram.add(process.path("ramMb"), observation.time());
                if (observation.gaming() == current.gaming()) {
                    cpu.add(process.path("cpuPct"), observation.time());
                    gpu.add(process.path("gpuPct"), observation.time());
                    vram.add(process.path("vramMb"), observation.time());
                }
            }

            var result = new java.util.ArrayList<Signal>();
            double cpuThreshold = current.gaming() ? 15 : 45;
            if (cpu.exceeds(current.time(), cpuThreshold)) {
                result.add(new Signal("CPU_SPIKE", name + " sustained high CPU use",
                        Map.of("cpuPct", cpu.value(), "thresholdPct", cpuThreshold, "peakCpuPct", cpu.peak, "durationSeconds", 30d)));
            }
            double growth = growthBaseline != null && latest.path("ramMb").isNumber()
                    ? latest.path("ramMb").doubleValue() - growthBaseline.path("ramMb").doubleValue() : 0;
            if (ram.exceeds(current.time(), 3072) || growth > 250) {
                result.add(new Signal("RAM_LEAK", name + " used unusually high or increasing RAM",
                        Map.of("ramMb", latest.path("ramMb").asDouble(), "growthMb", growth, "peakRamMb", ram.peak, "durationSeconds", growth > 250 ? 60d : 30d)));
            }
            if (current.gaming() && (gpu.exceeds(current.time(), 10) || vram.exceeds(current.time(), 1024))) {
                result.add(new Signal("GPU_BACKGROUND", name + " competed for GPU resources during gameplay",
                        Map.of("gpuPct", gpu.value(), "vramMb", vram.value(), "peakGpuPct", gpu.peak, "durationSeconds", 30d)));
            }
            return result;
        }

        private static JsonNode find(JsonNode processes, long pid, String name) {
            for (JsonNode process : processes) {
                if (process.path("pid").longValue() == pid && name.equalsIgnoreCase(process.path("name").asText())) {
                    return process;
                }
            }
            return null;
        }
    }

    private static final class Average {
        private Instant first;
        private Instant last;
        private double peak;
        private double sum;
        private int count;

        void add(JsonNode value, Instant time) {
            if (value.isNumber()) {
                if (first == null || time.isAfter(last.plusSeconds(5))) {
                    first = time;
                    peak = 0;
                    sum = 0;
                    count = 0;
                }
                last = time;
                peak = Math.max(peak, value.doubleValue());
                sum += value.doubleValue();
                count++;
            }
        }

        double value() {
            return count == 0 ? 0 : sum / count;
        }

        boolean exceeds(Instant now, double threshold) {
            return first != null && !first.isAfter(now.minusSeconds(29)) && now.equals(last) && value() > threshold;
        }
    }
}
