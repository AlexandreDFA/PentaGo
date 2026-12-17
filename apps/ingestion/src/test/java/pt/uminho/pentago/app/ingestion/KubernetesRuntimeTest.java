package pt.uminho.pentago.app.ingestion;

import java.net.InetSocketAddress;
import java.nio.file.*;
import java.util.ArrayList;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import pt.uminho.pentago.ingestion.preparation.OsmSource;

class KubernetesRuntimeTest {
    @TempDir Path temp;
    @Test void providedRegionalOsmIsCopiedWithoutExtraction()throws Exception {
        String hash="a".repeat(64), input="/artifacts/osm/"+hash+".osm.pbf";
        String root="/artifacts/builds/fixture", bounds="-9.0,41.0,-8.0,42.0";
        assertThat(KubernetesRuntime.osmPreparationCommand(root,input,bounds,hash,OsmSource.PROVIDED_PROFILE))
            .contains("/app/prepare-osm.sh", "'"+input+"'", "'provided-osm-v1'");
        assertThat(KubernetesRuntime.osmPreparationCommand(root,input,bounds,hash,OsmSource.EXTRACT_PROFILE))
            .contains("'osmium-1.19.0-renumber-nodes-complete-ways-v1'");
        assertThat(KubernetesRuntime.osmPreparationCommand(root,input,bounds,hash,OsmSource.LEGACY_EXTRACT_PROFILE))
            .contains("'osmium-1.19.0-complete-ways'");
        assertThatThrownBy(()->KubernetesRuntime.osmPreparationCommand(root+";touch /tmp/oops",input,bounds,hash,OsmSource.EXTRACT_PROFILE))
            .isInstanceOf(java.io.IOException.class);
        assertThatThrownBy(()->KubernetesRuntime.osmPreparationCommand(root,input,bounds,hash,"unknown"))
            .isInstanceOf(java.io.IOException.class);
    }
    @Test void buildHonoursConfigurableOsmExtractionResources() throws Exception {
        var received = new ArrayList<String>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            if ("POST".equals(exchange.getRequestMethod())) {
                received.add(new String(exchange.getRequestBody().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
                exchange.sendResponseHeaders(201, -1);
            } else {
                exchange.sendResponseHeaders(404, -1);
            }
            exchange.close();
        });
        server.start();
        try {
            Path root = temp.resolve("build");
            Files.createDirectories(root);
            String hash = "b".repeat(64);
            Files.writeString(root.resolve("osm-source.txt"),
                    "/artifacts/osm/" + hash + ".osm.pbf\n-9.0,41.0,-8.0,42.0\n" + hash + "\n" + OsmSource.EXTRACT_PROFILE + "\n");
            var runtime = new KubernetesRuntime("http://127.0.0.1:" + server.getAddress().getPort(), "fixture",
                    "pentago/motis:2.11.4", "pentago/ingestion:0.2.0-local", temp, "5Gi", "2", "256Mi");
            runtime.build("fixture", root.toString());
            assertThat(received).hasSize(1);
            assertThat(received.getFirst()).contains("\"memory\":\"5Gi\"", "\"memory\":\"256Mi\"",
                    "/app/prepare-osm.sh", OsmSource.EXTRACT_PROFILE);
        } finally {
            server.stop(0);
        }
    }

    @Test void serverAllowsWritesOnlyInItsOwnTilesDirectory() {
        String root="/artifacts/builds/fixture";
        var mounts=KubernetesRuntime.motisMounts(root,false,true);
        assertThat(mounts).hasSize(2);
        assertThat(mounts.get(0)).containsEntry("mountPath","/artifacts").containsEntry("readOnly",true);
        assertThat(mounts.get(1)).containsEntry("mountPath",root+"/data/tiles")
            .containsEntry("subPath","builds/fixture/data/tiles").containsEntry("readOnly",false);
        assertThat(KubernetesRuntime.motisMounts(root,false,false)).hasSize(1);
        assertThat(KubernetesRuntime.motisMounts(root,true,true)).hasSize(1);
        assertThat(KubernetesRuntime.motisMounts(root,true,true).getFirst()).containsEntry("readOnly",false);
        assertThatThrownBy(()->KubernetesRuntime.motisMounts("/artifacts/osm",false,true))
            .isInstanceOf(IllegalArgumentException.class);
    }
    @Test void reloadsProjectedTokenAfterAtomicRotation()throws Exception {
        var received=new ArrayList<String>();
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        server.createContext("/apis/batch/v1/namespaces/fixture/jobs/missing",exchange->{
            received.add(exchange.getRequestHeaders().getFirst("Authorization"));
            exchange.sendResponseHeaders(404,-1);exchange.close();
        });
        server.start();
        try {
            Files.writeString(temp.resolve("token"),"token-a");
            var runtime=new KubernetesRuntime("http://127.0.0.1:"+server.getAddress().getPort(),"fixture","fixture","fixture",temp);
            assertThat(runtime.get("jobs","missing")).isEmpty();
            Files.writeString(temp.resolve("next"),"token-b");
            Files.move(temp.resolve("next"),temp.resolve("token"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            assertThat(runtime.get("jobs","missing")).isEmpty();
            assertThat(received).containsExactly("Bearer token-a","Bearer token-b");
        } finally {server.stop(0);}
    }
}
