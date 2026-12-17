package pt.uminho.pentago.app.ingestion;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Prevents a later record from advancing the committed offset past a record
 * that failed transiently. While a barrier exists, the consumer does not commit
 * and the route is stopped/restarted by the recovery timer, which replays from
 * the last committed offset (before the failed record).
 */
final class KafkaOffsetGuard {
    record Barrier(String routeId, String stage, String topic, int partition, long offset, Instant since, Instant retryAt) {}

    private final ConcurrentHashMap<String, Barrier> barriers = new ConcurrentHashMap<>();

    void suspend(String routeId, String topic, int partition, long offset, String stage) {
        suspend(routeId,topic,partition,offset,stage,Instant.now());
    }

    void suspend(String routeId, String topic, int partition, long offset, String stage, Instant retryAt) {
        barriers.merge(routeId, new Barrier(routeId, stage, topic, partition, offset, Instant.now(),retryAt),
            (old, fresh) -> old.partition() == fresh.partition()
                ? new Barrier(routeId, stage, topic, partition, Math.min(old.offset(), offset), old.since(),
                    old.retryAt().isAfter(fresh.retryAt())?old.retryAt():fresh.retryAt())
                : fresh);
    }

    boolean suspended(String routeId) { return barriers.containsKey(routeId); }

    Map<String, Barrier> barriers() { return Map.copyOf(barriers); }

    void clear(String routeId) { barriers.remove(routeId); }
}
