package pt.uminho.pentago.ingestion;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;

import java.lang.management.ManagementFactory;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Manual measurement harness; skipped unless -Dpentago.bench=true. */
class ValidationBenchManualTest {
    @TempDir Path temp;

    @Test
    void measureRealFeeds() throws Exception {
        Assumptions.assumeTrue(Boolean.getBoolean("pentago.bench"), "Definir -Dpentago.bench=true para medir feeds reais");
        String feeds = System.getProperty("pentago.bench.feeds",
            "../../data/gtfs/BRG/tub_2026.zip,../../data/gtfs/AVE/gtfs_ave_v9.13_20261103-2.zip");
        for (String feed : feeds.split(",")) {
            Path zip = Path.of(feed.strip());
            Assumptions.assumeTrue(Files.exists(zip), "Feed indisponível: " + zip.toAbsolutePath());
            var peak = new AtomicLong();
            var stop = new java.util.concurrent.atomic.AtomicBoolean();
            Thread sampler = new Thread(() -> {
                var memory = ManagementFactory.getMemoryMXBean();
                while (!stop.get()) {
                    peak.accumulateAndGet(memory.getHeapMemoryUsage().getUsed(), Math::max);
                    try { Thread.sleep(10); } catch (InterruptedException e) { return; }
                }
            });
            sampler.setDaemon(true);
            sampler.start();
            long t0 = System.nanoTime();
            CanonicalGtfs.verifyArchive(zip);
            long guard = System.nanoTime() - t0;
            var validator = new CanonicalValidator(temp.resolve("reports"));
            t0 = System.nanoTime();
            var result = validator.validate(zip, "op-" + zip.getFileName(), "ORIGINAL");
            long total = System.nanoTime() - t0;
            stop.set(true);
            sampler.join(1000);
            var report = result.report();
            String keep = System.getProperty("pentago.bench.report");
            if (keep != null && !keep.isBlank()) {
                Path target = Path.of(keep, zip.getFileName().toString() + ".json");
                Files.createDirectories(target.getParent());
                Files.copy(Path.of(report.path()), target, StandardCopyOption.REPLACE_EXISTING);
                System.out.println("BENCH_REPORT " + target);
            }
            System.out.printf(Locale.ROOT,
                "BENCH %s size=%dKiB guard=%dms validate=%dms notices=%d errors=%d warnings=%d info=%d issues=%d blockingCodes=%d peakHeap=%dMiB report=%s%n",
                zip.getFileName(), Files.size(zip) / 1024, guard / 1_000_000, total / 1_000_000,
                report.noticeCount(), report.errorCount(), report.warningCount(), report.infoCount(),
                result.issues().size(), result.issues().stream().filter(CanonicalValidator.Issue::blocking).count(),
                peak.get() / (1024 * 1024), report.path());
            result.issues().stream().filter(CanonicalValidator.Issue::blocking)
                .sorted(Comparator.comparingInt(CanonicalValidator.Issue::occurrenceCount).reversed()).limit(10)
                .forEach(i -> System.out.printf(Locale.ROOT, "BENCH_ERROR %s x%d file=%s %s%n",
                    i.code(), i.occurrenceCount(), i.fileName(), i.description()));
        }
    }
}
