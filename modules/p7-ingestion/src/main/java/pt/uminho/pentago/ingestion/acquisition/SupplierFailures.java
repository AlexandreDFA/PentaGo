package pt.uminho.pentago.ingestion.acquisition;

/** External acquisition failures end after Camel retries; infrastructure recovery stays durable. */
public final class SupplierFailures {
    private SupplierFailures() {}

    public static final String SIMULATION = "FORNECEDOR_INDISPONIVEL";

    /** Marks a network error specifically at the external HTTP boundary. */
    public static final class TransportFailure extends java.io.IOException {
        public TransportFailure(String message,Throwable cause) {super(message,cause);}
    }

    public static final class SimulatedUnavailable extends IllegalStateException {
        public SimulatedUnavailable() {
            super("SIMULAÇÃO: fornecedor indisponível (HTTP 503); nenhum pedido externo efetuado");
        }
    }

    public static boolean unavailable(Throwable error) {
        boolean supplier = false;
        for (Throwable cause = error; cause != null && cause != cause.getCause(); cause = cause.getCause()) {
            // Never terminate recovery of a database failure, even if its deepest
            // cause resembles a network failure at the external boundary.
            if (cause instanceof org.springframework.dao.DataAccessException
                || cause instanceof java.sql.SQLException) return false;
            if (cause instanceof SimulatedUnavailable || cause instanceof TransportFailure) supplier = true;
            if (cause instanceof org.apache.camel.http.base.HttpOperationFailedException http
                && (http.getStatusCode() == 408 || http.getStatusCode() == 425
                    || http.getStatusCode() == 429 || http.getStatusCode() >= 500)) supplier = true;
        }
        return supplier;
    }
}
