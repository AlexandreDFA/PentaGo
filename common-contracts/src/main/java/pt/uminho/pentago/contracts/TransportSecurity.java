package pt.uminho.pentago.contracts;

import java.io.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.util.*;

/** Private installation CA plus the JRE public roots; never disables hostname verification. */
public final class TransportSecurity {
    private TransportSecurity() {}
    public static boolean enabled() { return Boolean.parseBoolean(System.getProperty("pentago.tls.enabled",System.getenv("PENTAGO_TLS_ENABLED"))); }
    public static void configure() {
        if(!enabled())return;
        configure(Path.of(System.getenv().getOrDefault("PENTAGO_TLS_CA","/tls/ca.crt")));
    }
    public static void configure(Path ca) {
        try {
            // Preserve public HTTPS trust for GTFS providers and other official sources.
            var store=KeyStore.getInstance("JKS");
            try(var in=Files.newInputStream(Path.of(System.getProperty("java.home"),"lib/security/cacerts"))) {
                store.load(in,"changeit".toCharArray());
            }
            try(var in=Files.newInputStream(ca)) {
                store.setCertificateEntry("pentago-installation",CertificateFactory.getInstance("X.509").generateCertificate(in));
            }
            Path target=Files.createTempFile("pentago-trust-",".jks");
            Files.setPosixFilePermissions(target,java.nio.file.attribute.PosixFilePermissions.fromString("rw-------"));
            char[] password=UUID.randomUUID().toString().toCharArray();
            try(var out=Files.newOutputStream(target)) {store.store(out,password);}
            target.toFile().deleteOnExit();
            System.setProperty("javax.net.ssl.trustStore",target.toString());
            System.setProperty("javax.net.ssl.trustStoreType","JKS");
            System.setProperty("javax.net.ssl.trustStorePassword",new String(password));
            Arrays.fill(password,'\0');
            var trust=javax.net.ssl.TrustManagerFactory.getInstance(javax.net.ssl.TrustManagerFactory.getDefaultAlgorithm());trust.init(store);
            var context=javax.net.ssl.SSLContext.getInstance("TLS");context.init(null,trust.getTrustManagers(),null);
            javax.net.ssl.SSLContext.setDefault(context);
        }catch(Exception failure){throw new IllegalStateException("Não foi possível carregar a autoridade TLS da instalação",failure);}
    }
    public static String serviceUrl(String value) {
        var uri=java.net.URI.create(value);
        if(enabled()&&(!"https".equals(uri.getScheme())||uri.getHost()==null||uri.getUserInfo()!=null))throw new IllegalArgumentException("O serviço interno exige HTTPS verificado");
        return value;
    }
    /** Upgrade legacy published URLs without changing publication identity or rebuilding graphs. */
    public static String engineUrl(String value) {
        if(!enabled())return value;
        var uri=java.net.URI.create(value);
        if("https".equals(uri.getScheme()))return value;
        if(!"http".equals(uri.getScheme())||uri.getHost()==null||!uri.getHost().matches("motis-[a-f0-9-]+\\.pentago\\.svc(?:\\.cluster\\.local)?")||uri.getPort()!=8080||uri.getRawQuery()!=null||uri.getUserInfo()!=null)
            throw new IllegalArgumentException("URL do motor incompatível com TLS interno");
        return "https://"+uri.getHost()+":8443";
    }
    /** Raw Kafka Admin clients must use the same verified transport as Camel. */
    public static Map<String,Object> kafkaProperties(String brokers) {
        var result=new HashMap<String,Object>();result.put("bootstrap.servers",brokers);
        if(enabled()) {
            result.put("security.protocol","SSL");
            result.put("ssl.truststore.type","PEM");
            result.put("ssl.truststore.location",System.getenv().getOrDefault("PENTAGO_TLS_CA","/tls/ca.crt"));
            result.put("ssl.endpoint.identification.algorithm","https");
        }
        return result;
    }
}
