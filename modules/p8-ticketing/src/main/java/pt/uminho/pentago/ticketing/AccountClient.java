package pt.uminho.pentago.ticketing;

/** P6 owns identities and email addresses; P8 never reads the account tables. */
public interface AccountClient {
    String account(String cookie);
    String email(String account);
    class Unavailable extends RuntimeException {
        public Unavailable(String message, Throwable cause) { super(message, cause); }
    }
}
