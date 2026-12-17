package pt.uminho.pentago.transport;

import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.*;

class NetworkQueriesTest {
    @Test void usesTheInstantFormatVerifiedWithMotisStoptimes(){
        assertThat(NetworkQueries.motisTime("2026-12-11T16:37:23.714213121Z")).isEqualTo("2026-12-11T16:37:23Z");
        assertThat(NetworkQueries.motisTime("2026-12-11T16:37:23.123Z")).isEqualTo("2026-12-11T16:37:23Z");
        assertThatThrownBy(()->NetworkQueries.motisTime("2026-12-11")).isInstanceOf(java.time.DateTimeException.class);
    }
}
