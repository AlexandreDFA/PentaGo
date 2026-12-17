package pt.uminho.pentago.ingestion.acquisition;

import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.apache.camel.ProducerTemplate;
import org.apache.camel.http.base.HttpOperationFailedException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;

/**
 * Internal MAP/CKAN fetcher. Resolves the configured CKAN package to one GTFS
 * resource, records the resource revision, and downloads the ZIP through Camel.
 * No ZIP or metadata is sent through Kafka.
 */
public final class GtfsFetcher {
    /** CKAN metadata is small; bound it defensively before parsing. */
    static final int MAX_METADATA_BYTES = 1_048_576;

    private final ProducerTemplate camel;
    private final ObjectMapper json = new ObjectMapper();

    public GtfsFetcher(ProducerTemplate camel) {
        this.camel = Objects.requireNonNull(camel, "camel");
    }

    public record Resolved(String sourceId, String downloadUrl, String revision, String resourceName,
                           String etag, String lastModified, boolean notModified) {
        static Resolved downloaded(String sourceId, String url, String revision, String name, String etag, String lastModified) {
            return new Resolved(sourceId, url, revision, name, etag, lastModified, false);
        }
    }

    /** HTTP 304: the source did not change; no bytes were transferred. */
    public static final class NotModified extends IOException {
        NotModified(String message) { super(message); }
    }

    /**
     * Resolves the source and writes the GTFS ZIP to {@code target}. Only a
     * completed download is left at the target; callers move a ``.part`` file.
     */
    public Resolved download(FeedSource source, Path target) throws IOException {
        Resolved resolved = resolve(source);
        var headers = new java.util.LinkedHashMap<String, Object>();
        headers.put("SourceUrl", resolved.downloadUrl());
        headers.put("TargetPath", target.toString());
        if (resolved.etag() != null && !resolved.etag().isBlank()) headers.put("If-None-Match", resolved.etag());
        if (resolved.lastModified() != null && !resolved.lastModified().isBlank()) headers.put("If-Modified-Since", resolved.lastModified());
        Map<?, ?> response;
        try {
            response = camel.requestBodyAndHeaders("direct:fetch-gtfs", null, headers, Map.class);
        } catch (RuntimeException failure) {
            IOException classified = classify(failure, "descarregar " + resolved.downloadUrl());
            if (classified instanceof NotModified)
                return new Resolved(resolved.sourceId(), resolved.downloadUrl(), resolved.revision(), resolved.resourceName(),
                    source.etag(), source.lastModified(), true);
            throw classified;
        }
        if (!Files.exists(target) || Files.size(target) == 0)
            throw new IOException("Download GTFS vazio: " + resolved.downloadUrl());
        String etag = response == null ? null : text(response.get("etag"));
        String modified = response == null ? null : text(response.get("lastModified"));
        return Resolved.downloaded(resolved.sourceId(), resolved.downloadUrl(), resolved.revision(), resolved.resourceName(),
            etag == null ? resolved.etag() : etag, modified == null ? resolved.lastModified() : modified);
    }

    public Resolved resolve(FeedSource source) throws IOException {
        if (source.ckan()) return resolveCkan(source);
        if (source.url() == null || source.url().isBlank())
            throw new IllegalArgumentException("Fonte sem URL: " + source.id());
        return Resolved.downloaded(source.id(), source.url(), null, null, source.etag(), source.lastModified());
    }

