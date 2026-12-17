package pt.uminho.pentago.ticketing;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class TicketPdfTest {
    private static final String PURCHASE="a2620c5e-ee17-4294-994c-90e94c2c6b3c";
    @Test void qrOpensAuthenticatedWalletReference(){
        assertEquals("https://pentago.example/#bilhetes?compra="+PURCHASE,TicketPdf.qrLink("https://pentago.example/",PURCHASE));
    }
    @Test void acceptsExistingPurchaseIdentifiersWithSafeQueryEncoding(){
        assertEquals("https://pentago.example/#bilhetes?compra=CMP%3AIT-1",TicketPdf.qrLink("https://pentago.example","CMP:IT-1"));
    }
    @Test void rejectsInvalidBaseAndIdentifier(){
        assertThrows(IllegalArgumentException.class,()->TicketPdf.qrLink("javascript:alert(1)",PURCHASE));
        assertThrows(IllegalArgumentException.class,()->TicketPdf.qrLink("https://pentago.example/?token=secret",PURCHASE));
        assertThrows(IllegalArgumentException.class,()->TicketPdf.qrLink("https://pentago.example","invalid&account=other"));
    }
}
