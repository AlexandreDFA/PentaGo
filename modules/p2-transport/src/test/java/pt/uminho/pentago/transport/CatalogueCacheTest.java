package pt.uminho.pentago.transport;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;
class CatalogueCacheTest {
 @Test void concurrentIdenticalRequestsExecuteOnceAndDatasetPagesStaySeparate() throws Exception {
  var cache=new CatalogueCache();var calls=new AtomicInteger();var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  java.util.function.Supplier<Map<String,Object>> read=()->{calls.incrementAndGet();entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();throw new IllegalStateException(e);}return Map.of("resultados",List.of("line"));};
  try(var workers=Executors.newFixedThreadPool(20)){
   var owner=workers.submit(()->cache.obtain("dataset",Map.of(),read));assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();
   var others=new ArrayList<Future<Map<String,Object>>>();for(int i=0;i<19;i++){int n=i;others.add(workers.submit(()->cache.obtain("dataset",Map.of("id_pedido",String.valueOf(n)),read)));}
   release.countDown();assertThat(owner.get(3,TimeUnit.SECONDS)).containsKey("resultados");for(var future:others)assertThat(future.get(3,TimeUnit.SECONDS)).containsKey("resultados");
   assertThat(calls.get()).isEqualTo(1);
  }
  cache.obtain("new-dataset",Map.of(),read);cache.obtain("dataset",Map.of("inicio","40"),read);assertThat(calls.get()).isEqualTo(3);
 }
 @Test void failureIsNotCached(){
  var cache=new CatalogueCache();assertThatThrownBy(()->cache.obtain("dataset",Map.of(),()->{throw new IllegalStateException("DB");})).isInstanceOf(IllegalStateException.class);
  assertThat(cache.obtain("dataset",Map.of(),()->Map.of("resultados",List.of()))).containsKey("resultados");
 }
}
