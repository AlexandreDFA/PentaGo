package pt.uminho.pentago.app.mobility;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.CannotGetJdbcConnectionException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import pt.uminho.pentago.alerts.ServiceInformation;
import pt.uminho.pentago.alerts.VehiclePositions;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class VehiclePositionsErrorsTest {
    @Test void exhaustedDatabasePoolReturnsUnavailableJsonWithoutErrorDispatch() throws Exception {
        var db=mock(JdbcTemplate.class);
        when(db.queryForList(anyString(),eq(String.class)))
            .thenThrow(new CannotGetJdbcConnectionException("private database details"));
        var controller=new VehiclePositions("unused",db,mock(ServiceInformation.class));
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new TransportErrors()).build();
        mvc.perform(get("/api/p5/posicoes")).andExpect(status().isServiceUnavailable())
            .andExpect(jsonPath("$.codigo").value("FALHA_CARREGAMENTO"))
            .andExpect(jsonPath("$.mensagem").isString()).andExpect(jsonPath("$.descricao").doesNotExist())
            .andExpect(content().string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("private database details"))));
    }
    @Test void absentSnapshotStaysExpiredWithoutInventingPositions() throws Exception {
        var controller=new VehiclePositions("unused",mock(JdbcTemplate.class),mock(ServiceInformation.class));
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new TransportErrors()).build();
        mvc.perform(get("/api/p5/posicoes/detalhe").param("fonte","tub").param("id","absent")
            .param("viagem","trip").param("dataset","dataset")).andExpect(status().isOk())
            .andExpect(jsonPath("$.estado").value("DESATUALIZADO"));
    }
    @Test void invalidVehicleQueryRetainsBadRequestStatus() throws Exception {
        var controller=new VehiclePositions("unused",mock(JdbcTemplate.class),mock(ServiceInformation.class));
        var mvc=MockMvcBuilders.standaloneSetup(controller).setControllerAdvice(new TransportErrors()).build();
        mvc.perform(get("/api/p5/posicoes/detalhe").param("fonte","x".repeat(41)).param("id","absent")
            .param("viagem","trip").param("dataset","dataset")).andExpect(status().isBadRequest());
    }
}
