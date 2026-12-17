package com.pc.collector.process;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.regex.Pattern;

/** Read only Steam's cached banners for games detected locally. */
public final class SteamArtwork {
    private static final Pattern DIRECTORY = Pattern.compile("(?im)^\\s*\"installdir\"\\s+\"([^\"]+)\"");
    private SteamArtwork() {}

    public static String banner(Path game) throws IOException {
        if (game == null || game.getParent() == null || !game.getParent().endsWith("common")) return null;
        Path apps = game.getParent().getParent();
        if (apps == null || !apps.endsWith("steamapps") || !Files.isDirectory(apps)) return null;
        try (var manifests = Files.newDirectoryStream(apps, "appmanifest_*.acf")) {
            for (Path manifest : manifests) {
                String name = manifest.getFileName().toString();
                if (!name.matches("appmanifest_[0-9]+[.]acf") || Files.size(manifest) > 1_000_000) continue;
                var dir = DIRECTORY.matcher(Files.readString(manifest));
                if (!dir.find() || !dir.group(1).equalsIgnoreCase(game.getFileName().toString())) continue;
                String id = name.substring(12, name.length() - 4);
                Path cache = apps.resolveSibling("appcache").resolve("librarycache");
                if (!Files.isDirectory(cache)) {
                    cache = Path.of(System.getenv().getOrDefault("ProgramFiles(x86)", "C:/Program Files (x86)"),
                            "Steam", "appcache", "librarycache");
                }
                Path file = cache.resolve(id + "_library_header.jpg");
                if (!Files.isRegularFile(file) && Files.isDirectory(cache.resolve(id))) {
                    try (var paths = Files.walk(cache.resolve(id), 2)) {
                        file = paths.filter(p -> p.endsWith("library_header.jpg")).findFirst().orElse(file);
                    }
                }
                if (Files.isRegularFile(file) && !Files.isSymbolicLink(file)) {
                    try (var in = Files.newInputStream(file)) {
                        byte[] bytes = in.readNBytes(290001);
                        if (bytes.length > 3 && bytes.length <= 290000 && bytes[0] == -1 && bytes[1] == -40 && bytes[2] == -1)
                            return "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(bytes);
                    }
                }
            }
        }
        return null;
    }
}