    private Resolved resolveCkan(FeedSource source) throws IOException {
        if (source.packageId() == null || source.packageId().isBlank())
            throw new IllegalArgumentException("Fonte CKAN sem package_id: " + source.id());
        String metadataUrl = metadataBase(source);
        String metadataQuery = metadataQuery(source);
        String body;
        try {
            body = camel.requestBodyAndHeaders("direct:fetch-map-metadata", null,
                Map.of("MetadataUrl", metadataUrl, "MetadataQuery", metadataQuery), String.class);
        } catch (RuntimeException failure) {
            throw classify(failure, "consultar " + metadataUrl);
        }
        var root = json.readValue(body, new TypeReference<Map<String, Object>>() {});
        if (!Boolean.TRUE.equals(root.get("success")))
            throw new IllegalArgumentException("CKAN recusou o pacote " + source.packageId() + ": " + root.get("error"));
        Object result = root.get("result");
        if (!(result instanceof Map<?, ?> packageResult))
            throw new IllegalArgumentException("CKAN não devolveu o pacote " + source.packageId());
        Object resources = packageResult.get("resources");
        if (!(resources instanceof List<?> list) || list.isEmpty())
            throw new IllegalArgumentException("Pacote CKAN sem recursos: " + source.packageId());
        List<Map<String, Object>> candidates = new ArrayList<>();
        for (Object item : list) if (item instanceof Map<?, ?> map) candidates.add(cast(map));
        Map<String, Object> resource = select(source, candidates);
        String url = text(resource.get("url"));
        if (url == null || url.isBlank())
            throw new IllegalArgumentException("Recurso CKAN sem URL: " + source.resourceName());
        URI uri;
        try {
            uri = URI.create(url);
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("URL CKAN inválido: " + url, invalid);
        }
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !"http".equalsIgnoreCase(uri.getScheme()))
            throw new IllegalArgumentException("Recurso CKAN não é HTTP(S): " + url);
        String revision = firstNonBlank(text(resource.get("last_modified")), text(resource.get("hash")),
            text(resource.get("created")), text(resource.get("id")));
        String name = text(resource.get("name"));
        boolean sameResource = source.resourceId() != null && source.resourceId().equals(text(resource.get("id")));
        return Resolved.downloaded(source.id(), url, trim(revision, 200), trim(name, 300),
            sameResource ? source.etag() : null, sameResource ? source.lastModified() : null);
    }

    private static Map<String, Object> select(FeedSource source, List<Map<String, Object>> resources) {
        Map<String, Object> pinned = resources.stream()
            .filter(r -> source.resourceId() != null && source.resourceId().equals(text(r.get("id"))))
            .findFirst().orElse(null);
        String name = pinned == null ? source.resourceName() : text(pinned.get("name"));
        if (name != null && !name.isBlank()) {
            String family = withoutYear(name);
            var matches = resources.stream().filter(GtfsFetcher::looksLikeGtfs)
                .filter(r -> family.equals(withoutYear(text(r.get("name"))))).toList();
            if (!matches.isEmpty()) return uniqueAnnual(matches);
            throw new IllegalArgumentException("Recurso CKAN sem correspondência anual: " + name);
        }
        if (source.resourceId() != null && !source.resourceId().isBlank()) {
            if (pinned != null) return pinned;
            throw new IllegalArgumentException("Recurso CKAN inexistente: " + source.resourceId());
        }
        var candidates = resources.stream().filter(GtfsFetcher::looksLikeGtfs).toList();
        if (candidates.stream().map(r -> withoutYear(text(r.get("name")))).distinct().count() > 1)
            throw new IllegalArgumentException("Recursos CKAN ambíguos; configure a família GTFS pretendida");
        return uniqueAnnual(candidates);
    }

    private static String withoutYear(String name) {
        return name == null ? "" : name.toLowerCase(java.util.Locale.ROOT)
            .replaceAll("(?<!\\d)20\\d{2}(?!\\d)", " ").replaceAll("\\s+", " ").strip();
    }

    /** Timestamps do not establish which of two resources is authoritative. */
    private static Map<String, Object> uniqueAnnual(List<Map<String, Object>> resources) {
        if (resources.isEmpty()) throw new IllegalArgumentException("Pacote CKAN sem recurso GTFS");
        if (resources.size() == 1) return resources.getFirst();
        int highest = -1;
        Map<String, Object> selected = null;
        boolean duplicate = false;
        for (var resource : resources) {
            var years = java.util.regex.Pattern.compile("(?<!\\d)20\\d{2}(?!\\d)")
                .matcher(text(resource.get("name")) == null ? "" : text(resource.get("name")));
            if (!years.find()) throw new IllegalArgumentException("Recursos CKAN ambíguos: ano não identificado");
            int year = Integer.parseInt(years.group());
            if (years.find()) throw new IllegalArgumentException("Recursos CKAN ambíguos: vários anos no nome");
            if (year > highest) { highest = year; selected = resource; duplicate = false; }
            else if (year == highest) duplicate = true;
        }
        if (duplicate) throw new IllegalArgumentException("Recursos CKAN ambíguos para " + highest);
        return selected;
    }

    private static boolean looksLikeGtfs(Map<String, Object> resource) {
        String format = text(resource.get("format"));
        String name = text(resource.get("name"));
        String url = text(resource.get("url"));
        String combined = ((name == null ? "" : name) + " " + (url == null ? "" : url)).toLowerCase(java.util.Locale.ROOT);
        if (combined.contains("trip_updates") || combined.contains("vehicle_positions")
            || combined.contains(".pb") || combined.contains("geojson") || combined.contains(".kml")) return false;
        boolean zip = "ZIP".equalsIgnoreCase(format) || combined.endsWith(".zip") || combined.contains(".zip?");
        return zip && (combined.contains("gtfs") || combined.contains("tub") || combined.contains("_bar")
            || combined.contains("_bcl") || combined.contains("_cav") || combined.contains("_ave")
            || combined.contains("gmr") || combined.contains("famalicao"));
    }

    private static String metadataBase(FeedSource source) {
        String base = source.url();
        if (base == null || base.isBlank()) return "https://minhoaccesspoint.eu/api/3/action/package_show";
        int query = base.indexOf('?');
        return query < 0 ? base : base.substring(0, query);
    }

    private static String metadataQuery(FeedSource source) {
        String url = source.url();
        if (url != null) {
            int query = url.indexOf('?');
            if (query >= 0 && !url.substring(query + 1).isBlank()) return url.substring(query + 1);
        }
        return "id=" + java.net.URLEncoder.encode(source.packageId(), StandardCharsets.UTF_8);
    }

    private static IOException classify(RuntimeException failure, String action) {
        for (Throwable cause = failure; cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            if (cause instanceof HttpOperationFailedException http) {
                int status = http.getStatusCode();
                if (status == 304) return new NotModified("Fonte não modificada: " + action);
                if (status == 408 || status == 425 || status == 429 || status >= 500)
                    return new SupplierFailures.TransportFailure("CKAN/MAP indisponível ao " + action + " (HTTP " + status + ")", failure);
                throw new IllegalArgumentException("CKAN/MAP rejeitou " + action + " (HTTP " + status + ")", failure);
            }
            if(cause instanceof java.net.SocketException || cause instanceof java.net.SocketTimeoutException
                || cause instanceof java.net.UnknownHostException)
                return new SupplierFailures.TransportFailure("Fornecedor indisponível ao " + action,failure);
        }
        return new IOException("Falha de rede ao " + action, failure);
    }

    private static String text(Object value) {
        return value == null ? null : value.toString();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) if (value != null && !value.isBlank()) return value;
        return null;
    }

    private static String trim(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> cast(Map<?, ?> map) {
        return (Map<String, Object>) map;
    }
}
