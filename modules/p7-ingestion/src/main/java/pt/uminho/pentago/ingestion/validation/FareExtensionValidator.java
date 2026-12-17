package pt.uminho.pentago.ingestion.validation;

import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/** Checks the Area Sets extension that the standard validator does not interpret. */
public final class FareExtensionValidator {
    private final JdbcTemplate db;
    public FareExtensionValidator(JdbcTemplate db){this.db=db;}

    /** F3 reads its received ZIP, never F2's canonical_record repository. */
    public void validateArchive(String operation, java.nio.file.Path archive) throws java.io.IOException {
        CanonicalGtfs.verifyArchive(archive);
        try (var zip = new java.util.zip.ZipFile(archive.toFile())) {
            validateRows(operation, (entity, consumer) -> {
                var entry=zip.getEntry(entity+".txt"); if(entry==null)return;
                try(var reader=new java.io.InputStreamReader(zip.getInputStream(entry),java.nio.charset.StandardCharsets.UTF_8);
                    var csv=org.apache.commons.csv.CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).get().parse(reader)) {
                    for(var row:csv)consumer.accept(row.toMap());
                } catch(java.io.IOException error){throw new java.io.UncheckedIOException(error);}
            });
        }
    }

    private void validateRows(String operation, java.util.function.BiConsumer<String,java.util.function.Consumer<Map<String,String>>> rows) {
        var areas=new HashSet<String>();var sets=new HashSet<String>();
        var samples=new ArrayList<Map<String,String>>();long[] errors={0};
        rows.accept("areas",row->areas.add(row.get("area_id")));
        rows.accept("area_set_elements",row->{
            String set=row.getOrDefault("area_set_id","");
            if(set.isBlank()||!areas.contains(row.get("area_id"))) {
                errors[0]++;if(samples.size()<100)samples.add(row);
            } else sets.add(set);
        });
        rows.accept("fare_leg_rules",row->{
            for(String field:List.of("contains_area_set_id","contains_exactly_area_set_id")) {
                String set=row.getOrDefault(field,"");
                if(!set.isBlank()&&!sets.contains(set)){errors[0]++;if(samples.size()<100)samples.add(row);}
            }
        });
        db.update("DELETE FROM candidate_validation_issue WHERE operation_id=? AND stage='MOTIS_EXT' AND source='PIPELINE' AND source_ref='AREA_SET_REFERENCE'",operation);
        if(errors[0]>0)db.update("""
            INSERT INTO candidate_validation_issue(operation_id,entity,severity,blocking,code,description,stage,occurrence_count,sample_details,source,source_ref)
            VALUES (?,'area_set_elements','ERROR',TRUE,'AREA_SET_REFERENCE',?,'MOTIS_EXT',?,?,'PIPELINE','AREA_SET_REFERENCE')
            """,operation,"Referências Area Sets inválidas: "+errors[0],errors[0],new ObjectMapper().writeValueAsString(samples));
        if(!sets.isEmpty()||errors[0]>0)db.update("INSERT INTO candidate_preparation_audit(operation_id,kind,details) VALUES (?,'AREA_SET_VALIDATION',?) ON DUPLICATE KEY UPDATE details=VALUES(details)",operation,
            new ObjectMapper().writeValueAsString(Map.of("profile","motis-area-sets-refs-v1","sets",sets.size(),"errors",errors[0])));
    }
}
