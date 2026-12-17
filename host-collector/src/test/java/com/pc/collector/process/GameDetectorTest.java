package com.pc.collector.process;

import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

class GameDetectorTest {
    @Test
    void tracksForegroundGameThroughAltTabButHonorsIgnoreRule() throws Exception {
        var mapper = new ObjectMapper();
        var detector = new GameDetector();
        var processes = mapper.readTree("""
                [{"name":"Game.exe","path":"D:/SteamLibrary/steamapps/common/Game/Binaries/Win64/Game.exe","pid":42,"startedAt":10},
                 {"name":"explorer.exe","pid":100,"startedAt":5}]
                """);
        assertNull(detector.detect(processes, 100));
        assertEquals("D:\\SteamLibrary\\steamapps\\common\\Game", detector.detect(processes, 42).installPath());
        assertEquals(42, detector.detect(processes, 100).pid());
        detector.updateCatalog(mapper.readTree("""
                [{"executableName":"game.exe","title":"A Game","ignoreTracking":true}]
                """));
        assertNull(detector.detect(processes, 100));
        assertNull(detector.detect(processes, 42));
    }

    @Test
    void detectsGraphicsFallbackAndDoesNotRetainReusedPid() throws Exception {
        var mapper = new ObjectMapper();
        var detector = new GameDetector();
        var processes = mapper.readTree("""
                [{"name":"game.exe","pid":42,"startedAt":10,"graphics":true,"vramMb":1510}]
                """);
        assertEquals(42, detector.detect(processes, 42).pid());
        var replacement = mapper.readTree("""
                [{"name":"unrelated.exe","pid":42,"startedAt":20}]
                """);
        assertNull(detector.detect(replacement, 0));
    }

    @Test
    void recoversWhenDesktopPipeIsUnavailable() throws Exception {
        var mapper = new ObjectMapper();
        var detector = new GameDetector();
        var processes = mapper.readTree("""
                [{"name":"AMDRSServ.exe","pid":11,"gpuPct":50,"vramMb":2001},
                 {"name":"EpicGamesLauncher.exe","path":"C:/Epic Games/Launcher/EpicGamesLauncher.exe","pid":12,"gpuPct":60},
                 {"name":"volleyball.exe","path":"C:/Steam/steamapps/common/just volleyball/volleyball.exe",
                  "pid":10116,"gpuPct":21,"vramMb":1474,"graphics":false}]
                """);
        assertEquals(10116, detector.detect(processes, 0).pid());
        detector.updateCatalog(mapper.readTree("""
                [{"executableName":"volleyball.exe","title":"Just Volleyball","ignoreTracking":true}]
                """));
        assertNull(detector.detect(processes, 0));
    }
}
