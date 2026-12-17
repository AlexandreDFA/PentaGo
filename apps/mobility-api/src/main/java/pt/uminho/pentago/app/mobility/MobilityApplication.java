package pt.uminho.pentago.app.mobility;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"pt.uminho.pentago.app.mobility", "pt.uminho.pentago.planning", "pt.uminho.pentago.transport", "pt.uminho.pentago.connections", "pt.uminho.pentago.alerts"})
public class MobilityApplication {
    public static void main(String[] args) {
        pt.uminho.pentago.contracts.TransportSecurity.configure();
        SpringApplication.run(MobilityApplication.class, args);
    }
}
