package pt.uminho.pentago.app.mobility;

import java.io.IOException;
import java.util.concurrent.Semaphore;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/** Bound public in-flight work before JDBC/MOTIS queues; each replica has its own budget. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
final class MobilityAdmission extends OncePerRequestFilter {
    private final Semaphore slots;
    MobilityAdmission(@Value("${pentago.mobility.max-concurrent:0}") int configured,
                      @Value("${spring.datasource.hikari.maximum-pool-size:3}") int pool){
        slots=new Semaphore(configured>0?configured:Math.max(1,pool)*4);
    }
    protected boolean shouldNotFilter(HttpServletRequest request){return !request.getRequestURI().startsWith("/api/");}
    protected void doFilterInternal(HttpServletRequest request,HttpServletResponse response,FilterChain chain)throws ServletException,IOException{
        if(!slots.tryAcquire()){
            response.setStatus(503);response.setHeader("Retry-After","2");response.setContentType("application/json;charset=UTF-8");
            response.getWriter().write("{\"estado\":\"ERRO\",\"codigo\":\"SOBRECARGA\",\"mensagem\":\"Serviço temporariamente ocupado; tenta novamente dentro de instantes.\"}");return;
        }
        try{chain.doFilter(request,response);}finally{slots.release();}
    }
}
