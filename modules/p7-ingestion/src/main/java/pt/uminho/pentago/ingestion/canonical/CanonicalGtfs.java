package pt.uminho.pentago.ingestion.canonical;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import java.util.function.Consumer;
import java.util.zip.*;
import org.apache.commons.csv.*;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/** Streaming CSV staging. Canonical records are the common input to SQL and engine export. */
public final class CanonicalGtfs {
    /** Bump when the canonical export changes (for example, fare files included). */
    public static final String CANONICAL_PREPARATION_PROFILE = "canonical-v3-fares-v2-audited-distances";
    /** MOTIS reads the same prepared fares and timetable as the SQL projection. */
    public static final String MOTIS_PREPARATION_PROFILE = "motis-v2-fares-area-sets";
    private static final int MAX_ENTRIES = 100;
    private static final long MAX_ENTRY_BYTES = 512L*1024*1024;
    private static final long MAX_TOTAL_BYTES = 1024L*1024*1024;
    public enum ExportProfile { CANONICAL, MOTIS }
    private static final Map<String,List<String>> KEYS = Map.ofEntries(
        Map.entry("agency",List.of("agency_id")), Map.entry("routes",List.of("route_id")),
        Map.entry("stops",List.of("stop_id")), Map.entry("trips",List.of("trip_id")),
        Map.entry("stop_times",List.of("trip_id","stop_sequence")), Map.entry("calendar",List.of("service_id")),
        Map.entry("calendar_dates",List.of("service_id","date")), Map.entry("shapes",List.of("shape_id","shape_pt_sequence")),
        Map.entry("pentago_source_asset",List.of("source_id")),Map.entry("pentago_stop_municipality",List.of("stop_id")),Map.entry("fare_products",List.of("fare_product_id")),Map.entry("areas",List.of("area_id")),
        Map.entry("stop_areas",List.of("area_id","stop_id")),Map.entry("area_set_elements",List.of("area_set_id","area_id")),
        Map.entry("networks",List.of("network_id")),Map.entry("route_networks",List.of("network_id","route_id")));
    private final JdbcTemplate db;
    private final ObjectMapper json = new ObjectMapper();
    public CanonicalGtfs(JdbcTemplate db) { this.db=db; }
    public static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    public static String fileHash(Path file) throws IOException {
        try (var in=Files.newInputStream(file)) {
            var digest=MessageDigest.getInstance("SHA-256"); byte[] buffer=new byte[65536]; int n;
            while ((n=in.read(buffer))!=-1) digest.update(buffer,0,n);
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
    /**
     * Runs before any external ZIP reaches a parser or the Canonical Validator:
     * root-level .txt names, no duplicates, entry count and decompression limits.
     */
    public static void verifyArchive(Path zipPath) throws IOException {
        try (var zip=new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            var seen=new HashSet<String>(); long declared=0,expanded=0;
            var entries=zip.entries();
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if(entry.isDirectory()) continue;
                String name=entry.getName();
                if(name.contains("/") || name.contains("\\") || !name.matches("[A-Za-z0-9_]+\\.txt"))
                    throw new GtfsFormatException("GTFS exige ficheiros .txt na raiz: " + name);
                if(!seen.add(name)) throw new GtfsFormatException("Ficheiro repetido: " + name);
                if(seen.size()>MAX_ENTRIES) throw new GtfsFormatException("Demasiadas entradas no ZIP GTFS");
                long size=entry.getSize();
                if(size<0 || size>MAX_ENTRY_BYTES) throw new GtfsFormatException("Limite de expansão ZIP excedido");
                if((declared+=size)>MAX_TOTAL_BYTES) throw new GtfsFormatException("Limite de expansão ZIP excedido");
                // Declared sizes can lie; stream the entry to enforce the real expansion limit.
                try(var in=zip.getInputStream(entry)) {
                    byte[] buffer=new byte[65536]; int n; long entryBytes=0;
                    while((n=in.read(buffer))!=-1) {
                        entryBytes+=n; expanded+=n;
                        if(entryBytes>MAX_ENTRY_BYTES || expanded>MAX_TOTAL_BYTES)
                            throw new GtfsFormatException("Limite de expansão ZIP excedido");
                    }
                }
            }
        }
    }
    public long load(String version, Path zipPath) throws IOException {
        verifyArchive(zipPath);
        long total=0; var seen=new HashSet<String>();
        try (var zip=new ZipFile(zipPath.toFile(), StandardCharsets.UTF_8)) {
            var entries=zip.entries();
            while(entries.hasMoreElements()) {
                var entry=entries.nextElement();
                if(entry.isDirectory()) continue;
                String name=entry.getName();
                seen.add(name);
                String entity=name.substring(0,name.length()-4);
                try(var reader=new BufferedReader(new InputStreamReader(zip.getInputStream(entry),StandardCharsets.UTF_8))) {
                    reader.mark(1); if(reader.read()!=0xfeff) reader.reset();
                    try(var csv=CSVFormat.RFC4180.builder().setHeader().setSkipHeaderRecord(true).setIgnoreEmptyLines(true).get().parse(reader)) {
                        if(csv.getHeaderNames().isEmpty() || new HashSet<>(csv.getHeaderNames().stream().map(String::strip).toList()).size()!=csv.getHeaderNames().size())
                            throw new GtfsFormatException("Cabeçalhos inválidos: " + name);
                        if(csv.getHeaderNames().stream().anyMatch(h->!h.equals(h.strip())))
                            db.update("INSERT INTO validation_issue(operation_id,entity,severity,code,description,stage,blocking) SELECT id,?,'WARNING','HEADER_WHITESPACE','Espaços exteriores nos nomes das colunas normalizados; original preservado','ORIGINAL',FALSE FROM import_operation WHERE feed_version=?",entity,version);
                        var batch=new ArrayList<Object[]>(500);
                        for(var record:csv) {
                            if(!record.isConsistent()) throw new GtfsFormatException("Colunas inconsistentes: " + name + ":" + record.getRecordNumber());
                            var row=new TreeMap<String,String>(); record.toMap().forEach((key,value)->row.put(key.strip(),value));
                            if(entity.equals("agency")) row.putIfAbsent("agency_id","_default");
                            String payload=json.writeValueAsString(row);
                            String key=KEYS.containsKey(entity) ? json.writeValueAsString(KEYS.get(entity).stream().map(k -> {
                                String value=row.get(k); if(value==null || value.isBlank()) throw new IllegalArgumentException("Chave obrigatória " + entity+"."+k);
                                return value;
                            }).toList()) : hash(payload.getBytes(StandardCharsets.UTF_8));
                            batch.add(new Object[]{version,entity,key,hash(payload.getBytes(StandardCharsets.UTF_8)),payload});
                            total++;
                            if(batch.size()==500) { insert(batch); batch.clear(); }
                        }
                        if(!batch.isEmpty()) insert(batch);
                    }
                }
            }
        }
        for(String file:List.of("agency.txt","routes.txt","stops.txt","trips.txt","stop_times.txt"))
            if(!seen.contains(file)) throw new GtfsFormatException("Ficheiro obrigatório em falta: " + file);
        if(!seen.contains("calendar.txt") && !seen.contains("calendar_dates.txt")) throw new GtfsFormatException("Calendário em falta");
        return total;
    }
    public String recordKey(String entity,Map<String,String> row) {
        if(!KEYS.containsKey(entity))return hash(json.writeValueAsBytes(new TreeMap<>(row)));
        return json.writeValueAsString(KEYS.get(entity).stream().map(k->{
            String value=row.get(k);if(value==null||value.isBlank())throw new IllegalArgumentException("Chave obrigatória "+entity+"."+k);return value;
        }).toList());
    }
    private void insert(List<Object[]> rows) {
        db.batchUpdate("INSERT INTO canonical_record(version_id,entity,record_key,record_hash,payload) VALUES (?,?,?,?,?)",rows);
    }
    /** Replaces staging rows only; caller owns the transaction and candidate state. */
    public void replace(String version,String entity,List<Map<String,String>> rows) {
        db.update("DELETE FROM canonical_record WHERE version_id=? AND entity=?",version,entity);
        var batch=new ArrayList<Object[]>(500);
        for(var row:rows) {
            String payload=json.writeValueAsString(new TreeMap<>(row));
            String hash=hash(payload.getBytes(StandardCharsets.UTF_8));
            String key=KEYS.containsKey(entity)?json.writeValueAsString(KEYS.get(entity).stream().map(k->{
                String value=row.get(k);if(value==null||value.isBlank())throw new IllegalArgumentException("Chave obrigatória "+entity+"."+k);return value;
            }).toList()):hash;
            batch.add(new Object[]{version,entity,key,hash,payload});if(batch.size()==500){insert(batch);batch.clear();}
        }
        if(!batch.isEmpty())insert(batch);
    }
    public String semanticHash(String version) {
        try {
            var digest=MessageDigest.getInstance("SHA-256");
            db.query("SELECT entity,record_key,record_hash FROM canonical_record WHERE version_id=? ORDER BY entity,record_key",rs -> {
                for(int i=1;i<=3;i++) { digest.update(rs.getString(i).getBytes(StandardCharsets.UTF_8)); digest.update((byte)0); }
            },version);
            return HexFormat.of().formatHex(digest.digest());
        } catch(Exception e) { throw new IllegalStateException(e); }
    }
    public void rows(String version,String entity,Consumer<Map<String,String>> consumer) {
        db.query("SELECT payload FROM canonical_record WHERE version_id=? AND entity=? ORDER BY record_key",(org.springframework.jdbc.core.RowCallbackHandler) rs ->
            consumer.accept(json.readValue(rs.getString(1),new TypeReference<Map<String,String>>(){})),version,entity);
    }
    public Path export(String version,Path target) throws IOException {
        return export(version,target,ExportProfile.CANONICAL);
    }
    public Path export(String version,Path target,ExportProfile profile) throws IOException {
        Files.createDirectories(target.getParent());
        Path partial=Files.createTempFile(target.getParent(),target.getFileName().toString(),".part");
        try {
        try(var zip=new ZipOutputStream(Files.newOutputStream(partial))) {
            for(String entity:db.queryForList("SELECT DISTINCT entity FROM canonical_record WHERE version_id=? ORDER BY entity",String.class,version)) {
                // Territorial provenance stays in the canonical dataset, outside the GTFS schema.
                if(entity.startsWith("pentago_"))continue;
                // Both profiles export the common prepared dataset, including audited Fares v2.
                var headers=new TreeSet<>(db.queryForList("SELECT DISTINCT k.field_name FROM canonical_record r, "
                    + "JSON_TABLE(JSON_KEYS(r.payload),'$[*]' COLUMNS(field_name VARCHAR(128) PATH '$')) k WHERE r.version_id=? AND r.entity=?",
                    String.class,version,entity));
                var entry=new ZipEntry(entity+".txt"); entry.setTime(0); zip.putNextEntry(entry);
                var writer=new OutputStreamWriter(zip,StandardCharsets.UTF_8);
                var csv=new CSVPrinter(writer,CSVFormat.RFC4180.builder().setHeader(headers.toArray(String[]::new)).get());
                rows(version,entity,row -> { try { csv.printRecord(headers.stream().map(k->row.getOrDefault(k,"")).toList()); } catch(IOException e) {throw new UncheckedIOException(e);} });
                csv.flush(); zip.closeEntry();
            }
        }
        verifyArchive(partial);
        Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE);
        return target;
        } finally {Files.deleteIfExists(partial);}
    }
    public static int seconds(String value) {
        if(value==null || value.isBlank()) return -1;
        if(!value.matches("\\d{1,3}:[0-5]\\d:[0-5]\\d")) throw new IllegalArgumentException("Hora GTFS inválida: "+value);
        var parts=value.split(":"); return Integer.parseInt(parts[0])*3600+Integer.parseInt(parts[1])*60+Integer.parseInt(parts[2]);
    }
}
