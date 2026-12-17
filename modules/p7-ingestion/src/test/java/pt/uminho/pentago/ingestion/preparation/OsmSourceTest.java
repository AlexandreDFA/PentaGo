package pt.uminho.pentago.ingestion.preparation;

import java.net.URI;
import java.io.IOException;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class OsmSourceTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path temp;
    @Test void acquiresRedirectedArtifactThroughCamelAndReusesVerifiedBytes()throws Exception {
        var requests=new java.util.ArrayList<String>();
        try(var camel=new org.apache.camel.impl.DefaultCamelContext()) {
            camel.addRoutes(new org.apache.camel.builder.RouteBuilder(){public void configure(){
                from("direct:fetch-gtfs").process(exchange->{
                    String uri=exchange.getMessage().getHeader("SourceUrl",String.class);requests.add(uri);
                    if(uri.equals(OsmSource.URL))throw new org.apache.camel.http.base.HttpOperationFailedException(uri,307,"Temporary Redirect",
                        "https://download.geofabrik.de/europe/portugal/portugal-261209.osm.pbf",java.util.Map.of(),"");
                    try(var out=new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(java.nio.file.Path.of(exchange.getMessage().getHeader("TargetPath",String.class))))) {
                        out.writeInt(9);out.writeBytes("OSMHeader");
                    }
                    exchange.getMessage().setBody(java.util.Map.of("downloaded",true));
                });
            }});camel.start();
            var source=new OsmSource(camel.createProducerTemplate(),temp,temp.resolve("osm/minho.osm.pbf"),true);
            var first=source.acquire();var cached=source.acquire();
            assertThat(first.sha256()).isEqualTo(cached.sha256());
            assertThat(java.nio.file.Files.exists(first.path())).isTrue();
            assertThat(requests).hasSize(2);
        }
    }
    @Test void followsDatedFileOnlyInsideOfficialHttpsOrigin()throws Exception {
        var source=URI.create(OsmSource.URL);
        assertThat(OsmSource.redirect(source,"portugal-261209.osm.pbf").getPath()).isEqualTo("/europe/portugal/portugal-261209.osm.pbf");
        for(String target:java.util.List.of("http://download.geofabrik.de/europe/portugal/x.pbf","https://127.0.0.1/x","https://example.org/x","../../../internal","https://u:secret@download.geofabrik.de/europe/portugal/x.pbf"))
            assertThatThrownBy(()->OsmSource.redirect(source,target)).isInstanceOf(IOException.class);
    }
}
