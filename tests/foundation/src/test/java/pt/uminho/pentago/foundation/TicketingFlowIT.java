package pt.uminho.pentago.foundation;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.*;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.apache.camel.CamelContext;
import org.apache.camel.support.DefaultExchange;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;
import pt.uminho.pentago.accounts.AccountErasure;
import pt.uminho.pentago.app.account.AccountApplication;
import pt.uminho.pentago.app.ticketing.TicketingApplication;
import pt.uminho.pentago.favorites.FavoriteRoutes;
import pt.uminho.pentago.ticketing.TicketingService;
import tools.jackson.databind.ObjectMapper;

/** Real P6+P8+P4+MySQL+SMTP flow, with disposable identities and simulated payment. */
class TicketingFlowIT {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void buysEmailsTicketsAndCoordinatesAccountErasure() throws Exception {
        try (PlanningFixture planning = new PlanningFixture();
             MySQLContainer mysql = new MySQLContainer("mysql@sha256:32e5836cf9530d670b55a27114f647c7d6bca27efacb87b47f83b41e7362c378")
                .withDatabaseName("personal");
             GenericContainer<?> mailpit = new GenericContainer<>("axllent/mailpit:latest").withExposedPorts(1025, 8025)) {
            mysql.start();
            mailpit.start();
            String[] accountArgs = {
                    "--spring.profiles.active=modules",
                    "--server.port=0", "--server.address=127.0.0.1",
                    "--spring.datasource.url=" + mysql.getJdbcUrl(),
                    "--spring.datasource.username=" + mysql.getUsername(),
                    "--spring.datasource.password=" + mysql.getPassword(),
                    "--spring.datasource.hikari.read-only=false",
                    "--spring.flyway.locations=classpath:db/migration/account",
                    "--spring.flyway.table=flyway_account_history",
                    "--pentago.session.secure=false",
                    "--pentago.accounts.kafka.enabled=false",
                    "--PENTAGO_SERVICE_TOKEN=fixture-service-token"
            };
            try (var account = new SpringApplicationBuilder(AccountApplication.class).run(accountArgs)) {
                String accountBase = "http://127.0.0.1:" + ((WebServerApplicationContext) account).getWebServer().getPort();
                String[] ticketingArgs = {
                        "--spring.profiles.active=modules",
                        "--server.port=0", "--server.address=127.0.0.1",
                        "--spring.datasource.url=" + mysql.getJdbcUrl(),
                        "--spring.datasource.username=" + mysql.getUsername(),
                        "--spring.datasource.password=" + mysql.getPassword(),
                        "--spring.datasource.hikari.read-only=false",
                        "--spring.flyway.locations=classpath:db/migration/ticketing",
                        "--spring.flyway.table=flyway_ticketing_history",
                        "--spring.flyway.baseline-on-migrate=true",
                        "--spring.flyway.baseline-version=0",
                        "--pentago.ticketing.kafka.enabled=false",
                        "--pentago.planning.base-url=" + planning.base(),
                        "--PENTAGO_PLANNING_SERVICE_TOKEN=fixture-planning-token-12345678901234567890",
                        "--pentago.account.base-url=" + accountBase,
                        "--pentago.ticketing.csrf.secret=fixture-csrf-secret",
                        "--PENTAGO_SERVICE_TOKEN=fixture-service-token",
                        "--PENTAGO_MAIL_HOST=" + mailpit.getHost(),
                        "--PENTAGO_MAIL_PORT=" + mailpit.getMappedPort(1025),
                        "--spring.mail.host=" + mailpit.getHost(),
                        "--spring.mail.port=" + mailpit.getMappedPort(1025),
                        "--spring.mail.properties.mail.smtp.auth=false",
                        "--pentago.ticketing.payment.maximum-amount=100.00",
                        "--pentago.ticketing.email.retry-seconds=1",
                        "--pentago.ticketing.erasure.retry-seconds=1"
                };
                try (var ticketing = new SpringApplicationBuilder(TicketingApplication.class).run(ticketingArgs)) {
                    String ticketingBase = "http://127.0.0.1:" + ((WebServerApplicationContext) ticketing).getWebServer().getPort();
                    var db = ticketing.getBean(JdbcTemplate.class);
                    var service = ticketing.getBean(TicketingService.class);

                    var browser = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
                    String secret = UUID.randomUUID() + "-fixture";
                    String email = "ticket-passenger@example.invalid";
                    var registration = Map.of("email", email, "palavra_passe", secret, "consentimento", true,
                            "versao_aviso_privacidade", "1");
                    var csrfResponse = send(browser, accountBase, "/p6/csrf", "GET", null, null);
                    var csrfMap = json.readValue(csrfResponse.body(), Map.class);
                    var register = send(browser, accountBase, "/api/p6/registo", "POST", registration, csrfMap);
                    assertThat(register.statusCode()).withFailMessage(register.body()).isEqualTo(200);
                    login(browser, accountBase, email, secret);

                    var journey = journey(1.5499999523162842);
                    var estimate = send(browser, ticketingBase, "/bilhetes/estimativa", "POST",
                            Map.of("id_pedido", "req-estimate", "percurso", journey), null);
                    assertThat(estimate.statusCode()).isEqualTo(200);
                    assertThat(estimate.body()).contains("\"preco_estimado\":1.55", "\"moeda\":\"EUR\"");

                    var ambiguous = send(browser, ticketingBase, "/bilhetes/estimativa", "POST",
                            Map.of("id_pedido", "req-ambiguous", "percurso", journey(1.55, 3.4)), null);
                    assertThat(ambiguous.body()).contains("\"preco_estimado\":1.55"); // Browser fares are ignored.

                    var purchaseBody = Map.of("id_pedido", "req-purchase", "id_compra", "CMP-IT-1",
                            "percurso", journey, "preco_estimado", 1.55, "pagamento_confirmado", true);
                    assertThat(send(browser, ticketingBase, "/bilhetes", "POST", purchaseBody, null).statusCode()).isEqualTo(403);
                    var tampered=new LinkedHashMap<String,Object>(purchaseBody);tampered.put("preco_estimado",0.01);
                    assertThat(send(browser,ticketingBase,"/bilhetes","POST",tampered,ticketCsrf(browser,ticketingBase)).statusCode()).isEqualTo(409);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase",Integer.class)).isZero();
                    planning.amount="2.00";
                    assertThat(send(browser,ticketingBase,"/bilhetes","POST",purchaseBody,ticketCsrf(browser,ticketingBase)).statusCode()).isEqualTo(409);
                    planning.amount="1.55";planning.status=503;
                    assertThat(send(browser,ticketingBase,"/bilhetes","POST",purchaseBody,ticketCsrf(browser,ticketingBase)).statusCode()).isEqualTo(503);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase",Integer.class)).isZero();planning.status=200;
                    var purchase = send(browser, ticketingBase, "/bilhetes", "POST", purchaseBody, ticketCsrf(browser, ticketingBase));
                    assertThat(purchase.statusCode()).isEqualTo(200);
                    assertThat(purchase.body()).contains("\"id_compra\":\"CMP-IT-1\"", "\"estado\":\"ACEITE\"");
                    String accountId = db.queryForObject("SELECT id_conta FROM purchase WHERE id_compra='CMP-IT-1'", String.class);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticketing_outbox WHERE topic='pentago.bilhetes.emissao'", Integer.class)).isEqualTo(1);

                    assertThat(send(browser, ticketingBase, "/bilhetes", "POST",
                            Map.of("id_pedido", "req-purchase", "id_compra", "CMP-IT-1", "percurso", journey,
                                    "preco_estimado", 1.55, "pagamento_confirmado", true), ticketCsrf(browser, ticketingBase)).statusCode()).isEqualTo(200);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase", Integer.class)).isEqualTo(1);

                    service.emit(outboxPayload(db, "pentago.bilhetes.emissao"));
                    assertThat(db.queryForObject("SELECT estado FROM ticket WHERE id_compra='CMP-IT-1'", String.class)).isEqualTo("EMITIDO");
                    service.send(outboxPayload(db, "pentago.bilhetes.envio"));
                    assertThat(db.queryForObject("SELECT estado FROM ticket WHERE id_compra='CMP-IT-1'", String.class)).isEqualTo("ENVIADO");

                    var mail = HttpClient.newHttpClient().send(HttpRequest.newBuilder(
                                    URI.create("http://" + mailpit.getHost() + ":" + mailpit.getMappedPort(8025) + "/api/v1/messages"))
                            .GET().build(), HttpResponse.BodyHandlers.ofString());
                    assertThat(mail.statusCode()).isEqualTo(200);
                    assertThat(mail.body()).contains("bilhete digital");

                    planning.status=503;
                    var status = send(browser, ticketingBase, "/bilhetes/CMP-IT-1", "GET", null, null);
                    assertThat(status.statusCode()).isEqualTo(200);
                    assertThat(status.body()).contains("\"estado_bilhete\":\"ENVIADO\"");

                    assertThat(send(browser,ticketingBase,"/bilhetes","POST",purchaseBody,ticketCsrf(browser,ticketingBase)).statusCode()).isEqualTo(200);
                    planning.status=200;
                    String ticketId = db.queryForObject("SELECT id_bilhete FROM ticket WHERE id_compra='CMP-IT-1'", String.class);
                    var listed=send(browser,ticketingBase,"/bilhetes","GET",null,null);
                    assertThat(listed.statusCode()).isEqualTo(200);assertThat(listed.body()).contains(ticketId);
                    var document=browser.send(HttpRequest.newBuilder(URI.create(ticketingBase+"/bilhetes/"+ticketId+"/pdf")).GET().build(),HttpResponse.BodyHandlers.ofByteArray());
                    assertThat(document.statusCode()).isEqualTo(200);assertThat(new String(document.body(),0,4,StandardCharsets.US_ASCII)).isEqualTo("%PDF");
                    var reader=new com.lowagie.text.pdf.PdfReader(document.body());
                    assertThat(reader.getNumberOfPages()).isGreaterThan(0);reader.close();
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->service.document(ticketId,"another-account")).isInstanceOf(TicketingService.TicketingException.class);
                    var resend = send(browser, ticketingBase, "/bilhetes/" + ticketId + "/reenvio", "POST", null, ticketCsrf(browser, ticketingBase));
                    assertThat(resend.statusCode()).isEqualTo(200);
                    assertThat(resend.body()).contains("\"estado\":\"REENVIO_PEDIDO\"");
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticketing_outbox WHERE topic='pentago.bilhetes.envio'", Integer.class)).isGreaterThanOrEqualTo(2);
                    for (var pending : db.queryForList("SELECT payload FROM ticketing_outbox WHERE topic='pentago.bilhetes.envio' AND published_at IS NULL ORDER BY created_at")) {
                        service.send(pending.get("payload").toString());
                    }

                    var eraseBody = Map.of("id_pedido", "req-erase", "confirmado", true, "palavra_passe", secret);
                    var erase = send(browser, accountBase, "/api/p6/conta/eliminacao", "POST", eraseBody, csrf(browser, accountBase));
                    assertThat(erase.statusCode()).isEqualTo(200);
                    String operation = (String) ((Map<?, ?>) json.readValue(erase.body(), Map.class).get("dados")).get("id_operacao");
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM user_account WHERE enabled=TRUE", Integer.class)).isZero();

                    var favoriteRoutes = account.getBean(FavoriteRoutes.class);
                    var erasure = account.getBean(AccountErasure.class);
                    var camel = account.getBean(CamelContext.class);
                    for (var command : db.queryForList("SELECT topic,payload FROM account_outbox WHERE published_at IS NULL")) {
                        String topic = command.get("topic").toString();
                        String payload = command.get("payload").toString();
                        if (topic.equals("pentago.contas.eliminacao.p4")) {
                            var exchange = new DefaultExchange(camel);
                            exchange.getMessage().setBody(payload);
                            favoriteRoutes.erase(exchange);
                        } else if (topic.equals("pentago.contas.eliminacao.p8")) {
                            service.erase(payload);
                        }
                    }
                    for (var result : db.queryForList("SELECT payload FROM account_outbox WHERE topic='pentago.contas.eliminacao.resultados'")) {
                        erasure.acceptResult(result.get("payload").toString());
                    }
                    for (var result : db.queryForList("SELECT payload FROM ticketing_outbox WHERE topic='pentago.contas.eliminacao.resultados'")) {
                        erasure.acceptResult(result.get("payload").toString());
                    }
                    assertThat(db.queryForObject("SELECT state FROM account_operation WHERE id_operacao=?", String.class, operation)).isEqualTo("CONCLUIDO");
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM user_account", Integer.class)).isZero();
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM favorite", Integer.class)).isZero();
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase WHERE id_conta IS NOT NULL", Integer.class)).isZero();
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticket WHERE id_conta IS NOT NULL", Integer.class)).isZero();
                    assertThat(db.queryForObject("SELECT resultado FROM ticketing_erasure_command", String.class)).isEqualTo("ANONIMIZADO");
                    assertThat(accountId).isNotBlank();

                    // Retention branch: an active purchase is a legal obligation and must not be anonymized.
                    var keeper = HttpClient.newBuilder().cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL)).build();
                    String keeperEmail = "ticket-retained@example.invalid", keeperSecret = UUID.randomUUID() + "-fixture";
                    var keeperRegistration = Map.of("email", keeperEmail, "palavra_passe", keeperSecret, "consentimento", true,
                            "versao_aviso_privacidade", "1");
                    var keeperRegister = send(keeper, accountBase, "/api/p6/registo", "POST", keeperRegistration, csrf(keeper, accountBase));
                    assertThat(keeperRegister.statusCode()).withFailMessage(keeperRegister.body()).isEqualTo(200);
                    String keeperId = (String) ((Map<?, ?>) json.readValue(keeperRegister.body(), Map.class).get("dados")).get("id_conta");
                    login(keeper, accountBase, keeperEmail, keeperSecret);
                    var keeperPurchase = Map.of("id_pedido", "req-keeper", "id_compra", "CMP-IT-RETAIN",
                            "percurso", journey(1.5499999523162842), "preco_estimado", 1.55, "pagamento_confirmado", true);
                    assertThat(send(keeper, ticketingBase, "/bilhetes", "POST", keeperPurchase, ticketCsrf(keeper, ticketingBase)).statusCode()).isEqualTo(200);
                    var retain = new LinkedHashMap<String, Object>();
                    retain.put("id_mensagem", UUID.randomUUID().toString());retain.put("tipo", "TRATAR_DADOS_CONTA");
                    retain.put("versao_esquema", 1);retain.put("id_operacao", "op-retain");
                    retain.put("id_conta", keeperId);retain.put("destino", "P8");retain.put("tentativa", 10);
                    service.erase(json.writeValueAsString(retain));
                    assertThat(db.queryForObject("SELECT resultado FROM ticketing_erasure_command WHERE id_operacao='op-retain'", String.class))
                            .isEqualTo("PENDENTE");
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM purchase WHERE id_conta=?", Integer.class, keeperId)).isEqualTo(1);
                    assertThat(db.queryForObject("SELECT COUNT(*) FROM ticketing_outbox WHERE topic='pentago.contas.eliminacao.resultados' AND JSON_EXTRACT(payload,'$.id_operacao')='op-retain'", Integer.class)).isZero();
                    var late=new LinkedHashMap<String,Object>(keeperPurchase);late.put("id_compra","CMP-IT-LATE");
                    org.assertj.core.api.Assertions.assertThatThrownBy(()->service.purchase(late,keeperId)).isInstanceOf(SecurityException.class);
                }
            }
        }
    }

    static class PlanningFixture implements AutoCloseable {
        final com.sun.net.httpserver.HttpServer server;
        volatile String amount="1.55";volatile int status=200;
        PlanningFixture() throws Exception {
            server=com.sun.net.httpserver.HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/internal/p1/reconfirmar",e->{
                if(!"fixture-planning-token-12345678901234567890".equals(e.getRequestHeaders().getFirst("X-PentaGo-Planning-Token"))){e.sendResponseHeaders(403,-1);e.close();return;}
                if(status!=200){e.sendResponseHeaders(status,-1);e.close();return;}
                var nativeLeg=new LinkedHashMap<String,Object>();
                nativeLeg.put("mode","BUS");nativeLeg.put("routeId","tub_66");nativeLeg.put("tripId","20261212_trip");nativeLeg.put("agencyId","op-tub");
                nativeLeg.put("from",Map.of("stopId","tub_12","name","Central IV"));nativeLeg.put("to",Map.of("stopId","tub_1434","name","Universidade"));
                nativeLeg.put("startTime","2026-12-12T08:24:00Z");nativeLeg.put("endTime","2026-12-12T08:39:00Z");
                nativeLeg.put("fareTransferIndex",0);nativeLeg.put("effectiveFareLegIndex",0);
                var product=Map.of("name","Single","amount",Float.parseFloat(amount),"currency","EUR");
                var body=Map.of("versao_dados","dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c","id_itinerario","native-fixture",
                    "itinerario",Map.of("legs",List.of(nativeLeg),"fareTransfers",List.of(Map.of("effectiveFareLegProducts",List.of(List.of(List.of(product)))))),
                    "produtos_canonicos",List.of(Map.of("feed_id","tub","payload",Map.of("fare_product_name","Single","amount",amount,"currency","EUR"))));
                byte[] bytes=new ObjectMapper().writeValueAsBytes(body);e.getRequestBody().close();e.sendResponseHeaders(200,bytes.length);e.getResponseBody().write(bytes);e.close();
            });server.start();
        }
        String base(){return "http://127.0.0.1:"+server.getAddress().getPort();}
        public void close(){server.stop(0);}
    }

    static Map<String, Object> journey(Number... fares) {
        var products = new ArrayList<Object>();
        for (Number fare : fares) products.add(Map.of("name", "Fare", "amount", fare, "currency", "EUR"));
        var segment = new LinkedHashMap<String, Object>();
        segment.put("modo", "BUS");
        segment.put("id_viagem", "20261212_trip");
        segment.put("route_id", "tub_66");
        segment.put("id_operador", "op-tub");
        segment.put("linha", "66");
        segment.put("paragem_partida", Map.of("name", "Central IV", "id", "tub_12"));
        segment.put("paragem_chegada", Map.of("name", "Universidade", "id", "tub_1434"));
        segment.put("partida", "2026-12-12T08:24:00Z");
        segment.put("chegada", "2026-12-12T08:39:00Z");
        segment.put("tipo_horario", "programado");
        return Map.of("id_percurso", "PRC-IT-1", "id_itinerario", "native-fixture", "versao_dados", "dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c", "tarifas",
                Map.of("transferencias", List.of(Map.of("effectiveFareLegProducts", List.of(List.of(products))))),
                "etapas", List.of(segment));
    }

    private static String outboxPayload(JdbcTemplate db, String topic) {
        return db.queryForObject("SELECT payload FROM ticketing_outbox WHERE topic=? AND published_at IS NULL ORDER BY created_at LIMIT 1", String.class, topic);
    }

    Map<?, ?> csrf(HttpClient client, String base) throws Exception {
        return json.readValue(send(client, base, "/p6/csrf", "GET", null, null).body(), Map.class);
    }

    Map<?, ?> ticketCsrf(HttpClient client, String base) throws Exception {
        return json.readValue(send(client, base, "/bilhetes/csrf", "GET", null, null).body(), Map.class);
    }

    void login(HttpClient client, String base, String email, String secret) throws Exception {
        var csrf = csrf(client, base);
        String form = "username=" + URLEncoder.encode(email, StandardCharsets.UTF_8)
                + "&password=" + URLEncoder.encode(secret, StandardCharsets.UTF_8)
                + "&_csrf=" + URLEncoder.encode(csrf.get("token").toString(), StandardCharsets.UTF_8);
        var response = client.send(HttpRequest.newBuilder(URI.create(base + "/p6/login"))
                .header("Content-Type", "application/x-www-form-urlencoded")
                .POST(HttpRequest.BodyPublishers.ofString(form)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(200);
    }

    HttpResponse<String> send(HttpClient client, String base, String path, String method, Object body, Map<?, ?> csrf) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path));
        if (csrf != null) builder.header(csrf.get("header").toString(), csrf.get("token").toString());
        if (body != null) builder.header("Content-Type", "application/json");
        if (body != null) builder.method(method, HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)));
        else builder.method(method, HttpRequest.BodyPublishers.noBody());
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
