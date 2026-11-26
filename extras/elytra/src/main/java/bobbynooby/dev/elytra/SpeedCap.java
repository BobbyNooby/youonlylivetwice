package bobbynooby.dev.elytra;

import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.Set;

/**
 * The speed cap's arithmetic and the packet that holds a glider to it. Movements are in blocks per tick, as the game
 * keeps them, and the cap in metres per second. Only the speed across the ground counts: a dive is never capped.
 * <p>
 * The client moves itself, and the one packet that changes part of its velocity and leaves the rest is a position
 * packet. The correction moves the player nowhere and keeps their view and their vertical speed as their own client
 * has them at that moment; only the horizontal velocity is set. It sets it, whatever the client's speed is when it
 * lands, so one that lands after the client has slowed speeds it up again: only one is sent at a time.
 */
final class SpeedCap {
    static final double TICKS_PER_SECOND = 20.0;
    /**
     * The client answers every position packet with an accept of its id. The server's own teleport ids count up from
     * 1 and go back to 0 just before they would reach this one, so the accept of a correction never matches a teleport
     * the server waits for, and the server drops it without a word. The mod reads it to know its correction landed.
     * YOLT Hardcore's own corrections use -1, so neither mod takes the other's answer for its own. It isn't negative,
     * so a mod that reads teleport ids as they go out takes it for one like any other.
     */
    static final int CORRECTION_ID = Integer.MAX_VALUE;
    private static final Set<Relative> KEEP_ALL_BUT_HORIZONTAL = Set.copyOf(EnumSet.of(Relative.X, Relative.Y,
            Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y));

    private SpeedCap() {}

    /** Metres per second across the ground. */
    static double metresPerSecond(Vec3 movement) {
        return movement.horizontalDistance() * TICKS_PER_SECOND;
    }

    /** True when the movement is faster across the ground than the cap. A cap of 0 is off. */
    static boolean past(Vec3 movement, double cap) {
        return cap > 0 && metresPerSecond(movement) > cap;
    }

    /** The horizontal velocity the same way as the movement at the cap's speed, with no vertical part. */
    static Vec3 atCap(Vec3 movement, double cap) {
        double scale = cap / metresPerSecond(movement);
        return new Vec3(movement.x * scale, 0.0, movement.z * scale);
    }

    /** The packet that sets the client's horizontal velocity to this and leaves all else as the client has it. */
    static ClientboundPlayerPositionPacket correction(Vec3 horizontal) {
        return new ClientboundPlayerPositionPacket(CORRECTION_ID,
                new PositionMoveRotation(Vec3.ZERO, horizontal, 0.0F, 0.0F), KEEP_ALL_BUT_HORIZONTAL);
    }
}
