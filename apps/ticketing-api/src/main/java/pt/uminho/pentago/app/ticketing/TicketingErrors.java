package pt.uminho.pentago.app.ticketing;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import pt.uminho.pentago.ticketing.TicketingService.TicketingException;

/** Common synchronous envelope, without internal details (RNF28). */
@RestControllerAdvice
class TicketingErrors {
    @ExceptionHandler(TicketingException.class)
    ResponseEntity<Map<String, Object>> ticketing(TicketingException error) {
        return fail(error.status(), error.code(), error.getMessage());
    }

    @ExceptionHandler(SecurityException.class)
    ResponseEntity<Map<String, Object>> session(SecurityException error) {
        return fail(401, "SESSAO_INVALIDA", "Sessão inválida ou expirada. Inicie sessão novamente.");
    }

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<Map<String, Object>> invalid(IllegalArgumentException error) {
        return fail(400, "DADOS_INVALIDOS", error.getMessage() == null ? "Dados inválidos" : error.getMessage());
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String, Object>> unexpected(Exception error) {
        return fail(503, "SERVICO_INDISPONIVEL", "Não foi possível concluir o pedido; tenta novamente.");
    }

    private static ResponseEntity<Map<String, Object>> fail(int status, String code, String description) {
        var body = new LinkedHashMap<String, Object>();
        body.put("id_pedido", UUID.randomUUID().toString());
        body.put("versao_esquema", 1);
        body.put("estado", "ERRO");
        body.put("codigo", code);
        body.put("descricao", description);
        return ResponseEntity.status(status).body(body);
    }
}
