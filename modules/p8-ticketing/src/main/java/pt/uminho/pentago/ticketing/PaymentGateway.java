package pt.uminho.pentago.ticketing;

import java.math.BigDecimal;

/** D6 is simulated: the PentaGo never stores card data and never calls a real financial service. */
public interface PaymentGateway {
    Payment authorize(String purchaseId, BigDecimal amount, String currency);
    /** Read the result of the original request; an unknown outcome is never a new authorization. */
    default java.util.Optional<Payment> status(String purchaseId,BigDecimal amount,String currency) {
        return java.util.Optional.empty();
    }
    record Payment(boolean approved, String transactionId) {}
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) { super(message, cause); }
    }
}
