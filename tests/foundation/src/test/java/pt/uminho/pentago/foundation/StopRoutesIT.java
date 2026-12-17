package pt.uminho.pentago.foundation;

import java.nio.file.Path;
import java.time.LocalDate;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.transport.TransportQueries;
import static org.assertj.core.api.Assertions.*;

class StopRoutesIT {
    private static String id(String name){return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();}
    @SuppressWarnings("unchecked")
    private static Map<String,Object> stop(TransportQueries p2,String key){return (Map<String,Object>)p2.query("consultar-paragem",Map.of("id_paragem",key)).get("dados");}
    @Test void resolvesPlatformsBeforeTimetablesAndPreservesFutureCalendarsAndPublication() {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")){
            mysql.start();var db=new JdbcTemplate(new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword()));
            Flyway.configure().dataSource(db.getDataSource()).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            String version=id("stop-current"),previous=id("stop-previous"),dataset=id("stop-dataset"),operation=id("stop-operation"),agency=id("stop-agency");
            db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'tub','tub-direct','VALIDATED'),(?,'tub','tub-direct','VALIDATED')",version,previous);
            db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','agency','stop-agency')",agency);
            db.update("INSERT INTO agency_version VALUES (?,'a',?,'Operador de ensaio','Europe/Lisbon'),(?,'a',?,'Operador anterior','Europe/Lisbon')",version,agency,previous,agency);
            for(String key:List.of("station","platform1","platform2","elsewhere")){
                db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','stop',?)",id(key),key);
                db.update("INSERT INTO stop_version VALUES (?,?,?,?,41.55,-8.42),(?,?,?,?,41.55,-8.42)",version,key,id(key),key,previous,key,id(key),key);
                String parent=key.startsWith("platform")?",\"parent_station\":\"station\"":"";
                db.update("INSERT INTO canonical_record VALUES (?,'stops',?,?,CAST(? AS JSON))",version,"[\""+key+"\"]","0".repeat(64),"{\"stop_id\":\""+key+"\""+parent+"}");
            }
            LocalDate today=LocalDate.now(java.time.ZoneId.of("Europe/Lisbon"));
            db.update("INSERT INTO service_calendar_version VALUES (?,'active','1111111',?,?),(?,'expired','1111111',?,?),(?,'future','1111111',?,?),(?,'none','0000000',?,?)",version,today.minusDays(30),today.plusDays(30),version,today.minusDays(30),today.minusDays(10),version,today.plusDays(1),today.plusDays(30),version,today,today.plusDays(30));
            for(int n=1;n<=6;n++){
                String route="route"+n,service=switch(n){case 3->"expired";case 4->"future";case 5->"none";default->"active";};
                db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','route',?)",id(route),route);
                db.update("INSERT INTO route_version VALUES (?,?,?,'a',?,?)",version,route,id(route),String.valueOf(n),route);
                db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id) VALUES (?,?,?,?)",version,"trip"+n,route,service);
                db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,?,1,?,28800,28800)",version,"trip"+n,n==6?"elsewhere":n==2?"platform2":"platform1");
            }
            // Same route served twice must still appear once; unpublished data stays invisible.
            db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id) VALUES (?,'duplicate','route1','active')",version);
            db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,'duplicate',1,'platform1',32400,32400)",version);
            db.update("INSERT INTO route_version VALUES (?,'route6',?,'a','OLD','Only historical')",previous,id("route6"));
            db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id) VALUES (?,'old-trip','route6','old-service')",previous);
            db.update("INSERT INTO service_calendar_version VALUES (?,'old-service','1111111',?,?)",previous,today.minusDays(1),today.plusDays(30));
            db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,'old-trip',1,'platform1',32400,32400)",previous);
            db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,"1".repeat(64));
            db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
            db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'PUBLISHED','fixture',CURRENT_TIMESTAMP+INTERVAL 1 HOUR)",operation,version);
            db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact,instance_url) VALUES (?,?,?,'PUBLISHED','fixture','http://unused.invalid')",dataset,operation,dataset);
            db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,dataset);
            db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
            var p2=new TransportQueries(db);
            var station=stop(p2,id("station"));
            var lines=(List<Map<String,Object>>)station.get("linhas");
            assertThat(lines).extracting(row->row.get("id_linha")).containsExactly(id("route1"),id("route2"),id("route4"));
            assertThat(station).doesNotContainKey("version_id");
            assertThat((List<Map<String,Object>>)stop(p2,"tub_platform1").get("linhas")).extracting(row->row.get("id_linha")).containsExactly(id("route1"),id("route4"));
            assertThat((List<?>)stop(p2,id("platform2")).get("linhas")).hasSize(1);
            assertThat((List<Map<String,Object>>)stop(p2,id("elsewhere")).get("linhas")).extracting(row->row.get("id_linha")).containsExactly(id("route6"));
        }
    }
}
