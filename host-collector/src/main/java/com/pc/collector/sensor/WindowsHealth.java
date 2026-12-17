package com.pc.collector.sensor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

public final class WindowsHealth {
    private WindowsHealth() {}

    public static JsonNode read(ObjectMapper mapper) throws Exception {
        String script;
        try (var resource = WindowsHealth.class.getResourceAsStream("/health.ps1")) {
            if (resource == null) throw new IOException("Missing health probe");
            script = new String(resource.readAllBytes(), StandardCharsets.UTF_8);
        }
        var shell = Path.of(System.getenv("SystemRoot"), "System32", "WindowsPowerShell", "v1.0", "powershell.exe");
        var process = new ProcessBuilder(shell.toString(), "-NoProfile", "-NonInteractive", "-Command", script)
                .redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            var output = new FutureTask<>(() -> process.getInputStream().readNBytes(65536));
            Thread.startVirtualThread(output);
            if (!process.waitFor(45, TimeUnit.SECONDS) || process.exitValue() != 0)
                throw new IOException("Windows health probe failed or timed out");
            return mapper.readTree(output.get(2, TimeUnit.SECONDS));
        } finally {
            process.destroyForcibly();
            process.getInputStream().close();
        }
    }
}
