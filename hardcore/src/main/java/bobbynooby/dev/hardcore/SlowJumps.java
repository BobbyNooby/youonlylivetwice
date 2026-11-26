package bobbynooby.dev.hardcore;

import bobbynooby.dev.hardcore.mixin.HardcoreTeleportWaitAccessor;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.phys.Vec3;

import java.util.Map;
import java.util.WeakHashMap;

/**
 * A slowed player's sprint-jump, held to their running pace through the air. The slowdown is a movement speed, which
 * the client's jump push and air movement don't use, so hopping would skip most of it. The server learns of the jump
 * from the move the client sends for it, which arrives after the client has made it, and from then until a move on the
 * ground it sets the client's speed across the ground back to the hold each time a move reaches it; see
 * {@link JumpHold}. Height, place and view stay the client's own, so the jump is as high as ever.
 * <p>
 * Only a sprint-jump starts a hold, of a player in the rules with a slowdown on them, while hardcore.slow.jumps is on.
 * A glide, water, a ladder, a ride, flight, a hit or a push ends it, since the speed from then on is theirs.
 */
public final class SlowJumps {
    // The hold of each player in the air after a slowed sprint-jump, in blocks a tick. Only the server thread reads or
    // writes it, and a player who goes or respawns takes their entry with them.
    private static final Map<ServerPlayer, Double> HOLDS = new WeakHashMap<>();

    private SlowJumps() {}

    /** The server has seen the player jump off the ground: a slowed sprint-jump starts a hold, anything else ends one. */
    public static void onJump(ServerPlayer player) {
        Guard.run(() -> {
            if (applies(player) && player.isSprinting() && !takenOver(player)) {
                HOLDS.put(player, JumpHold.hold(player.getAttributeValue(Attributes.MOVEMENT_SPEED)));
            } else {
                HOLDS.remove(player);
            }
        }, "Could not start holding the jump of {}", player.nameAndId().name());
    }

    /**
     * The server has the player's latest move. Within a hold, a move on the ground ends it, and a move at or past the
     * hold is answered with a correction, unless a teleport waits: it set the client's speed itself, and a correction
     * from before its accept would undo that.
     */
    public static void onMove(ServerPlayer player) {
        // Every player's every move comes through here, so one who isn't held costs one lookup
        Double hold = HOLDS.get(player);
        if (hold == null) {
            return;
        }
        Guard.run(() -> {
            if (!applies(player) || player.onGround() || takenOver(player)) {
                HOLDS.remove(player);
                return;
            }
            Vec3 move = player.getKnownMovement();
            if (JumpHold.atOrPast(move, hold) && !teleportWaits(player)) {
                player.connection.send(JumpHold.correction(JumpHold.velocity(move, hold)));
            }
        }, "Could not hold the jump of {}", player.nameAndId().name());
    }

    // The switch, the rules and a slowdown, read at each use, so a change applies mid-jump
    private static boolean applies(ServerPlayer player) {
        return Host.on(c -> c.slow.jumps) && !Hardcore.exempt(player) && !Host.isStandIn(player)
                && Slowdowns.applied(player) > 0.0;
    }

    // Moving some other way than a jump through the air
    private static boolean takenOver(ServerPlayer player) {
        return player.isFallFlying() || player.isInLiquid() || player.onClimbable() || player.isPassenger()
                || player.getAbilities().flying || player.hurtTime > 0 || player.isInPostImpulseGraceTime();
    }

    private static boolean teleportWaits(ServerPlayer player) {
        return ((HardcoreTeleportWaitAccessor) player.connection).yoltHardcoreAwaitingPositionFromClient() != null;
    }
}
