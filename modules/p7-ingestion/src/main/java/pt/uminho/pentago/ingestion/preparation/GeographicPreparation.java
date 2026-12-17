package pt.uminho.pentago.ingestion.preparation;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.apache.camel.ProducerTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/** Acquires official CAOP, associates stops, and applies the laboratory CP regional projection. */
public final class GeographicPreparation {
    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final ProducerTemplate camel;
    private final Path artifacts;
    private final OsmSource osmSource;
    private final ObjectMapper json=new ObjectMapper();
    public GeographicPreparation(JdbcTemplate db,TransactionTemplate tx,ProducerTemplate camel,Path artifacts,OsmSource osmSource) {
        this.db=db;this.tx=tx;this.camel=camel;this.artifacts=artifacts;
        this.osmSource=osmSource;
    }
    private record Context(MunicipalBoundaries boundaries, Map<String,String> hashes, String boundaryHash,
                           OsmSource.Asset osm, String bounds) {}

    /** Compare current, verified external inputs with the certified canonical snapshot.
     * A missing historical fingerprint is a cache miss, never an assumption of equivalence. */
    public boolean matchesSnapshot(String version) throws IOException {
        var context=capture();
        var expected=assetRow(context);
        var assets=db.queryForList("SELECT payload FROM canonical_record WHERE version_id=? AND entity='pentago_source_asset'",version);
        if(assets.size()!=1)return false;
        var actual=json.readValue(assets.getFirst().get("payload").toString(),Map.class);
        if(!expected.equals(actual))return false;
        var boundaries=db.queryForList("SELECT DISTINCT JSON_UNQUOTE(JSON_EXTRACT(payload,'$.boundary_hash')) FROM canonical_record WHERE version_id=? AND entity='pentago_stop_municipality'",String.class,version);
        return boundaries.size()==1 && context.boundaryHash().equals(boundaries.getFirst());
    }

    private Context capture() throws IOException {
        Path directory=artifacts.resolve("caop");Files.createDirectories(directory);
        var documents=new TreeMap<String,String>();var hashes=new TreeMap<String,String>();
        for(String code:new TreeSet<>(pt.uminho.pentago.contracts.MunicipalityScope.configured().keySet())) {
            Path pointer=directory.resolve(code+".sha256");String hash=Files.exists(pointer)?Files.readString(pointer).strip():null;
            if(hash!=null && !hash.matches("[a-f0-9]{64}"))throw new IOException("Referência CAOP inválida");
            Path original=hash==null?null:directory.resolve(hash+".geojson");
            boolean cached=original!=null&&Files.exists(original)&&CanonicalGtfs.fileHash(original).equals(hash);
            if(!cached || Files.getLastModifiedTime(pointer).toInstant().isBefore(Instant.now().minusSeconds(30L*86400))) {
                try {
                    String body=camel.requestBodyAndHeaders("direct:fetch-map-metadata",null,Map.of(
                        "MetadataUrl","https://ogcapi.dgterritorio.gov.pt/collections/municipios/items",
                        "MetadataQuery","dtmn="+code+"&f=json&limit=10"),String.class);
                    // Validate the complete configured scope below before using this acquisition.
                    hash=CanonicalGtfs.hash(body.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    original=directory.resolve(hash+".geojson");
                    atomicWrite(original,body);
                } catch(RuntimeException failure) {if(!cached)throw failure;}
            }
            String body=Files.readString(original);documents.put(code,body);hashes.put(code,hash);
        }
        var boundaries=new MunicipalBoundaries(documents);
        // Publish cache pointers only after the complete collection has passed validation.
        for(var entry:hashes.entrySet())atomicWrite(directory.resolve(entry.getKey()+".sha256"),entry.getValue());
        String boundaryHash=CanonicalGtfs.hash(json.writeValueAsBytes(hashes));
        var osm=osmSource.acquire();
        var envelope=boundaries.envelope();envelope.expandBy(0.15);
        String bounds=String.format(Locale.ROOT,"%.6f,%.6f,%.6f,%.6f",envelope.getMinX(),envelope.getMinY(),envelope.getMaxX(),envelope.getMaxY());
        return new Context(boundaries,Map.copyOf(hashes),boundaryHash,osm,bounds);
    }

    private Map<String,String> assetRow(Context context) {
        var osm=context.osm();
        return Map.of("source_id","osm","source_url",osm.origin(),"sha256",osm.sha256(),"bounds",context.bounds(),"profile",osm.profile());
    }

    public void prepare(String operation,String feed,String version) throws IOException {
        var context=capture();var boundaries=context.boundaries();String boundaryHash=context.boundaryHash();
        var gtfs=new CanonicalGtfs(db);var membership=new HashMap<String,String>();
        gtfs.rows(version,"stops",row->{
            String lat=row.getOrDefault("stop_lat",""),lon=row.getOrDefault("stop_lon","");
            if(lat.isBlank()||lon.isBlank())return;
            String municipality=boundaries.municipality(Double.parseDouble(lat),Double.parseDouble(lon));
            if(municipality!=null)membership.put(row.get("stop_id"),municipality);
        });
        tx.executeWithoutResult(status->{
            db.update("DELETE FROM stop_municipality_version WHERE version_id=?",version);
            var rows=membership.entrySet().stream().map(e->new Object[]{version,e.getKey(),e.getValue(),boundaryHash}).toList();
            if(!rows.isEmpty())db.batchUpdate("INSERT INTO stop_municipality_version VALUES (?,?,?,?)",rows);
        });
        if(feed.equals("cp")) {
            var tables=new TreeMap<String,List<Map<String,String>>>();
            for(String entity:db.queryForList("SELECT DISTINCT entity FROM canonical_record WHERE version_id=?",String.class,version)) {
                var rows=new ArrayList<Map<String,String>>();gtfs.rows(version,entity,rows::add);tables.put(entity+".txt",rows);
            }
            var regional=new RegionalRailFilter().filter(tables,membership);
            tx.executeWithoutResult(status->{
                regional.tables().forEach((file,rows)->gtfs.replace(version,file.replace(".txt",""),rows));
                audit(operation,"REGIONAL_RAIL",regional.counts());
            });
        }
        // Territorial metadata participates in comparison without becoming a nonstandard GTFS file.
        var retained=new HashSet<String>();gtfs.rows(version,"stops",row->retained.add(row.get("stop_id")));
        var geographicRows=membership.entrySet().stream().filter(e->retained.contains(e.getKey()))
            .map(e->Map.of("stop_id",e.getKey(),"municipality_code",e.getValue(),"boundary_hash",boundaryHash)).toList();
        tx.executeWithoutResult(status->gtfs.replace(version,"pentago_stop_municipality",geographicRows));
        tx.executeWithoutResult(status->gtfs.replace(version,"pentago_source_asset",List.of(assetRow(context))));
        audit(operation,"CAOP",Map.of("source","https://ogcapi.dgterritorio.gov.pt/collections/municipios/items","documents",context.hashes(),"boundary_sha256",boundaryHash,"assigned_stops",membership.size()));
    }
    private void audit(String operation,String kind,Object details) {
        db.update("INSERT INTO preparation_audit(operation_id,kind,details) VALUES (?,?,?) ON DUPLICATE KEY UPDATE details=VALUES(details)",operation,kind,json.writeValueAsString(details));
    }
    private static void atomicWrite(Path target,String content)throws IOException {
        if(Files.exists(target)&&Files.readString(target).equals(content))return;
        Path partial=Files.createTempFile(target.getParent(),"caop-",".part");
        try{Files.writeString(partial,content);Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(partial);}
    }
}
