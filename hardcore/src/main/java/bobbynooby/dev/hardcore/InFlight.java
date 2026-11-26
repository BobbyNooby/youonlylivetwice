package bobbynooby.dev.hardcore;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * At most one correction on its way to each player. The server only learns of a move after the client made it, so
 * while one correction is on its way more moves past the limit keep coming in, and each would send another. Each sets
 * the speed of a move a round trip old, so the ones that land after the client has slowed would speed it up again.
 * <p>
 * The client answers each correction with an accept of its id, in the order the packets came, and every move it sends
 * after that accept was made with the corrected speed. So once a correction goes out, the next one waits for the
 * answer and then for a move that came after it. One that never gets an answer stops waiting after LIMIT_TICKS.
 * Only the server thread uses it, and a player who goes takes their entry with them.
 */
final class InFlight<K> {
    /**
     * Two seconds: longer than a round trip on any connection a game is played on, so a correction that is only slow is
     * still waited for. A vanilla client answers every one while it stays connected, so this only ends a wait whose
     * answer never comes.
     */
    static final int LIMIT_TICKS = 40;
    // Marks an answered correction, waiting for a move made after it
    private static final long ANSWERED = Long.MIN_VALUE;

    private final Map<K, Long> sentAt = new WeakHashMap<>();

    /** True when a correction may go out now: none is on its way, or the last one waited LIMIT_TICKS for its answer. */
    boolean maySend(K key, long tick) {
        Long at = sentAt.get(key);
        return at == null || at != ANSWERED && tick - at >= LIMIT_TICKS;
    }

    /** A correction went out at this tick. */
    void sent(K key, long tick) {
        sentAt.put(key, tick);
    }

    /** The client accepted the correction. Moves that came before this were made before it landed. */
    void answered(K key) {
        sentAt.computeIfPresent(key, (ignored, at) -> ANSWERED);
    }

    /** A move came in. One after the answer was made with the corrected speed, so it may be corrected again. */
    void moved(K key) {
        Long at = sentAt.get(key);
        if (at != null && at == ANSWERED) {
            sentAt.remove(key);
        }
    }

    /** Stops waiting: what the correction was for no longer counts. */
    void forget(K key) {
        sentAt.remove(key);
    }
}
