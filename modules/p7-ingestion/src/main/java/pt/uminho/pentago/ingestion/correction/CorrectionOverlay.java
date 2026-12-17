package pt.uminho.pentago.ingestion.correction;

import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
/** Immutable correction revisions; record hashes are recomputed before either SQL or engine projection. */
public final class CorrectionOverlay {
 private final JdbcTemplate db;private final ObjectMapper json=new ObjectMapper();
 public CorrectionOverlay(JdbcTemplate db){this.db=db;}
 public void apply(String op,String feed,String version){
  for(var c:db.queryForList("SELECT * FROM correction_revision WHERE feed_id=? AND state IN ('PROPOSED','APPROVED') ORDER BY created_at,id",feed)){
   var rows=db.queryForList("SELECT payload FROM canonical_record WHERE version_id=? AND entity=? AND record_key=?",String.class,version,c.get("entity"),c.get("record_key"));
   String outcome="CONFLICT";String field=c.get("field_name").toString();
   if(!rows.isEmpty()){
    var row=new TreeMap<>(json.readValue(rows.getFirst(),new TypeReference<Map<String,String>>(){}));
    if(Objects.equals(row.get(field),c.get("original_value"))){row.put(field,Objects.toString(c.get("proposed_value"),""));String payload=json.writeValueAsString(row);db.update("UPDATE canonical_record SET payload=?,record_hash=? WHERE version_id=? AND entity=? AND record_key=?",payload,CanonicalGtfs.hash(payload.getBytes(StandardCharsets.UTF_8)),version,c.get("entity"),c.get("record_key"));outcome="APPLIED";}
    else if(Objects.equals(row.get(field),c.get("proposed_value")))outcome="SUPPLIER_FIXED";
   }
   db.update("INSERT INTO correction_application VALUES (?,?,?) ON DUPLICATE KEY UPDATE outcome=VALUES(outcome)",op,c.get("id"),outcome);
   // Provenance is explicit: revalidation replaces VALIDATOR rows only, so a
   // conflict keeps blocking the candidate until the correction is resolved.
   db.update("""
       INSERT INTO validation_issue(operation_id,entity,record_key,severity,blocking,code,description,stage,source,source_ref)
       VALUES (?,?,?,?,?,?,?,'PREPARED','CORRECTION',?)
       ON DUPLICATE KEY UPDATE severity=VALUES(severity),blocking=VALUES(blocking),
         code=VALUES(code),description=VALUES(description)
       """,op,c.get("entity"),c.get("record_key"),outcome.equals("CONFLICT")?"ERROR":"WARNING",
       outcome.equals("CONFLICT"),"CORRECTION_"+outcome,"Correção "+c.get("id")+": "+outcome,c.get("id").toString());
  }
 }
 public String propose(String feed,String entity,String key,String field,String original,String proposed,String reason,String evidence,String actor){
  if(!entity.matches("[a-z_]{1,80}")||!field.matches("[a-z_]{1,100}")||reason.isBlank()||evidence.isBlank())throw new IllegalArgumentException("Correção incompleta");
  // Source identities and sequence keys need an explicit identity-mapping workflow, not an ordinary field edit.
  if(Set.of("agency_id","stop_id","route_id","trip_id","service_id","shape_id","stop_sequence","shape_pt_sequence","date").contains(field))throw new IllegalArgumentException("Alteração de identificadores exige correspondência administrativa específica");
  String id=UUID.randomUUID().toString();db.update("INSERT INTO correction_revision(id,feed_id,entity,record_key,field_name,original_value,proposed_value,reason,evidence,author) VALUES (?,?,?,?,?,?,?,?,?,?)",id,feed,entity,key,field,original,proposed,reason,evidence,actor);return id;
 }
}
