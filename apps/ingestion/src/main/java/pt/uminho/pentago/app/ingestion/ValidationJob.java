package pt.uminho.pentago.app.ingestion;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;

/**
 * Execution entrypoint of the dedicated GTFS validation Job.
 *
 * <p>It deliberately avoids Spring, the database and Kafka: the Job only reads
 * one archive from the shared artifacts volume and writes one complete report.
 * Reusing the same jar keeps a single validator implementation.</p>
 */
public final class ValidationJob {
    public static final String INPUT = "--validation-input";
    public static final String OUTPUT = "--validation-output";
    public static final String STAGE = "--validation-stage";

    private ValidationJob() {}

    public static boolean requested(String[] args) {
        for (String arg : args) if (arg.startsWith(INPUT + "=")) return true;
        return false;
    }

    public static int run(String[] args) {
        Map<String, String> values = new HashMap<>();
        for (String arg : args) {
            int separator = arg.indexOf('=');
            if (arg.startsWith("--") && separator > 2) values.put(arg.substring(0, separator), arg.substring(separator + 1));
        }
        String input = values.get(INPUT), output = values.get(OUTPUT);
        String stage = values.getOrDefault(STAGE, "PREPARED").toUpperCase(Locale.ROOT);
        if (input == null || output == null) {
            System.err.println("Validação GTFS: faltam " + INPUT + " e " + OUTPUT);
            return 2;
        }
        try {
            Path report = Path.of(output);
            new CanonicalValidator(report.getParent()).validateJob(Path.of(input), report, stage);
            System.out.println("GTFS_VALIDATION_REPORT " + report.toAbsolutePath());
            return 0;
        } catch (Exception error) {
            System.err.println("Validação GTFS falhou: " + error.getMessage());
            return 1;
        }
    }
}
