package com.personalpc.controlcenter;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;
import java.util.zip.GZIPOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class TelemetryControllerTest {
    private static final String INGEST = "/api/v1/telemetry/ingest/batch";
    private static final String KEY = "test-key";
    private static final String BATCH_ID = "1bf5989c-af3a-4229-9b3b-06b82204d45e";
    private static final String BATCH = """
            {"batchId":"%s","activeDriver":{"adrenalinVer":"26.12.1","driverBuild":"1"},
             "samples":%s}
            """;

    private final ObjectMapper mapper = new ObjectMapper();
    private final TelemetryService telemetry = mock(TelemetryService.class);
    private MockMvc mvc;

    @BeforeEach
    void setup() {
        var controller = new TelemetryController(new BatchReader(mapper), telemetry, mock(HostStatusService.class), mock(LiveWebSocket.class));
        mvc = MockMvcBuilders.standaloneSetup(controller).addFilters(new ApiKeyFilter(new ApiKey(KEY))).build();
    }

    @Test
    void requiresApiKeyBeforeReadingTheBatch() throws Exception {
        mvc.perform(post(INGEST).contentType("application/json")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/v1/host/status").header("X-API-Key", "wrong")).andExpect(status().isUnauthorized());
        verifyNoInteractions(telemetry);
    }

    @Test
    void rejectsInvalidGzipAndNonGzipRequests() throws Exception {
        mvc.perform(post(INGEST).header("X-API-Key", KEY).contentType("application/json")
                        .header("Content-Encoding", "gzip").content("{}"))
                .andExpect(status().isBadRequest());
        mvc.perform(post(INGEST).header("X-API-Key", KEY).contentType("application/json").content("{}"))
                .andExpect(status().isUnsupportedMediaType());
        verifyNoInteractions(telemetry);
    }

    @Test
    void acceptsEmptyHeartbeats() throws Exception {
        when(telemetry.receive(any())).thenReturn(new TelemetryService.Receipt(false, 0));
        mvc.perform(post(INGEST).header("X-API-Key", KEY).contentType("application/json")
                        .header("Content-Encoding", "gzip").content(gzip(BATCH.formatted(BATCH_ID, "[]"))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedSamples").value(0));
        var batch = ArgumentCaptor.forClass(TelemetryBatch.class);
        verify(telemetry).receive(batch.capture());
        assertThat(batch.getValue().id()).isEqualTo(UUID.fromString(BATCH_ID));
        assertThat(batch.getValue().samples()).isEmpty();
    }

    @Test
    void acceptsIdleSamplesWithoutFrametimesAndSortsByRecordingTime() throws Exception {
        when(telemetry.receive(any())).thenReturn(new TelemetryService.Receipt(false, 2));
        String samples = """
                [
                  {"recordedAt":"2026-12-16T12:00:02Z","topProcesses":[],"gpu_temp_edge_c":60},
                  {"recordedAt":"2026-12-16T12:00:01Z","topProcesses":[],"gpu_temp_edge_c":57}
                ]
                """;
        mvc.perform(post(INGEST).header("X-API-Key", KEY).contentType("application/json")
                        .header("Content-Encoding", "gzip").content(gzip(BATCH.formatted(BATCH_ID, samples))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.acceptedSamples").value(2));
        var batch = ArgumentCaptor.forClass(TelemetryBatch.class);
        verify(telemetry).receive(batch.capture());
        assertThat(batch.getValue().samples()).extracting(TelemetryBatch.Sample::recordedAt)
                .containsExactly(Instant.parse("2026-12-16T12:00:01Z"), Instant.parse("2026-12-16T12:00:02Z"));
    }

    private static byte[] gzip(String input) throws IOException {
        var bytes = new ByteArrayOutputStream();
        try (var gzip = new GZIPOutputStream(bytes)) {
            gzip.write(input.getBytes(StandardCharsets.UTF_8));
        }
        return bytes.toByteArray();
    }
}
