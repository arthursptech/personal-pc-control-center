package com.pc.collector.process;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class GameDetector {
    private static final List<String> LIBRARIES = List.of("\\steamapps\\common\\", "\\epic games\\",
            "\\xboxgames\\", "\\gog galaxy\\games\\", "\\gog galaxy\\", "\\riot games\\");
    private record Rule(String title, boolean ignore) {}
    public record Game(String title, String executableName, String installPath, int pid) {}

    private volatile Map<String, Rule> rules = Map.of();
    private JsonNode previous;

    public void updateCatalog(JsonNode catalog) {
        if (catalog == null || !catalog.isArray()) {
            throw new IllegalArgumentException("Expected a game catalog array");
        }
        var updated = new HashMap<String, Rule>();
        for (JsonNode game : catalog) {
            if (!game.path("executableName").isTextual() || !game.path("title").isTextual()
                    || !game.path("ignoreTracking").isBoolean()) {
                throw new IllegalArgumentException("Invalid game catalog entry");
            }
            var rule = new Rule(game.path("title").asText(), game.path("ignoreTracking").asBoolean());
            updated.merge(normalize(game.path("executableName").asText()), rule,
                    (first, next) -> first.ignore() ? first : next);
        }
        rules = Map.copyOf(updated);
    }

    public Game detect(JsonNode processes, int foregroundPid) {
        JsonNode foreground = null;
        JsonNode running = null;
        for (JsonNode process : processes) {
            if (foregroundPid > 0 && process.path("pid").asInt() == foregroundPid) {
                foreground = process;
            }
            if (previous != null && process.path("pid").equals(previous.path("pid"))
                    && process.path("name").equals(previous.path("name"))
                    && process.path("startedAt").equals(previous.path("startedAt"))) {
                running = process;
            }
        }
        Map<String, Rule> catalog = rules;
        Game detected = candidate(foreground, catalog);
        if (detected != null) {
            previous = foreground;
            return detected;
        }
        // Alt-tab or a temporarily missing foreground window does not end a running game.
        if (running != null) {
            Rule rule = catalog.get(normalize(running.path("name").asText()));
            if (rule == null || !rule.ignore()) {
                previous = running;
                return game(running, rule);
            }
        }
        // Service session 0 may have no foreground report. Prefer a rendering game
        // from a known library or the catalog, never an arbitrary high-VRAM app.
        previous = null;
        if (foregroundPid <= 0) {
            double best = 0;
            for (JsonNode process : processes) {
                String name = normalize(process.path("name").asText());
                Rule rule = catalog.get(name);
                if (rule != null && rule.ignore()) continue;
                if (rule == null) {
                    String path = normalize(process.path("path").asText(""));
                    if (LIBRARIES.stream().noneMatch(path::contains)
                            || name.contains("launcher") || name.contains("helper") || name.contains("crashreport")
                            || name.startsWith("riotclient") || name.startsWith("leagueclient")) continue;
                }
                double vram = process.path("vramMb").asDouble();
                double gpu = process.path("gpuPct").asDouble();
                if (name.isBlank() || process.path("pid").asInt() <= 0
                        || (rule == null && vram < 128 && gpu < 2)) continue;
                double score = 1 + gpu + Math.min(vram / 128, 20);
                if (score > best) {
                    previous = process;
                    best = score;
                }
            }
        }
        return candidate(previous, catalog);
    }

    private static Game candidate(JsonNode process, Map<String, Rule> catalog) {
        if (process == null || process.path("name").asText().isBlank()) {
            return null;
        }
        Rule rule = catalog.get(normalize(process.path("name").asText()));
        if (rule != null) {
            return rule.ignore() ? null : game(process, rule);
        }
        String path = normalize(process.path("path").asText());
        boolean graphics = process.path("graphics").asBoolean() && process.path("vramMb").asDouble() > 1500;
        return graphics || LIBRARIES.stream().anyMatch(path::contains) ? game(process, null) : null;
    }

    private static Game game(JsonNode process, Rule rule) {
        String name = process.path("name").asText();
        String path = process.path("path").asText("").replace('/', '\\');
        String title = rule == null ? name.replaceFirst("(?i)\\.exe$", "") : rule.title();
        return new Game(title, name, installDirectory(path), process.path("pid").asInt());
    }

    private static String installDirectory(String path) {
        String normalized = normalize(path);
        for (String library : LIBRARIES) {
            int start = normalized.indexOf(library);
            if (start >= 0) {
                int end = path.indexOf('\\', start + library.length());
                if (end >= 0) {
                    return path.substring(0, end);
                }
            }
        }
        int separator = path.lastIndexOf('\\');
        return separator < 0 ? null : path.substring(0, separator);
    }

    private static String normalize(String name) {
        return name.replace('/', '\\').toLowerCase(Locale.ROOT);
    }
}
