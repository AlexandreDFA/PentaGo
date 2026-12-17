package pt.uminho.pentago.ingestion;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.canonical.GtfsFormatException;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class CanonicalValidatorTest {
    @TempDir Path temp;

    @Test
    void validFixtureProducesReportWithoutBlockingIssues() throws Exception {
        var validator = new CanonicalValidator(temp.resolve("reports"));
        var result = validator.validate(zip(fixture(false)), "op-valid", "ORIGINAL");
        assertTrue(Files.exists(Path.of(result.report().path())));
        assertEquals("ORIGINAL", result.report().stage());
        assertEquals(CanonicalValidator.VALIDATION_PROFILE, result.report().validationProfile());
        assertEquals(0, result.report().errorCount(), () -> "Erros inesperados: " + result.issues());
        assertTrue(result.issues().stream().noneMatch(CanonicalValidator.Issue::blocking));
        assertTrue(result.issues().stream().allMatch(i -> CanonicalValidator.SOURCE_VALIDATOR.equals(i.source())));
    }

    @Test
    void invalidReferenceIsABlockingErrorWithOriginalSeverity() throws Exception {
        var validator = new CanonicalValidator(temp.resolve("reports"));
        var result = validator.validate(zip(fixture(true)), "op-invalid", "PREPARED");
        var blocking = result.issues().stream().filter(CanonicalValidator.Issue::blocking).toList();
        assertFalse(blocking.isEmpty(), "A referência inválida deve bloquear a publicação");
        assertTrue(blocking.stream().allMatch(i -> "ERROR".equals(i.severity())));
        assertTrue(blocking.stream().anyMatch(i -> i.code().contains("foreign_key") || i.code().contains("reference")));
        assertEquals(blocking.stream().mapToInt(CanonicalValidator.Issue::occurrenceCount).sum(), result.report().errorCount());
    }

    @Test
    void overlappingBlockTripsRemainErrorAndAreNotDowngraded() throws Exception {
        var validator = new CanonicalValidator(temp.resolve("reports"));
        var result = validator.validate(zip(overlapping()), "op-overlap", "ORIGINAL");
        var overlap = result.issues().stream().filter(i -> i.code().equals("block_trips_with_overlapping_stop_times")).toList();
        assertFalse(overlap.isEmpty(), "O aviso/erro de sobreposição deve ser preservado: " + result.issues());
        assertTrue(overlap.stream().allMatch(i -> "ERROR".equals(i.severity()) && i.blocking()),
            "A gravidade MobilityData não pode ser reclassificada pelo PentaGo");
    }

    @Test
    void jobFormatMarkerIsReportedAsDataError() throws Exception {
        Path marker = temp.resolve("reports/op-marker/original.json");
        Files.createDirectories(marker.getParent());
        Files.writeString(marker, "{\"validatorStatus\":\"GTFS_FORMAT_ERROR\",\"message\":\"ZIP inseguro\",\"notices\":[]}");
        assertThrows(GtfsFormatException.class,
            () -> new CanonicalValidator(temp.resolve("reports")).parse(marker, "ORIGINAL"));
    }

    @Test
    void zipGuardRejectsUnsafeNamesAndDuplicates() throws Exception {
        Path unsafe = temp.resolve("unsafe.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(unsafe))) {
            zip.putNextEntry(new ZipEntry("../evil.txt"));
            zip.write("x".getBytes(StandardCharsets.UTF_8));
            zip.closeEntry();
        }
        var unsafeError = assertThrows(IOException.class, () -> CanonicalGtfs.verifyArchive(unsafe));
        assertTrue(unsafeError.getMessage().contains("raiz"));

        Path many = temp.resolve("many.zip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(many))) {
            for (int i = 0; i < 101; i++) {
                zip.putNextEntry(new ZipEntry("file" + i + ".txt"));
                zip.write("x\n".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        var manyError = assertThrows(IOException.class, () -> CanonicalGtfs.verifyArchive(many));
        assertTrue(manyError.getMessage().contains("Demasiadas"));
    }

    @Test
    void realTubFeedIsExplicitlySkippedWhenFixtureIsUnavailable() throws Exception {
        Path tub = Path.of("../../data/gtfs/BRG/tub_2026.zip");
        Assumptions.assumeTrue(Files.exists(tub), "Feed real TUB indisponível em " + tub.toAbsolutePath());
        var validator = new CanonicalValidator(temp.resolve("reports"));
        var result = validator.validate(tub, "op-real-tub", "ORIGINAL");
        assertFalse(result.issues().isEmpty());
        assertTrue(result.report().noticeCount() > 0);
    }

    private Path zip(Map<String, String> files) throws IOException {
        Path zip = temp.resolve("fixture-" + UUID.randomUUID() + ".zip");
        return writeZip(zip, files);
    }

    private static Path writeZip(Path zip, Map<String, String> files) throws IOException {
        try (var out = new ZipOutputStream(Files.newOutputStream(zip))) {
            for (var file : files.entrySet()) {
                out.putNextEntry(new ZipEntry(file.getKey() + ".txt"));
                out.write(file.getValue().getBytes(StandardCharsets.UTF_8));
                out.closeEntry();
            }
        }
        return zip;
    }

    private static Map<String, String> fixture(boolean invalidReference) {
        var files = new LinkedHashMap<String, String>();
        files.put("agency", "agency_id,agency_name,agency_url,agency_timezone\n"
            + "a,TUB fixture,https://www.tub.pt,Europe/Lisbon\n");
        files.put("stops", "stop_id,stop_name,stop_lat,stop_lon\n"
            + "a,Origem,41.55,-8.42\nb,Destino,41.56,-8.43\n");
        files.put("routes", "route_id,agency_id,route_short_name,route_long_name,route_type\n"
            + "r,a,1,Teste,3\n");
        files.put("trips", "route_id,service_id,trip_id\n"
            + (invalidReference ? "missing" : "r") + ",s,t\n");
        files.put("stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
            + "t,08:00:00,08:00:00,a,1\nt,08:10:00,08:10:00,b,2\n");
        files.put("calendar", "service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\n"
            + "s,1,1,1,1,1,1,1,20260101,20271231\n");
        return files;
    }

    private static Map<String, String> overlapping() {
        var files = fixture(false);
        files.put("trips", "route_id,service_id,trip_id,block_id\n"
            + "r,s,t1,b\nr,s,t2,b\n");
        files.put("stop_times", "trip_id,arrival_time,departure_time,stop_id,stop_sequence\n"
            + "t1,08:00:00,08:00:00,a,1\nt1,08:10:00,08:10:00,b,2\n"
            + "t2,08:05:00,08:05:00,a,1\nt2,08:15:00,08:15:00,b,2\n");
        return files;
    }
}
