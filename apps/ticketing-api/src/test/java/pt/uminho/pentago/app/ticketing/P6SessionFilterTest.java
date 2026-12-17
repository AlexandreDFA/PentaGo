package pt.uminho.pentago.app.ticketing;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import pt.uminho.pentago.ticketing.AccountClient;
import static org.assertj.core.api.Assertions.assertThat;

class P6SessionFilterTest {
    private final P6SessionFilter filter = new P6SessionFilter(new AccountClient() {
        public String account(String cookie) { throw new SecurityException("no session"); }
        public String email(String account) { throw new AssertionError("not needed"); }
    }, "test-secret", "");

    @Test void onlyExactReadOnlyEstimateIsPublic() throws Exception {
        var response = new MockHttpServletResponse();
        filter.doFilter(new MockHttpServletRequest("POST", "/bilhetes/estimativa"), response,
            (request, result) -> result.getWriter().write("estimate reached"));
        assertThat(response.getContentAsString()).isEqualTo("estimate reached");
        assertThat(response.getStatus()).isEqualTo(200);
    }

    @Test void purchaseWalletAndOtherEstimateMethodsStillRequireSession() throws Exception {
        for (String[] target : new String[][] {{"POST", "/bilhetes"}, {"GET", "/bilhetes"},
                {"GET", "/bilhetes/estimativa"}, {"POST", "/bilhetes/estimativa/extra"}}) {
            var response = new MockHttpServletResponse();
            filter.doFilter(new MockHttpServletRequest(target[0], target[1]), response,
                (request, result) -> { throw new AssertionError("protected route reached"); });
            assertThat(response.getStatus()).isEqualTo(401);
        }
    }
}
