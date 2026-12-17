package pt.uminho.pentago.foundation;

import java.nio.file.Path;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.transport.TransportQueries;
import static org.assertj.core.api.Assertions.*;

class OperatorDetailsIT {
 @Test void exposesOnlyThePublishedOfficialWebsiteWithoutInventingMissingLinks(){
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")){
   mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
   Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root"),"apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
   String version=UUID.randomUUID().toString(),old=UUID.randomUUID().toString(),agency=UUID.randomUUID().toString(),dataset=UUID.randomUUID().toString(),operation=UUID.randomUUID().toString();
   db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'tub','tub-direct','VALIDATED'),(?,'tub','tub-direct','VALIDATED')",version,old);
   db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','agency','a')",agency);
   db.update("INSERT INTO agency_version VALUES (?,'a',?,'Operador publicado','Europe/Lisbon'),(?,'a',?,'Operador antigo','Europe/Lisbon')",version,agency,old,agency);
   db.update("INSERT INTO canonical_record VALUES (?,'agency','[\"a\"]',?,'{\"agency_url\":\"https://www.tub.pt/\"}'),(?,'agency','[\"a\"]',?,'{\"agency_url\":\"https://old.invalid/\"}')",version,"0".repeat(64),old,"1".repeat(64));
   db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'PUBLISHED','fixture',CURRENT_TIMESTAMP+INTERVAL 1 HOUR)",operation,version);
   db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,"2".repeat(64));db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
   db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact,instance_url) VALUES (?,?,?,'PUBLISHED','fixture','http://engine.invalid')",dataset,operation,dataset);
   db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,dataset);db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
   var p2=new TransportQueries(db);
   var details=(Map<?,?>)p2.query("consultar-operador",Map.of("id_operador",agency)).get("dados");
   assertThat(details.get("website")).isEqualTo("https://www.tub.pt/");
   assertThat(details.get("nome")).isEqualTo("Operador publicado");
   db.update("DELETE FROM canonical_record WHERE version_id=?",version);
   assertThat(((Map<?,?>)p2.query("consultar-operador",Map.of("id_operador",agency)).get("dados")).get("website")).isNull();
  }
 }
}
