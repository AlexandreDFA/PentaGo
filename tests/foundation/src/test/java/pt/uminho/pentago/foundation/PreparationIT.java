package pt.uminho.pentago.foundation;

import java.nio.file.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.*;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.preparation.PreparedDataset;
import static org.assertj.core.api.Assertions.*;

class PreparationIT {
    @TempDir Path temp;
    @Test void preparesOnlyInvalidDistancesPreservesRegionalMatrixAndAuditsExclusions()throws Exception {
        try(var mysql=new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")) {
            mysql.start();var source=new DriverManagerDataSource(mysql.getJdbcUrl(),mysql.getUsername(),mysql.getPassword());var db=new JdbcTemplate(source);
            Flyway.configure().dataSource(source).locations("filesystem:"+Path.of(System.getProperty("pentago.root")).resolve("apps/ingestion/src/main/resources/db/migration/mobility")).load().migrate();
            String version=UUID.randomUUID().toString(),operation=UUID.randomUUID().toString();
            db.update("INSERT INTO feed_version(id,feed_id,source_id,status) VALUES (?,'tub','tub-direct','RECEIVED')",version);
            db.update("INSERT INTO import_operation(id,feed_id,feed_version,state,requested_by,deadline) VALUES (?,'tub',?,'RECEIVED','fixture',TIMESTAMPADD(HOUR,1,CURRENT_TIMESTAMP))",operation,version);
            var gtfs=new CanonicalGtfs(db);
            gtfs.replace(version,"stops",List.of(Map.of("stop_id","a","zone_id","A"),Map.of("stop_id","b","zone_id","B")));
            gtfs.replace(version,"trips",List.of(Map.of("trip_id","too-long","route_id","r","shape_id","shape"),Map.of("trip_id","valid","route_id","r")));
            gtfs.replace(version,"stop_times",List.of(Map.of("trip_id","too-long","stop_id","a","stop_sequence","1","shape_dist_traveled","0"),Map.of("trip_id","too-long","stop_id","b","stop_sequence","2","shape_dist_traveled","20"),Map.of("trip_id","valid","stop_id","a","stop_sequence","1","shape_dist_traveled","0"),Map.of("trip_id","valid","stop_id","b","stop_sequence","2","shape_dist_traveled","5")));
            gtfs.replace(version,"shapes",List.of(Map.of("shape_id","shape","shape_pt_sequence","1","shape_dist_traveled","0"),Map.of("shape_id","shape","shape_pt_sequence","2","shape_dist_traveled","10")));
            gtfs.replace(version,"fare_attributes",List.of(Map.of("fare_id","p","price","2.50","currency_type","EUR","transfers","1","transfer_duration","5400","payment_method","0")));
            gtfs.replace(version,"fare_rules",List.of(Map.of("fare_id","p","origin_id","REGIONAL_A","destination_id","REGIONAL_B"),Map.of("fare_id","missing","origin_id","A","destination_id","B")));
            new PreparedDataset(db,new TransactionTemplate(new DataSourceTransactionManager(source))).prepare(operation,version);
            var calls=new ArrayList<Map<String,String>>();gtfs.rows(version,"stop_times",calls::add);
            assertThat(calls.stream().filter(r->r.get("trip_id").equals("too-long"))).allMatch(r->!r.containsKey("shape_dist_traveled"));
            assertThat(calls.stream().filter(r->r.get("trip_id").equals("valid"))).allMatch(r->r.containsKey("shape_dist_traveled"));
            assertThat(db.queryForObject("SELECT COUNT(*) FROM preparation_record WHERE operation_id=?",Long.class,operation)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM canonical_record WHERE version_id=? AND entity='fare_leg_rules'",Long.class,version)).isEqualTo(1);
            String audit=db.queryForObject("SELECT details FROM preparation_audit WHERE operation_id=? AND kind='FARES_V2'",String.class,operation);
            assertThat(audit).contains("unknown_fare_id","missing","UNVERIFIED");
            var areas=new ArrayList<Map<String,String>>();gtfs.rows(version,"areas",areas::add);
            assertThat(areas).anyMatch(r->r.get("area_id").equals("REGIONAL_A"));
            Path canonical=gtfs.export(version,temp.resolve("canonical.zip")),motis=gtfs.export(version,temp.resolve("motis.zip"),CanonicalGtfs.ExportProfile.MOTIS);
            assertThat(CanonicalGtfs.fileHash(canonical)).isEqualTo(CanonicalGtfs.fileHash(motis));
            gtfs.replace(version,"area_set_elements",List.of(Map.of("area_set_id","SET","area_id","UNKNOWN_AREA")));
            gtfs.replace(version,"fare_leg_rules",List.of(Map.of("fare_product_id","p","contains_exactly_area_set_id","UNKNOWN_SET")));
            var extension=new pt.uminho.pentago.ingestion.validation.FareExtensionValidator(db);
            Path candidate=gtfs.export(version,temp.resolve("candidate.zip"));
            extension.validateArchive(operation,candidate);extension.validateArchive(operation,candidate);
            assertThat(db.queryForObject("SELECT COUNT(*) FROM candidate_validation_issue WHERE operation_id=? AND stage='MOTIS_EXT' AND blocking=TRUE",Long.class,operation)).isEqualTo(1);
            assertThat(db.queryForObject("SELECT occurrence_count FROM candidate_validation_issue WHERE operation_id=? AND code='AREA_SET_REFERENCE'",Long.class,operation)).isEqualTo(2);
        }
    }
}
