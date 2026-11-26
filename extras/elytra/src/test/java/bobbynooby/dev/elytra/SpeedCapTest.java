package bobbynooby.dev.elytra;

import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Movements are in blocks per tick, as the game keeps them, and the cap in metres per second: 1 block a tick is 20 m/s
class SpeedCapTest {
    private static final double CLOSE = 1e-12;

    @Test
    void onlyAHorizontalSpeedPastTheCapIsPastIt() {
        assertTrue(SpeedCap.past(new Vec3(1.5, 0.0, 0.0), 20.0), "30 m/s east");
        assertTrue(SpeedCap.past(new Vec3(0.8, 0.0, -0.8), 20.0), "about 22.6 m/s north-east");
        assertFalse(SpeedCap.past(new Vec3(1.0, 0.0, 0.0), 20.0), "20 m/s, at the cap and not past it");
        assertFalse(SpeedCap.past(new Vec3(0.5, 0.0, 0.0), 20.0), "10 m/s");
        // A dive is never capped: straight down at 60 m/s with 10 m/s across the ground
        assertFalse(SpeedCap.past(new Vec3(0.0, -3.0, 0.5), 20.0), "a steep dive");
    }

    @Test
    void aCapOfZeroIsOff() {
        assertFalse(SpeedCap.past(new Vec3(5.0, 0.0, 0.0), 0.0));
    }

    // The direction across the ground stays, the speed across it is the cap's, and the vertical part is left out, as the
    // client keeps its own
    @Test
    void atTheCapKeepsTheDirectionAndDropsTheVerticalPart() {
        Vec3 held = SpeedCap.atCap(new Vec3(1.2, -0.7, -1.6), 20.0);
        assertEquals(1.0, held.horizontalDistance(), CLOSE, "speed across the ground");
        assertEquals(0.6, held.x, CLOSE, "x");
        assertEquals(0.0, held.y, CLOSE, "y");
        assertEquals(-0.8, held.z, CLOSE, "z");
        assertEquals(20.0, SpeedCap.metresPerSecond(held), CLOSE, "m/s");
    }

    // The client keeps where it is, where it looks and how fast it falls: only the horizontal velocity is set
    @Test
    void theCorrectionSetsOnlyTheHorizontalVelocity() {
        ClientboundPlayerPositionPacket packet = SpeedCap.correction(new Vec3(0.6, 0.0, -0.8));
        assertEquals(Integer.MAX_VALUE, packet.id(), "the id");
        assertEquals(EnumSet.of(Relative.X, Relative.Y, Relative.Z, Relative.Y_ROT, Relative.X_ROT, Relative.DELTA_Y),
                EnumSet.copyOf(packet.relatives()), "what stays as the client has it");
        assertEquals(Vec3.ZERO, packet.change().position(), "the step");
        assertEquals(0.0F, packet.change().yRot(), "the turn");
        assertEquals(0.0F, packet.change().xRot(), "the tilt");
        assertEquals(new Vec3(0.6, 0.0, -0.8), packet.change().deltaMovement(), "the velocity");
    }

    // Read with the same arithmetic the client applies a position packet with
    @Test
    void theClientTakesItWithoutMovingOrTurning() {
        PositionMoveRotation client = new PositionMoveRotation(new Vec3(1234.5, 90.25, -987.75), new Vec3(1.4, -0.65, 0.3),
                -135.5F, 42.0F);
        Vec3 held = SpeedCap.atCap(client.deltaMovement(), 20.0);
        ClientboundPlayerPositionPacket packet = SpeedCap.correction(held);
        PositionMoveRotation after = PositionMoveRotation.calculateAbsolute(client, packet.change(), packet.relatives());
        assertEquals(client.position(), after.position(), "where the client is");
        assertEquals(client.yRot(), after.yRot(), "where the client faces");
        assertEquals(client.xRot(), after.xRot(), "the client's tilt");
        assertEquals(-0.65, after.deltaMovement().y, CLOSE, "the client's vertical speed");
        assertEquals(1.0, after.deltaMovement().horizontalDistance(), CLOSE, "the client's speed across the ground");
    }
}
