package pt.uminho.pentago.foundation;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;
import pt.uminho.pentago.ingestion.correction.CorrectionOverlay;
import pt.uminho.pentago.ingestion.projection.RelationalProjector;
import pt.uminho.pentago.ingestion.acquisition.GtfsAcquisitionRoute;

import java.io.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import com.sun.net.httpserver.HttpServer;
import org.apache.camel.impl.DefaultCamelContext;
import org.apache.camel.builder.RouteBuilder;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ingestion.*;
import pt.uminho.pentago.transport.TransportQueries;
import static org.assertj.core.api.Assertions.*;

class ProgrammedPipelineIT {
    @TempDir Path temp;
    @Test void importsValidatesApprovesAndPreservesCanonicalDataOnRealMysql() throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var camel=new DefaultCamelContext()) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Path root=Path.of(System.getProperty("pentago.root"));
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            Path zip=fixture();
            camel.addRoutes(new RouteBuilder(){public void configure(){from("direct:fetch-gtfs").process(e->Files.copy(zip,Path.of(e.getMessage().getHeader("TargetPath",String.class)),StandardCopyOption.REPLACE_EXISTING));}});camel.start();
            var pipeline=new ProgrammedPipeline(db,new TransactionTemplate(new DataSourceTransactionManager(source)),camel.createProducerTemplate(),temp.resolve("artifacts"));
            String rejected=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,rejected)).isEqualTo("PENDING");
            pipeline.decide(rejected,false,"gestor-teste","Primeira proposta rejeitada");
            String op=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("PENDING");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_time_version",Integer.class)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=?",Integer.class,op)).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage='PREPARED' AND blocking=TRUE",Integer.class,op)).isZero();
            pipeline.decide(op,true,"gestor-teste","Dados de teste verificados");
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("APPROVED");
            String version=db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,op);
            assertThat(db.queryForObject("SELECT changed FROM change_set WHERE operation_id=?",Long.class,op)).isZero();
            assertThat(db.queryForObject("SELECT inserted FROM change_set WHERE operation_id=?",Long.class,op)).isPositive();
            // Exercise the same projection used by the publication destination, after approval.
            new RelationalProjector(db,new CanonicalGtfs(db)).project("tub",version);
            assertThat(db.queryForObject("SELECT departure_seconds FROM stop_time_version WHERE stop_sequence=2",Integer.class)).isEqualTo(90600);
            Path output=new CanonicalGtfs(db).export(version,temp.resolve("engine.zip"));
            try(var exported=new ZipFile(output.toFile())) {
                assertThat(new String(exported.getInputStream(exported.getEntry("stop_times.txt")).readAllBytes())).contains("25:10:00");
                assertThat(exported.getEntry("fare_attributes.txt")).isNull();
                assertThat(exported.getEntry("fare_rules.txt")).isNull();
                assertThat(exported.getEntry("fare_products.txt")).isNotNull();
                assertThat(exported.getEntry("fare_leg_rules.txt")).isNotNull();
            }
            assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_inbox",Integer.class)).isPositive();
            assertThatThrownBy(()->pipeline.decide(op,true,"gestor-teste","duplicada")).isInstanceOf(IllegalStateException.class);
            var p2=new TransportQueries(db);assertThat(p2.query("consultar-operadores",Map.of()).get("codigo")).isEqualTo("SEM_VERSAO_VALIDA");
            // A candidate cannot leak into public reads before a coordinated publication.
            assertThat(db.queryForObject("SELECT COUNT(*) FROM agency_version",Integer.class)).isEqualTo(1);
            // Routing metadata is a fixture here; the actual MOTIS Job is exercised separately in K3d.
            String dataset=UUID.randomUUID().toString();
            db.update("INSERT INTO dataset_version VALUES (?, ?, CURRENT_TIMESTAMP)",dataset,CanonicalGtfs.hash("fixture".getBytes()));
            db.update("INSERT INTO dataset_feed VALUES (?,'tub',?)",dataset,version);
            db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact,instance_url) VALUES (?,?,?,'PUBLISHED','fixture','http://engine-fixture.invalid')",dataset,op,dataset);
            db.update("INSERT INTO publication(dataset_id,build_id) VALUES (?,?)",dataset,dataset);
            db.update("UPDATE publication_head SET publication_id=1 WHERE id=1");
            // Match the coordinated publisher: an approved operation is terminally
            // published before the next acquisition of that feed is admitted.
            db.update("UPDATE import_operation SET state='PUBLISHED' WHERE id=?",op);
            var published=p2.query("consultar-operadores",Map.of());assertThat(published.get("estado")).isEqualTo("OK");assertThat(published.get("versao_dados")).isEqualTo(dataset);
            // An inactive earlier departure must not consume the first page for a date.
            db.update("INSERT INTO service_calendar_version VALUES (?, 'inactive','0000000','2026-01-01','2027-12-31')",version);
            db.update("INSERT INTO trip_version VALUES (?, 'inactive','r','inactive',NULL,NULL,NULL)",version);
            db.update("INSERT INTO stop_time_version(version_id,trip_id,stop_sequence,stop_id,arrival_seconds,departure_seconds) VALUES (?, 'inactive',1,'a',0,0)",version);
            var dated=p2.query("consultar-horarios-data",Map.of("data","2026-12-10","limite","1"));
            @SuppressWarnings("unchecked") var datedData=(Map<String,Object>)dated.get("dados");
            @SuppressWarnings("unchecked") var datedTimes=(java.util.List<Map<String,Object>>)datedData.get("horarios");
            assertThat(datedTimes).hasSize(1);assertThat(datedTimes.getFirst().get("id_viagem")).isEqualTo("t");
            db.update("DELETE FROM stop_time_version WHERE version_id=? AND trip_id='inactive'",version);
            db.update("DELETE FROM trip_version WHERE version_id=? AND source_id='inactive'",version);
            db.update("DELETE FROM service_calendar_version WHERE version_id=? AND service_id='inactive'",version);
            String repeat=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,repeat)).isEqualTo("UNCHANGED");
            String repeatVersion=db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,repeat);
            assertThat(db.queryForObject("SELECT validation_profile FROM feed_version WHERE id=?",String.class,repeatVersion)).isEqualTo(CanonicalValidator.VALIDATION_PROFILE);
            // A validator/profile change must revalidate byte-identical data without creating a publication.
            db.update("UPDATE feed_version SET validation_profile='gtfs-validator-0.0.0+legacy' WHERE feed_id='tub'");
            String revalidated=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,revalidated)).isEqualTo("UNCHANGED");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=?",Integer.class,revalidated)).isEqualTo(2);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isEqualTo(1);
            // A snapshot already validated with the current profiles is reused without
            // another validation run; the active publication is untouched.
            String reused=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,reused)).isEqualTo("UNCHANGED");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=?",Integer.class,reused)).isZero();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Integer.class)).isEqualTo(1);
            var overlay=new CorrectionOverlay(db);overlay.propose("tub","stops","[\"a\"]","stop_name","Origem","Origem corrigida","Corrigir designação","Fixture de teste","gestor-teste");
            String corrected=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,corrected)).isEqualTo("PENDING");
            String newVersion=db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,corrected);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_version WHERE version_id=?",Integer.class,newVersion)).isZero();
            assertThat(db.queryForObject("SELECT name FROM stop_version WHERE version_id=? AND source_id='a'",String.class,version)).isEqualTo("Origem");
            assertThat(db.queryForObject("SELECT COUNT(DISTINCT identity_id) FROM stop_version WHERE source_id='a'",Integer.class)).isEqualTo(1);
            Path correctedZip=new CanonicalGtfs(db).export(newVersion,temp.resolve("corrected.zip"));try(var z=new ZipFile(correctedZip.toFile())){assertThat(new String(z.getInputStream(z.getEntry("stops.txt")).readAllBytes())).contains("Origem corrigida");}
            assertThat(p2.query("consultar-operadores",Map.of()).get("versao_dados")).isEqualTo(dataset);
            pipeline.decide(corrected,false,"gestor-teste","Teste de rejeição");
            assertThat(db.queryForObject("SELECT state FROM correction_revision",String.class)).isEqualTo("REJECTED");
            fixture(true);String invalid=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,invalid)).isEqualTo("BLOCKED");
            assertThat(db.queryForObject("SELECT publication_id FROM publication_head",Long.class)).isEqualTo(1L);
        }
    }
    @Test void historicalErrorDoesNotBlockCorrectedCandidate() throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var camel=new DefaultCamelContext()) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Path root=Path.of(System.getProperty("pentago.root"));
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            Path zip=fixtureWithEmptyStopName();
            camel.addRoutes(new RouteBuilder(){public void configure(){from("direct:fetch-gtfs").process(e->Files.copy(zip,Path.of(e.getMessage().getHeader("TargetPath",String.class)),StandardCopyOption.REPLACE_EXISTING));}});camel.start();
            var pipeline=new ProgrammedPipeline(db,new TransactionTemplate(new DataSourceTransactionManager(source)),camel.createProducerTemplate(),temp.resolve("artifacts"));
            new CorrectionOverlay(db).propose("tub","stops","[\"a\"]","stop_name","","Origem corrigida","Campo obrigatório vazio","Fixture de teste","gestor-teste");
            String op=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("PENDING");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage='ORIGINAL' AND blocking=TRUE",Integer.class,op)).isPositive();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage='PREPARED' AND blocking=TRUE",Integer.class,op)).isZero();
            assertThat(db.queryForObject("SELECT error_count FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=? AND stage='ORIGINAL'",Integer.class,op)).isPositive();
            assertThat(db.queryForObject("SELECT error_count FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.REPORTS+" WHERE operation_id=? AND stage='PREPARED'",Integer.class,op)).isZero();
            String version=db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,op);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_version WHERE version_id=?",Integer.class,version)).isZero();
            Path correctedZip=new CanonicalGtfs(db).export(version,temp.resolve("validated-corrected.zip"));
            try(var z=new ZipFile(correctedZip.toFile())) {
                assertThat(new String(z.getInputStream(z.getEntry("stops.txt")).readAllBytes())).contains("Origem corrigida");
            }
        }
    }
    @Test void correctionConflictSurvivesRevalidationAndBlocksCandidate() throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var camel=new DefaultCamelContext()) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Path root=Path.of(System.getProperty("pentago.root"));
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            Path zip=fixture();
            camel.addRoutes(new RouteBuilder(){public void configure(){from("direct:fetch-gtfs").process(e->Files.copy(zip,Path.of(e.getMessage().getHeader("TargetPath",String.class)),StandardCopyOption.REPLACE_EXISTING));}});camel.start();
            var pipeline=new ProgrammedPipeline(db,new TransactionTemplate(new DataSourceTransactionManager(source)),camel.createProducerTemplate(),temp.resolve("artifacts"));
            // The stored original value no longer matches the feed: applying it is a conflict.
            new CorrectionOverlay(db).propose("tub","stops","[\"a\"]","stop_name","Valor desatualizado","Origem corrigida","Conflito deliberado","Fixture de teste","gestor-teste");
            String op=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("BLOCKED");
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage='PREPARED' AND source='CORRECTION' AND code='CORRECTION_CONFLICT' AND blocking=TRUE",Integer.class,op)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM "+pt.uminho.pentago.ingestion.validation.ValidationReadModel.ISSUES+" WHERE operation_id=? AND stage='PREPARED' AND source='VALIDATOR'",Integer.class,op)).isPositive();
            assertThat(db.queryForObject("SELECT COUNT(*) FROM stop_version",Integer.class)).isZero();
        }
    }
    @Test void fallsBackToCkanWhenTheDirectSourceFails() throws Exception {
        byte[] zip=Files.readAllBytes(fixture());
        var http=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        http.createContext("/ckan",exchange->{
            String body="""
                {"success":true,"result":{"resources":[
                  {"id":"fixture-resource","name":"GTFS Fixture 2026","format":"ZIP","last_modified":"2026-05-20T13:35:57.144552","url":"http://127.0.0.1:PORT/download/fixture.zip"}
                ]}}
                """.replace("PORT",Integer.toString(http.getAddress().getPort()));
            byte[] data=body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200,data.length);exchange.getResponseBody().write(data);exchange.close();
        });
        http.createContext("/download/fixture.zip",exchange->{
            exchange.sendResponseHeaders(200,zip.length);exchange.getResponseBody().write(zip);exchange.close();
        });
        http.start();
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility");var camel=new DefaultCamelContext()) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Path root=Path.of(System.getProperty("pentago.root"));
            Flyway.configure().dataSource(source).locations("filesystem:"+root.resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            camel.addRoutes(new GtfsAcquisitionRoute());camel.start();
            String base="http://127.0.0.1:"+http.getAddress().getPort();
            db.update("UPDATE feed_source SET url='http://127.0.0.1:1/tub.zip' WHERE id='tub-direct'");
            db.update("UPDATE feed_source SET url=?,package_id='fixture-package',resource_id='fixture-resource' WHERE id='tub-map'",base+"/ckan");
            var pipeline=new ProgrammedPipeline(db,new TransactionTemplate(new DataSourceTransactionManager(source)),camel.createProducerTemplate(),temp.resolve("artifacts"));
            String op=pipeline.request("tub","gestor-teste");drain(db,pipeline);
            assertThat(db.queryForObject("SELECT state FROM import_operation WHERE id=?",String.class,op)).isEqualTo("PENDING");
            String version=db.queryForObject("SELECT feed_version FROM import_operation WHERE id=?",String.class,op);
            var row=db.queryForMap("SELECT source_id,source_revision,source_url FROM feed_version WHERE id=?",version);
            assertThat(row.get("source_id")).isEqualTo("tub-map");
            assertThat(row.get("source_revision")).isEqualTo("2026-05-20T13:35:57.144552");
            assertThat(row.get("source_url").toString()).endsWith("/download/fixture.zip");
        } finally { http.stop(0); }
    }
    private void drain(JdbcTemplate db,ProgrammedPipeline pipeline) {
        var stages=Map.of("pedidos","receber-map","recebidos","comparar-dados","diferencas","verificar-dados","verificados","classificar-validacao","aptos","preparar-propostas");
        while(true){var rows=db.queryForList("SELECT * FROM pipeline_outbox WHERE sent=FALSE ORDER BY sequence_id LIMIT 100");if(rows.isEmpty())return;
            for(var row:rows){String topic=row.get("topic").toString().replace("pentago.programados.","");if(stages.containsKey(topic)){
                if(topic.equals("verificados"))pipeline.consume("recordar-validacao",row.get("payload").toString());pipeline.consume(stages.get(topic),row.get("payload").toString());pipeline.consume(stages.get(topic),row.get("payload").toString());
            }db.update("UPDATE pipeline_outbox SET sent=TRUE WHERE id=?",row.get("id"));}
        }
    }
    private Path fixture() throws IOException {return fixture(false);}
    private Path fixture(boolean invalid) throws IOException {
        var files=new LinkedHashMap<String,String>();
        files.put("agency","agency_id,agency_name,agency_url,agency_timezone\na,TUB fixture,https://www.tub.pt,Europe/Lisbon\n");
        files.put("stops","stop_id,stop_name,stop_lat,stop_lon\na,Origem,41.55,-8.42\nb,Destino,41.56,-8.43\n");
        files.put("routes","route_id,agency_id,route_short_name,route_long_name,route_type\nr,a,1,Teste,3\n");
        files.put("trips","route_id,service_id,trip_id\n"+(invalid?"missing":"r")+",s,t\n");
        files.put("stop_times","trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt,25:00:00,25:00:00,a,1\nt,25:10:00,25:10:00,b,2\n");
        files.put("shapes","shape_id,shape_pt_lat,shape_pt_lon,shape_pt_sequence\ns,41.55,-8.42,0\n");
        files.put("fare_attributes","fare_id,price,currency_type,payment_method,transfers\nf,1.50,EUR,0,0\n");
        files.put("fare_rules","fare_id,route_id\nf,r\n");
        files.put("calendar","service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns,1,1,1,1,1,1,1,20260101,20271231\n");
        Path zip=temp.resolve("fixture.zip");try(var out=new ZipOutputStream(Files.newOutputStream(zip))){for(var f:files.entrySet()){out.putNextEntry(new ZipEntry(f.getKey()+".txt"));out.write(f.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();}}return zip;
    }
    private Path fixtureWithEmptyStopName() throws IOException {
        var files=new LinkedHashMap<String,String>();files.put("agency","agency_id,agency_name,agency_url,agency_timezone\na,TUB fixture,https://www.tub.pt,Europe/Lisbon\n");files.put("stops","stop_id,stop_name,stop_lat,stop_lon\na,,41.55,-8.42\nb,Destino,41.56,-8.43\n");files.put("routes","route_id,agency_id,route_short_name,route_long_name,route_type\nr,a,1,Teste,3\n");files.put("trips","route_id,service_id,trip_id\nr,s,t\n");files.put("stop_times","trip_id,arrival_time,departure_time,stop_id,stop_sequence\nt,08:00:00,08:00:00,a,1\nt,08:10:00,08:10:00,b,2\n");files.put("calendar","service_id,monday,tuesday,wednesday,thursday,friday,saturday,sunday,start_date,end_date\ns,1,1,1,1,1,1,1,20260101,20271231\n");
        Path zip=temp.resolve("fixture-empty-name.zip");try(var out=new ZipOutputStream(Files.newOutputStream(zip))){for(var f:files.entrySet()){out.putNextEntry(new ZipEntry(f.getKey()+".txt"));out.write(f.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8));out.closeEntry();}}return zip;
    }
}
