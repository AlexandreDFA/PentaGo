package pt.uminho.pentago.foundation;

import java.nio.file.Files;
import java.nio.file.Path;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;
import static org.assertj.core.api.Assertions.*;

/** Execute the delivered evidence query against real, migrated schemas; no production data. */
class RnfObservationsIT {
    @Test void evidenceQueryUsesActualSchemaAndDetectsUnpaidTicket() throws Exception {
        Path root=Path.of(System.getProperty("pentago.root"));
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")
                .withDatabaseName("pentago_mobility")) {
            mysql.start();
            var source=new DriverManagerDataSource(mysql.getJdbcUrl(),"root",mysql.getPassword());
            var db=new JdbcTemplate(source);
            db.execute("CREATE DATABASE pentago_personal");
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            var personal=new DriverManagerDataSource(mysql.getJdbcUrl().replace("/pentago_mobility","/pentago_personal"),"root",mysql.getPassword());
            for(String module:new String[]{"account","ticketing"}) {
                String app=module.equals("account")?"account-api":"ticketing-api";
                Flyway.configure().dataSource(personal).table("flyway_"+module+"_history").baselineOnMigrate(true)
                    .baselineVersion("0").locations("filesystem:"+root.resolve("apps/"+app+"/src/main/resources/db/migration/"+module)).load().migrate();
            }
            String query=Files.readString(root.resolve("tests/rnf/observations.sql"));
            var json=new ObjectMapper();
            var before=json.readTree(db.queryForObject(query,String.class));
            assertThat(before.get("publication").isNull()).isTrue();
            assertThat(before.get("ticket_integrity").get("invalid_payment_links").asInt()).isZero();
            assertThat(before.get("scheduler").size()).isEqualTo(8);
            assertThat(before.get("publications_overdue").asInt()).isZero();
            db.update("INSERT INTO publication_batch(id,state,requested_by,reason,requested_at) VALUES ('synthetic','FAILED','fixture','synthetic',CURRENT_TIMESTAMP-INTERVAL 25 HOUR)");
            db.update("INSERT INTO pentago_personal.purchase(id_compra,valor,moeda,estado,percurso,preco_tipo,preco_mensagem) VALUES ('synthetic',1,'EUR','RECUSADO','{}','ESTIMATIVA','synthetic')");
            db.update("INSERT INTO pentago_personal.ticket(id_bilhete,id_compra,valor,moeda,percurso,estado) VALUES ('synthetic','synthetic',1,'EUR','{}','EMITIDO')");
            var after=json.readTree(db.queryForObject(query,String.class));
            assertThat(after.get("ticket_integrity").get("invalid_payment_links").asInt()).isEqualTo(1);
            assertThat(after.get("ticket_integrity").get("duplicates").asInt()).isZero();
            assertThat(after.get("publications_overdue").asInt()).isEqualTo(1);
        }
    }
}
