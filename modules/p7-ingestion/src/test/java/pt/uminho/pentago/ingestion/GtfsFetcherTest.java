package pt.uminho.pentago.ingestion;
import pt.uminho.pentago.ingestion.acquisition.FeedSource;
import pt.uminho.pentago.ingestion.acquisition.GtfsAcquisitionRoute;
import pt.uminho.pentago.ingestion.acquisition.GtfsFetcher;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.apache.camel.impl.DefaultCamelContext;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class GtfsFetcherTest {
    @TempDir Path temp;

    @Test void resolvesExplicitResourceAndDownloadsTheZip() throws Exception {
        byte[] zip = "gtfs-fixture".getBytes(StandardCharsets.UTF_8);
        var server = server();
        try {
            server.createContext("/api/3/action/package_show", exchange -> {
                byte[] body = packageWithTwoVersions(server.getAddress().getPort()).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            server.createContext("/download/gtfs-2026.zip", exchange -> {
                exchange.sendResponseHeaders(200, zip.length);
                exchange.getResponseBody().write(zip);
                exchange.close();
            });
            try (var camel = camel()) {
                var fetcher = new GtfsFetcher(camel.createProducerTemplate());
                var source = new FeedSource("gmr-map", "CKAN", base(server) + "/api/3/action/package_show",
                    "operador-de-sptp-de-guimaraes", "res-2026", "GTFS do Município de Guimarães 2026", null, null);
                var resolved = fetcher.resolve(source);
                assertThat(resolved.downloadUrl()).endsWith("/download/gtfs-2026.zip");
                assertThat(resolved.revision()).isEqualTo("2026-05-20T13:35:57.144552");
                assertThat(resolved.resourceName()).isEqualTo("GTFS Rede 2026");
                Path target = temp.resolve("feed.part");
                assertThat(fetcher.download(source, target).downloadUrl()).endsWith("/download/gtfs-2026.zip");
                assertThat(Files.readAllBytes(target)).isEqualTo(zip);
            }
        } finally { server.stop(0); }
    }

    @Test void selectsTheNewestGtfsResourceAndIgnoresRealtimeAndKml() throws Exception {
        var server = server();
        try {
            server.createContext("/api/3/action/package_show", exchange -> {
                byte[] body = packageWithTwoVersions(server.getAddress().getPort()).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            try (var camel = camel()) {
                var fetcher = new GtfsFetcher(camel.createProducerTemplate());
                var source = new FeedSource("braga-map", "CKAN", base(server) + "/api/3/action/package_show",
                    "operador-de-sptp-de-braga", null, null, null, null);
                var resolved = fetcher.resolve(source);
                assertThat(resolved.downloadUrl()).endsWith("/download/gtfs-2026.zip");
                assertThat(resolved.resourceName()).isEqualTo("GTFS Rede 2026");
            }
        } finally { server.stop(0); }
    }

    @Test void rejectsUnknownResourceAndFailedCkanPackage() throws Exception {
        var server = server();
        try {
            server.createContext("/api/3/action/package_show", exchange -> {
                byte[] body = packageWithTwoVersions(server.getAddress().getPort()).getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body);
                exchange.close();
            });
            try (var camel = camel()) {
                var fetcher = new GtfsFetcher(camel.createProducerTemplate());
                var source = new FeedSource("x", "CKAN", base(server) + "/api/3/action/package_show",
                    "missing-package", "missing-resource", null, null, null);
                assertThatThrownBy(() -> fetcher.resolve(source)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("missing-resource");
            }
        } finally { server.stop(0); }
    }

    @Test void treatsServerErrorsAsTransientAndDirectSourcesKeepTheirUrl() throws Exception {
        var server = server();
        try {
            server.createContext("/api/3/action/package_show", exchange -> {
                exchange.sendResponseHeaders(503, -1);
                exchange.close();
            });
            try (var camel = camel()) {
                var fetcher = new GtfsFetcher(camel.createProducerTemplate());
                var source = new FeedSource("x", "CKAN", base(server) + "/api/3/action/package_show",
                    "pkg", null, null, null, null);
                assertThatThrownBy(() -> fetcher.resolve(source)).isInstanceOf(IOException.class);
                var direct = new FeedSource("tub-direct", "DIRECT", "https://example.invalid/tub.zip", null, null, null, null, null);
                assertThat(fetcher.resolve(direct).downloadUrl()).isEqualTo("https://example.invalid/tub.zip");
            }
        } finally { server.stop(0); }
    }

    @Test void followsAnnualReplacementAndRejectsAmbiguousResources() throws Exception {
        var server = server();
        var metadata = new java.util.concurrent.atomic.AtomicReference<String>();
        var conditional = new java.util.concurrent.atomic.AtomicReference<String>();
        try {
            String resources = """
                {"success":true,"result":{"resources":[
                  {"id":"old","name":"GTFS_Rede_2026","format":"ZIP","url":"%s/old.zip"},
                  {"id":"new","name":"GTFS_Rede_2027","format":"ZIP","url":"%s/new.zip"}
                ]}}
                """.formatted(base(server), base(server));
            metadata.set(resources);
            server.createContext("/api", exchange -> {
                byte[] body = metadata.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, body.length);
                exchange.getResponseBody().write(body); exchange.close();
            });
            server.createContext("/new.zip", exchange -> {
                conditional.set(exchange.getRequestHeaders().getFirst("If-None-Match"));
                byte[] zip = "fixture-2027".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, zip.length);
                exchange.getResponseBody().write(zip); exchange.close();
            });
            try (var camel = camel()) {
                var fetcher = new GtfsFetcher(camel.createProducerTemplate());
                var source = new FeedSource("annual", "CKAN", base(server) + "/api", "pkg",
                    "old", "GTFS_Rede_2026", "old-etag", "old-date");
                assertThat(fetcher.download(source, temp.resolve("annual.part")).downloadUrl()).endsWith("/new.zip");
                assertThat(conditional.get()).isNull();
                assertThat(Files.readString(temp.resolve("annual.part"))).isEqualTo("fixture-2027");
                // The old id disappears in CKAN's annual replacement.
                metadata.set(resources.replaceFirst("\\{\"id\":\"old\"[^}]+},", ""));
                assertThat(fetcher.resolve(source).downloadUrl()).endsWith("/new.zip");
                // Two current-year candidates must not be resolved by timestamps or list order.
                metadata.set(resources.replace("\"id\":\"old\",\"name\":\"GTFS_Rede_2026\"",
                    "\"id\":\"other\",\"name\":\"GTFS_Rede_2027\""));
                assertThatThrownBy(() -> fetcher.resolve(source)).isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("ambíguos");
            }
        } finally { server.stop(0); }
    }

    private static HttpServer server() throws IOException {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        return server;
    }

    private static DefaultCamelContext camel() throws Exception {
        var camel = new DefaultCamelContext();
        camel.addRoutes(new GtfsAcquisitionRoute());
        camel.start();
        return camel;
    }

    private static String base(HttpServer server) {
        return "http://127.0.0.1:" + server.getAddress().getPort();
    }

    private static String packageWithTwoVersions(int port) {
        String base = "http://127.0.0.1:" + port;
        return """
            {"success":true,"result":{"resources":[
              {"id":"res-2025","name":"GTFS Rede 2025","format":"ZIP","last_modified":"2025-12-18T22:45:59.706818","url":"%s/download/gtfs-2025.zip"},
              {"id":"res-kml","name":"geoeub.kml","format":"KML","last_modified":"2026-06-01T00:00:00.000000","url":"%s/download/geoeub.kml"},
              {"id":"res-2026","name":"GTFS Rede 2026","format":"ZIP","last_modified":"2026-05-20T13:35:57.144552","url":"%s/download/gtfs-2026.zip"},
              {"id":"res-pb","name":"trip_updates.pb","format":"","last_modified":"2026-10-19T16:29:21.185242","url":"%s/download/trip_updates.pb"}
            ]}}
            """.formatted(base, base, base, base);
    }
}
