package pt.uminho.pentago.app.account;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = {"pt.uminho.pentago.app.account", "pt.uminho.pentago.favorites", "pt.uminho.pentago.accounts"})
public class AccountApplication {
    public static void main(String[] args) {
        pt.uminho.pentago.contracts.TransportSecurity.configure();
        SpringApplication.run(AccountApplication.class, args);
    }
}
