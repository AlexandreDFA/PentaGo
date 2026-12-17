package pt.uminho.pentago.app.ticketing;

import jakarta.servlet.http.HttpServletRequest;
import java.util.Map;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;
import pt.uminho.pentago.ticketing.TicketingService;

/** C1/C3 REST contract from package 8: estimate, buy, inspect and request resend. */
@RestController
@RequestMapping("/bilhetes")
@ConditionalOnProperty(name = "pentago.modules.enabled", havingValue = "true")
class TicketingController {
    private final TicketingService service;
    private final P6SessionFilter sessions;

    TicketingController(TicketingService service, P6SessionFilter sessions) {
        this.service = service;
        this.sessions = sessions;
    }

    @GetMapping("/csrf")
    Object csrf(HttpServletRequest request) {
        String account = account(request);
        return Map.of("token", sessions.issueToken(account, request.getHeader("Cookie")),
                "header", "X-PentaGo-CSRF");
    }

    @PostMapping("/estimativa")
    Object estimate(@RequestBody Map<String, Object> request) {
        return service.estimate(request);
    }
    @GetMapping
    Object list(HttpServletRequest request){return service.list(account(request));}
    @GetMapping("/{ticketId}/pdf")
    org.springframework.http.ResponseEntity<byte[]> document(HttpServletRequest request,@PathVariable String ticketId){
        return org.springframework.http.ResponseEntity.ok().contentType(org.springframework.http.MediaType.APPLICATION_PDF)
            .cacheControl(org.springframework.http.CacheControl.noStore())
            .header("Content-Disposition","attachment; filename=bilhete.pdf").body(service.document(ticketId,account(request)));
    }

    @PostMapping
    Object purchase(HttpServletRequest http, @RequestBody Map<String, Object> request) {
        return service.purchase(request, account(http));
    }

    @GetMapping("/{purchaseId}")
    Object status(HttpServletRequest http, @PathVariable String purchaseId) {
        return service.status(purchaseId, account(http));
    }

    @PostMapping("/{ticketId}/reenvio")
    Object resend(HttpServletRequest http, @PathVariable String ticketId) {
        return service.resend(ticketId, account(http));
    }

    private static String account(HttpServletRequest request) {
        Object account = request.getAttribute(P6SessionFilter.ACCOUNT_ATTRIBUTE);
        if (account == null) throw new SecurityException("Sessão inválida ou expirada");
        return account.toString();
    }
}
