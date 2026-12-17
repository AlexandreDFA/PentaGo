package pt.uminho.pentago.ingestion.validation;

import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.canonical.GtfsFormatException;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import org.mobilitydata.gtfsvalidator.input.CountryCode;
import org.mobilitydata.gtfsvalidator.runner.*;
import org.mobilitydata.gtfsvalidator.util.VersionResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Wrapper around MobilityData Canonical GTFS Schedule Validator (v8.0.1).
 *
 * <p>MobilityData severity is preserved verbatim. Publication blocking is a
 * separate PentaGo decision: an ERROR blocks until corrected; WARNING/INFO do
 * not. No code is downgraded globally.</p>
 */
public final class CanonicalValidator {
    public static final String VALIDATOR_VERSION = "8.0.1";
    /** Bump when validator version or PentaGo publication policy changes. */
    public static final String VALIDATION_PROFILE = "gtfs-validator-8.0.1+pentago-v2";
    public static final String SOURCE_VALIDATOR = "VALIDATOR";
    public static final String SOURCE_CORRECTION = "CORRECTION";
    public static final String SOURCE_PIPELINE = "PIPELINE";
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int MAX_SAMPLES_IN_ROW = 100;

    private final Path reportRoot;

    public CanonicalValidator(Path reportRoot) {
        this.reportRoot = reportRoot;
    }

    public record Issue(String stage, String entity, String recordKey, String severity, boolean blocking,
                        String code, String description, int occurrenceCount, String fileName,
                        String fieldName, Long rowNumber, String sampleDetails, String source) {}

    public record Report(String stage, String validatorVersion, String validationProfile,
                         int noticeCount, int errorCount, int warningCount, int infoCount, String path) {}

    public record Result(List<Issue> issues, Report report) {}

    public Result validate(Path zipPath, String operationId, String stage) throws IOException {
        return parse(validateTo(zipPath, reportPath(operationId, stage), stage), stage);
    }

    /**
     * Runs only the validator and writes the complete report to {@code target}.
     * Used by the Kubernetes Job entrypoint, which has no database access.
     */
    public Path validateTo(Path zipPath, Path target, String stage) throws IOException {
        // Security controls must run before the validator reads the archive.
        CanonicalGtfs.verifyArchive(zipPath);
        Files.createDirectories(target.getParent());
        Path outDir = Files.createTempDirectory("pentago-gtfs-val-");
        try {
            var config = ValidationRunnerConfig.builder()
                .setGtfsSource(zipPath.toUri())
                .setOutputDirectory(outDir)
                .setCountryCode(CountryCode.forStringOrUnknown("PT"))
                .setNumThreads(2)
                .setSkipValidatorUpdate(true)
                .build();
            var runner = new ValidationRunner(new VersionResolver(ApplicationType.CLI));
            var status = runner.run(config);
            Path reportPath = outDir.resolve("report.json");
            if (!Files.exists(reportPath)) {
                throw new IOException("Validador canónico terminou sem relatório (" + status + ")");
            }
            publishReport(target, Files.readAllBytes(reportPath));
            return target;
        } finally {
            deleteQuietly(outDir);
        }
    }

    /** Runs in the Kubernetes Job: data errors produce a marker instead of a failed Job. */
    public Path validateJob(Path zipPath, Path target, String stage) throws IOException {
        try {
            return validateTo(zipPath, target, stage);
        } catch (GtfsFormatException error) {
            Files.createDirectories(target.getParent());
            var body = new LinkedHashMap<String, Object>();
            body.put("validatorStatus", "GTFS_FORMAT_ERROR");
            body.put("message", error.getMessage());
            body.put("notices", List.of());
            publishReport(target, JSON.writeValueAsBytes(body));
            return target;
        }
    }

    public Path reportPath(String operationId, String stage) {
        String op = operationId == null || operationId.isBlank() ? "anonymous" : operationId;
        return reportRoot.resolve(op).resolve(stage.toLowerCase(Locale.ROOT) + ".json");
    }

    private static void publishReport(Path target, byte[] bytes) throws IOException {
        Path partial = Files.createTempFile(target.getParent(), "report-", ".part");
        try {
            Files.write(partial, bytes);
            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(partial);
        }
    }

