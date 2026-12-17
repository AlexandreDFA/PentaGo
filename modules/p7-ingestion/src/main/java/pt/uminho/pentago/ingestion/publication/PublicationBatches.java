package pt.uminho.pentago.ingestion.publication;

import java.nio.charset.StandardCharsets;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.proposal.PublicationBase;
import pt.uminho.pentago.ingestion.validation.CanonicalValidator;

/** Persistent consolidation of independently approved proposals; no worker waits for a decision. */
public final class PublicationBatches {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ObjectMapper json=new ObjectMapper();
    public PublicationBatches(JdbcTemplate db,TransactionTemplate tx){this.db=db;this.tx=tx;}

    public String request(String actor,String reason) {
        if(reason==null||reason.isBlank())throw new IllegalArgumentException("Justificação obrigatória");
        if(reason.length()>1000)throw new IllegalArgumentException("Justificação demasiado longa");
        String id=UUID.randomUUID().toString();
        db.update("INSERT INTO publication_batch(id,state,requested_by,reason) VALUES (?,'REQUESTED',?,?)",id,actor,reason);
        return id;
    }
    public List<Map<String,Object>> queue() {
        return db.queryForList("""
            SELECT o.id,o.feed_id,o.feed_version,p.decision_by,p.decision_reason,p.decided_at
            FROM import_operation o JOIN update_proposal p ON p.operation_id=o.id
            WHERE o.state='APPROVED' AND p.state='APPROVED'
              AND NOT EXISTS(SELECT 1 FROM publication_batch_item i WHERE i.operation_id=o.id)
            ORDER BY p.decided_at,o.id
            """);
    }
    public Map<String,Object> next(long windowSeconds) {
        var active=db.queryForList("SELECT * FROM publication_batch WHERE active_key=1");
        if(!active.isEmpty())return active.getFirst();
        var requested=db.queryForList("SELECT id FROM publication_batch WHERE state IN ('REQUESTED','RETRY_REQUESTED') ORDER BY requested_at,id LIMIT 1",String.class);
        if(requested.isEmpty()) {
            boolean due=Boolean.TRUE.equals(db.queryForObject("""
                SELECT EXISTS(SELECT 1 FROM import_operation o JOIN update_proposal p ON p.operation_id=o.id
                WHERE o.state='APPROVED' AND p.state='APPROVED'
                  AND p.decided_at<=TIMESTAMPADD(SECOND,?,CURRENT_TIMESTAMP(6))
                  AND NOT EXISTS(SELECT 1 FROM publication_batch_item i WHERE i.operation_id=o.id))
                """,Boolean.class,-windowSeconds));
            if(!due)return Map.of();
            requested=List.of(request("Agendado","Janela de consolidação das versões aprovadas"));
        }
        String id=requested.getFirst();
        try{return tx.execute(status->freeze(id));}
        catch(IllegalArgumentException|IllegalStateException failure){fail(id,failure.getMessage());return Map.of();}
    }
    private Map<String,Object> freeze(String id) {
        Long head=db.queryForObject("SELECT publication_id FROM publication_head WHERE id=1 FOR UPDATE",Long.class);
        if(Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM publication_batch WHERE active_key=1)",Boolean.class)))return Map.of();
        var batch=db.queryForMap("SELECT * FROM publication_batch WHERE id=? FOR UPDATE",id);
        if(!Set.of("REQUESTED","RETRY_REQUESTED").contains(batch.get("state")))return Map.of();
        boolean retry="RETRY_REQUESTED".equals(batch.get("state"));
        var candidates=retry?db.queryForList("""
            SELECT o.*,p.decided_at FROM publication_batch_item i JOIN import_operation o ON o.id=i.operation_id
            JOIN update_proposal p ON p.operation_id=o.id WHERE i.batch_id=? ORDER BY p.decided_at DESC,o.id DESC
            """,id):db.queryForList("""
            SELECT o.*,p.decided_at FROM import_operation o JOIN update_proposal p ON p.operation_id=o.id
            WHERE o.state='APPROVED' AND p.state='APPROVED'
              AND NOT EXISTS(SELECT 1 FROM publication_batch_item i WHERE i.operation_id=o.id)
            ORDER BY p.decided_at DESC,o.id DESC FOR UPDATE
            """);
        var selected=new TreeMap<String,Map<String,Object>>();
        for(var operation:candidates) {
            String feed=operation.get("feed_id").toString(),operationId=operation.get("id").toString();
            if(selected.containsKey(feed)) {
                db.update("UPDATE import_operation SET state='SUPERSEDED',superseded_by=?,error_message='Versão aprovada substituída por aprovação mais recente da mesma fonte' WHERE id=?",selected.get(feed).get("id"),operationId);
                continue;
            }
            if(!PublicationBase.sameFeed(db,operation.get("base_publication"),head,feed)) {
                if(retry)throw new IllegalStateException("A versão ativa da fonte mudou; reprocessar a proposta "+operationId);
                db.update("UPDATE import_operation SET state='OBSOLETE',error_message='Versão ativa da fonte mudou; reprocessar proposta' WHERE id=?",operationId);
                continue;
            }
            var version=db.queryForMap("SELECT preparation_profile,validation_profile FROM feed_version WHERE id=?",operation.get("feed_version"));
            if(!CanonicalGtfs.CANONICAL_PREPARATION_PROFILE.equals(version.get("preparation_profile"))
                ||!CanonicalValidator.VALIDATION_PROFILE.equals(version.get("validation_profile")))
            {
                if(retry)throw new IllegalStateException("Proposta de perfil anterior; reprocessar "+operationId);
                requireReprocessing(operationId,"Proposta de perfil anterior; reprocessar antes da publicação");
                continue;
            }
            var assets=new ArrayList<Map<String,String>>();
            new CanonicalGtfs(db).rows(operation.get("feed_version").toString(),"pentago_source_asset",assets::add);
            var osm=assets.stream().filter(r->"osm".equals(r.get("source_id"))).findFirst();
            if(osm.isEmpty()) {
                if(retry)throw new IllegalStateException("Proposta sem revisão OSM capturada; reprocessar "+operationId);
                requireReprocessing(operationId,"Proposta sem revisão OSM capturada; reprocessar antes da publicação");
                continue;
            }
            selected.put(feed,operation);
        }
        if(selected.isEmpty()){finishWithoutChanges(id,head);return Map.of();}
        Map<String,String> asset=null;
        for(var iterator=selected.values().iterator();iterator.hasNext();) {
            var operation=iterator.next();
            var rows=new ArrayList<Map<String,String>>();new CanonicalGtfs(db).rows(operation.get("feed_version").toString(),"pentago_source_asset",rows::add);
            var current=rows.stream().filter(r->"osm".equals(r.get("source_id"))).findFirst()
                .orElseThrow(()->new IllegalStateException("Proposta sem revisão OSM capturada; reprocessar"));
            if(asset!=null&&(!asset.get("sha256").equals(current.get("sha256"))||!asset.get("profile").equals(current.get("profile")))) {
                if(retry)throw new IllegalStateException("Propostas com revisões OSM incompatíveis; reprocessar");
                requireReprocessing(operation.get("id").toString(),"Revisão OSM incompatível com o lote; reprocessar para uniformizar a preparação");
                iterator.remove();
                continue;
            }
            asset=new TreeMap<>(current);
        }
        var versions=new TreeMap<String,String>();
        if(head!=null)for(var row:db.queryForList("SELECT df.feed_id,df.version_id FROM publication p JOIN dataset_feed df ON df.dataset_id=p.dataset_id WHERE p.id=?",head))
            versions.put(row.get("feed_id").toString(),row.get("version_id").toString());
        var activeVersions=new TreeMap<>(versions);
        selected.forEach((feed,op)->versions.put(feed,op.get("feed_version").toString()));
        var semantic=new TreeMap<String,String>();boolean unchanged=versions.keySet().equals(activeVersions.keySet());
        for(var entry:versions.entrySet()) {
            String hash=db.queryForObject("SELECT semantic_hash FROM feed_version WHERE id=?",String.class,entry.getValue());
            if(hash==null)throw new IllegalStateException("Versão sem hash semântico validado");
            semantic.put(entry.getKey(),hash);
            if(!Objects.equals(entry.getValue(),activeVersions.get(entry.getKey()))) {
                String previous=activeVersions.get(entry.getKey());
                unchanged&=previous!=null&&hash.equals(db.queryForObject("SELECT semantic_hash FROM feed_version WHERE id=?",String.class,previous));
            }
        }
        if(!retry)for(var entry:selected.entrySet())db.update("INSERT INTO publication_batch_item VALUES (?,?,?,?)",id,entry.getValue().get("id"),entry.getKey(),entry.getValue().get("feed_version"));
        if(unchanged) {
            selected.values().forEach(op->db.update("UPDATE import_operation SET state='UNCHANGED' WHERE id=?",op.get("id")));
            finishWithoutChanges(id,head);return Map.of();
        }
        LocalDate day=retry&&batch.get("first_day")!=null?((java.sql.Date)batch.get("first_day")).toLocalDate():LocalDate.now(ZoneId.of("Europe/Lisbon")).minusDays(1);
        var fingerprint=new TreeMap<String,Object>();
        fingerprint.put("feeds",semantic);fingerprint.put("versions",versions);fingerprint.put("osm",asset);
        fingerprint.put("first_day",day.toString());fingerprint.put("days",92);fingerprint.put("engine","motis2.11.4");
        fingerprint.put("profile",CanonicalGtfs.MOTIS_PREPARATION_PROFILE);
        String hash=CanonicalGtfs.hash(json.writeValueAsBytes(fingerprint));
        String dataset=UUID.nameUUIDFromBytes(hash.getBytes(StandardCharsets.UTF_8)).toString();
        db.update("INSERT IGNORE INTO dataset_version(id,content_hash) VALUES (?,?)",dataset,hash);
        versions.forEach((feed,version)->db.update("INSERT IGNORE INTO dataset_feed VALUES (?,?,?)",dataset,feed,version));
        db.update("UPDATE publication_batch SET state='PREPARING',base_publication=?,dataset_id=?,first_day=?,osm_asset=?,frozen_at=CURRENT_TIMESTAMP(6),candidate_since=NULL,completed_at=NULL,error_message=NULL WHERE id=?",head,dataset,day,json.writeValueAsString(asset),id);
        db.update("INSERT INTO publication_batch_attempt(batch_id,attempt,requested_by,reason,state,dataset_id) VALUES (?,?,?,?,'PREPARING',?) ON DUPLICATE KEY UPDATE state='PREPARING',dataset_id=VALUES(dataset_id)",id,batch.get("attempt"),batch.get("requested_by"),batch.get("reason"),dataset);
        selected.values().forEach(op->db.update("UPDATE import_operation SET state='CONSOLIDATING' WHERE id=?",op.get("id")));
        return db.queryForMap("SELECT * FROM publication_batch WHERE id=?",id);
    }
    private void finishWithoutChanges(String id,Long head) {
        db.update("UPDATE publication_batch SET state='NO_CHANGES',base_publication=?,completed_at=CURRENT_TIMESTAMP(6) WHERE id=?",head,id);
    }
    private void requireReprocessing(String id,String reason) {
        db.update("UPDATE import_operation SET state='REPROCESS_REQUIRED',error_message=? WHERE id=?",reason,id);
    }
    public void fail(String id,String error) {
        String message=error==null?"Falha de publicação":error.substring(0,Math.min(error.length(),990));
        tx.executeWithoutResult(status->{
            if("PUBLISHED".equals(db.queryForObject("SELECT state FROM publication_batch WHERE id=? FOR UPDATE",String.class,id)))return;
            db.update("UPDATE routing_build SET state='FAILED',error_message=?,deactivated_at=COALESCE(deactivated_at,CURRENT_TIMESTAMP(6)) WHERE id=(SELECT build_id FROM publication_batch WHERE id=? AND state<>'PUBLISHED') AND id NOT IN (SELECT p.build_id FROM publication_head h JOIN publication p ON p.id=h.publication_id)",message,id);
            db.update("UPDATE publication_batch SET state='FAILED',error_message=?,completed_at=CURRENT_TIMESTAMP(6) WHERE id=? AND state<>'PUBLISHED'",message,id);
            db.update("UPDATE publication_batch_attempt a JOIN publication_batch b ON b.id=a.batch_id AND b.attempt=a.attempt SET a.state='FAILED',a.error_message=?,a.finished_at=CURRENT_TIMESTAMP(6) WHERE b.id=?",message,id);
            db.update("UPDATE import_operation SET state='BUILD_FAILED',error_message=? WHERE id IN (SELECT operation_id FROM publication_batch_item WHERE batch_id=?) AND state<>'PUBLISHED'",message,id);
        });
    }
    public void retry(String id,String actor,String reason) {
        if(reason==null||reason.isBlank())throw new IllegalArgumentException("Justificação obrigatória");
        if(reason.length()>1000)throw new IllegalArgumentException("Justificação demasiado longa");
        tx.executeWithoutResult(status->{
            var batch=db.queryForMap("SELECT state FROM publication_batch WHERE id=? FOR UPDATE",id);
            if(!"FAILED".equals(batch.get("state")))throw new IllegalStateException("Só é possível repetir uma publicação falhada");
            db.update("UPDATE publication_batch SET state='RETRY_REQUESTED',attempt=attempt+1,requested_by=?,reason=?,requested_at=CURRENT_TIMESTAMP(6),build_id=NULL WHERE id=?",actor,reason,id);
        });
    }
}
