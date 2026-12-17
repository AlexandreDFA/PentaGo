package pt.uminho.pentago.app.mobility;

import org.apache.camel.ProducerTemplate;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pt.uminho.pentago.planning.MotisClient;
import pt.uminho.pentago.planning.PlanningService;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PlanningControllerTest {
    private static final String DATASET="dc9bc72b-2c9c-33ee-aa50-1abb5c13a22c";
    private static final String URL="/api/p1/mapa/"+DATASET+"/10/500/500.mvt";

    @Test void tileFailureReturnsEmptyUncachedResponseNotJson() throws Exception {
        var service=mock(PlanningService.class);
        var motis=mock(MotisClient.class);
        when(service.engineForDataset(DATASET)).thenReturn("http://engine");
        when(motis.tile("http://engine",10,500,500)).thenThrow(new IllegalStateException("unavailable"));
        var mvc=MockMvcBuilders.standaloneSetup(new PlanningController(mock(ProducerTemplate.class),service,motis,8)).build();
        mvc.perform(get(URL).accept("application/vnd.mapbox-vector-tile"))
            .andExpect(status().isServiceUnavailable())
            .andExpect(header().string(HttpHeaders.CACHE_CONTROL,"no-store"))
            .andExpect(header().doesNotExist(HttpHeaders.CONTENT_ENCODING))
            .andExpect(content().string(""));
    }

    @Test void invalidTilePathDoesNotAttemptJsonSerialization() throws Exception {
        var mvc=MockMvcBuilders.standaloneSetup(new PlanningController(mock(ProducerTemplate.class),mock(PlanningService.class),mock(MotisClient.class),8)).build();
        mvc.perform(get("/api/p1/mapa/"+DATASET+"/bad/500/500.mvt").accept("application/vnd.mapbox-vector-tile"))
            .andExpect(status().isBadRequest()).andExpect(header().string(HttpHeaders.CACHE_CONTROL,"no-store"))
            .andExpect(content().string(""));
    }

    @Test void validTilePreservesBinaryResponse() throws Exception {
        var service=mock(PlanningService.class);
        var motis=mock(MotisClient.class);
        when(service.engineForDataset(DATASET)).thenReturn("http://engine");
        byte[] bytes={31,(byte)139,8};
        when(motis.tile("http://engine",10,500,500)).thenReturn(bytes);
        var mvc=MockMvcBuilders.standaloneSetup(new PlanningController(mock(ProducerTemplate.class),service,motis,8)).build();
        mvc.perform(get(URL).accept("application/vnd.mapbox-vector-tile"))
            .andExpect(status().isOk())
            .andExpect(header().string(HttpHeaders.CONTENT_ENCODING,"gzip"))
            .andExpect(content().bytes(bytes));
    }
}
