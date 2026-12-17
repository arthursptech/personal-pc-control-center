package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class ProcessMonitorTest {
    private static final Instant START = Instant.parse("2026-12-16T12:00:00Z");
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void sustainedCpuIsDetectedForGamingButNotForIdle() {
        var process = process(25, 100);
        var game = new ProcessMonitor.Window(List.of());
        var idle = new ProcessMonitor.Window(List.of());
        for (int second = 0; second < 29; second++) {
            game.add(observation(second, process, true));
            idle.add(observation(second, process, false));
        }
        assertThat(game.signals(process)).isEmpty();
        game.add(observation(29, process, true));
        idle.add(observation(29, process, false));
        assertThat(game.signals(process)).extracting(ProcessMonitor.Signal::type).containsExactly("CPU_SPIKE");
        assertThat(idle.signals(process)).isEmpty();
    }

    @Test
    void restoredHistoryDetectsSixtySecondRamGrowth() {
        var prior = new ArrayList<ProcessMonitor.Observation>();
        for (int second = 0; second < 60; second++) {
            prior.add(observation(second, process(0, 100 + 5 * second), false));
        }
        var window = new ProcessMonitor.Window(prior);
        var current = process(0, 400);
        window.add(observation(60, current, false));
        assertThat(window.signals(current)).extracting(ProcessMonitor.Signal::type).containsExactly("RAM_LEAK");
    }

    @Test
    void aSamplingGapDoesNotCountAsSustainedActivity() {
        var process = process(60, 100);
        var window = new ProcessMonitor.Window(List.of(observation(0, process, true)));
        window.add(observation(30, process, true));
        assertThat(window.signals(process)).isEmpty();
    }

    private JsonNode process(double cpu, double ram) {
        return mapper.createObjectNode().put("pid", 42).put("name", "background.exe").put("cpuPct", cpu)
                .put("ramMb", ram).put("gpuPct", 0).put("vramMb", 0);
    }

    private ProcessMonitor.Observation observation(int second, JsonNode process, boolean gaming) {
        return new ProcessMonitor.Observation(START.plusSeconds(second), mapper.createArrayNode().add(process), gaming);
    }
}
