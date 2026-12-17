package com.pc.collector.buffer;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DiskQueueTest {
    @TempDir Path directory;

    @Test
    void restartsWithOldestUnacknowledgedBatch() throws Exception {
        Path file = directory.resolve("queue.db");
        try (var queue = new DiskQueue(file, 64 * 1024)) {
            queue.append(new byte[]{1});
            queue.append(new byte[]{2});
        }
        try (var queue = new DiskQueue(file, 64 * 1024)) {
            var first = queue.head();
            assertArrayEquals(new byte[]{1}, first.gzip());
            queue.acknowledge(first.sequence());
            assertArrayEquals(new byte[]{2}, queue.head().gzip());
            queue.acknowledge(first.sequence());
            assertArrayEquals(new byte[]{2}, queue.head().gzip());
        }
    }

    @Test
    void hardLimitEvictsOldestButKeepsNewest() throws Exception {
        Path file = directory.resolve("queue.db");
        long cap = 64 * 1024;
        try (var queue = new DiskQueue(file, cap)) {
            for (byte value = 1; value <= 10; value++) {
                byte[] contents = new byte[20 * 1024];
                Arrays.fill(contents, value);
                queue.append(contents);
            }
            assertTrue(Files.size(file) <= cap);
            var entry = queue.head();
            assertTrue(entry.gzip()[0] > 1);
            byte last = 0;
            while (entry != null) {
                assertTrue(entry.gzip()[0] > last);
                last = entry.gzip()[0];
                queue.acknowledge(entry.sequence());
                entry = queue.head();
            }
            assertEquals(10, last);
        }
    }
}
