package com.personalpc.controlcenter;

import java.time.Instant;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class SessionReportsTest {
    @Test
    void weightsAverageFpsAndLowFpsChanges() {
        var baseline = new SessionReports.Performance(1, 1, 100.0, 80.0);
        var newSession = new SessionReports.Performance(2, 2, 120.0, 72.0);
        assertThat(SessionReports.delta(newSession, baseline)).isCloseTo(9.5, within(0.001));
    }

    @Test
    void missingFrametimeMetricsStillAllowFpsComparison() {
        var baseline = new SessionReports.Performance(1, 1, 100.0, null);
        var newSession = new SessionReports.Performance(2, 1, 75.0, null);
        assertThat(SessionReports.delta(newSession, baseline)).isCloseTo(-25.0, within(0.001));
    }

    @Test
    void phaseThresholdsUseExactElapsedTime() {
        var startedAt = Instant.parse("2026-12-16T12:00:00Z");
        assertThat(TelemetryService.elapsed(startedAt, startedAt.plusMillis(14_999), TelemetryService.WARMUP_SECONDS))
                .isFalse();
        assertThat(TelemetryService.elapsed(startedAt, startedAt.plusSeconds(15), TelemetryService.WARMUP_SECONDS))
                .isTrue();
        assertThat(TelemetryService.elapsed(startedAt, startedAt.plusMillis(9_999), TelemetryService.COOLDOWN_SECONDS))
                .isFalse();
        assertThat(TelemetryService.elapsed(startedAt, startedAt.plusSeconds(10), TelemetryService.COOLDOWN_SECONDS))
                .isTrue();
    }
}
