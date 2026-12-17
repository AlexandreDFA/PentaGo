package pt.uminho.pentago.app.mobility;
import java.util.*;
import org.apache.camel.ProducerTemplate;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
@RestController
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
class TransportController {
    private final ProducerTemplate camel;
    private final pt.uminho.pentago.alerts.ServiceInformation service;
    private final org.springframework.beans.factory.ObjectProvider<pt.uminho.pentago.alerts.VehiclePositions> positions;
    TransportController(ProducerTemplate camel,pt.uminho.pentago.alerts.ServiceInformation service,org.springframework.beans.factory.ObjectProvider<pt.uminho.pentago.alerts.VehiclePositions> positions) {this.camel=camel;this.service=service;this.positions=positions;}
    @GetMapping("/api/p2/municipios")
    Object municipalities() {
        return Map.of("municipios",pt.uminho.pentago.contracts.MunicipalityScope.configured().entrySet().stream()
            .map(entry->Map.of("codigo",entry.getKey(),"nome",entry.getValue())).toList());
    }
    @GetMapping("/api/p2/{operation}")
    Object query(@PathVariable("operation") String operation,@RequestParam Map<String,String> params) {
        if(!pt.uminho.pentago.transport.TransportQueries.OPERATIONS.contains(operation)) throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.NOT_FOUND);
        params=new HashMap<>(params);params.remove("_rt_instancias");
        if("consultar-variantes".equals(operation))addActiveInstances(params);
        if("consultar-horarios-data".equals(operation)&&params.containsKey("id_variante"))return civilDepartures(params);
        var result=camel.requestBody("direct:"+operation,params,Map.class);
        if("consultar-horarios-data".equals(operation) && result.get("dados") instanceof Map<?,?> data && data.get("horarios") instanceof List<?> rows) {
            // P2 remains the authoritative programmed view. P5 enriches it without changing the timetable.
            service.enrichDepartures(rows,params.get("data"));
        }
        return result;
    }
    private void addActiveInstances(Map<String,String> params){
        var provider=positions.getIfAvailable();if(provider==null)return;
        try{
            if(!(provider.positions() instanceof Map<?,?> data)||!(data.get("veiculos") instanceof List<?> rows))return;
            if(params.containsKey("versao_dados")&&!params.get("versao_dados").equals(data.get("versao_dados")))return;
            var active=new ArrayList<String>();
            for(var item:rows)if(item instanceof Map<?,?> row&&Objects.equals(params.get("id_linha"),row.get("id_linha"))&&row.get("data_servico") instanceof String date&&!date.isBlank())active.add(row.get("fonte")+"|"+row.get("id_viagem")+"|"+date);
            params.put("_rt_instancias",new tools.jackson.databind.ObjectMapper().writeValueAsString(active));
            params.putIfAbsent("versao_dados",data.get("versao_dados").toString());
        }catch(Exception unavailable){/* P5 outage must not prevent programmed network consultation. */}
    }
    @SuppressWarnings("unchecked")
    private Map<String,Object> civilDepartures(Map<String,String> params){
        var day=java.time.LocalDate.parse(Objects.requireNonNull(params.get("data")));
        var since=pt.uminho.pentago.transport.DepartureWindow.selected(day,Integer.parseInt(params.getOrDefault("desde_segundos","0")));
        if("true".equals(params.get("agora"))&&day.equals(java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon"))))since=java.time.Instant.now();
        var until=day.plusDays(1).atStartOfDay(java.time.ZoneId.of("Europe/Lisbon")).toInstant();
        int offset=Integer.parseInt(params.getOrDefault("inicio","0")),limit=Integer.parseInt(params.getOrDefault("limite","20"));
        var all=new ArrayList<Map<String,Object>>();Map<String,Object> response=null;
        for(int previous=2;previous>=0;previous--){
            var serviceDay=day.minusDays(previous);var request=new HashMap<>(params);request.put("data",serviceDay.toString());request.put("inicio","0");request.put("limite","1000");request.remove("desde_segundos");
            if(response!=null)request.put("versao_dados",response.get("versao_dados").toString());
            var part=(Map<String,Object>)camel.requestBody("direct:consultar-horarios-data",request,Map.class);
            if(response==null)response=new LinkedHashMap<>(part);
            if(!(part.get("dados") instanceof Map<?,?> data)||!(data.get("horarios") instanceof List<?> rows))continue;
            if(rows.size()>=1000)throw new IllegalArgumentException("Demasiadas partidas nesta seleção; escolhe uma linha, percurso e paragem mais específicos");
            service.enrichDepartures(rows,serviceDay.toString());
            for(Object item:rows){var row=new LinkedHashMap<>((Map<String,Object>)item);if(!(row.get("partida_segundos") instanceof Number sec)||sec.longValue()<0)continue;row.put("data_servico",serviceDay.toString());row.put("partida_programada",pt.uminho.pentago.transport.DepartureWindow.programmed(serviceDay,sec,Objects.toString(row.get("timezone"),"Europe/Lisbon")).toString());all.add(row);}
        }
        var selected=pt.uminho.pentago.transport.DepartureWindow.select(all,since,until,offset,limit);
        response.put("dados",Map.of("horarios",selected,"inicio",offset,"limite",limit));return response;
    }
    @ExceptionHandler(Exception.class)
    org.springframework.http.ResponseEntity<?> failed(Exception exception){
        Throwable error=exception;while(error.getCause()!=null&&error.getCause()!=error)error=error.getCause();
        int status=error instanceof org.springframework.web.server.ResponseStatusException response?response.getStatusCode().value():error instanceof NoSuchElementException?404:error instanceof IllegalArgumentException||error instanceof java.time.DateTimeException?400:503;
        return org.springframework.http.ResponseEntity.status(status).body(Map.of("estado","ERRO","mensagem",status==503?"Não foi possível consultar a rede. Tenta novamente.":Objects.toString(error.getMessage(),"Consulta inválida")));
    }
}
