package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.StringJoiner;

/** Plain text for the lock screen. Keep user-provided names in the UTF-8 body. */
record NotificationText(String title, String body) {
    static NotificationText format(JsonNode payload) {
        if (payload.has("gameTitle") && payload.has("durationSeconds")) return session(payload);
        var details = payload.path("details");
        String process = payload.path("processName").asText("Background app");
        return switch (payload.path("anomalyType").asText()) {
            case "CPU_SPIKE" -> new NotificationText("High CPU usage",
                    process + " averaged " + rounded(details, "cpuPct") + "% CPU over 30s.");
            case "GPU_BACKGROUND" -> new NotificationText("Background GPU usage",
                    process + " · " + rounded(details, "gpuPct") + "% GPU · " + rounded(details, "vramMb") + " MB VRAM");
            case "RAM_LEAK" -> new NotificationText("High memory usage", process + " · "
                    + rounded(details, "ramMb") + " MB RAM" + (details.path("growthMb").asDouble() > 250
                    ? " · +" + rounded(details, "growthMb") + " MB in 1 min" : ""));
            case "THERMAL" -> temperatures(details);
            case "DRIVER_REGRESSION" -> new NotificationText("Performance drop",
                    "Down " + Math.round(Math.abs(details.path("deltaPct").asDouble())) + "% vs. the previous driver.");
            default -> new NotificationText("PC alert", payload.path("message").asText("See Alerts for details."));
        };
    }

    private static NotificationText session(JsonNode report) {
        long seconds = report.path("durationSeconds").asLong();
        long minutes = seconds / 60;
        String duration = minutes >= 60 ? minutes / 60 + "h " + minutes % 60 + "m"
                : minutes + "m " + seconds % 60 + "s";
        String game = report.path("gameTitle").asText("Game");
        var stats = new StringJoiner(" · ");
        if (report.path("averageFps").isNumber()) stats.add(rounded(report, "averageFps") + " FPS avg");
        if (report.path("onePercentLowFps").isNumber()) stats.add(rounded(report, "onePercentLowFps") + " FPS 1% low");
        int alerts = report.path("anomaliesDuringSession").asInt();
        if (alerts > 0) stats.add(alerts + (alerts == 1 ? " alert" : " alerts"));
        return new NotificationText("Session complete", game + " · " + duration
                + (stats.length() == 0 ? "" : "\n" + stats));
    }

    private static NotificationText temperatures(JsonNode details) {
        var values = new StringJoiner(" · ");
        if (details.hasNonNull("cpuTempC")) values.add("CPU " + rounded(details, "cpuTempC") + "°C");
        if (details.hasNonNull("gpuTempC")) values.add("GPU " + rounded(details, "gpuTempC") + "°C");
        if (details.hasNonNull("gpuHotspotC")) values.add("GPU hotspot " + rounded(details, "gpuHotspotC") + "°C");
        return new NotificationText("High temperature", values.setEmptyValue("Check hardware sensors.").toString());
    }

    private static long rounded(JsonNode values, String key) {
        return Math.round(values.path(key).asDouble());
    }
}
