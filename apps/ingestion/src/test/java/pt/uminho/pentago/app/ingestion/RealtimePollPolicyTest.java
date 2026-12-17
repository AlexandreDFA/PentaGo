package pt.uminho.pentago.app.ingestion;
import java.time.Instant;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
class RealtimePollPolicyTest {
    @Test void backsOff429AndRespectsBothRetryAfterFormats() {
        var now=Instant.parse("2026-12-11T22:00:00Z");
        assertThat(RealtimePollPolicy.delay(503,0,null,now,30)).isEqualTo(30);
        assertThat(RealtimePollPolicy.delay(429,1,null,now,30)).isEqualTo(60);
        assertThat(RealtimePollPolicy.delay(429,2,null,now,30)).isEqualTo(120);
        assertThat(RealtimePollPolicy.delay(429,20,null,now,30)).isEqualTo(900);
        assertThat(RealtimePollPolicy.delay(429,1,"1800",now,30)).isEqualTo(1800);
        assertThat(RealtimePollPolicy.delay(429,1,"Fri, 11 Dec 2026 22:05:00 GMT",now,30)).isEqualTo(300);
        assertThat(RealtimePollPolicy.delay(429,1,"invalid",now,30)).isEqualTo(60);
    }
}
