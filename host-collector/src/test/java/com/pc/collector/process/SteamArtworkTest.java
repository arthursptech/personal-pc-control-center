package com.pc.collector.process;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SteamArtworkTest {
    @Test
    void matchesTabbedManifestAndHashedBanner(@TempDir Path root) throws Exception {
        Path apps = Files.createDirectories(root.resolve("steamapps"));
        Files.writeString(apps.resolve("appmanifest_123.acf"), "\t\"installdir\"\t\t\"Replay Circuit\"");
        Path cache = Files.createDirectories(root.resolve("appcache/librarycache/123/hash"));
        Files.write(cache.resolve("library_header.jpg"), new byte[]{-1, -40, -1, -39});
        assertEquals("data:image/jpeg;base64,/9j/2Q==", SteamArtwork.banner(apps.resolve("common/replay circuit")));
        assertNull(SteamArtwork.banner(apps.resolve("common/other")));
    }
}
