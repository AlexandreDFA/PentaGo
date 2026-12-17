package pt.uminho.pentago.ticketing;

import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/** Deterministic academic simulator: positive amounts up to a configured ceiling are approved. */
@Component
@ConditionalOnProperty(name="pentago.modules.enabled",havingValue="true")
public class SimulatedPaymentGateway implements PaymentGateway {
    private final BigDecimal maximum;
    public SimulatedPaymentGateway(@Value("${pentago.ticketing.payment.maximum-amount:100.00}") BigDecimal maximum){this.maximum=maximum;}
    public Payment authorize(String purchaseId,BigDecimal amount,String currency){
        return result(purchaseId,amount);
    }
    public java.util.Optional<Payment> status(String purchaseId,BigDecimal amount,String currency){
        // The academic simulator has a deterministic result, including after process restart.
        // This is a read operation and never invokes authorize or a financial provider.
        return java.util.Optional.of(result(purchaseId,amount));
    }
    private Payment result(String purchaseId,BigDecimal amount){
        if(amount==null||amount.signum()<=0)return new Payment(false,null);
        if(amount.compareTo(maximum)>0)return new Payment(false,null);
        // Deterministic per purchase id: retries never create a second simulated charge.
        return new Payment(true,"PAY-SIM-"+UUID.nameUUIDFromBytes(purchaseId.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
    }
}
