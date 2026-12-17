package pt.uminho.pentago.ingestion.preparation;

import java.io.IOException;
import java.nio.file.*;
import java.time.Instant;
import java.util.Map;
import org.apache.camel.ProducerTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;

/** Immutable raw OSM acquisition. Graphs are always imported by PentaGo, never copied from the lab. */
public final class OsmSource {
    private static final Object ACQUISITION_LOCK=new Object();
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(OsmSource.class);
    public static final String URL="https://download.geofabrik.de/europe/portugal/portugal-latest.osm.pbf";
    public static final String LEGACY_EXTRACT_PROFILE="osmium-1.19.0-complete-ways";
    public static final String EXTRACT_PROFILE="osmium-1.19.0-renumber-nodes-complete-ways-v1";
    public static final String PROVIDED_PROFILE="provided-osm-v1";
    public record Asset(Path path,String sha256,String profile,String origin) {}
    private final ProducerTemplate camel;
    private final Path directory;
    private final Path providedPath;
    private final boolean automatic;
    public OsmSource(ProducerTemplate camel,Path artifacts){this(camel,artifacts,artifacts.resolve("osm/minho.osm.pbf"),false);}
    public OsmSource(ProducerTemplate camel,Path artifacts,Path providedPath,boolean automatic){
        this.camel=camel;directory=artifacts.resolve("osm");this.providedPath=providedPath;this.automatic=automatic;
    }
    public Asset acquire() throws IOException {
        // All workers on this single-node installation share the artifacts PVC.
        // OS locks release on process failure; no stale lock directory or DB lease.
        synchronized(ACQUISITION_LOCK) {
            Files.createDirectories(directory);
            try(var channel=java.nio.channels.FileChannel.open(directory.resolve("acquisition.lock"),
                    StandardOpenOption.CREATE,StandardOpenOption.WRITE);var lock=channel.lock()) {
                return acquireLocked();
            }
        }
    }
    private Asset acquireLocked() throws IOException {
        if(!automatic)return provided();
        Files.createDirectories(directory);Path pointer=directory.resolve("portugal.sha256");
        String previous=Files.exists(pointer)?Files.readString(pointer).strip():null;
        if(previous!=null && !previous.matches("[a-f0-9]{64}"))throw new IOException("Referência OSM inválida");
        Path cached=previous==null?null:directory.resolve(previous+".osm.pbf");
        boolean valid=cached!=null&&Files.exists(cached)&&CanonicalGtfs.fileHash(cached).equals(previous);
        if(valid && Files.getLastModifiedTime(pointer).toInstant().isAfter(Instant.now().minusSeconds(30L*86400)))return new Asset(cached,previous,EXTRACT_PROFILE,URL);
        Path partial=Files.createTempFile(directory,"portugal-",".part");
        try {
            download(partial);
            // PBF starts with a bounded big-endian BlobHeader length and OSMHeader type.
            try(var input=new java.io.DataInputStream(Files.newInputStream(partial))) {
                int length=input.readInt();if(length<1||length>65536)throw new IOException("Cabeçalho OSM PBF inválido");
                String header=new String(input.readNBytes(length),java.nio.charset.StandardCharsets.ISO_8859_1);
                if(!header.contains("OSMHeader"))throw new IOException("Resposta não é um OSM PBF");
            }
            String hash=CanonicalGtfs.fileHash(partial);Path target=directory.resolve(hash+".osm.pbf");
            Files.move(partial,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            Path reference=Files.createTempFile(directory,"reference-",".part");
            try{Files.writeString(reference,hash);Files.move(reference,pointer,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}finally{Files.deleteIfExists(reference);}
            return new Asset(target,hash,EXTRACT_PROFILE,URL);
        } catch(RuntimeException|IOException failure) {
            if(valid)return new Asset(cached,previous,EXTRACT_PROFILE,URL);
            throw failure;
        } finally {Files.deleteIfExists(partial);}
    }

    private Asset provided() throws IOException {
        if(!Files.isRegularFile(providedPath)||!Files.isReadable(providedPath))
            throw new IOException("OSM local inexistente ou ilegível: "+providedPath+"; fornecer o PBF no volume persistente");
        Files.createDirectories(directory);
        String hash=CanonicalGtfs.fileHash(providedPath);
        Path checksum=providedPath.resolveSibling(providedPath.getFileName()+".sha256");
        if(Files.exists(checksum)&&!Files.readString(checksum).strip().split("\\s+")[0].equals(hash))
            throw new IOException("Checksum do OSM local não corresponde ao ficheiro fornecido");
        // A manual replacement must not change the OSM captured by approved candidates.
        Path snapshot=directory.resolve(hash+".osm.pbf");
        if(!Files.exists(snapshot)) {
            Path partial=Files.createTempFile(directory,"provided-",".part");
            try {
                Files.copy(providedPath,partial,StandardCopyOption.REPLACE_EXISTING);
                if(!CanonicalGtfs.fileHash(partial).equals(hash))throw new IOException("OSM alterado durante a cópia; repetir importação");
                Files.move(partial,snapshot,StandardCopyOption.ATOMIC_MOVE);
            }finally{Files.deleteIfExists(partial);}
        }
        if(!CanonicalGtfs.fileHash(snapshot).equals(hash))throw new IOException("Snapshot OSM alterado");
        return new Asset(snapshot,hash,PROVIDED_PROFILE,providedPath.toAbsolutePath().toUri().toString());
    }

    private void download(Path partial) throws IOException {
        var uri=java.net.URI.create(URL);
        for(int attempt=0;attempt<5;attempt++) {
            try {
                LOG.info("OSM aquisição HTTP: {}",uri);
                camel.requestBodyAndHeaders("direct:fetch-gtfs",null,Map.of("SourceUrl",uri.toString(),"TargetPath",partial.toString(),"DownloadLimit",1024L*1024*1024));
                LOG.info("OSM aquisição concluída: {} bytes",Files.size(partial));
                return;
            } catch(RuntimeException failure) {
                org.apache.camel.http.base.HttpOperationFailedException response=null;
                for(Throwable cause=failure;cause!=null;cause=cause.getCause())
                    if(cause instanceof org.apache.camel.http.base.HttpOperationFailedException http){response=http;break;}
                if(response==null||!java.util.Set.of(301,302,303,307,308).contains(response.getStatusCode())||response.getRedirectLocation()==null)throw failure;
                uri=redirect(uri,response.getRedirectLocation());
            }
        }
        throw new IOException("Demasiados redirecionamentos na fonte OSM");
    }

    static java.net.URI redirect(java.net.URI current,String location)throws IOException {
        var next=current.resolve(location).normalize();
        if(!"https".equalsIgnoreCase(next.getScheme())||!"download.geofabrik.de".equalsIgnoreCase(next.getHost())
            ||next.getUserInfo()!=null||(next.getPort()!=-1&&next.getPort()!=443)||!next.getPath().startsWith("/europe/portugal/"))
            throw new IOException("Redirecionamento OSM fora da origem autorizada");
        return next;
    }
}
