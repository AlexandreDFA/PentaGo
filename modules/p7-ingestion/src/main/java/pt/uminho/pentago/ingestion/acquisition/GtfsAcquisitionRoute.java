package pt.uminho.pentago.ingestion.acquisition;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import org.apache.camel.builder.RouteBuilder;
/** Consume the HTTP stream inside its exchange, before Camel releases the response. */
public final class GtfsAcquisitionRoute extends RouteBuilder {
    public void configure() {
        for(String scheme:java.util.List.of("http","https"))getContext().getComponent(scheme,org.apache.camel.component.http.HttpComponent.class).setHttpClientConfigurer(builder->builder.disableAutomaticRetries());
        // CKAN Action API metadata. The response is bounded before parsing and is
        // never persisted as a GTFS input; only the selected resource URL is used.
        from("direct:fetch-map-metadata").routeId("p7-fetch-map-metadata").streamCache(false)
            .setHeader(org.apache.camel.Exchange.HTTP_QUERY, org.apache.camel.builder.Builder.simple("${header.MetadataQuery}"))
            .toD("${header.MetadataUrl}?httpMethod=GET&throwExceptionOnFailure=true&followRedirects=false&connectTimeout=10000&responseTimeout=30000&disableStreamCache=true")
            .process(e -> {
                try(InputStream input=e.getMessage().getBody(InputStream.class)) {
                    byte[] data=input.readNBytes(GtfsFetcher.MAX_METADATA_BYTES+1);
                    if(data.length>GtfsFetcher.MAX_METADATA_BYTES)throw new IOException("Metadados CKAN excedem limite");
                    e.getMessage().setBody(new String(data,StandardCharsets.UTF_8));
                }
            });
        from("direct:fetch-gtfs").routeId("p7-fetch-http").streamCache(false)
            .toD("${header.SourceUrl}?httpMethod=GET&throwExceptionOnFailure=true&followRedirects=false&connectTimeout=10000&responseTimeout=60000&disableStreamCache=true")
            .process(e -> {
                Path target=Path.of(e.getMessage().getHeader("TargetPath",String.class));
                try(InputStream input=e.getMessage().getBody(InputStream.class);OutputStream output=Files.newOutputStream(target)) {
                    Long configured=e.getMessage().getHeader("DownloadLimit",Long.class);long limit=configured==null?256L*1024*1024:Math.min(configured,1024L*1024*1024);
                    byte[] buffer=new byte[65536];long bytes=0;int n;
                    while((n=input.read(buffer))!=-1){bytes+=n;if(bytes>limit)throw new IOException("Download excede limite");output.write(buffer,0,n);}
                }
                var result=new java.util.LinkedHashMap<String,Object>();
                result.put("path",target.toString());
                result.put("etag",e.getMessage().getHeader("ETag",String.class));
                result.put("lastModified",e.getMessage().getHeader("Last-Modified",String.class));
                e.getMessage().setBody(result);
            });
    }
}
