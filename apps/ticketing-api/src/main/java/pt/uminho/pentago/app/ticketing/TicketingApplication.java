package pt.uminho.pentago.app.ticketing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"pt.uminho.pentago.app.ticketing", "pt.uminho.pentago.ticketing"})
public class TicketingApplication {
    public static void main(String[] args) {
        pt.uminho.pentago.contracts.TransportSecurity.configure();
        SpringApplication.run(TicketingApplication.class, args);
    }
}
