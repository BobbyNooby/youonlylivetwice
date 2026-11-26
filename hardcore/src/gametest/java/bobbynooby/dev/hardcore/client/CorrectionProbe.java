package bobbynooby.dev.hardcore.client;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;

/**
 * Each position packet the client's own player takes, read just before and just after the client applies it, so a test
 * can tell what the packet changed apart from the client's own movement that tick, and the id of each accept the client
 * sends back. Only the client thread writes and reads it.
 */
public final class CorrectionProbe {
    /**
     * One position packet the client took: its id, the player's tick count when it came, and the player's movement and
     * place just before and after.
     */
    public record Taken(int id, int tick, Vec3 movementBefore, Vec3 movementAfter, Vec3 placeBefore, Vec3 placeAfter) {}

    private static final List<Taken> TAKEN = new ArrayList<>();
    private static final List<Integer> ACCEPTED = new ArrayList<>();
    private static Vec3 movementBefore;
    private static Vec3 placeBefore;

    private CorrectionProbe() {}

    public static void before(LocalPlayer player) {
        movementBefore = player.getDeltaMovement();
        placeBefore = player.position();
    }

    public static void after(LocalPlayer player, int id) {
        TAKEN.add(new Taken(id, player.tickCount, movementBefore, player.getDeltaMovement(), placeBefore, player.position()));
    }

    public static void accepted(int id) {
        ACCEPTED.add(id);
    }

    /** Every position packet taken since the last clear, oldest first. */
    public static List<Taken> taken() {
        return List.copyOf(TAKEN);
    }

    /** The id of every accept sent since the last clear, oldest first. */
    public static List<Integer> accepted() {
        return List.copyOf(ACCEPTED);
    }

    public static void clear() {
        TAKEN.clear();
        ACCEPTED.clear();
    }
}
