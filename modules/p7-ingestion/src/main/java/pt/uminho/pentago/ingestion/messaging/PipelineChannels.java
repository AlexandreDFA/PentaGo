package pt.uminho.pentago.ingestion.messaging;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Logical pipe names stay stable; physical connectors are deployment configuration. */
public record PipelineChannels(Map<String,String> names) {
    public static final List<String> LOGICAL = List.of("pedidos","recebidos","diferencas","verificados",
        "aptos","propostas","erros-validacao","rejeitados");
    public PipelineChannels() { this(Map.of()); }
    public PipelineChannels {
        var resolved=new LinkedHashMap<String,String>();
        for(String logical:LOGICAL) {
            String topic=names.getOrDefault(logical,"pentago.programados."+logical);
            if(!topic.matches("[A-Za-z0-9._-]{1,100}") || topic.equals(".") || topic.equals(".."))
                throw new IllegalArgumentException("Tópico Kafka inválido: "+logical);
            resolved.put(logical,topic);
        }
        if(resolved.values().stream().distinct().count()!=resolved.size())throw new IllegalArgumentException("Pipes Kafka têm de ser distintos");
        names=java.util.Collections.unmodifiableMap(resolved);
    }
    public String topic(String logical) {
        String topic=names.get(logical);
        if(topic==null)throw new IllegalArgumentException("Pipe desconhecido: "+logical);
        return topic;
    }
}
