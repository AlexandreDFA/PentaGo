package pt.uminho.pentago.app.ingestion;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import pt.uminho.pentago.contracts.RealtimeSources;
import org.apache.camel.builder.RouteBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.ProgrammedPipeline;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.projection.RelationalProjector;
import pt.uminho.pentago.ingestion.preparation.OsmSource;
import pt.uminho.pentago.ingestion.support.TransientFailures;

/** One operational worker replica initially; all jobs/names and publication transitions are persisted. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
@org.springframework.boot.autoconfigure.condition.ConditionalOnExpression("'${pentago.ingestion.role:combined}' != 'worker'")
final class PublicationCoordinator extends RouteBuilder {
    private final JdbcTemplate db;
    private final KubernetesRuntime runtime;
    private final Path artifacts;
    private final TransactionTemplate tx;
    private final pt.uminho.pentago.ingestion.publication.PublicationBatches batches;
    private final long windowSeconds,candidateTimeout,buildTimeout;
    private final java.util.concurrent.atomic.AtomicBoolean ticking=new java.util.concurrent.atomic.AtomicBoolean(false);
    PublicationCoordinator(JdbcTemplate db,KubernetesRuntime runtime,PlatformTransactionManager manager,
            pt.uminho.pentago.ingestion.publication.PublicationBatches batches,
            @Value("${pentago.artifacts:/artifacts}") String root,
            @Value("${pentago.publication.window-seconds:60}") long windowSeconds,
            @Value("${pentago.publication.candidate-timeout-seconds:180}") long candidateTimeout,
            @Value("${pentago.publication.build-timeout-seconds:1200}") long buildTimeout) {
        this.db=db;this.runtime=runtime;this.artifacts=Path.of(root);this.batches=batches;
        this.windowSeconds=windowSeconds;this.candidateTimeout=candidateTimeout;this.buildTimeout=buildTimeout;
        tx=new TransactionTemplate(manager);
    }
    public void configure(){from("timer:p7-publication?period=3000&delay=10000").routeId("p7-publication").process(e->tick());}
    void tick() throws Exception {
        if(!ticking.compareAndSet(false,true))return;
        try {
            rollbacks();
            for(var old:db.queryForList("SELECT b.id FROM routing_build b WHERE b.retired_at IS NULL AND b.state IN ('PUBLISHED','SUPERSEDED','FAILED') AND b.id NOT IN (SELECT p.build_id FROM publication_head h JOIN publication p ON p.id=h.publication_id) AND NOT EXISTS(SELECT 1 FROM publication_batch pb WHERE pb.build_id=b.id AND pb.active_key=1) AND b.deactivated_at IS NOT NULL AND b.deactivated_at<DATE_SUB(CURRENT_TIMESTAMP,INTERVAL 120 SECOND)")) {
                runtime.retire(old.get("id").toString());db.update("UPDATE routing_build SET retired_at=CURRENT_TIMESTAMP WHERE id=?",old.get("id"));
            }
            var batch=batches.next(windowSeconds);if(batch.isEmpty())return;
            String id=batch.get("id").toString();
            try {
                Instant frozen=((java.sql.Timestamp)batch.get("frozen_at")).toInstant();
                if(frozen.plusSeconds(buildTimeout+candidateTimeout).isBefore(Instant.now())) {batches.fail(id,"Tempo limite da construção/publicação excedido");return;}
                if("PREPARING".equals(batch.get("state")))prepare(batch);
                batch=db.queryForMap("SELECT * FROM publication_batch WHERE id=?",id);
                if(batch.get("build_id")==null)return;
                var build=db.queryForMap("SELECT * FROM routing_build WHERE id=?",batch.get("build_id"));
                String bid=build.get("id").toString(),root=build.get("artifact").toString();
                if(build.get("built_at")==null) {
                    runtime.build(bid,root);String state=runtime.buildState(bid);
                    if(state.equals("FAILED")){fail(batch,build,"MOTIS Job falhou; consultar logs Kubernetes");return;}
                    if(!state.equals("READY"))return;
                    db.update("UPDATE routing_build SET built_at=CURRENT_TIMESTAMP(6) WHERE id=?",bid);
                }
                String url=runtime.start(bid,root);
                db.update("UPDATE publication_batch SET state='CANDIDATE',candidate_since=COALESCE(candidate_since,CURRENT_TIMESTAMP(6)) WHERE id=?",id);
                db.update("UPDATE routing_build SET instance_url=? WHERE id=?",url,bid);
                db.update("UPDATE import_operation SET state='CANDIDATE' WHERE id IN (SELECT operation_id FROM publication_batch_item WHERE batch_id=?)",id);
                var since=db.queryForObject("SELECT candidate_since FROM publication_batch WHERE id=?",java.sql.Timestamp.class,id);
                if(since.toInstant().plusSeconds(candidateTimeout).isBefore(Instant.now())){fail(batch,build,"Candidato não passou as verificações funcionais dentro do prazo");return;}
                if(!verifyPreparedArtifacts(Path.of(root))){fail(batch,build,"Integridade dos artefactos do candidato inválida");return;}
                if(runtime.healthy(url)&&candidateMatches(url,batch.get("dataset_id").toString()))publish(batch,build);
            } catch(Exception error) {
                if(TransientFailures.isTransient(error))org.slf4j.LoggerFactory.getLogger(getClass()).warn("Publicação {} aguarda recuperação: {}",id,ProgrammedPipeline.brief(error));
                else batches.fail(id,ProgrammedPipeline.brief(error));
            }
        }finally{ticking.set(false);}
    }
    private void fail(Map<String,Object> batch,Map<String,Object> build,String error) {
        batches.fail(batch.get("id").toString(),error);
        db.update("UPDATE routing_build SET state='FAILED',error_message=?,deactivated_at=CURRENT_TIMESTAMP(6) WHERE id=?",error,build.get("id"));
    }
    private void rollbacks() throws Exception {
        for(var a:db.queryForList("SELECT a.*,p.dataset_id,p.build_id,b.artifact FROM publication_action a JOIN publication p ON p.id=a.target_publication JOIN routing_build b ON b.id=p.build_id WHERE a.state='REQUESTED' ORDER BY a.created_at LIMIT 1")) {
            String bid=a.get("build_id").toString(); String url=runtime.start(bid,a.get("artifact").toString());
            if(!runtime.healthy(url)||!candidateMatches(url,a.get("dataset_id").toString()))return;
            tx.executeWithoutResult(status->{
                Long current=db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1 FOR UPDATE",Long.class);
                if(!Objects.equals(current,a.get("base_publication"))){db.update("UPDATE publication_action SET state='OBSOLETE' WHERE id=?",a.get("id"));return;}
                db.update("INSERT INTO publication(dataset_id,build_id,previous_id) VALUES (?,?,?)",a.get("dataset_id"),bid,current);
                Long next=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
                db.update("UPDATE routing_build SET deactivated_at=CURRENT_TIMESTAMP(6) WHERE id IN (SELECT build_id FROM publication WHERE id=?) AND id<>?",current,bid);
                db.update("UPDATE routing_build SET deactivated_at=NULL WHERE id=?",bid);
                db.update("UPDATE publication_head SET publication_id=? WHERE id=1",next);
                db.update("UPDATE routing_build SET retired_at=NULL,state='PUBLISHED',instance_url=? WHERE id=?",url,bid);
                db.update("UPDATE publication_action SET state='COMPLETED' WHERE id=?",a.get("id"));
            });
        }
    }
    private boolean verifyPreparedArtifacts(Path root) throws java.io.IOException {
        Path osm=root.resolve("region.osm.pbf"),checksum=root.resolve("region.osm.pbf.sha256");
        if(!Files.exists(osm)||!Files.exists(checksum)||!CanonicalGtfs.fileHash(osm).equals(Files.readString(checksum).strip().split(" ")[0]))return false;
        try(var files=Files.list(root)) {
            for(Path archive:files.filter(p->p.toString().endsWith(".zip")).toList()) {
                Path reference=archive.resolveSibling(archive.getFileName()+".sha256");
                if(!Files.exists(reference)||!CanonicalGtfs.fileHash(archive).equals(Files.readString(reference).strip()))return false;
                CanonicalGtfs.verifyArchive(archive);
            }
        }
        return true;
    }
    private void writeArtifact(Path target,String content) throws java.io.IOException {
        if(Files.exists(target) && Files.readString(target).equals(content))return;
        Path partial=Files.createTempFile(target.getParent(),target.getFileName().toString(),".part");
        try{Files.writeString(partial,content);Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(partial);}
    }
    private boolean candidateMatches(String url,String dataset) {
        return new CandidateProbe(db,runtime).verify(url,dataset);
    }
    private void prepare(Map<String,Object> batch) throws Exception {
        String id=batch.get("id").toString(),dataset=batch.get("dataset_id").toString();
        var items=db.queryForList("SELECT * FROM publication_batch_item WHERE batch_id=? ORDER BY feed_id",id);
        for(var item:items)new RelationalProjector(db,new CanonicalGtfs(db)).project(item.get("feed_id").toString(),item.get("version_id").toString());
        var previous=db.queryForList("SELECT * FROM routing_build WHERE dataset_id=? AND built_at IS NOT NULL ORDER BY built_at DESC",dataset);
        for(var reusable:previous)if(verifyPreparedArtifacts(Path.of(reusable.get("artifact").toString()))) {
            if("FAILED".equals(reusable.get("state")))runtime.retire(reusable.get("id").toString());
            attach(batch,reusable.get("id").toString());return;
        }
        var versions=new TreeMap<String,String>();
        for(var row:db.queryForList("SELECT feed_id,version_id FROM dataset_feed WHERE dataset_id=?",dataset))versions.put(row.get("feed_id").toString(),row.get("version_id").toString());
        var source=new tools.jackson.databind.ObjectMapper().readValue(batch.get("osm_asset").toString(),new tools.jackson.core.type.TypeReference<Map<String,String>>(){});
        String osmHash=source.get("sha256"),bounds=source.get("bounds"),osmProfile=source.get("profile");
        if(!Set.of(OsmSource.PROVIDED_PROFILE,OsmSource.EXTRACT_PROFILE,OsmSource.LEGACY_EXTRACT_PROFILE).contains(osmProfile)||!osmHash.matches("[a-f0-9]{64}")||!bounds.matches("[-0-9.,]+"))throw new IllegalStateException("Referência OSM inválida");
        Path osmPath=artifacts.resolve("osm").resolve(osmHash+".osm.pbf");
        if(!Files.exists(osmPath)||!CanonicalGtfs.fileHash(osmPath).equals(osmHash))throw new IllegalStateException("OSM capturado ausente ou alterado; publicação preservada");
        String day=batch.get("first_day").toString(),hash=db.queryForObject("SELECT content_hash FROM dataset_version WHERE id=?",String.class,dataset);
        String buildId=UUID.randomUUID().toString();
        Path root=artifacts.resolve("builds").resolve(buildId);Files.createDirectories(root);
        var config=new StringBuilder("osm: "+root.resolve("region.osm.pbf")+"\ntiles:\n  profile: /tiles-profiles/full.lua\n  db_size: 274877906944\n  flush_threshold: 100000\ntimetable:\n  first_day: \"").append(day).append("\"\n  num_days: 92\n  with_shapes: true\n  update_interval: 10\n  http_timeout: 5\n  incremental_rt_update: false\n  merge_dupes_intra_src: false\n  merge_dupes_inter_src: false\n  datasets:\n");
        for(var entry:versions.entrySet()) {
            // Revalidate archive integrity and bind each artifact to a checksum.
            Path zip=root.resolve(entry.getKey()+".zip");
            Path checksum=zip.resolveSibling(zip.getFileName()+".sha256");
            if(Files.exists(zip) && (!Files.exists(checksum)||!Files.readString(checksum).strip().equals(CanonicalGtfs.fileHash(zip))))Files.delete(zip);
            if(!Files.exists(zip))new CanonicalGtfs(db).export(entry.getValue(),zip,CanonicalGtfs.ExportProfile.MOTIS);
            CanonicalGtfs.verifyArchive(zip);writeArtifact(checksum,CanonicalGtfs.fileHash(zip));
            config.append("    ").append(entry.getKey()).append(":\n      path: ").append(zip).append("\n      extend_calendar: false\n");
            if(RealtimeSources.configured().stream().anyMatch(feed->feed.source().equals(entry.getKey()) && feed.type().equals("trip_updates")))config.append("      rt:\n        - url: ").append(pt.uminho.pentago.contracts.TransportSecurity.enabled()?"http://127.0.0.1:8081":"http://ingestion:8080").append("/internal/gtfsrt/").append(dataset).append("/").append(entry.getKey()).append("/trip_updates.pb\n");
        }
        config.append("street_routing: true\nosr_footpath: true\ngeocoding: true\nreverse_geocoding: true\nserver:\n  host: 0.0.0.0\n  port: 8080\n");
        writeArtifact(root.resolve("osm-source.txt"),osmPath+"\n"+bounds+"\n"+osmHash+"\n"+osmProfile+"\n");
        Path cfg=root.resolve("config.yml");writeArtifact(cfg,config.toString());
        writeArtifact(root.resolve("manifest.txt"),"content_sha256="+hash+"\nfare_status=UNVERIFIED\nprofile=multimodal-fares-v2\nosm_source="+osmHash+"\nosm_bounds="+bounds+"\nosm_profile="+osmProfile+"\n");
        tx.executeWithoutResult(status->{
            db.update("INSERT INTO routing_build(id,operation_id,dataset_id,state,artifact) VALUES (?,?,?,'BUILDING',?)",buildId,items.getFirst().get("operation_id"),dataset,root.toString());
            attach(batch,buildId);
        });
    }
    private void attach(Map<String,Object> batch,String buildId) {
        String id=batch.get("id").toString();
        tx.executeWithoutResult(status->{
            db.update("UPDATE publication_batch SET state='BUILDING',build_id=? WHERE id=?",buildId,id);
            db.update("UPDATE publication_batch_attempt SET state='BUILDING',build_id=? WHERE batch_id=? AND attempt=?",buildId,id,batch.get("attempt"));
            db.update("UPDATE import_operation SET state='BUILDING',candidate_build_id=? WHERE id IN (SELECT operation_id FROM publication_batch_item WHERE batch_id=?)",buildId,id);
        });
    }
    private void publish(Map<String,Object> batch,Map<String,Object> build) {
        tx.executeWithoutResult(status->{
            Long head=db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1 FOR UPDATE",Long.class);
            if(!Objects.equals(head,batch.get("base_publication"))){batches.fail(batch.get("id").toString(),"Publicação base mudou durante a construção; repetir consolidação");return;}
            if(!Boolean.TRUE.equals(db.queryForObject("SELECT state<>'PUBLISHED' FROM publication_batch WHERE id=? FOR UPDATE",Boolean.class,batch.get("id"))))return;
            db.update("INSERT INTO publication(dataset_id,build_id,previous_id) VALUES (?,?,?)",batch.get("dataset_id"),build.get("id"),head);
            Long next=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
            db.update("UPDATE routing_build SET deactivated_at=CURRENT_TIMESTAMP(6) WHERE id IN (SELECT build_id FROM publication WHERE id=?) AND id<>?",head,build.get("id"));
            db.update("UPDATE publication_head SET publication_id=? WHERE id=1",next);
            db.update("UPDATE routing_build SET state='PUBLISHED',deactivated_at=NULL,retired_at=NULL,error_message=NULL WHERE id=?",build.get("id"));
            db.update("UPDATE feed_version SET status='PUBLISHED' WHERE id IN (SELECT version_id FROM publication_batch_item WHERE batch_id=?)",batch.get("id"));
            db.update("UPDATE import_operation SET state='PUBLISHED',error_message=NULL WHERE id IN (SELECT operation_id FROM publication_batch_item WHERE batch_id=?)",batch.get("id"));
            db.update("UPDATE publication_batch SET state='PUBLISHED',completed_at=CURRENT_TIMESTAMP(6),error_message=NULL WHERE id=?",batch.get("id"));
            db.update("UPDATE publication_batch_attempt SET state='PUBLISHED',finished_at=CURRENT_TIMESTAMP(6) WHERE batch_id=? AND attempt=?",batch.get("id"),batch.get("attempt"));
        });
    }
}
