package bobbynooby.dev.hardcore;

import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Movements and paces are in blocks per tick, as the game keeps them: 1 block a tick is 20 m/s. The paces here are the
// ones a real client was measured at on flat ground.
class HardcoreJumpHoldTest {
    private static final double CLOSE = 1e-9;
    // Vanilla's movement speed, sprinting, and the same with 40% taken off
    private static final double SPRINT = 0.1 * 1.3;
    private static final double SPRINT_SLOWED = SPRINT * 0.6;
    // What the client adds each tick in the air while sprinting, whatever its movement speed
    private static final double AIR_PUSH = 0.026 * 0.98;

    // 5.612 m/s sprinting and 3.367 m/s sprinting 40% slower, as a client runs on flat ground
    @Test
    void theRunningPaceIsTheFlatGroundPace() {
        assertEquals(5.612, JumpHold.runningPace(SPRINT) * 20.0, 0.001);
        assertEquals(3.367, JumpHold.runningPace(SPRINT_SLOWED) * 20.0, 0.001);
    }

    @Test
    void theHoldIsNineTenthsOfTheRunningPace() {
        assertEquals(0.9 * JumpHold.runningPace(SPRINT_SLOWED), JumpHold.hold(SPRINT_SLOWED), CLOSE);
    }

    // A move at the hold is held again, since the next one would be past it. Only the speed across the ground counts.
    @Test
    void aMoveAtOrPastTheHoldIsHeld() {
        double hold = 0.15;
        assertTrue(JumpHold.atOrPast(new Vec3(0.0, 0.42, 0.43), hold), "a jump's own move");
        assertTrue(JumpHold.atOrPast(new Vec3(0.09, -0.2, -0.12), hold), "at the hold, falling");
        assertFalse(JumpHold.atOrPast(new Vec3(0.06, 0.0, 0.08), hold), "two thirds of the hold");
        assertFalse(JumpHold.atOrPast(new Vec3(0.0, -3.0, 0.1), hold), "a fall straight down");
    }

    // Nothing to hold and no way to tell which way to send the speed
    @Test
    void aPlayerStandingStillIsNeverHeld() {
        assertFalse(JumpHold.atOrPast(Vec3.ZERO, 0.15));
        assertFalse(JumpHold.atOrPast(new Vec3(0.0, 0.42, 0.0), 0.0), "a jump straight up under a hold of 0");
    }

    // The way across the ground stays and the vertical part is left out, as the client keeps its own. The client adds
    // its air push the same way before it moves, so its next move is the hold.
    @Test
    void theVelocityKeepsTheWayAndLeavesRoomForTheAirPush() {
        Vec3 velocity = JumpHold.velocity(new Vec3(0.3, 0.42, -0.4), 0.15);
        assertEquals(0.15 - AIR_PUSH, velocity.horizontalDistance(), CLOSE, "speed across the ground");
        assertEquals(0.6 * (0.15 - AIR_PUSH), velocity.x, CLOSE, "x");
        assertEquals(0.0, velocity.y, CLOSE, "y");
        assertEquals(-0.8 * (0.15 - AIR_PUSH), velocity.z, CLOSE, "z");
        Vec3 next = velocity.add(new Vec3(0.6, 0.0, -0.8).scale(AIR_PUSH));
        assertEquals(0.15, next.horizontalDistance(), CLOSE, "the next move");
    }

    // A hold slower than one air push sends no speed rather than speed the other way
    @Test
    void aHoldUnderOneAirPushSendsNoSpeed() {
        assertEquals(Vec3.ZERO, JumpHold.velocity(new Vec3(0.0, 0.42, 0.3), 0.01));
    }

    // The client keeps where it is, where it looks and how fast it rises or falls: only the horizontal velocity is set
    @Test
    void theCorrectionSetsOnlyTheHorizontalVelocity() {
        ClientboundPlayerPositionPacket packet = JumpHold.correction(new Vec3(0.075, 0.0, -0.1));
        assertEquals(Integer.MAX_VALUE, packet.id(), "the id");
        assertEquals(EnumSet.of(Relative.X, Relative.Y, Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y),
                EnumSet.copyOf(packet.relatives()), "what stays as the client has it");
        assertEquals(Vec3.ZERO, packet.change().position(), "the step");
        assertEquals(0.0F, packet.change().yRot(), "the turn");
        assertEquals(0.0F, packet.change().xRot(), "the tilt");
        assertEquals(new Vec3(0.075, 0.0, -0.1), packet.change().deltaMovement(), "the velocity");
    }

    // Read with the same arithmetic the client applies a position packet with, mid-jump on its way up
    @Test
    void theClientTakesItWithoutMovingTurningOrLandingSooner() {
        PositionMoveRotation client = new PositionMoveRotation(new Vec3(-321.5, 64.42, 1017.25), new Vec3(0.15, 0.3332, 0.2),
                -36.87F, 12.0F);
        ClientboundPlayerPositionPacket packet = JumpHold.correction(JumpHold.velocity(client.deltaMovement(), 0.15));
        PositionMoveRotation after = PositionMoveRotation.calculateAbsolute(client, packet.change(), packet.relatives());
        assertEquals(client.position(), after.position(), "where the client is");
        assertEquals(client.yRot(), after.yRot(), "where the client faces");
        assertEquals(client.xRot(), after.xRot(), "the client's tilt");
        assertEquals(0.3332, after.deltaMovement().y, CLOSE, "the client's vertical speed");
        assertEquals(0.15 - AIR_PUSH, after.deltaMovement().horizontalDistance(), CLOSE, "the speed across the ground");
    }
}
