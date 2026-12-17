package pt.uminho.pentago.ingestion.preparation;

import java.nio.charset.StandardCharsets;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/** Deterministic preparation; originals remain in the source ZIP and transformation audit. */
public final class PreparedDataset {
    private final JdbcTemplate db;
    private final CanonicalGtfs gtfs;
    private final TransactionTemplate tx;
    private final ObjectMapper json=new ObjectMapper();
    public PreparedDataset(JdbcTemplate db, TransactionTemplate tx){this.db=db;this.tx=tx;gtfs=new CanonicalGtfs(db);}
    public void prepare(String operation,String version){
        removeInvalidDistances(operation,version);
        tx.executeWithoutResult(status -> convertFares(operation,version));
    }
    private void convertFares(String operation,String version){
        long legacy=db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=? AND entity='fare_attributes'",Long.class,version);
        long modern=db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=? AND entity='fare_products'",Long.class,version);
        if(legacy==0 || modern>0)return;
        var cache=new HashMap<String,List<Map<String,String>>>();
        FareConverter.Input input=file->cache.computeIfAbsent(file,key->{var rows=new ArrayList<Map<String,String>>();gtfs.rows(version,key.replace(".txt",""),rows::add);return rows;});
        var result=new FareConverter().convert(input);
        long normalized=0;
        for(var fare:input.rows("fare_attributes.txt")) {
            String amount=FareConverter.currencyAmount(fare.get("price"),fare.get("currency_type"));
            if(!amount.equals(fare.get("price"))) {
                normalized++;
                db.update("INSERT INTO preparation_record(operation_id,entity,record_key,field_name,original_value,reason) VALUES (?,'fare_attributes',?,'price',?,'EXACT_CURRENCY_AMOUNT_FORMAT')",
                    operation,gtfs.recordKey("fare_attributes",fare),json.writeValueAsString(Map.of("price",fare.get("price"),"currency",fare.get("currency_type"),"normalized_amount",amount)));
            }
        }
        db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,'FARES_V2',?) ON DUPLICATE KEY UPDATE details=VALUES(details)",operation,json.writeValueAsString(Map.of("mode",result.mode(),"counts",result.counts(),"excluded",result.rejectedRules(),"ambiguities",result.ambiguousPairs(),"fare_status","UNVERIFIED")));
        if(normalized>0)db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,'CURRENCY_AMOUNT_FORMAT',?)",operation,json.writeValueAsString(Map.of("policy","ISO4217_EXACT_NO_ROUNDING_V1","products",normalized)));
        for(var table:result.tables().entrySet()){
            String entity=table.getKey().replace(".txt","");
            db.update("DELETE FROM canonical_record WHERE version_id=? AND entity=?",version,entity);
            var batch=new ArrayList<Object[]>(500);
            for(var values:table.getValue().rows()){
                var row=new TreeMap<String,String>();for(int i=0;i<values.size();i++)row.put(table.getValue().columns().get(i),values.get(i));
                String payload=json.writeValueAsString(row),hash=CanonicalGtfs.hash(payload.getBytes(StandardCharsets.UTF_8));
                batch.add(new Object[]{version,entity,gtfs.recordKey(entity,row),hash,payload});if(batch.size()==500){insert(batch);batch.clear();}
            }if(!batch.isEmpty())insert(batch);
        }
        db.update("DELETE FROM canonical_record WHERE version_id=? AND entity IN ('fare_attributes','fare_rules')",version);
    }
    private void removeInvalidDistances(String operation, String version) {
        var policy = new OptionalDistances();
        for (String entity : List.of("stop_times", "shapes")) {
            String groupField = entity.equals("stop_times") ? "trip_id" : "shape_id";
            String sequence = entity.equals("stop_times") ? "stop_sequence" : "shape_pt_sequence";
            // One scan per table; only load groups with a demonstrably invalid optional series.
            var groups = new LinkedHashSet<>(db.queryForList("""
                SELECT DISTINCT g FROM (
                  SELECT g,d,CAST(d AS DECIMAL(30,8)) AS n,
                    LAG(CAST(d AS DECIMAL(30,8))) OVER (PARTITION BY g ORDER BY seq) AS previous
                  FROM (SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.%s')) AS g,
                    JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_dist_traveled')) AS d,
                    CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.%s')) AS UNSIGNED) AS seq
                    FROM canonical_record WHERE version_id=? AND entity=?) source_rows
                  WHERE d IS NOT NULL AND d<>''
                ) distances WHERE d NOT REGEXP '^[0-9]+([.][0-9]+)?$' OR n<0 OR n<=previous ORDER BY g
                """.formatted(groupField,sequence), String.class, version,entity));
            var exceedsShape = new HashSet<String>();
            if(entity.equals("stop_times")) {
                exceedsShape.addAll(db.queryForList("""
                    SELECT DISTINCT JSON_UNQUOTE(JSON_EXTRACT(t.payload,'$.trip_id'))
                    FROM canonical_record t JOIN (
                      SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_id')) AS shape_id,
                        MAX(CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_dist_traveled')) AS DECIMAL(30,8))) AS distance
                      FROM canonical_record WHERE version_id=? AND entity='shapes'
                        AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_dist_traveled')) REGEXP '^[0-9]+([.][0-9]+)?$'
                      GROUP BY shape_id
                    ) shape_distance ON shape_distance.shape_id=JSON_UNQUOTE(JSON_EXTRACT(t.payload,'$.shape_id'))
                    JOIN (
                      SELECT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.trip_id')) AS trip_id,
                        MAX(CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_dist_traveled')) AS DECIMAL(30,8))) AS distance
                      FROM canonical_record WHERE version_id=? AND entity='stop_times'
                        AND JSON_UNQUOTE(JSON_EXTRACT(payload,'$.shape_dist_traveled')) REGEXP '^[0-9]+([.][0-9]+)?$'
                      GROUP BY trip_id
                    ) stop_distance ON stop_distance.trip_id=JSON_UNQUOTE(JSON_EXTRACT(t.payload,'$.trip_id'))
                    WHERE t.version_id=? AND t.entity='trips' AND stop_distance.distance>shape_distance.distance
                    """,String.class,version,version,version));
                groups.addAll(exceedsShape);
            }
            for (String group : groups) {
                var rows = new ArrayList<Map<String,String>>();
                String prefix=json.writeValueAsString(List.of(group));prefix=prefix.substring(0,prefix.length()-1)+",";
                db.query("SELECT record_key,payload FROM canonical_record WHERE version_id=? AND entity=? AND record_key>=? AND record_key<? ORDER BY CAST(JSON_UNQUOTE(JSON_EXTRACT(payload,'$."
                    + sequence + "')) AS UNSIGNED)", (org.springframework.jdbc.core.RowCallbackHandler) rs -> {
                        var row = json.readValue(rs.getString(2), new tools.jackson.core.type.TypeReference<Map<String,String>>(){});
                        row.put("_key",rs.getString(1)); rows.add(row);
                    }, version, entity, prefix,prefix+"\uffff");
                var removals = exceedsShape.contains(group)
                    ? rows.stream().filter(r->!r.getOrDefault("shape_dist_traveled","").isBlank()).map(r->new OptionalDistances.Removal(r.get("_key"),r.get("shape_dist_traveled"))).toList()
                    : policy.invalidGroup(rows);
                if (removals.isEmpty()) continue;
                var byKey = new HashMap<String,Map<String,String>>();
                rows.forEach(row -> byKey.put(row.get("_key"),row));
                tx.executeWithoutResult(status -> {
                    var changes = new ArrayList<Object[]>();
                    for (var removal : removals) {
                        var row = new TreeMap<>(byKey.get(removal.recordKey()));
                        row.remove("_key"); row.remove("shape_dist_traveled");
                        String payload = json.writeValueAsString(row);
                        changes.add(new Object[]{payload,CanonicalGtfs.hash(payload.getBytes(StandardCharsets.UTF_8)),version,entity,removal.recordKey()});
                    }
                    db.batchUpdate("UPDATE canonical_record SET payload=?,record_hash=? WHERE version_id=? AND entity=? AND record_key=?",changes);
                    db.update("INSERT INTO preparation_record(operation_id,entity,record_key,field_name,original_value,reason) VALUES (?,?,?,?,?,?)",
                        operation,entity,group,"shape_dist_traveled",json.writeValueAsString(removals),"INVALID_OPTIONAL_DISTANCE_SERIES");
                });
            }
        }
    }
    private void insert(List<Object[]> rows){db.batchUpdate("INSERT INTO canonical_record(version_id,entity,record_key,record_hash,payload) VALUES (?,?,?,?,?)",rows);}
}
