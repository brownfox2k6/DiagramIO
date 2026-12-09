package com.diagramio.issue30;

import static com.diagramio.issue30.RawJsonFixtures.diagram;
import static com.diagramio.issue30.RawJsonFixtures.writeBytes;

import com.diagramio.issue30.RawJsonFixtures.Message;
import com.diagramio.issue30.RawJsonFixtures.Payload;
import com.diagramio.issue30.RawJsonPrototype.Variant;
import com.sun.management.ThreadMXBean;
import java.io.IOException;
import java.io.OutputStream;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import org.springframework.http.MediaType;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;

/** Standalone benchmark. Launch explicitly after RawJsonPrototypeTest passes. */
public final class RawJsonMicrobenchmark {
    private static final int FORKS_PER_VARIANT = 3;
    private static final int WARMUP_BATCHES = 3;
    private static final int MEASUREMENT_BATCHES = 5;
    private static final int LARGE_OPERATIONS = 96;
    private static final int SMALL_OPERATIONS = 12_000;
    private static final String CSV_HEADER = "fork,variant,group,data_bytes,batch,operations,cpu_ns_op,wall_ns_op,"
            + "allocated_bytes_op,ops_per_second,gc_count,gc_ms,output_bytes_op";

    private RawJsonMicrobenchmark() {}

    public static void main(String[] args) throws Exception {
        if (args.length == 5 && "--fork".equals(args[0])) {
            runFork(Integer.parseInt(args[1]), Variant.valueOf(args[2]), Path.of(args[3]), Boolean.parseBoolean(args[4]));
            return;
        }
        if (args.length == 2 && "--ad".equals(args[0])) {
            launchForks(Path.of(args[1]).toAbsolutePath(), true);
            return;
        }
        if (args.length != 1) {
            throw new IllegalArgumentException("Usage: RawJsonMicrobenchmark [--ad] <results-directory>");
        }
        launchForks(Path.of(args[0]).toAbsolutePath(), false);
    }

    private static void launchForks(Path directory, boolean chunked) throws IOException, InterruptedException {
        Files.createDirectories(directory);
        String java = ProcessHandle.current().info().command().orElseThrow();
        Variant[] variants = chunked ? new Variant[]{Variant.A, Variant.D} : new Variant[]{Variant.A, Variant.B, Variant.C};
        for (int fork = 1; fork <= FORKS_PER_VARIANT; fork++) {
            for (Variant variant : variants) {
                String run = runName(fork, variant);
                if (Files.exists(directory.resolve(run + ".csv")) || Files.exists(directory.resolve(run + ".log"))) {
                    throw new IllegalArgumentException("Results already exist for " + run + ". Choose a new directory.");
                }
            }
        }
        for (int fork = 0; fork < FORKS_PER_VARIANT; fork++) {
            for (int position = 0; position < variants.length; position++) {
                Variant variant = variants[(fork + position) % variants.length];
                String run = runName(fork + 1, variant);
                System.out.println("Running " + run + " (" + variant.description() + ")");
                Process child = new ProcessBuilder(java, "-Xms256m", "-Xmx256m", "-XX:+UseG1GC",
                        "-cp", System.getProperty("java.class.path"), RawJsonMicrobenchmark.class.getName(),
                        "--fork", Integer.toString(fork + 1), variant.name(), directory.resolve(run + ".csv").toString(),
                        Boolean.toString(chunked))
                        .redirectOutput(directory.resolve(run + ".log").toFile())
                        .redirectErrorStream(true)
                        .start();
                if (child.waitFor() != 0) {
                    throw new IllegalStateException(run + " failed. See " + directory.resolve(run + ".log"));
                }
            }
        }
    }

    private static String runName(int fork, Variant variant) {
        return "fork-" + fork + "-" + variant;
    }

