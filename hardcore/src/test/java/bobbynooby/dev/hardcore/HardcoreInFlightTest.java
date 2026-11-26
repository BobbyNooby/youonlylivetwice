package bobbynooby.dev.hardcore;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Ticks are the server's. Any object stands in for a player.
class HardcoreInFlightTest {
    private final Object player = new Object();
    private final Object other = new Object();

    @Test
    void theFirstCorrectionMayGoAtOnce() {
        assertTrue(new InFlight<>().maySend(player, 100));
    }

    // Moves that came in before the answer were made before the correction landed
    @Test
    void noSecondCorrectionUntilTheAnswerAndAMoveAfterIt() {
        InFlight<Object> corrections = new InFlight<>();
        corrections.sent(player, 100);
        corrections.moved(player);
        assertFalse(corrections.maySend(player, 101), "a move before the answer");
        corrections.answered(player);
        assertFalse(corrections.maySend(player, 102), "the answer with no move after it");
        corrections.moved(player);
        assertTrue(corrections.maySend(player, 102), "a move after the answer");
    }

    // An accept with no correction on its way, as a late one after a wait that ran out, changes nothing
    @Test
    void anAnswerWithNothingOnItsWayChangesNothing() {
        InFlight<Object> corrections = new InFlight<>();
        corrections.answered(player);
        assertTrue(corrections.maySend(player, 100), "before any correction");
        corrections.moved(player);
        assertTrue(corrections.maySend(player, 100), "after a move");
    }

    @Test
    void eachPlayerWaitsForTheirOwn() {
        InFlight<Object> corrections = new InFlight<>();
        corrections.sent(player, 100);
        assertTrue(corrections.maySend(other, 100), "another player");
        corrections.answered(other);
        corrections.moved(other);
        assertFalse(corrections.maySend(player, 101), "after another player's answer");
    }

    @Test
    void anUnansweredCorrectionIsWaitedForUpToTheLimit() {
        InFlight<Object> corrections = new InFlight<>();
        corrections.sent(player, 100);
        assertFalse(corrections.maySend(player, 100 + InFlight.LIMIT_TICKS - 1), "a tick before the limit");
        assertTrue(corrections.maySend(player, 100 + InFlight.LIMIT_TICKS), "at the limit");
        corrections.sent(player, 100 + InFlight.LIMIT_TICKS);
        assertFalse(corrections.maySend(player, 101 + InFlight.LIMIT_TICKS), "after the next one went out");
    }

    @Test
    void forgettingEndsTheWait() {
        InFlight<Object> corrections = new InFlight<>();
        corrections.sent(player, 100);
        corrections.forget(player);
        assertTrue(corrections.maySend(player, 101), "after it was forgotten");
        corrections.sent(player, 101);
        corrections.answered(player);
        corrections.forget(player);
        assertTrue(corrections.maySend(player, 102), "after an answered one was forgotten");
    }
}
