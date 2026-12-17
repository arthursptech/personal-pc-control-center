package com.pc.collector;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.pc.collector.buffer.DiskQueue;
import com.pc.collector.frametime.PresentMon;
import com.pc.collector.process.GameDetector;
import com.pc.collector.process.SteamArtwork;
import com.pc.collector.process.GameDetector.Game;
import com.pc.collector.sensor.AmdDriver;
import com.pc.collector.sensor.SensorBridge;
import com.pc.collector.sensor.WindowsHealth;
import java.util.concurrent.atomic.AtomicReference;
import com.pc.collector.transport.CloudClient;
import java.io.IOException;
import java.net.URI;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public final class CollectorApplication {
    private static final System.Logger LOG = System.getLogger(CollectorApplication.class.getName());
    private static final List<String> METRICS = List.of("cpuPct", "ramMb", "gpuPct", "vramMb");
    private final ObjectMapper mapper = new ObjectMapper();
    private final GameDetector games = new GameDetector();
    private final DiskQueue queue;
    private final SensorBridge bridge;
    private final PresentMon presentMon;
    private final CloudClient cloud;
    private final ShutdownAgent shutdown;
    private final Path catalog;
    private final List<ObjectNode> pending = new ArrayList<>(10);
    private volatile AmdDriver activeDriver = new AmdDriver("unknown", "unknown");
    private AmdDriver batchDriver;
    private boolean gaming;
    private Game lastGame;
    private final java.util.Map<String, Path> artworkQueue = new java.util.concurrent.ConcurrentHashMap<>();
    private boolean bridgeFailed;
    private final AtomicReference<JsonNode> health = new AtomicReference<>();

    private CollectorApplication(Path home, DiskQueue queue, URI cloudUrl, String apiKey) {
        this.queue = queue;
        bridge = new SensorBridge(home.resolve("bin/HardwareSensorBridge.exe"));
        presentMon = new PresentMon(home.resolve("bin/PresentMon.exe"));
        cloud = new CloudClient(cloudUrl, apiKey);
        shutdown = new ShutdownAgent(home, cloud, mapper);
        catalog = home.resolve("games.json");
    }

    public static void main(String[] args) throws Exception {
        Path home = Path.of(args.length == 0 ? Path.of(System.getenv("ProgramData"), "PCControlCenter").toString()
                : args[0]).toAbsolutePath();
        var config = new Properties();
        try (var reader = Files.newBufferedReader(home.resolve("collector.properties"))) {
            config.load(reader);
        }
        URI cloudUrl = URI.create(config.getProperty("cloudUrl", "http://pc-control-vm:8080"));
        if (cloudUrl.getHost() == null || cloudUrl.getUserInfo() != null
                || !List.of("http", "https").contains(cloudUrl.getScheme())) {
            throw new IllegalArgumentException("cloudUrl must be an HTTP(S) origin");
        }
        String apiKey = config.getProperty("apiKey");
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("apiKey is missing from collector.properties");
        }
        try (var channel = FileChannel.open(home.resolve("collector.lock"), StandardOpenOption.CREATE,
                StandardOpenOption.WRITE); var lock = channel.tryLock()) {
            if (lock == null) {
                throw new IllegalStateException("Another collector uses " + home);
            }
            try (var queue = new DiskQueue(home.resolve("queue.db"), 500 * 1024 * 1024L)) {
                new CollectorApplication(home, queue, cloudUrl, apiKey).run();
            }
        }
    }

    private void run() throws InterruptedException {
        activeDriver = AmdDriver.refresh(activeDriver);
        if (Files.isRegularFile(catalog)) {
            try {
                games.updateCatalog(mapper.readTree(catalog.toFile()));
            } catch (IOException | IllegalArgumentException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not load the cached game catalog: {0}", failure.getMessage());
            }
        }
        var maintenance = Executors.newScheduledThreadPool(2);
        var sampling = Executors.newSingleThreadScheduledExecutor();
        var controls = Thread.startVirtualThread(shutdown);
        var uploader = Thread.startVirtualThread(() -> cloud.upload(queue));
        var done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            controls.interrupt();
            maintenance.shutdownNow();
            sampling.shutdownNow();
            try {
                sampling.awaitTermination(2, TimeUnit.SECONDS);
                synchronized (this) {
                    flush();
                }
            } catch (IOException | SQLException failure) {
                LOG.log(System.Logger.Level.ERROR, "Could not persist final telemetry batch", failure);
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
            } finally {
                presentMon.close();
                bridge.close();
                uploader.interrupt();
                try {
                    uploader.join(Duration.ofSeconds(2));
                    queue.close();
                } catch (InterruptedException stopping) {
                    Thread.currentThread().interrupt();
                } catch (SQLException failure) {
                    LOG.log(System.Logger.Level.WARNING, "Could not close queue", failure);
                } finally {
                    done.countDown();
                }
            }
        }, "collector-shutdown"));
        maintenance.scheduleWithFixedDelay(() -> activeDriver = AmdDriver.refresh(activeDriver), 5, 5, TimeUnit.MINUTES);
        maintenance.scheduleWithFixedDelay(() -> {
            try {
                health.set(WindowsHealth.read(mapper));
            } catch (InterruptedException shutdown) {
                Thread.currentThread().interrupt();
            } catch (Exception failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not read storage and Windows events", failure);
            }
        }, 0, 5, TimeUnit.MINUTES);
        maintenance.scheduleWithFixedDelay(this::refreshCatalog, 0, 1, TimeUnit.MINUTES);
        sampling.scheduleAtFixedRate(this::sample, 0, 1, TimeUnit.SECONDS);
        done.await();
    }

    private void refreshCatalog() {
        try {
            JsonNode updated = cloud.games(mapper);
            games.updateCatalog(updated);
            for (JsonNode item : updated) {
                String exe = item.path("executableName").asText();
                Path dir = artworkQueue.get(exe);
                if (dir == null) continue;
                if (item.path("needsCover").asBoolean()) {
                    String image = SteamArtwork.banner(dir);
                    if (image != null) cloud.cover(item.path("id").asLong(), image, mapper);
                }
                artworkQueue.remove(exe, dir);
            }
            Path temporary = catalog.resolveSibling("games.json.tmp");
            mapper.writeValue(temporary.toFile(), updated);
            Files.move(temporary, catalog, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException | IllegalArgumentException failure) {
            LOG.log(System.Logger.Level.WARNING, "Game catalog refresh failed: {0}", failure.getMessage());
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        }
    }

    private synchronized void sample() {
        Instant recordedAt = Instant.now();
        try {
            JsonNode snapshot = mapper.createObjectNode();
            try {
                snapshot = bridge.poll(mapper);
                bridgeFailed = false;
            } catch (IOException failure) {
                if (!bridgeFailed) {
                    LOG.log(System.Logger.Level.WARNING, "Sensor bridge unavailable: {0}", failure.getMessage());
                    bridgeFailed = true;
                }
            }
            JsonNode processes = snapshot.path("processes");
            shutdown.update(processes);
            Game nextGame = processes.isArray() ? games.detect(processes, snapshot.path("foregroundPid").asInt()) : lastGame;
            if (!processes.isArray() && nextGame != null
                    && ProcessHandle.of(nextGame.pid()).filter(ProcessHandle::isAlive).isEmpty()) {
                nextGame = null;
            }
            var bucket = presentMon.advance(nextGame == null ? 0 : nextGame.pid());
            Game game = bucket.frameTimes().isEmpty() ? nextGame : lastGame;
            if (nextGame != null && lastGame == null && nextGame.installPath() != null) {
                artworkQueue.put(nextGame.executableName(), Path.of(nextGame.installPath()));
            }
            lastGame = nextGame;
            AmdDriver driver = activeDriver;
            boolean active = game != null;
            if (!pending.isEmpty() && (gaming != active || !driver.equals(batchDriver)
                    || pending.size() >= (gaming ? 2 : 10))) {
                flush();
            }
            gaming = active;
            batchDriver = driver;
            ObjectNode sample = mapper.createObjectNode().put("recordedAt", recordedAt.toString());
            if (active) {
                sample.set("game", mapper.valueToTree(game));
            }
            sample.set("topProcesses", topProcesses(processes, game));
            sample.set("frameTimesMs", mapper.valueToTree(bucket.frameTimes()));
            sample.set("current_fps", mapper.valueToTree(bucket.fps()));
            sample.set("frametime_p99_ms", mapper.valueToTree(bucket.p99()));
            for (String field : SensorBridge.FIELDS) {
                sample.set(field, snapshot.get(field));
            }
            JsonNode report = health.getAndSet(null);
            if (report != null) sample.set("hardwareHealth", report);
            pending.add(sample);
            if (pending.size() >= (gaming ? 2 : 10)) {
                flush();
            }
        } catch (InterruptedException stopping) {
            Thread.currentThread().interrupt();
        } catch (IOException | SQLException | RuntimeException failure) {
            LOG.log(System.Logger.Level.ERROR, "Could not collect or persist telemetry", failure);
        }
    }

    private JsonNode topProcesses(JsonNode processes, Game game) {
        var eligible = new ArrayList<JsonNode>();
        for (JsonNode process : processes) {
            int pid = process.path("pid").asInt();
            if (pid > 0 && (game == null || game.pid() != pid) && !process.path("name").asText().isBlank()) {
                eligible.add(process);
            }
        }
        // Rank CPU, GPU and memory pressure together so an anomaly in any category can reach the cloud.
        eligible.sort(Comparator.comparingDouble(CollectorApplication::pressure).reversed()
                .thenComparingInt(process -> process.path("pid").asInt()));
        var result = mapper.createArrayNode();
        for (JsonNode process : eligible.subList(0, Math.min(5, eligible.size()))) {
            ObjectNode entry = result.addObject();
            for (String field : List.of("name", "pid", "path")) {
                entry.set(field, process.get(field));
            }
            for (String field : METRICS) {
                entry.set(field, process.get(field));
            }
        }
        return result;
    }

    private static double pressure(JsonNode process) {
        return Math.max(Math.max(process.path("cpuPct").asDouble() / 15, process.path("gpuPct").asDouble() / 10),
                Math.max(process.path("ramMb").asDouble() / 3072, process.path("vramMb").asDouble() / 1024));
    }

    private void flush() throws IOException, SQLException {
        if (pending.isEmpty()) {
            return;
        }
        var batch = mapper.createObjectNode().put("batchId", UUID.randomUUID().toString());
        batch.set("activeDriver", mapper.valueToTree(batchDriver));
        batch.set("samples", mapper.valueToTree(pending));
        queue.append(CloudClient.gzip(mapper, batch));
        pending.clear();
    }
}
