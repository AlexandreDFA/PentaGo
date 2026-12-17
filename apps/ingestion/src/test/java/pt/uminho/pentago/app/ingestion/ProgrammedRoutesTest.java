package pt.uminho.pentago.app.ingestion;

import java.sql.SQLTransientConnectionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;
import static org.junit.jupiter.api.Assertions.*;

class ProgrammedRoutesTest {
    @Test void supplierExhaustionIsSeparateFromDatabaseAndLocalStorageRecovery() {
        var unavailable=new org.apache.camel.http.base.HttpOperationFailedException(
            "https://example.test/feed.zip",503,"Unavailable",null,java.util.Map.of(),"");
        assertTrue(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new IllegalStateException("acquisition",unavailable)));
        assertTrue(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new pt.uminho.pentago.ingestion.acquisition.SupplierFailures.SimulatedUnavailable()));
        assertFalse(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new DataAccessResourceFailureException("database",new java.net.ConnectException("down"))));
        assertFalse(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new java.io.IOException("disk full")));
        assertFalse(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new org.apache.kafka.common.errors.RetriableException(new java.net.UnknownHostException("kafka")) {}));
        assertTrue(pt.uminho.pentago.ingestion.acquisition.SupplierFailures.unavailable(new pt.uminho.pentago.ingestion.acquisition.SupplierFailures.TransportFailure("supplier network",new java.net.UnknownHostException("supplier"))));
        assertTrue(ProgrammedRoutes.transientFailure(new DataAccessResourceFailureException("database down")));
    }
    @Test
    void transientDatabaseFailuresKeepOffsetsReplayable() {
        assertTrue(ProgrammedRoutes.transientFailure(new DataAccessResourceFailureException("database down")));
        assertTrue(ProgrammedRoutes.transientFailure(new SQLTransientConnectionException("pool timeout")));
        assertTrue(ProgrammedRoutes.transientFailure(new IllegalStateException("wrapper",
            new org.springframework.dao.TransientDataAccessResourceException("temporary"))));
    }

    @Test
    void permanentBusinessFailuresAreNotTreatedAsTransient() {
        assertFalse(ProgrammedRoutes.transientFailure(new IllegalArgumentException("ESQUEMA_DESCONHECIDO")));
        assertFalse(ProgrammedRoutes.transientFailure(new IllegalStateException("Contagem do lote inconsistente")));
    }

    @Test void retryableHttpFailuresAreDistinguishedFromMissingResources() {
        assertTrue(ProgrammedRoutes.transientFailure(new org.apache.camel.http.base.HttpOperationFailedException(
            "https://example.test/feed.zip",503,"Unavailable",null,java.util.Map.of(),"")));
        assertTrue(ProgrammedRoutes.transientFailure(new org.apache.camel.http.base.HttpOperationFailedException(
            "https://example.test/feed.zip",429,"Limited",null,java.util.Map.of("Retry-After","60"),"")));
        assertFalse(ProgrammedRoutes.transientFailure(new org.apache.camel.http.base.HttpOperationFailedException(
            "https://example.test/feed.zip",404,"Missing",null,java.util.Map.of(),"")));
    }

    @Test void supplierDelaysStartAtFiveSecondsAndRespectRetryAfterAboveTheCap() {
        var now=java.time.Instant.parse("2026-12-15T00:00:00Z");
        assertEquals(5000,ProgrammedRoutes.supplierRetryDelay(503,1,null,now,5000,60000));
        assertEquals(10000,ProgrammedRoutes.supplierRetryDelay(503,2,null,now,5000,60000));
        assertEquals(20000,ProgrammedRoutes.supplierRetryDelay(503,3,null,now,5000,60000));
        assertEquals(120000,ProgrammedRoutes.supplierRetryDelay(429,1,"120",now,5000,60000));
    }
}
