package pt.uminho.pentago.app.mobility;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.*;
import static org.assertj.core.api.Assertions.*;
class MobilityAdmissionTest {
 @Test void refusesOverloadImmediatelyAndReleasesCapacity() throws Exception {
  var filter=new MobilityAdmission(1,3);var entered=new CountDownLatch(1);var release=new CountDownLatch(1);
  try(var task=Executors.newSingleThreadExecutor()){
   var first=task.submit(()->{try{filter.doFilter(new MockHttpServletRequest("GET","/api/p2/pesquisar-rede"),new MockHttpServletResponse(),(req,res)->{entered.countDown();try{release.await();}catch(InterruptedException e){Thread.currentThread().interrupt();}});}catch(Exception e){throw new RuntimeException(e);}});
   assertThat(entered.await(2,TimeUnit.SECONDS)).isTrue();var rejected=new MockHttpServletResponse();long start=System.nanoTime();
   try{filter.doFilter(new MockHttpServletRequest("GET","/api/p1/locais"),rejected,(req,res)->{throw new AssertionError("must not execute");});}
   finally{release.countDown();}
   assertThat(rejected.getStatus()).isEqualTo(503);assertThat(rejected.getHeader("Retry-After")).isEqualTo("2");assertThat(System.nanoTime()-start).isLessThan(TimeUnit.SECONDS.toNanos(1));first.get(2,TimeUnit.SECONDS);
   var next=new MockHttpServletResponse();filter.doFilter(new MockHttpServletRequest("GET","/api/p2/pesquisar-rede"),next,(req,res)->res.getWriter().write("OK"));assertThat(next.getContentAsString()).isEqualTo("OK");
  }
 }
}
