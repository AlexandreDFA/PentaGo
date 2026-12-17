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

/** Real MySQL: full publication search, stable identities and calendars before paging. */
class NetworkQueriesIT {
    private static String id(String name){return UUID.nameUUIDFromBytes(name.getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();}
    @SuppressWarnings("unchecked") private static List<Map<String,Object>> rows(Map<String,Object> response,String key){return (List<Map<String,Object>>)((Map<String,Object>)response.get("dados")).get(key);}
    @Test void searchesBeyondInitialPageAndKeepsCalendarsDirectionsAndExtendedTimes() {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")){
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            String version=id("network-version"),dataset=id("network-dataset"),operation=id("network-operation"),agency=id("network-agency");
            db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'tub','tub-direct','VALIDATED')",version);
            db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'PUBLISHED','fixture',CURRENT_TIMESTAMP+INTERVAL 1 HOUR)",operation,version);
            db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','agency','a')",agency);
            db.update("INSERT INTO agency_version(version_id,source_id,identity_id,name,timezone) VALUES (?,'a',?,'Operador de ensaio','Europe/Lisbon')",version,agency);
            var identities=new ArrayList<Object[]>();var routes=new ArrayList<Object[]>();var records=new ArrayList<Object[]>();
            for(int n=0;n<300;n++){String key=String.format("r%03d",n),route=id(key);identities.add(new Object[]{route,"tub","route",key});routes.add(new Object[]{version,key,route,"a",String.valueOf(n),String.format("Rede %03d",n)+(n==299?" Última ligação":"")});records.add(new Object[]{version,"routes","[\""+key+"\"]","0".repeat(64),"{\"route_type\":\"3\"}"});}
            db.batchUpdate("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,?,?,?)",identities);
            db.batchUpdate("INSERT INTO route_version(version_id,source_id,identity_id,agency_id,short_name,long_name) VALUES (?,?,?,?,?,?)",routes);
            db.batchUpdate("INSERT INTO canonical_record(version_id,entity,record_key,record_hash,payload) VALUES (?,?,?,?,?)",records);
            for(String stop:List.of("s1","s2")){db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'tub','stop',?)",id(stop),stop);db.update("INSERT INTO stop_version VALUES (?,?,?,?,41.55,-8.42)",version,stop,id(stop),"Paragem "+stop);}
            db.update("INSERT INTO service_calendar_version VALUES (?,'all','1111111','2026-01-01','2027-12-31'),(?,'none','0000000','2026-01-01','2027-12-31')",version,version);
            LocalDate day=LocalDate.of(2026,12,12);
            db.update("INSERT INTO service_exception_version VALUES (?,'removed',?,2),(?,'added',?,1)",version,day,version,day);
            db.update("INSERT INTO service_calendar_version VALUES (?,'removed','1111111','2026-01-01','2027-12-31')",version);
            for(String trip:List.of("inactive","removed","added","active","late","reverse")){
                String service=switch(trip){case "inactive"->"none";case "removed"->"removed";case "added"->"added";default->"all";};
                db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id,headsign,direction_id) VALUES (?,?,'r000',?,'Destino',?)",version,trip,service,trip.equals("reverse")?"1":"0");
                int departure=trip.equals("late")?88200:32400;
                db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,?,1,'s1',?,?),(?,?,2,'s2',?,?)",version,trip,departure,departure,version,trip,departure+600,departure+600);
            }
            // Every catalog fixture must have service: lines without trips are correctly hidden.
            for(int n=1;n<300;n++){
                String route=String.format("r%03d",n),trip="catalog-"+n;
                db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id) VALUES (?,?,?,'all')",version,trip,route);
                db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,?,1,'s1',32400,32400),(?,?,2,'s2',33000,33000)",version,trip,version,trip);
            }
            db.update("INSERT INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,"1".repeat(64));
            db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
            String cpVersion=id("cp-network-version"),cpAgency=id("cp-agency"),cpRoute=id("cp-r000"),cpStop=id("cp-s1");
            db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'cp','cp-direct','VALIDATED')",cpVersion);
            db.update("INSERT INTO transport_identity(id,feed_id,entity,source_key) VALUES (?,'cp','agency','a'),(?,'cp','route','r000'),(?,'cp','stop','s1')",cpAgency,cpRoute,cpStop);
            db.update("INSERT INTO agency_version VALUES (?,'a',?,'Ferrovia de ensaio','Europe/Lisbon')",cpVersion,cpAgency);
            db.update("INSERT INTO route_version VALUES (?,'r000',?,'a','0','Comboio de ensaio')",cpVersion,cpRoute);
            db.update("INSERT INTO canonical_record VALUES (?,'routes','[\"r000\"]',?,'{\"route_type\":\"2\"}')",cpVersion,"2".repeat(64));
            db.update("INSERT INTO stop_version VALUES (?,'s1',?,'Paragem s1',41.55,-8.42)",cpVersion,cpStop);
            db.update("INSERT INTO service_calendar_version VALUES (?,'cp-service','1111111','2026-01-01','2027-12-31')",cpVersion);
            db.update("INSERT INTO trip_version(version_id,source_id,route_id,service_id) VALUES (?,'cp-trip','r000','cp-service')",cpVersion);
            db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?,'cp-trip',1,'s1',32400,32400)",cpVersion);
            db.update("INSERT INTO dataset_feed VALUES (?,'cp',?)",dataset,cpVersion);
            db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact,instance_url) VALUES (?,?,?,'PUBLISHED','fixture','http://engine-fixture.invalid')",dataset,operation,dataset);
            db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,dataset);db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
            var traced=new JdbcTemplate(source){
                private boolean explained;
                @Override public List<Map<String,Object>> queryForList(String sql,Object...parameters){
                    if(!explained&&sql.startsWith("WITH catalogue_service_keys")){
                        explained=true;String plan=db.queryForObject("EXPLAIN FORMAT=JSON "+sql,String.class,parameters);
                        assertThat(plan).contains("materialized_from_subquery","sharing_temporary_table_with");
                        try{Path output=Path.of(System.getProperty("pentago.root"),".local/validation/catalogue-plan.json");java.nio.file.Files.createDirectories(output.getParent());java.nio.file.Files.writeString(output,plan);}
                        catch(java.io.IOException error){throw new IllegalStateException(error);}
                    }
                    return super.queryForList(sql,parameters);
                }
            };
            var p2=new TransportQueries(traced);
            var found=rows(p2.query("pesquisar-rede",Map.of("q","Última ligação","limite","10")),"resultados");
            assertThat(found).singleElement().satisfies(r->assertThat(r).containsEntry("id",id("r299")).containsEntry("modo","BUS"));
            var first=rows(p2.query("pesquisar-rede",Map.of("limite","250")),"resultados");var second=rows(p2.query("pesquisar-rede",Map.of("limite","250","inicio","250")),"resultados");
            assertThat(first).hasSize(250);assertThat(first.stream().map(r->r.get("id"))).doesNotContain(id("r299"));assertThat(second).hasSize(51);assertThat(first.stream().map(r->r.get("id"))).doesNotContainAnyElementsOf(second.stream().map(r->r.get("id")).toList());
            assertThat(rows(p2.query("pesquisar-rede",Map.of("q","%' OR 1=1 --")),"resultados")).isEmpty();
            assertThat(rows(p2.query("pesquisar-rede",Map.of("modo","RAIL")),"resultados")).singleElement().satisfies(r->assertThat(r).containsEntry("id",cpRoute));
            assertThat(rows(p2.query("pesquisar-rede",Map.of("q","Paragem s1")),"resultados")).extracting(r->r.get("id")).containsExactlyInAnyOrder(id("s1"),cpStop);
            assertThat(((Map<?,?>)p2.query("consultar-paragem",Map.of("id_paragem","cp_s1")).get("dados")).get("id_paragem")).isEqualTo(cpStop);
            var variants=rows(p2.query("consultar-variantes",Map.of("id_linha",id("r000"),"data",day.toString(),"limite","100")),"variantes");
            assertThat(variants).hasSize(2);assertThat(variants).extracting(r->r.get("sentido")).containsExactlyInAnyOrder("0","1");
            assertThat(variants).extracting(r->r.get("id_viagem")).doesNotContain("inactive","removed");
            var activeTimes=rows(p2.query("consultar-horarios-data",Map.of("id_linha",id("r000"),"id_paragem",id("s1"),"data",day.toString(),"limite","100")),"horarios");
            assertThat(activeTimes).extracting(r->r.get("id_viagem")).containsExactlyInAnyOrder("active","added","late","reverse");
            assertThat(rows(p2.query("consultar-variantes",Map.of("id_linha",id("r000"),"data",day.toString(),"limite","1")),"variantes")).hasSize(1);
            var schedule=rows(p2.query("consultar-horarios-data",Map.of("id_linha",id("r000"),"id_paragem",id("s1"),"data",day.toString(),"sentido","1","limite","1")),"horarios");
            assertThat(schedule).singleElement().satisfies(r->assertThat(r).containsEntry("id_viagem","reverse"));
            assertThat(rows(p2.query("consultar-horarios-data",Map.of("id_linha",id("r000"),"id_paragem",id("s1"),"data",day.toString(),"limite","100")),"horarios")).anySatisfy(r->assertThat(r).containsEntry("hora","24:30:00"));
            var pattern=p2.query("consultar-percurso",Map.of("id_linha",id("r000"),"id_viagem","active"));assertThat(rows(pattern,"paragens")).extracting(r->r.get("nome")).containsExactly("Paragem s1","Paragem s2");
            assertThatThrownBy(()->p2.query("pesquisar-rede",Map.of("versao_dados",id("old-dataset")))).isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        }
    }
}
