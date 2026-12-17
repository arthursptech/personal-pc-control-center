package com.personalpc.controlcenter;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.zip.GZIPInputStream;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class BatchReader {
    private static final int MAX_BYTES = 8 * 1024 * 1024;
    private final ObjectMapper mapper;

    BatchReader(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    JsonNode read(HttpServletRequest request) {
        String encoding = request.getHeader("Content-Encoding");
        if (!"gzip".equalsIgnoreCase(encoding)) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "Content-Encoding must be gzip");
        }
        try (var input = new GZIPInputStream(request.getInputStream())) {
            byte[] json = input.readNBytes(MAX_BYTES + 1);
            if (json.length > MAX_BYTES) {
                throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "Telemetry batch exceeds 8 MiB");
            }
            return mapper.reader()
                    .with(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
                    .with(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
                    .readTree(json);
        } catch (IOException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Invalid gzip or JSON payload", e);
        }
    }
}