    private static void runFork(int fork, Variant variant, Path csv, boolean chunked) throws IOException {
        var converter = new MappingJackson2HttpMessageConverter(RawJsonPrototype.mapper(variant));
        var baseline = new MappingJackson2HttpMessageConverter(RawJsonPrototype.mapper(Variant.A));
        List<Payload> payloads = chunked ? RawJsonFixtures.chunkedPayloads() : RawJsonFixtures.payloads();
        Collections.rotate(payloads, fork - 1);
        var tasks = new ArrayList<Workload>(payloads.size());
        for (Payload payload : payloads) {
            if (payload.group().equals("seed_like")) {
                int nonAscii = RawJsonFixtures.nonAsciiUtf8Bytes(payload.json());
                System.out.printf(Locale.ROOT, "seed_like %d bytes: %d non-ASCII UTF-8 bytes (%.4f%%)%n",
                        payload.sizeBytes(), nonAscii, 100.0 * nonAscii / payload.sizeBytes());
            }
            Object dto = diagram(payload.json());
            byte[] expected = writeBytes(baseline, dto);
            if (!Arrays.equals(expected, writeBytes(converter, dto))) {
                throw new IllegalStateException("Output bytes differ for " + variant + " / " + payload.group()
                        + " / " + payload.sizeBytes());
            }
            tasks.add(new Workload(payload, dto, expected.length));
        }

        System.out.printf("JDK %s | OS %s %s (%s) | processors=%d%n",
                Runtime.version(), System.getProperty("os.name"), System.getProperty("os.version"),
                System.getProperty("os.arch"), Runtime.getRuntime().availableProcessors());
        System.out.println(ManagementFactory.getRuntimeMXBean().getInputArguments());
        System.out.println("Variant " + variant + ": " + variant.description());
        System.out.printf("warmup=%d measurement=%d batch operations: large=%d small=%d%n",
                WARMUP_BATCHES, MEASUREMENT_BATCHES, LARGE_OPERATIONS, SMALL_OPERATIONS);
        Metrics metrics = new Metrics();
        var sink = new CountingSink();
        var message = new Message(sink);
        try (var writer = Files.newBufferedWriter(csv, StandardCharsets.UTF_8)) {
            writer.write(CSV_HEADER);
            writer.newLine();
            for (Workload task : tasks) {
                int iterations = task.payload().sizeBytes() >= RawJsonFixtures.MIB / 2
                        ? LARGE_OPERATIONS : SMALL_OPERATIONS;
                for (int batch = 0; batch < WARMUP_BATCHES; batch++) {
                    runBatch(converter, task, message, sink, iterations);
                }
                for (int batch = 1; batch <= MEASUREMENT_BATCHES; batch++) {
                    long gcCountStart = metrics.gcCount();
                    long gcTimeStart = metrics.gcTime();
                    long allocationStart = metrics.allocation();
                    long cpuStart = metrics.cpu();
                    long wallStart = System.nanoTime();
                    runBatch(converter, task, message, sink, iterations);
                    long wall = System.nanoTime() - wallStart;
                    long cpu = delta(cpuStart, metrics.cpu());
                    long allocation = delta(allocationStart, metrics.allocation());
                    long gcCount = delta(gcCountStart, metrics.gcCount());
                    long gcTime = delta(gcTimeStart, metrics.gcTime());
                    writer.write(String.format(Locale.ROOT, "%d,%s,%s,%d,%d,%d,%s,%.2f,%s,%.2f,%s,%s,%d%n",
                            fork, variant, task.payload().group(), task.payload().sizeBytes(), batch, iterations,
                            perOperation(cpu, iterations), (double) wall / iterations,
                            perOperation(allocation, iterations), iterations * 1_000_000_000.0 / wall,
                            counter(gcCount), counter(gcTime), sink.count / iterations));
                }
            }
        }
    }

    private static void runBatch(MappingJackson2HttpMessageConverter converter, Workload task, Message message,
                                 CountingSink sink, int iterations) throws IOException {
        sink.count = 0;
        for (int i = 0; i < iterations; i++) {
            converter.write(task.dto(), MediaType.APPLICATION_JSON, message);
        }
        if (sink.count != (long) iterations * task.outputBytes()) {
            throw new IllegalStateException("Unexpected byte count for " + task.payload().group()
                    + " / " + task.payload().sizeBytes());
        }
    }

    private static long delta(long start, long end) {
        return start < 0 || end < 0 ? -1 : end - start;
    }

    private static String counter(long value) {
        return value < 0 ? "unavailable" : Long.toString(value);
    }

    private static String perOperation(long value, int iterations) {
        return value < 0 ? "unavailable" : String.format(Locale.ROOT, "%.2f", (double) value / iterations);
    }

    private record Workload(Payload payload, Object dto, int outputBytes) {}

    private static final class CountingSink extends OutputStream {
        private long count;

        @Override
        public void write(int value) {
            count++;
        }

        @Override
        public void write(byte[] bytes, int offset, int length) {
            count += length;
        }
    }

    private static final class Metrics {
        private final java.lang.management.ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        private final ThreadMXBean allocationThreads = threads instanceof ThreadMXBean bean ? bean : null;
        private final List<GarbageCollectorMXBean> collectors = ManagementFactory.getGarbageCollectorMXBeans();
        private final boolean cpuEnabled;
        private final boolean allocationEnabled;

        private Metrics() {
            cpuEnabled = threads.isCurrentThreadCpuTimeSupported();
            if (cpuEnabled && !threads.isThreadCpuTimeEnabled()) {
                threads.setThreadCpuTimeEnabled(true);
            }
            allocationEnabled = allocationThreads != null && allocationThreads.isThreadAllocatedMemorySupported();
            if (allocationEnabled && !allocationThreads.isThreadAllocatedMemoryEnabled()) {
                allocationThreads.setThreadAllocatedMemoryEnabled(true);
            }
            if (!cpuEnabled) {
                System.out.println("CPU time unavailable: JVM does not support current-thread CPU time.");
            }
            if (!allocationEnabled) {
                System.out.println("Allocated bytes unavailable: JVM does not expose thread allocation counters.");
            }
            if (gcCount() < 0) {
                System.out.println("GC count unavailable: missing collector metrics or JVM counter unsupported.");
            }
            if (gcTime() < 0) {
                System.out.println("GC time unavailable: missing collector metrics or JVM counter unsupported.");
            }
        }

        private long cpu() {
            return cpuEnabled ? threads.getCurrentThreadCpuTime() : -1;
        }

        private long allocation() {
            return allocationEnabled ? allocationThreads.getCurrentThreadAllocatedBytes() : -1;
        }

        private long gcCount() {
            long total = 0;
            for (GarbageCollectorMXBean collector : collectors) {
                long count = collector.getCollectionCount();
                if (count < 0) {
                    return -1;
                }
                total += count;
            }
            return collectors.isEmpty() ? -1 : total;
        }

        private long gcTime() {
            long total = 0;
            for (GarbageCollectorMXBean collector : collectors) {
                long time = collector.getCollectionTime();
                if (time < 0) {
                    return -1;
                }
                total += time;
            }
            return collectors.isEmpty() ? -1 : total;
        }
    }
}
