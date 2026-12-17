package pt.uminho.pentago.app.ticketing;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Base64;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import pt.uminho.pentago.ticketing.AccountClient;

/**
 * P8 never reads P6 session tables (architecture/06-SECURITY.md). Every request is
 * validated against P6's <code>validar-sessao</code> contract and mutations carry a
 * stateless CSRF token bound to the account and the current session cookie.
 */
@Component
@ConditionalOnProperty(name = "pentago.modules.enabled", havingValue = "true")
class P6SessionFilter extends OncePerRequestFilter {
    static final String ACCOUNT_ATTRIBUTE = "pentago.account";
    private static final String CSRF_HEADER = "X-PentaGo-CSRF";
    private static final long TOKEN_SECONDS = 1800;
    private final AccountClient accounts;
    private final byte[] secret;

    P6SessionFilter(AccountClient accounts,
            @Value("${pentago.ticketing.csrf.secret:}") String configured,
            @Value("${PENTAGO_SERVICE_TOKEN:}") String serviceToken) {
        this.accounts = accounts;
        String material = configured == null || configured.isBlank() ? serviceToken : configured;
        if (material == null || material.isBlank()) {
            byte[] generated = new byte[32];
            new SecureRandom().nextBytes(generated);
            this.secret = generated;
        } else {
            this.secret = material.getBytes(StandardCharsets.UTF_8);
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().startsWith("/bilhetes")
                || ("POST".equals(request.getMethod()) && "/bilhetes/estimativa".equals(request.getRequestURI()));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String cookie = request.getHeader("Cookie");
        String account;
        try {
            account = accounts.account(cookie);
        } catch (SecurityException invalid) {
            fail(response, 401, "SESSAO_INVALIDA", "Sessão inválida ou expirada. Inicie sessão novamente.");
            return;
        } catch (AccountClient.Unavailable unavailable) {
            fail(response, 503, "SERVICO_INDISPONIVEL", "Serviço de contas temporariamente indisponível; tenta novamente.");
            return;
        }
        if (requiresCsrf(request) && !valid(request.getHeader(CSRF_HEADER), account, cookie)) {
            fail(response, 403, "CSRF_INVALIDO", "Token CSRF em falta ou inválido.");
            return;
        }
        request.setAttribute(ACCOUNT_ATTRIBUTE, account);
        chain.doFilter(request, response);
    }

    String issueToken(String account, String cookie) {
        long expiry = Instant.now().getEpochSecond() + TOKEN_SECONDS;
        String payload = account + "|" + expiry + "|" + signature(account, expiry, cookie);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(payload.getBytes(StandardCharsets.UTF_8));
    }

    private boolean valid(String token, String account, String cookie) {
        if (token == null || token.length() > 512) return false;
        try {
            String payload = new String(Base64.getUrlDecoder().decode(token), StandardCharsets.UTF_8);
            String[] parts = payload.split("\\|");
            if (parts.length != 3 || !parts[0].equals(account)) return false;
            long expiry = Long.parseLong(parts[1]);
            if (expiry < Instant.now().getEpochSecond()) return false;
            return MessageDigest.isEqual(signature(account, expiry, cookie).getBytes(StandardCharsets.UTF_8),
                    parts[2].getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    private String signature(String account, long expiry, String cookie) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret, "HmacSHA256"));
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest((cookie == null ? "" : cookie).getBytes(StandardCharsets.UTF_8));
            return Base64.getUrlEncoder().withoutPadding()
                    .encodeToString(mac.doFinal((account + "|" + expiry + "|" + Base64.getEncoder().encodeToString(digest))
                            .getBytes(StandardCharsets.UTF_8)));
        } catch (Exception error) {
            throw new IllegalStateException("Não foi possível assinar o token CSRF", error);
        }
    }

    private static boolean isSafe(String method) {
        return "GET".equals(method) || "HEAD".equals(method) || "OPTIONS".equals(method);
    }

    /** The estimate is a POST per the academic contract but does not mutate state. */
    private static boolean requiresCsrf(HttpServletRequest request) {
        return !isSafe(request.getMethod()) && !"/bilhetes/estimativa".equals(request.getRequestURI());
    }

    private static void fail(HttpServletResponse response, int status, String code, String description) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        response.getWriter().write("{\"versao_esquema\":1,\"estado\":\"ERRO\",\"codigo\":\"" + code
                + "\",\"descricao\":\"" + description + "\"}");
    }
}
