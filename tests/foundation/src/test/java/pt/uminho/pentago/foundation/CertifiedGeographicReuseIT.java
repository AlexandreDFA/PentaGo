package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.apache.camel.ProducerTemplate;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.comparison.ChangeSetBuilder;
import pt.uminho.pentago.ingestion.correction.CorrectionOverlay;
import pt.uminho.pentago.ingestion.messaging.*;
import pt.uminho.pentago.ingestion.preparation.*;
import pt.uminho.pentago.ingestion.validation.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class CertifiedGeographicReuseIT {
 @TempDir Path temp;
 @Test void reusesOnlyCertifiedBytesWithTheSameGeographicDependenciesAndNoCorrections() throws Exception {
  try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378").withDatabaseName("mobility")){
   mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
   Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root"),"apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
   var tx=new TransactionTemplate(new DataSourceTransactionManager(source));var gtfs=new CanonicalGtfs(db);var json=new ObjectMapper();
   String base=UUID.randomUUID().toString(),operation=UUID.randomUUID().toString();
   db.update("INSERT INTO feed_version(id,feed_id,source_id,raw_hash,status,validation_profile,preparation_profile) VALUES (?,'tub','tub-direct',?,'VALIDATED',?,?)",base,"1".repeat(64),CanonicalValidator.VALIDATION_PROFILE,CanonicalGtfs.CANONICAL_PREPARATION_PROFILE);
   operation(db,operation,base);
   gtfs.replace(base,"stops",List.of(Map.of("stop_id","a","stop_name","Original","stop_lat","0.5","stop_lon","0.5")));
   var documents=new TreeMap<String,String>();int offset=0;
   Path artifacts=temp.resolve("artifacts"),caop=artifacts.resolve("caop"),pbf=temp.resolve("minho.osm.pbf");Files.createDirectories(caop);Files.writeString(pbf,"synthetic-pbf-original");
   for(String code:new TreeSet<>(pt.uminho.pentago.contracts.MunicipalityScope.configured().keySet())){
    int x=offset++*4;
    String body="{\"type\":\"FeatureCollection\",\"features\":[{\"type\":\"Feature\",\"properties\":{\"dtmn\":\""+code+"\"},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[[["+x+",0],["+(x+3)+",0],["+(x+3)+",3],["+x+",3],["+x+",0]]]}}]}";
    documents.put(code,body);cache(caop,code,body);
   }
   var camel=mock(ProducerTemplate.class);var geography=new GeographicPreparation(db,tx,camel,artifacts,new OsmSource(camel,artifacts,pbf,false));
   geography.prepare(operation,"tub",base);String semantic=gtfs.semanticHash(base);db.update("UPDATE feed_version SET semantic_hash=? WHERE id=?",semantic,base);
   var validations=new AtomicInteger();ValidationExecutor executor=(id,stage,zip)->{validations.incrementAndGet();throw new IllegalStateException("FULL_PREPARATION_REQUIRED");};
   var outbox=new Outbox(db);var channel=new ArtifactChannel(db,outbox,1024);
   var builder=new ChangeSetBuilder(db,tx,gtfs,new CanonicalValidator(temp.resolve("validation")),executor,new ValidationIssues(db),50,geography,channel);
   var certificate=message(operation,base,base,"1".repeat(64));
   var fields=new LinkedHashMap<String,Object>(certificate.content());fields.putAll(Map.of("id_lote",operation,"id_mensagem",UUID.randomUUID().toString(),"id_conjunto_dados","tub","versao_esquema",4,"tipo","VERIFICACAO_CONCLUIDA","n_criticos",0,"semantic_hash",semantic,"perfil_validacao",CanonicalValidator.VALIDATION_PROFILE,"perfil_preparacao",CanonicalGtfs.CANONICAL_PREPARATION_PROFILE));
   builder.rememberValidation(PipelineMessage.from(fields));
   assertThat(geography.matchesSnapshot(base)).isTrue();
   long originals=db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=?",Long.class,base);
   var reusable=newMessage(db,base,"1".repeat(64));builder.build(reusable);
   assertThat(validations).hasValue(0);
   assertThat(db.queryForObject("SELECT equivalent_to FROM feed_version WHERE id=?",String.class,reusable.string("versao_map"))).isEqualTo(base);
   assertThat(db.queryForObject("SELECT COUNT(*) FROM change_record WHERE operation_id=?",Long.class,reusable.operationId())).isZero();
   assertThat(db.queryForObject("SELECT details FROM preparation_audit WHERE operation_id=? AND kind='CERTIFIED_REUSE'",String.class,reusable.operationId())).contains(base,"geographic_dependencies_verified");
   // The existing v4 candidate still crosses the verified block channel to F3.
   PipelineMessage manifest=null;
   for(String payload:db.queryForList("SELECT payload FROM pipeline_outbox WHERE message_key=? ORDER BY sequence_id",String.class,reusable.operationId())){
    var message=PipelineMessage.from(json.readValue(payload,Map.class));
    String transport=ArtifactChannel.transportType(message,ArtifactChannel.DIFFERENCES);
    if(transport.equals(ArtifactChannel.BLOCK))channel.receive("verification",message);
    else if(transport.equals(ArtifactChannel.END))manifest=message;
   }
   assertThat(manifest).isNotNull();assertThat(manifest.get("equivalente")).isEqualTo(true);
   Path received=channel.assemble("verification",manifest,temp.resolve("transport"));
   var ready=new LinkedHashMap<String,Object>(manifest.content());ready.putAll(Map.of("id_lote",manifest.operationId(),"id_mensagem",manifest.id(),"id_conjunto_dados","tub","versao_esquema",4,"tipo",manifest.type(),"ref_candidato",received.toString()));
   new CandidateVerifier(db,tx,new CanonicalValidator(temp.resolve("verification")),executor,outbox).verify(PipelineMessage.from(ready));
   assertThat(validations).hasValue(0);
   assertThat(db.queryForObject("SELECT COUNT(*) FROM pipeline_outbox WHERE topic='pentago.programados.verificados' AND message_key=?",Long.class,reusable.operationId())).isEqualTo(1);
   assertThat(db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=?",Long.class,base)).isEqualTo(originals);
   assertThat(db.queryForObject("SELECT COUNT(*) FROM publication",Long.class)).isZero();
   // New bytes, profiles, boundaries, OSM, corrections and absent certificates never skip validation.
   var requestedReprocess=newMessage(db,base,"1".repeat(64));
   db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,'REPROCESSING','{}')",requestedReprocess.operationId());
   assertFull(builder,requestedReprocess);
   var withoutGeography=new ChangeSetBuilder(db,tx,gtfs,new CanonicalValidator(temp.resolve("validation-disabled")),executor,new ValidationIssues(db),50,null,channel);
   assertFull(withoutGeography,newMessage(db,base,"1".repeat(64)));
   assertFull(builder,newMessage(db,base,"2".repeat(64)));
   db.update("UPDATE preparation_certificate SET validation_profile='legacy' WHERE version_id=?",base);
   assertFull(builder,newMessage(db,base,"1".repeat(64)));
   db.update("UPDATE preparation_certificate SET validation_profile=? WHERE version_id=?",CanonicalValidator.VALIDATION_PROFILE,base);
   Files.writeString(pbf,"synthetic-pbf-replacement");assertThat(geography.matchesSnapshot(base)).isFalse();assertFull(builder,newMessage(db,base,"1".repeat(64)));Files.writeString(pbf,"synthetic-pbf-original");
   cache(caop,"0302",documents.get("0302").replace("3,3","2.9,3"));assertThat(geography.matchesSnapshot(base)).isFalse();assertFull(builder,newMessage(db,base,"1".repeat(64)));cache(caop,"0302",documents.get("0302"));
   var correction=new CorrectionOverlay(db).propose("tub","stops","[\"a\"]","stop_name","Original","Corrigido","Fixture","Fixture","tester");
   assertFull(builder,newMessage(db,base,"1".repeat(64)));db.update("UPDATE correction_revision SET state='REJECTED' WHERE id=?",correction);
   db.update("DELETE FROM preparation_certificate WHERE version_id=?",base);assertFull(builder,newMessage(db,base,"1".repeat(64)));
   verifyNoInteractions(camel);
  }
 }
 private void cache(Path directory,String code,String body)throws Exception{String hash=CanonicalGtfs.hash(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));Files.writeString(directory.resolve(hash+".geojson"),body);Files.writeString(directory.resolve(code+".sha256"),hash);}
 private void operation(JdbcTemplate db,String operation,String version){db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'RECEIVED','fixture',CURRENT_TIMESTAMP+INTERVAL 1 HOUR)",operation,version);}
 private PipelineMessage newMessage(JdbcTemplate db,String base,String raw)throws Exception{
  String version=UUID.randomUUID().toString(),operation=UUID.randomUUID().toString();operation(db,operation,base);return message(operation,version,base,raw);
 }
 private PipelineMessage message(String operation,String version,String base,String raw)throws Exception{
  Path archive=temp.resolve(operation).resolve("original.zip");Files.createDirectories(archive.getParent());Files.writeString(archive,"synthetic source bytes; full validator is a test boundary");
  var fields=new LinkedHashMap<String,Object>();fields.putAll(Map.of("id_lote",operation,"id_mensagem",UUID.randomUUID().toString(),"id_conjunto_dados","tub","versao_esquema",4,"tipo","DADOS_MAP","versao_map",version,"versao_base",base,"checksum_sha256",raw,"source_id","tub-direct","ref_original",archive.toString()));fields.put("ref_staging",archive.toString());return PipelineMessage.from(fields);
 }
 private void assertFull(ChangeSetBuilder builder,PipelineMessage message){assertThatThrownBy(()->builder.build(message)).isInstanceOf(IllegalStateException.class).hasMessage("FULL_PREPARATION_REQUIRED");}
}
