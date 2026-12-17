package pt.uminho.pentago.ticketing;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import tools.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** P1 owns journey data. Client fares are never forwarded or consumed. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class JourneyConfirmation {
    private static final Logger log=LoggerFactory.getLogger(JourneyConfirmation.class);
    private final String base,token;
    private final ObjectMapper json=new ObjectMapper();
    private final HttpClient http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    public JourneyConfirmation(@Value("${pentago.planning.base-url:http://127.0.0.1:8081}") String base,
            @Value("${PENTAGO_PLANNING_SERVICE_TOKEN:}") String token){this.base=pt.uminho.pentago.contracts.TransportSecurity.serviceUrl(base);this.token=token;}
    @SuppressWarnings("unchecked")
    public Map<String,Object> confirm(Map<String,Object> selection){
        String dataset=Objects.toString(selection.get("versao_dados"),"");UUID.fromString(dataset);
        String id=Objects.toString(selection.get("id_itinerario"),"");
        if(id.isBlank()||id.length()>16000)throw new IllegalArgumentException("Pesquisa novamente para reconfirmar o percurso selecionado");
        if(token.length()<32)throw new IllegalStateException("Reconfirmação de percursos não configurada");
        try {
            var request=HttpRequest.newBuilder(URI.create(base+"/internal/p1/reconfirmar"))
                .timeout(Duration.ofSeconds(15)).header("Content-Type","application/json")
                .header("X-PentaGo-Planning-Token",token)
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(Map.of("versao_dados",dataset,"id_itinerario",id)))).build();
            var response=http.send(request,HttpResponse.BodyHandlers.ofInputStream());
            try(var body=response.body()){
                if(response.statusCode()!=200){
                    log.warn("P8 reconfirmation rejected by P1: status={}",response.statusCode());
                    throw new IllegalStateException("Não foi possível reconfirmar a viagem; pesquisa novamente ou tenta mais tarde");
                }
                byte[] bytes=body.readNBytes(4_000_001);
                if(bytes.length>4_000_000)throw new IllegalStateException("Resposta de reconfirmação demasiado grande");
                var confirmed=(Map<String,Object>)json.readValue(bytes,Map.class);
                if(!dataset.equals(confirmed.get("versao_dados"))||!id.equals(confirmed.get("id_itinerario")))
                    throw new IllegalStateException("Publicação reconfirmada inconsistente");
                verifySelection(selection,(Map<String,Object>)confirmed.get("itinerario"));
                return confirmed;
            }
        }catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException("Reconfirmação interrompida",e);}
        catch(java.io.IOException e){log.warn("P8 reconfirmation transport failed: type={}",e.getClass().getSimpleName());throw new IllegalStateException("Planeamento temporariamente indisponível",e);}
    }
    @SuppressWarnings("unchecked")
    static void verifySelection(Map<String,Object> selected,Map<String,Object> nativeJourney){
        Object raw=selected.getOrDefault("etapas",selected.get("segmentos"));
        if(!(raw instanceof List<?> list)||nativeJourney==null)throw new IllegalArgumentException("Percurso incompleto");
        var client=list.stream().map(x->(Map<String,Object>)x).filter(x->!"WALK".equals(x.get("modo"))).toList();
        var server=((List<Map<String,Object>>)nativeJourney.getOrDefault("legs",List.of())).stream().filter(x->!"WALK".equals(x.get("mode"))).toList();
        if(client.isEmpty()||client.size()!=server.size())throw new IllegalArgumentException("A alternativa selecionada mudou; pesquisa novamente");
        for(int i=0;i<client.size();i++){
            var a=client.get(i);var b=server.get(i);
            if(Boolean.TRUE.equals(b.get("cancelled"))||!Objects.equals(a.get("modo"),b.get("mode"))
                ||!Objects.equals(a.get("route_id"),b.get("routeId"))||!Objects.equals(a.get("id_viagem"),b.get("tripId"))
                ||!stop(a.get("paragem_partida")).equals(stop(b.get("from")))||!stop(a.get("paragem_chegada")).equals(stop(b.get("to")))
                ||!Objects.equals(a.get("partida"),b.get("startTime"))||!Objects.equals(a.get("chegada"),b.get("endTime")))
                throw new IllegalArgumentException("A alternativa selecionada mudou; pesquisa novamente");
        }
    }
    private static String stop(Object value){if(!(value instanceof Map<?,?> m))return "";return Objects.toString(m.get("stopId"),Objects.toString(m.get("id"),""));}
}
