package pt.uminho.pentago.ingestion.messaging;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.concurrent.atomic.AtomicLong;

/**
 * RFC 9562 UUIDv7 identifiers. Time-ordered ids keep the insert-only outbox and
 * inbox near the right edge of the B-tree; random v4 ids cost extra page reads
 * once a first import exceeds one million rows.
 */
public final class MessageId {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final AtomicLong CLOCK = new AtomicLong();

    private MessageId() {}

    public static String next() {
        long now = System.currentTimeMillis();
        long millis;
        for (;;) {
            long previous = CLOCK.get();
            millis = Math.max(now, previous + 1);
            if (CLOCK.compareAndSet(previous, millis)) break;
        }
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        for (int i = 0; i < 6; i++) bytes[i] = (byte) (millis >>> (40 - 8 * i));
        bytes[6] = (byte) ((bytes[6] & 0x0F) | 0x70);
        bytes[8] = (byte) ((bytes[8] & 0x3F) | 0x80);
        String hex = HexFormat.of().formatHex(bytes);
        return hex.substring(0, 8) + "-" + hex.substring(8, 12) + "-" + hex.substring(12, 16)
            + "-" + hex.substring(16, 20) + "-" + hex.substring(20);
    }
}
