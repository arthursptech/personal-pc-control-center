package com.pc.collector.frametime;

import static org.junit.jupiter.api.Assertions.*;

import java.io.StringReader;
import java.util.List;
import org.apache.commons.csv.CSVFormat;
import org.junit.jupiter.api.Test;

class PresentMonTest {
    @Test
    void prefersPresentMonV2FrameTimeAndExcludesInvalidRows() throws Exception {
        String csv = "Application,ProcessID,SwapChainAddress,FrameTime,CPUBusy,CPUWait\n"
                + "\"Game, Inc.exe\",42,0xAA,10.1234,9.1000,1.0233\n"
                + "game.exe,42,0xAA,NA,0,0\n"
                + "game.exe,42,0xAA,Infinity,0,0\n";
        try (var parser = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get()
                .parse(new StringReader(csv))) {
            var records = parser.getRecords();
            assertEquals(10.1234, PresentMon.frameTime(records.get(0)));
            assertEquals(0, PresentMon.frameTime(records.get(1)));
            assertEquals(0, PresentMon.frameTime(records.get(2)));
        }
        var bucket = PresentMon.Bucket.from(List.of(10.0, 10.0, 20.0));
        assertEquals(75, bucket.fps());
        assertEquals(20, bucket.p99());
    }
}
