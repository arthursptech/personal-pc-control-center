package com.personalpc.controlcenter;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
class TelemetryController {
    private final BatchReader reader;
    private final TelemetryService telemetry;
    private final HostStatusService host;

    private final LiveWebSocket live;

    TelemetryController(BatchReader reader, TelemetryService telemetry, HostStatusService host, LiveWebSocket live) {
        this.live = live;
        this.reader = reader;
        this.telemetry = telemetry;
        this.host = host;
    }

    @PostMapping(path = "/telemetry/ingest/batch", consumes = MediaType.APPLICATION_JSON_VALUE)
    TelemetryService.Receipt receive(HttpServletRequest request) {
        var batch = TelemetryBatch.parse(reader.read(request));
        var receipt = telemetry.receive(batch);
        if (receipt.acceptedSamples() > 0) {
            live.received(batch);
        }
        return receipt;
    }

    @GetMapping("/host/status")
    HostStatusService.HostStatus status() {
        return host.status();
    }
}
