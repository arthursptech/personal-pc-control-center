package com.pc.collector;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Pattern;

/** A missing manifest, closed client or unreadable library is not completion. */
final class SteamQueue {
    private final Path root;
    private final Set<Path> tracked = new HashSet<>();
    private static final Pattern LIBRARY = Pattern.compile("(?m)^\\s*\"path\"\\s+\"([^\"]+)\"");
    private static final int ACTIVE = 256 | 512 | 1024 | 32768 | 65536 | 131072 | 262144 | 524288 | 1048576 | 2097152 | 4194304 | 8388608;

    SteamQueue(Path root) { this.root = root; }

    private static long field(String text, String name) throws IOException {
        var match = Pattern.compile("\"" + name + "\"\\s+\"(\\d+)\"").matcher(text);
        if (!match.find()) throw new IOException("Incomplete Steam manifest");
        return Long.parseLong(match.group(1));
    }

    String check() throws IOException {
        var libraries = LIBRARY.matcher(Files.readString(root.resolve("steamapps/libraryfolders.vdf")));
        var found = new HashSet<Path>();
        boolean pending = false;
        while (libraries.find()) {
            Path apps = Path.of(libraries.group(1).replace("\\\\", "\\")).resolve("steamapps");
            if (!apps.isAbsolute() || !Files.isDirectory(apps)) return "UNKNOWN";
            try (var files = Files.newDirectoryStream(apps,"appmanifest_*.acf")) {
                for (Path path : files) {
                    if (Files.size(path) > 1_000_000) return "UNKNOWN";
                    String text = Files.readString(path);
                    long flags = field(text,"StateFlags");
                    boolean active = (flags & ACTIVE) != 0;
                    if (active) tracked.add(path);
                    if (!tracked.contains(path)) continue;
                    found.add(path);
                    if (active || (flags & ~0x44L) != 0 || (flags & 4) == 0
                            || field(text,"BytesDownloaded") < field(text,"BytesToDownload")
                            || field(text,"BytesStaged") < field(text,"BytesToStage")) pending = true;
                }
            }
        }
        if (tracked.isEmpty() || !found.containsAll(tracked)) return "UNKNOWN";
        return pending ? "BUSY" : "DONE";
    }
}
