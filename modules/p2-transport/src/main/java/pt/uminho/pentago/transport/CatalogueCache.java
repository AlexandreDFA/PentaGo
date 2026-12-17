package pt.uminho.pentago.transport;

import java.util.*;
import java.util.concurrent.*;
import java.util.function.Supplier;

/** Coalesce identical catalogue reads within one immutable dataset; never caches RT or failures. */
final class CatalogueCache {
    private record Entry(long created,CompletableFuture<Map<String,Object>> value) {}
    private final Map<List<?>,Entry> entries=new HashMap<>();
    Map<String,Object> obtain(String dataset,Map<String,String> request,Supplier<Map<String,Object>> query){
        var parameters=new TreeMap<>(request);parameters.remove("id_pedido");parameters.remove("_rt_instancias");
        var key=List.of(dataset,java.time.LocalDate.now(java.time.ZoneId.of("Europe/Lisbon")),parameters);
        Entry entry;boolean owner=false;long now=System.nanoTime();
        synchronized(entries){
            entries.entrySet().removeIf(e->e.getValue().value().isDone()&&now-e.getValue().created()>TimeUnit.SECONDS.toNanos(10));
            entry=entries.get(key);
            if(entry==null&&entries.size()<32){entry=new Entry(now,new CompletableFuture<>());entries.put(key,entry);owner=true;}
        }
        if(entry==null)return query.get(); // bounded memory; unrelated searches do not evict an in-flight owner.
        if(owner){
            try{entry.value().complete(query.get());}
            catch(RuntimeException failure){entry.value().completeExceptionally(failure);synchronized(entries){entries.remove(key,entry);}throw failure;}
        }
        try{return entry.value().get(2500,TimeUnit.MILLISECONDS);}
        catch(InterruptedException interrupted){Thread.currentThread().interrupt();throw new IllegalStateException("Consulta interrompida",interrupted);}
        catch(TimeoutException timeout){throw new IllegalStateException("Catálogo temporariamente ocupado",timeout);}
        catch(ExecutionException failed){if(failed.getCause() instanceof RuntimeException runtime)throw runtime;throw new IllegalStateException(failed.getCause());}
    }
}