    public Result parse(Path reportPath, String stage) throws IOException {
        var report = JSON.readValue(Files.readString(reportPath), new TypeReference<Map<String, Object>>() {});
        if ("GTFS_FORMAT_ERROR".equals(Objects.toString(report.get("validatorStatus"), ""))) {
            throw new GtfsFormatException(Objects.toString(report.get("message"), "Feed GTFS inválido"));
        }
        String validatorVersion = Objects.toString(report.get("validatorVersion"), VALIDATOR_VERSION);
        @SuppressWarnings("unchecked")
        var notices = (List<Map<String, Object>>) report.getOrDefault("notices", List.of());
        var issues = new ArrayList<Issue>();
        int errors = 0, warnings = 0, infos = 0, codes = 0;
        for (var notice : notices) {
            String code = Objects.toString(notice.get("code"), "UNKNOWN");
            String severity = Objects.toString(notice.get("severity"), "INFO").toUpperCase(Locale.ROOT);
            int total = notice.get("totalNotices") instanceof Number n ? n.intValue() : 0;
            if (total == 0) continue;
            codes++;
            switch (severity) {
                case "ERROR" -> errors += total;
                case "WARNING" -> warnings += total;
                default -> infos += total;
            }
            @SuppressWarnings("unchecked")
            var samples = (List<Map<String, Object>>) notice.getOrDefault("sampleNotices", List.of());
            var kept = samples.size() > MAX_SAMPLES_IN_ROW ? samples.subList(0, MAX_SAMPLES_IN_ROW) : samples;
            var first = kept.isEmpty() ? Map.<String, Object>of() : kept.getFirst();
            String fileName = firstString(first, "filename", "childFilename");
            String fieldName = firstString(first, "fieldName", "childFieldName");
            Long row = first.get("csvRowNumber") instanceof Number n ? n.longValue() : null;
            String entity = fileName != null && fileName.endsWith(".txt")
                ? fileName.substring(0, fileName.length() - 4) : "dataset";
            // Validator sampling is preserved but never mistaken for the real occurrence count.
            String description = code + " (" + total + " ocorrências; " + samples.size() + " amostras)"
                + (fieldName != null ? " campo=" + fieldName : "")
                + (row != null ? " linha=" + row : "");
            issues.add(new Issue(stage, entity, extractKey(first), severity, "ERROR".equals(severity), code,
                truncate(description, 950), total, fileName, fieldName, row,
                kept.isEmpty() ? null : JSON.writeValueAsString(kept), SOURCE_VALIDATOR));
        }
        return new Result(issues, new Report(stage, validatorVersion, VALIDATION_PROFILE,
            codes, errors, warnings, infos, reportPath.toString()));
    }

    /**
     * Replaces only validator output for this stage. Corrections and other
     * pipeline findings are preserved because they describe the candidate and
     * must keep blocking it even after revalidation.
     */
    public void persist(JdbcTemplate db, String operationId, Result result) {
        persist(db, operationId, result, false);
    }

    public void persist(JdbcTemplate db, String operationId, Result result, boolean candidateOwned) {
        String issues = candidateOwned ? "candidate_validation_issue" : "validation_issue";
        String reports = candidateOwned ? "candidate_validation_report" : "validation_report";
        var report = result.report();
        db.update("DELETE FROM " + issues + " WHERE operation_id=? AND stage=? AND source=?",
            operationId, report.stage(), SOURCE_VALIDATOR);
        db.update("""
            INSERT INTO %s(operation_id,stage,validator_version,validation_profile,
              preparation_profile,notice_count,error_count,warning_count,info_count,report_path)
            VALUES (?,?,?,?,?,?,?,?,?,?)
            ON DUPLICATE KEY UPDATE validator_version=VALUES(validator_version),
              validation_profile=VALUES(validation_profile),preparation_profile=VALUES(preparation_profile),
              notice_count=VALUES(notice_count),error_count=VALUES(error_count),
              warning_count=VALUES(warning_count),info_count=VALUES(info_count),report_path=VALUES(report_path)
            """.formatted(reports), operationId, report.stage(), report.validatorVersion(), report.validationProfile(),
            "ORIGINAL".equals(report.stage()) ? null : CanonicalGtfs.CANONICAL_PREPARATION_PROFILE,
            report.noticeCount(), report.errorCount(), report.warningCount(), report.infoCount(), report.path());
        if (result.issues().isEmpty()) return;
        var batch = new ArrayList<Object[]>(result.issues().size());
        for (var i : result.issues()) {
            batch.add(new Object[]{
                operationId, i.entity(), i.recordKey(), i.severity(), i.blocking(), i.code(),
                truncate(i.description(), 950), i.stage(), i.fileName(), i.fieldName(), i.rowNumber(),
                i.occurrenceCount(), i.sampleDetails(), i.source()
            });
        }
        db.batchUpdate("""
            INSERT INTO %s(operation_id,entity,record_key,severity,blocking,code,description,
              stage,file_name,field_name,line_number,occurrence_count,sample_details,source)
            VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)
            """.formatted(issues), batch);
    }

    private static String firstString(Map<String, Object> values, String... keys) {
        for (String key : keys) {
            Object value = values.get(key);
            if (value != null && !value.toString().isBlank()) return value.toString();
        }
        return null;
    }

    private static String extractKey(Map<String, Object> sample) {
        for (String k : List.of("stopId", "routeId", "tripId", "serviceId", "agencyId", "shapeId",
                "childFieldValue", "fieldValue")) {
            Object v = sample.get(k);
            if (v != null && !v.toString().isBlank()) return v.toString();
        }
        return null;
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static void deleteQuietly(Path dir) {
        try (var walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try { Files.deleteIfExists(p); } catch (IOException ignored) {}
            });
        } catch (IOException ignored) {}
    }
}
