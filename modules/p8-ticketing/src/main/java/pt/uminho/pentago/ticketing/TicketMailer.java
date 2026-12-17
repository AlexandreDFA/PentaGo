package pt.uminho.pentago.ticketing;

public interface TicketMailer {
    void send(String email, String ticketId, byte[] pdf);
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) { super(message, cause); }
    }
}
