package bobbynooby.dev.hardcore;

import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Set;

/**
 * The arithmetic of holding a slowed sprint-jump to the player's running pace, and the packet that does it. Paces and
 * moves are in blocks per tick, as the game keeps them.
 * <p>
 * The client moves itself. The one packet that changes part of its velocity and leaves the rest is a position packet:
 * this one moves the player nowhere and keeps their view and their vertical speed as their own client has them at that
 * moment, so the jump is as high as ever. Only the horizontal velocity is set, whatever the client's speed is when it
 * lands, so one that lands after the client has stopped or turned pushes it on the old way: only one is sent at a time.
 */
final class JumpHold {
    /**
     * The client answers every position packet with an accept of its id. The server's own teleport ids count up from 1
     * and go back to 0 before they would reach Integer.MAX_VALUE, so they are never negative: the accept of a
     * correction never matches a teleport the server waits for, and the server drops it without a word. The mod reads
     * it to know its correction landed. YOLT Elytra's corrections use Integer.MAX_VALUE, the one other id the server
     * never waits for, so neither mod takes the other's answer for its own.
     */
    static final int CORRECTION_ID = -1;
    // The jump's own push and the first tick after it come before the server can answer, so the rest of the jump is
    // held a little under the running pace and the whole hop comes out about as fast as running
    static final double SHARE_OF_RUN = 0.9;
    // A held key moves the client at 0.98 of its speed, and a plain block keeps 0.6 x 0.91 of a ground tick's velocity
    private static final double INPUT = 0.98;
    private static final double GROUND_KEEPS = 0.6 * 0.91;
    // What a sprinting client adds each tick in the air, whatever its movement speed
    private static final double AIR_PUSH = 0.026 * INPUT;
    // A move this close to the hold is at it: the client's arithmetic isn't the server's to the last digit
    private static final double AT = 1.0E-4;
    private static final double STILL = 1.0E-6;
    private static final Set<Relative> KEEP_ALL_BUT_HORIZONTAL = Set.copyOf(EnumSet.of(Relative.X, Relative.Y,
            Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y));

    private JumpHold() {}

    /** How far a player with this movement speed runs each tick on flat ground, once up to speed. */
    static double runningPace(double movementSpeed) {
        return movementSpeed * INPUT / (1.0 - GROUND_KEEPS);
    }

    /** The pace a sprint-jump at this movement speed is held to through the air. */
    static double hold(double movementSpeed) {
        return SHARE_OF_RUN * runningPace(movementSpeed);
    }

    /** True when the move goes across the ground at the hold or faster. A player who isn't moving is never held. */
    static boolean atOrPast(Vec3 move, double hold) {
        double across = move.horizontalDistance();
        return across > STILL && across >= hold - AT;
    }

    /**
     * The horizontal velocity the same way as the move that leaves the client's next move at the hold once it has added
     * its air push, with no vertical part. Never the other way: a hold under one push sends no speed.
     */
    static Vec3 velocity(Vec3 move, double hold) {
        double across = move.horizontalDistance();
        double speed = Math.max(0.0, hold - AIR_PUSH);
        return new Vec3(move.x / across * speed, 0.0, move.z / across * speed);
    }

    /** The packet that sets the client's horizontal velocity to this and leaves all else as the client has it. */
    static ClientboundPlayerPositionPacket correction(Vec3 horizontal) {
        return new ClientboundPlayerPositionPacket(CORRECTION_ID,
                new PositionMoveRotation(Vec3.ZERO, horizontal, 0.0F, 0.0F), KEEP_ALL_BUT_HORIZONTAL);
    }
}
