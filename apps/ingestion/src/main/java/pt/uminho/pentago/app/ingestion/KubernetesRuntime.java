package pt.uminho.pentago.app.ingestion;

import java.io.*;
import java.net.URI;
import java.net.http.*;
import java.nio.file.*;
import java.security.*;
import java.security.cert.CertificateFactory;
import java.time.Duration;
import java.util.*;
import javax.net.ssl.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.ObjectMapper;
import pt.uminho.pentago.ingestion.preparation.OsmSource;

/** Fixed operational templates. No images, commands, volumes or ServiceAccounts supplied by web users. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
final class KubernetesRuntime {
    private final HttpClient http;
    private final HttpClient engineHttp=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final String base,namespace,image,ingestionImage;
    private final String osmExtractMemory,osmExtractCpu,osmExtractRequestMemory;
    private final Path tokenPath;
    private final ObjectMapper json=new ObjectMapper();
    @org.springframework.beans.factory.annotation.Autowired
    KubernetesRuntime(@Value("${pentago.kubernetes.api:https://kubernetes.default.svc}") String base,
            @Value("${pentago.kubernetes.namespace:pentago}") String namespace,
            @Value("${pentago.motis.image:pentago/motis:2.11.4}") String image,
            @Value("${pentago.validation.image:pentago/ingestion:build-required}") String ingestionImage,
            @Value("${pentago.osm.extract.memory:2Gi}") String osmExtractMemory,
            @Value("${pentago.osm.extract.cpu:2}") String osmExtractCpu,
            @Value("${pentago.osm.extract.request-memory:256Mi}") String osmExtractRequestMemory) throws Exception {
        this(base,namespace,image,ingestionImage,Path.of("/var/run/secrets/kubernetes.io/serviceaccount"),
                osmExtractMemory,osmExtractCpu,osmExtractRequestMemory);
    }
    KubernetesRuntime(String base,String namespace,String image,String ingestionImage,Path sa) throws Exception {
        this(base,namespace,image,ingestionImage,sa,"2Gi","2","256Mi");
    }
    KubernetesRuntime(String base,String namespace,String image,String ingestionImage,Path sa,
            String osmExtractMemory,String osmExtractCpu,String osmExtractRequestMemory) throws Exception {
        this.base=base;this.namespace=namespace;this.image=image;this.ingestionImage=ingestionImage;
        this.osmExtractMemory=osmExtractMemory;this.osmExtractCpu=osmExtractCpu;this.osmExtractRequestMemory=osmExtractRequestMemory;
        tokenPath=sa.resolve("token");
        var builder=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3));
        if(base.startsWith("https:")) {
            var store=KeyStore.getInstance(KeyStore.getDefaultType());store.load(null);
            try(var in=Files.newInputStream(sa.resolve("ca.crt"))) {store.setCertificateEntry("kubernetes",CertificateFactory.getInstance("X.509").generateCertificate(in));}
            var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());trust.init(store);
            var ssl=SSLContext.getInstance("TLS");ssl.init(null,trust.getTrustManagers(),null);builder.sslContext(ssl);
        } else if(!Set.of("localhost","127.0.0.1").contains(URI.create(base).getHost())) throw new IllegalArgumentException("Kubernetes HTTP apenas em loopback de testes");
        http=builder.build();
    }
    private static Map<String,Object> m(Object... entries) {var m=new LinkedHashMap<String,Object>();for(int i=0;i<entries.length;i+=2)m.put(entries[i].toString(),entries[i+1]);return m;}
    private HttpResponse<String> send(String method,String path,Object body) throws IOException,InterruptedException {
        var r=HttpRequest.newBuilder(URI.create(base+path)).timeout(Duration.ofSeconds(10)).header("Authorization","Bearer "+(Files.exists(tokenPath)?Files.readString(tokenPath).trim():""));
        if(body!=null)r.header("Content-Type","application/json");
        return http.send(r.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build(),HttpResponse.BodyHandlers.ofString());
    }
    private String path(String resource) {return (resource.equals("jobs")?"/apis/batch/v1":resource.equals("deployments")?"/apis/apps/v1":"/api/v1")+"/namespaces/"+namespace+"/"+resource;}
    Map<String,Object> get(String resource,String name) throws Exception {
        var r=send("GET",path(resource)+"/"+name,null);if(r.statusCode()==404)return Map.of();
        if(r.statusCode()!=200)throw new IOException("Kubernetes GET "+resource+": "+r.statusCode());
        return json.readValue(r.body(),new TypeReference<Map<String,Object>>(){});
    }
    private void create(String resource,String name,Object body) throws Exception {
        if(!get(resource,name).isEmpty())return;
        var r=send("POST",path(resource),body);if(r.statusCode()!=201 && r.statusCode()!=409)throw new IOException("Kubernetes create "+resource+": "+r.statusCode()+" "+r.body());
    }
    static List<Map<String,Object>> motisMounts(String root,boolean build,boolean hasTiles) {
        var mounts=new ArrayList<Map<String,Object>>();
        mounts.add(m("name","artifacts","mountPath","/artifacts","readOnly",!build));
        // MOTIS opens its tile database with write access at server startup.
        // Keep the remaining artifacts and the container root read-only.
        if(!build && hasTiles) {
            Path tiles=Path.of(root).resolve("data/tiles").normalize();
            Path artifacts=Path.of("/artifacts");
            if(!tiles.startsWith(artifacts.resolve("builds")))throw new IllegalArgumentException("Invalid MOTIS tiles path");
            mounts.add(m("name","artifacts","mountPath",tiles.toString(),
                "subPath",artifacts.relativize(tiles).toString(),"readOnly",false));
        }
        return mounts;
    }
    private Object pod(String id,String root,boolean build) {
        var container=m("name","motis","image",image,"imagePullPolicy","IfNotPresent",
            "command",List.of("/motis"),"args",build?List.of("import","-c",root+"/config.yml","-d",root+"/data"):List.of("server","-d",root+"/data"),
            "resources",m("requests",m("memory",build?"256Mi":"128Mi","cpu","100m"),"limits",m("memory",build?"2500Mi":"1500Mi","cpu","2")),
            "volumeMounts",motisMounts(root,build,!build && Files.isDirectory(Path.of(root).resolve("data/tiles"))),
            "securityContext",m("allowPrivilegeEscalation",false,"readOnlyRootFilesystem",true,"capabilities",m("drop",List.of("ALL"))));
        if(!build){container.put("ports",List.of(m("containerPort",8080)));container.put("readinessProbe",m("tcpSocket",m("port",8080),"periodSeconds",2));container.put("startupProbe",m("tcpSocket",m("port",8080),"periodSeconds",2,"failureThreshold",90));}
        return m("securityContext",m("runAsUser",10001,"runAsGroup",10001,"fsGroup",10001),"automountServiceAccountToken",false,
            "restartPolicy",build?"Never":"Always","containers",runtimeContainers(container,build),"volumes",runtimeVolumes(build));
    }
    private static boolean tls() {return pt.uminho.pentago.contracts.TransportSecurity.enabled();}
    private static List<Map<String,Object>> runtimeContainers(Map<String,Object> engine,boolean build) {
        if(build||!tls())return List.of(engine);
        var proxy=m("name","transport-tls","image","nginx@sha256:a3554c0d0b48177b1413c26e01f695334428020d9df01243fbae3e11cfd17417",
            "command",List.of("nginx","-c","/etc/pentago/nginx.conf","-g","daemon off;"),
            "resources",m("requests",m("memory","8Mi","cpu","10m"),"limits",m("memory","48Mi","cpu","500m")),
            "ports",List.of(m("containerPort",8443)),
            "readinessProbe",m("httpGet",m("scheme","HTTPS","path","/api/v1/health","port",8443),"periodSeconds",5),
            "volumeMounts",List.of(m("name","tls","mountPath","/tls","readOnly",true),m("name","tls-proxy","mountPath","/etc/pentago","readOnly",true),m("name","proxy-tmp","mountPath","/tmp")),
            "securityContext",m("allowPrivilegeEscalation",false,"readOnlyRootFilesystem",true,"capabilities",m("drop",List.of("ALL"))));
        // MOTIS binds loopback: its readiness probe cannot contact the pod IP on 8080.
        engine.remove("readinessProbe");engine.remove("startupProbe");
        return List.of(engine,proxy);
    }
    private static List<Map<String,Object>> runtimeVolumes(boolean build) {
        var volumes=new ArrayList<Map<String,Object>>();volumes.add(m("name","artifacts","persistentVolumeClaim",m("claimName","artifacts")));
        if(!build&&tls()) {
            volumes.add(m("name","tls","secret",m("secretName","pentago-tls-motis","defaultMode",288)));
            volumes.add(m("name","tls-proxy","configMap",m("name","pentago-motis-tls")));
            volumes.add(m("name","proxy-tmp","emptyDir",Map.of()));
        }
        return volumes;
    }
    static void prepareRuntimeTls(Path root)throws IOException {
        Path config=root.resolve("data/config.yml");
        String original=Files.readString(config);
        String prepared=original.replace("http://ingestion:8080/internal/gtfsrt/","http://127.0.0.1:8081/internal/gtfsrt/")
            .replaceAll("(?m)^  host: .*?$","  host: 127.0.0.1");
        if(!prepared.contains("  host: 127.0.0.1"))throw new IOException("Configuração runtime MOTIS sem bind verificável");
        if(original.equals(prepared))return;
        Path backup=config.resolveSibling("config.before-tls.yml");
        if(!Files.exists(backup))Files.copy(config,backup);
        Path partial=Files.createTempFile(config.getParent(),"runtime-tls-",".part");
        try {Files.writeString(partial,prepared);Files.move(partial,config,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
        finally {Files.deleteIfExists(partial);}
    }
    /**
     * Dedicated, short-lived validation Job. Reuses the ingestion image and the
     * persistent artifacts volume, so no second validator implementation exists.
     */
    void validationJob(String name,String input,String report,String stage,String image) throws Exception {
        var container=m("name","gtfs-validate","image",image,"imagePullPolicy","IfNotPresent",
            "args",List.of(ValidationJob.INPUT+"="+input,ValidationJob.OUTPUT+"="+report,
                ValidationJob.STAGE+"="+stage),
            // Measured with the real Ave feed: 639 MiB RSS / 5.8 s (TUB 361 MiB).
            "env",List.of(m("name","JAVA_TOOL_OPTIONS","value","-Xms64m -Xmx768m -XX:MaxMetaspaceSize=192m -XX:+UseSerialGC -XX:ActiveProcessorCount=2")),
            "resources",m("requests",m("memory","384Mi","cpu","100m"),"limits",m("memory","1536Mi","cpu","1")),
            "volumeMounts",List.of(m("name","artifacts","mountPath","/artifacts"),
                m("name","tmp","mountPath","/tmp")),
            "securityContext",m("allowPrivilegeEscalation",false,"readOnlyRootFilesystem",true,"capabilities",m("drop",List.of("ALL"))));
        var pod=m("securityContext",m("runAsUser",10001,"runAsGroup",10001,"fsGroup",10001),
            "automountServiceAccountToken",false,"restartPolicy","Never","containers",List.of(container),
            "volumes",List.of(m("name","artifacts","persistentVolumeClaim",m("claimName","artifacts")),
                m("name","tmp","emptyDir",Map.of())));
        create("jobs",name,m("apiVersion","batch/v1","kind","Job",
            "metadata",m("name",name,"labels",m("app","gtfs-validate")),
            "spec",m("backoffLimit",0,"activeDeadlineSeconds",900,"ttlSecondsAfterFinished",3600,"parallelism",1,
                "template",m("metadata",m("labels",m("app","gtfs-validate")),"spec",pod))));
    }

    String jobState(String name) throws Exception {
        var job=get("jobs",name);var status=(Map<String,Object>)job.getOrDefault("status",Map.of());
        if(((Number)status.getOrDefault("succeeded",0)).intValue()>0)return "SUCCEEDED";
        var conditions=(List<Map<String,Object>>)status.getOrDefault("conditions",List.of());
        if(conditions.stream().anyMatch(c->"Failed".equals(c.get("type"))&&"True".equals(c.get("status"))))return "FAILED";
        return job.isEmpty()?"MISSING":"RUNNING";
    }

    static String osmPreparationCommand(String root,String input,String bounds,String hash,String profile)throws IOException {
        if(!hash.matches("[a-f0-9]{64}")||!input.equals("/artifacts/osm/"+hash+".osm.pbf")||!bounds.matches("[-0-9.,]+"))
            throw new IOException("Referência OSM inválida");
        if(!Set.of(OsmSource.PROVIDED_PROFILE,OsmSource.EXTRACT_PROFILE,OsmSource.LEGACY_EXTRACT_PROFILE).contains(profile)
                ||!root.matches("/[A-Za-z0-9_./-]+"))throw new IOException("Perfil ou diretório OSM inválido");
        return "/bin/sh /app/prepare-osm.sh '"+root+"' '"+input+"' '"+bounds+"' '"+hash+"' '"+profile+"'";
    }

    void build(String id,String root) throws Exception {
        var spec=(Map<String,Object>)pod(id,root,true);
        Path source=Path.of(root).resolve("osm-source.txt");
        if(Files.exists(source)) {
            var lines=Files.readAllLines(source);String input=lines.get(0),bounds=lines.get(1),hash=lines.get(2);
            // Legacy three-line manifests were generated for the extraction path.
            String profile=lines.size()>3?lines.get(3):OsmSource.LEGACY_EXTRACT_PROFILE;
            String command=osmPreparationCommand(root,input,bounds,hash,profile);
            spec.put("initContainers",List.of(m("name","prepare-osm","image",ingestionImage,"imagePullPolicy","IfNotPresent",
                "command",List.of("/bin/sh","-c",command),
                "resources",m("requests",m("memory",osmExtractRequestMemory,"cpu","100m"),"limits",m("memory",osmExtractMemory,"cpu",osmExtractCpu)),
                "volumeMounts",List.of(m("name","artifacts","mountPath","/artifacts")),
                "securityContext",m("allowPrivilegeEscalation",false,"readOnlyRootFilesystem",true,"capabilities",m("drop",List.of("ALL"))))));
        }
        create("jobs","build-"+id,m("apiVersion","batch/v1","kind","Job","metadata",m("name","build-"+id,"labels",m("app","motis-build")),"spec",m("backoffLimit",1,"activeDeadlineSeconds",1200,"template",m("metadata",m("labels",m("app","motis-build")),"spec",spec))));
    }
    @SuppressWarnings("unchecked") String buildState(String id) throws Exception {
        var job=get("jobs","build-"+id);var status=(Map<String,Object>)job.getOrDefault("status",Map.of());
        if(((Number)status.getOrDefault("succeeded",0)).intValue()>0)return "READY";
        var conditions=(List<Map<String,Object>>)status.getOrDefault("conditions",List.of());
        if(conditions.stream().anyMatch(c->"Failed".equals(c.get("type"))&&"True".equals(c.get("status"))))return "FAILED";
        return "BUILDING";
    }
    String start(String id,String root) throws Exception {
        if(tls())prepareRuntimeTls(Path.of(root));
        String name="motis-"+id;
        create("deployments",name,m("apiVersion","apps/v1","kind","Deployment","metadata",m("name",name),"spec",m("replicas",1,"selector",m("matchLabels",m("app",name)),"template",m("metadata",m("labels",m("app",name)),"spec",pod(id,root,false)))));
        create("services",name,m("apiVersion","v1","kind","Service","metadata",m("name",name),"spec",m("selector",m("app",name),"ports",tls()?List.of(m("name","legacy","port",8080,"targetPort",8443),m("name","https","port",8443,"targetPort",8443)):List.of(m("port",8080,"targetPort",8080)))));
        return (tls()?"https://":"http://")+name+"."+namespace+".svc:"+(tls()?8443:8080);
    }
    void retire(String id) throws Exception {
        for(String resource:List.of("deployments","services")) {
            var r=send("DELETE",path(resource)+"/motis-"+id,Map.of("propagationPolicy","Background"));
            if(r.statusCode()!=200 && r.statusCode()!=202 && r.statusCode()!=404)throw new IOException("Kubernetes retire: "+r.statusCode());
        }
    }
    boolean containsStop(String url,String expected,double latitude,double longitude) {
        try {
            String bounds="/api/v1/map/stops?min="+(latitude-0.0001)+","+(longitude-0.0001)+"&max="+(latitude+0.0001)+","+(longitude+0.0001);
            var response=engineHttp.send(HttpRequest.newBuilder(URI.create(pt.uminho.pentago.contracts.TransportSecurity.engineUrl(url)+bounds)).timeout(Duration.ofSeconds(5)).build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)return false;
            var stops=json.readValue(response.body(),new TypeReference<List<Map<String,Object>>>(){});
            return stops.stream().anyMatch(stop->expected.equals(stop.get("stopId")));
        } catch(Exception failure){return false;}
    }
    boolean plansTransit(String url,String from,String to,java.time.ZonedDateTime departure,String feed) {
        try {
            String query="fromPlace="+java.net.URLEncoder.encode(from,java.nio.charset.StandardCharsets.UTF_8)
                +"&toPlace="+java.net.URLEncoder.encode(to,java.nio.charset.StandardCharsets.UTF_8)
                +"&time="+java.net.URLEncoder.encode(departure.format(java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME),java.nio.charset.StandardCharsets.UTF_8)
                +"&transitModes=BUS,RAIL&preTransitModes=WALK&postTransitModes=WALK&directModes=WALK&numItineraries=10&maxTransfers=3&searchWindow=3600";
            var response=engineHttp.send(HttpRequest.newBuilder(URI.create(pt.uminho.pentago.contracts.TransportSecurity.engineUrl(url)+"/api/v1/plan?"+query)).timeout(Duration.ofSeconds(10)).build(),HttpResponse.BodyHandlers.ofString());
            if(response.statusCode()!=200)return false;
            var plan=json.readValue(response.body(),new TypeReference<Map<String,Object>>(){});
            var itineraries=(List<Map<String,Object>>)plan.getOrDefault("itineraries",List.of());
            return itineraries.stream().anyMatch(i->((List<Map<String,Object>>)i.getOrDefault("legs",List.of())).stream()
                .anyMatch(leg->Objects.toString(leg.get("routeId"),"").startsWith(feed+"_")));
        } catch(Exception failure){return false;}
    }
    boolean healthy(String url) {
        try {return engineHttp.send(HttpRequest.newBuilder(URI.create(pt.uminho.pentago.contracts.TransportSecurity.engineUrl(url)+"/api/v1/health")).timeout(Duration.ofSeconds(3)).build(),HttpResponse.BodyHandlers.discarding()).statusCode()==200;}
        catch(Exception e){return false;}
    }
}
