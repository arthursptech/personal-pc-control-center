package com.pc.collector.frametime;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.TimeUnit;
import org.apache.commons.csv.CSVFormat;
import org.apache.commons.csv.CSVRecord;

public final class PresentMon implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(PresentMon.class.getName());
    private static final CSVFormat FORMAT = CSVFormat.DEFAULT.builder().setHeader().setSkipHeaderRecord(true).get();
    private final Path executable;
    private Capture capture;
    private int target;
    private long retryAt;

    public record Bucket(List<Double> frameTimes, Double fps, Double p99) {
        public static final Bucket EMPTY = new Bucket(List.of(), null, null);

        static Bucket from(List<Double> frames) {
            if (frames.isEmpty()) {
                return EMPTY;
            }
            var sorted = frames.stream().sorted().toList();
            int p99Index = (int) Math.ceil(sorted.size() * 0.99) - 1;
            double sum = frames.stream().mapToDouble(Double::doubleValue).sum();
            return new Bucket(List.copyOf(frames), 1000.0 * frames.size() / sum, sorted.get(p99Index));
        }
    }

    public PresentMon(Path executable) {
        this.executable = executable;
    }

    /** Drain the outgoing bucket, then arrange for capture of the next interval. */
    public Bucket advance(int pid) {
        Bucket bucket = capture == null ? Bucket.EMPTY : capture.drain();
        if (target != pid) {
            close();
            target = pid;
            retryAt = System.nanoTime();
        } else if (capture != null && !capture.process.isAlive()) {
            close();
            retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        }
        if (target != 0 && capture == null && System.nanoTime() - retryAt >= 0) {
            try {
                var process = new ProcessBuilder(executable.toString(), "--process_id", Integer.toString(target),
                        "--output_stdout", "--v2_metrics", "--no_console_stats", "--terminate_on_proc_exit",
                        "--session_name", "PCControlCenter", "--stop_existing_session")
                        .redirectError(ProcessBuilder.Redirect.INHERIT).start();
                capture = new Capture(process, target);
            } catch (IOException failure) {
                retryAt = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
                LOG.log(System.Logger.Level.WARNING, "PresentMon did not start: {0}", failure.getMessage());
            }
        }
        return bucket;
    }

    @Override
    public void close() {
        if (capture != null) {
            capture.close();
            capture = null;
            // Terminating the Windows process cannot run PresentMon's ETW cleanup code.
            try {
                var cleanup = new ProcessBuilder(executable.toString(), "--session_name", "PCControlCenter",
                        "--terminate_existing_session").redirectOutput(ProcessBuilder.Redirect.DISCARD)
                        .redirectError(ProcessBuilder.Redirect.DISCARD).start();
                if (!cleanup.waitFor(500, TimeUnit.MILLISECONDS)) {
                    cleanup.destroyForcibly();
                }
            } catch (IOException failure) {
                LOG.log(System.Logger.Level.WARNING, "Could not clean up the PresentMon trace session: {0}",
                        failure.getMessage());
            } catch (InterruptedException stopping) {
                Thread.currentThread().interrupt();
            }
        }
    }

    static double frameTime(CSVRecord row) {
        try {
            // PresentMon 2.3.1 emits the full interval as FrameTime.
            for (String column : List.of("FrameTime", "MsBetweenAppStart", "MsBetweenPresents")) {
                if (row.isMapped(column)) {
                    return positive(Double.parseDouble(row.get(column)));
                }
            }
            double value = Double.parseDouble(row.get(row.isMapped("MsCPUBusy") ? "MsCPUBusy" : "CPUBusy"))
                    + Double.parseDouble(row.get(row.isMapped("MsCPUWait") ? "MsCPUWait" : "CPUWait"));
            return positive(value);
        } catch (IllegalArgumentException failure) {
            return 0;
        }
    }

    private static double positive(double value) {
        return Double.isFinite(value) && value > 0 ? value : 0;
    }

    private static final class Capture {
        private final Process process;
        private final int pid;
        private final Map<String, List<Double>> chains = new HashMap<>();
        private final TreeMap<Double, Long> histogram = new TreeMap<>();
        private long frameCount;
        private double frameSum;

        Capture(Process process, int pid) {
            this.process = process;
            this.pid = pid;
            Thread.startVirtualThread(this::read);
        }

        private void read() {
            try (var parser = FORMAT.parse(process.inputReader(StandardCharsets.UTF_8))) {
                for (CSVRecord row : parser) {
                    double time = frameTime(row);
                    if (time > 0 && row.isSet("ProcessID") && Integer.toString(pid).equals(row.get("ProcessID"))
                            && row.isSet("SwapChainAddress")) {
                        add(row.get("SwapChainAddress"), time);
                    }
                }
            } catch (IOException | RuntimeException failure) {
                if (process.isAlive()) {
                    LOG.log(System.Logger.Level.WARNING, "PresentMon CSV stream ended: {0}", failure.getMessage());
                    process.destroy();
                }
            }
        }

        private synchronized void add(String chain, double milliseconds) {
            var frames = chains.get(chain);
            if (frames == null && chains.size() < 16) {
                frames = new ArrayList<>();
                chains.put(chain, frames);
            }
            if (frames != null && frames.size() < 10_000) {
                frames.add(milliseconds);
            }
        }

        synchronized Bucket drain() {
            // Count one swap chain, so overlays and secondary windows do not inflate FPS.
            var dominant = chains.entrySet().stream()
                    .max(java.util.Comparator.<Map.Entry<String, List<Double>>>comparingInt(e -> e.getValue().size())
                            .thenComparing(Map.Entry::getKey));
            Bucket bucket = dominant.map(entry -> Bucket.from(entry.getValue())).orElse(Bucket.EMPTY);
            chains.clear();
            for (double frame : bucket.frameTimes()) {
                histogram.merge(frame, 1L, Long::sum);
                frameCount++;
                frameSum += frame;
            }
            return bucket;
        }

        void close() {
            process.destroy();
            if (frameCount == 0) {
                return;
            }
            long slowCount = (frameCount + 99) / 100;
            long remaining = slowCount;
            double slowSum = 0;
            for (var entry : histogram.descendingMap().entrySet()) {
                long count = Math.min(remaining, entry.getValue());
                slowSum += entry.getKey() * count;
                remaining -= count;
                if (remaining == 0) {
                    break;
                }
            }
            LOG.log(System.Logger.Level.INFO, "PresentMon PID {0}: {1} frames, average FPS {2}, 1% low FPS {3}",
                    pid, frameCount, 1000.0 * frameCount / frameSum, 1000.0 * slowCount / slowSum);
        }
    }
}
