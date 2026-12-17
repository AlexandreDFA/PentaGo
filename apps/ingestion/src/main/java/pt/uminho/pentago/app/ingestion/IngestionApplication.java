package pt.uminho.pentago.app.ingestion;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"pt.uminho.pentago.app.ingestion", "pt.uminho.pentago.ingestion"})
public class IngestionApplication {
    public static void main(String[] args) {
        // The dedicated validation Job uses this jar but no Spring context:
        // no database, no Kafka, no web server.
        if (ValidationJob.requested(args)) System.exit(ValidationJob.run(args));
        pt.uminho.pentago.contracts.TransportSecurity.configure();
        SpringApplication.run(IngestionApplication.class, args);
    }
}
