package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class NotificationTextTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test void compactReportHandlesMissingFrames() {
        var report = mapper.createObjectNode().put("gameTitle", "Just Volleyball").put("durationSeconds", 379);
        assertEquals("Just Volleyball · 6m 19s", NotificationText.format(report).body());
        report.put("averageFps", 141.6).put("onePercentLowFps", 42.97);
        assertEquals("Just Volleyball · 6m 19s\n142 FPS avg · 43 FPS 1% low", NotificationText.format(report).body());
    }

    @Test void alertsShowOnlyRelevantReadings() {
        var event = mapper.createObjectNode().put("anomalyType", "THERMAL").put("executablePath", "private");
        event.putObject("details").put("gpuHotspotC", 104.1);
        assertEquals("GPU hotspot 104°C", NotificationText.format(event).body());
        event.put("anomalyType", "CPU_SPIKE").put("processName", "helper.exe");
        event.putObject("details").put("cpuPct", 25.3);
        assertEquals("helper.exe averaged 25% CPU over 30s.", NotificationText.format(event).body());
    }
}
