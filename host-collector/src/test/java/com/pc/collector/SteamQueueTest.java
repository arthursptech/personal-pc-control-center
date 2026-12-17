package com.pc.collector;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class SteamQueueTest {
    @Test void pausesAndMissingManifestsNeverMeanComplete(@TempDir Path root) throws Exception {
        Path dir = Files.createDirectory(root.resolve("steamapps"));
        Files.writeString(dir.resolve("libraryfolders.vdf"), "\"path\" \""+root+"\"");
        Path file = dir.resolve("appmanifest_42.acf");
        var queue = new SteamQueue(root);
        String complete = "\"StateFlags\" \"4\"\n\"BytesDownloaded\" \"10\"\n\"BytesToDownload\" \"10\"\n\"BytesStaged\" \"10\"\n\"BytesToStage\" \"10\"";
        Files.writeString(file,complete);
        assertEquals("UNKNOWN",queue.check());
        Files.writeString(file,"\"StateFlags\" \"1048580\"");
        assertEquals("BUSY",queue.check());
        Files.writeString(file,"\"StateFlags\" \"6\"");
        assertEquals("BUSY",queue.check());
        Files.delete(file);
        assertEquals("UNKNOWN",queue.check());
        Files.writeString(file,complete);
        assertEquals("DONE",queue.check());
    }
}
