package pt.uminho.pentago.ingestion.acquisition;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import pt.uminho.pentago.ingestion.canonical.CanonicalGtfs;
import pt.uminho.pentago.ingestion.messaging.PipelineMessage;
import pt.uminho.pentago.ingestion.support.Errors;
import pt.uminho.pentago.ingestion.support.TransientFailures;

/**
 * F1 — receives the configured snapshot. It preserves the original bytes,
 * records provenance and publishes the snapshot in bounded Kafka blocks.
 * Conditional requests and source fallbacks are driven by the catalog.
 */
public final class FeedAcquisitionService {
    private static final org.slf4j.Logger log =
        org.slf4j.LoggerFactory.getLogger(FeedAcquisitionService.class);

    private final JdbcTemplate db;
    private final TransactionTemplate tx;
    private final GtfsFetcher fetcher;
    private final Path artifacts;
    private final pt.uminho.pentago.ingestion.messaging.ArtifactChannel channel;

    public FeedAcquisitionService(JdbcTemplate db, TransactionTemplate tx, GtfsFetcher fetcher,
                                  Path artifacts, pt.uminho.pentago.ingestion.messaging.ArtifactChannel channel) {
        this.db = db;
        this.tx = tx;
        this.fetcher = fetcher;
        this.artifacts = artifacts;
        this.channel = channel;
    }

    public void acquire(PipelineMessage message) {
        String operationId = message.operationId(), feed = message.feed();
        message.requireV4();
        if (SupplierFailures.SIMULATION.equals(message.get("simulacao"))) {
            log.warn("P7 F1 simulation operation={} feed={}: fornecedor indisponível; sem pedido externo", operationId, feed);
            throw new SupplierFailures.SimulatedUnavailable();
        }
        long started = System.nanoTime();
        List<FeedSource> sources = db.queryForList(
                "SELECT id,kind,url,package_id,resource_id,resource_name,etag,last_modified FROM feed_source "
                    + "WHERE feed_id=? AND enabled=TRUE ORDER BY priority,id", feed)
            .stream().map(FeedSource::from).toList();
        if (sources.isEmpty()) throw new IllegalStateException("Sem fonte ativa para " + feed);
        String version = UUID.nameUUIDFromBytes(operationId.getBytes(StandardCharsets.UTF_8)).toString();
        try {
            Path directory = artifacts.resolve("originals").resolve(feed);
            Files.createDirectories(directory);
            Path zip = directory.resolve(version + ".zip"), partial = directory.resolve(version + ".part");
            String sourceId = null, revision = null, sourceUrl = null, resourceName = null, etag = null,
                lastModified = null;
            if (Files.exists(zip)) {
                var existing = db.queryForList(
                    "SELECT source_id,source_revision,source_url FROM acquisition_snapshot WHERE version_id=?", version);
                if (!existing.isEmpty()) {
                    sourceId = (String) existing.getFirst().get("source_id");
                    revision = (String) existing.getFirst().get("source_revision");
                    sourceUrl = (String) existing.getFirst().get("source_url");
                }
            }
            if (!Files.exists(zip) || sourceId == null) {
                RuntimeException failure = null;
                boolean transientFailure = false;
                for (FeedSource source : sources) {
                    try {
                        var resolved = fetcher.download(source, partial);
                        if (resolved.notModified()) {
                            // 304 keeps the previous bytes; SHA-256 equivalence then
                            // marks the batch unchanged without re-downloading it.
                            var previous = db.queryForList(
                                "SELECT artifact,source_revision,source_url FROM acquisition_snapshot "
                                    + "WHERE feed_id=? AND source_id=? AND artifact IS NOT NULL "
                                    + "ORDER BY created_at DESC LIMIT 1", feed, source.id());
                            if (previous.isEmpty())
                                throw new IllegalStateException("Fonte não modificada mas sem artefacto anterior: " + source.id());
                            Path artifact = Path.of((String) previous.getFirst().get("artifact"));
                            if (!Files.exists(artifact))
                                throw new IllegalStateException("Fonte não modificada mas artefacto anterior ausente: " + source.id());
                            Files.copy(artifact, partial, StandardCopyOption.REPLACE_EXISTING);
                            revision = (String) previous.getFirst().get("source_revision");
                            sourceUrl = (String) previous.getFirst().get("source_url");
                        } else {
                            revision = resolved.revision();
                            sourceUrl = resolved.downloadUrl();
                            resourceName = resolved.resourceName();
                        }
                        Files.move(partial, zip, StandardCopyOption.ATOMIC_MOVE);
                        sourceId = source.id();
                        etag = resolved.etag();
                        lastModified = resolved.lastModified();
                        failure = null;
                        break;
                    } catch (Exception attempt) {
                        Files.deleteIfExists(partial);
                        transientFailure |= TransientFailures.isTransient(attempt);
                        var wrapped = new IllegalStateException(
                            "Fonte " + source.id() + " indisponível: " + Errors.brief(attempt), attempt);
                        if (failure == null) failure = wrapped;
                        else failure.addSuppressed(attempt);
                    }
                }
                if (sourceId == null) {
                    if (transientFailure)
                        throw new IllegalStateException("Falha transitória em todas as fontes",
                            new java.io.IOException("Fonte indisponível", failure));
                    throw failure == null ? new IllegalStateException("Falha na aquisição GTFS") : failure;
                }
            }
            String hash = CanonicalGtfs.fileHash(zip);
            final String selectedSource = sourceId, finalRevision = revision, finalUrl = sourceUrl,
                finalResource = resourceName, finalEtag = etag, finalModified = lastModified;
            final Path artifact = zip;
            tx.executeWithoutResult(status -> {
                db.update("INSERT IGNORE INTO acquisition_snapshot(version_id,feed_id,source_id,raw_hash,artifact,source_revision,source_url) VALUES (?,?,?,?,?,?,?)",
                    version, feed, selectedSource, hash, artifact.toString(), finalRevision, finalUrl);
                if (finalEtag != null || finalModified != null)
                    db.update("UPDATE feed_source SET etag=COALESCE(?,etag),last_modified=COALESCE(?,last_modified) "
                        + "WHERE id=?", finalEtag, finalModified, selectedSource);
                {
                    var receipt = new java.util.LinkedHashMap<String, Object>(message.content());
                    receipt.put("checksum_sha256", hash);
                    receipt.put("versao_map", version);
                    receipt.put("source_id", selectedSource);
                    receipt.put("ref_original", artifact.toString());
                    if (finalUrl != null) receipt.put("source_url", finalUrl);
                    if (finalRevision != null) receipt.put("revisao_fonte", finalRevision);
                    if (finalResource != null) receipt.put("recurso_map", finalResource);
                    {
                        try { channel.send("recebidos", message, artifact, receipt); }
                        catch (java.io.IOException error) { throw new java.io.UncheckedIOException(error); }
                    }
                }
            });
            log.info("P7 F1 {}: {} bytes fonte={} em {} ms", feed, Files.size(artifact), sourceId,
                (System.nanoTime() - started) / 1_000_000);
        } catch (Exception error) {
            throw new IllegalStateException("Falha na aquisição GTFS", error);
        }
    }
}
