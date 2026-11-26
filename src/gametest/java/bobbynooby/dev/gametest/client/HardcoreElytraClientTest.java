package bobbynooby.dev.gametest.client;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.coords.CoordinateOffsets;
import bobbynooby.dev.coords.Offset;
import bobbynooby.dev.core.Yolt;
import bobbynooby.dev.elytra.YoltElytra;
import bobbynooby.dev.gametest.mixin.TeleportCountAccessor;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.CameraType;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The elytra speed cap inside YOLT, where every position packet the server sends goes through the coordinate offset.
 * With the offset on, a rocket fired from a slow level glide is held to the cap as on a server with YOLT Elytra alone,
 * and no correction moves the client: each tick its shown place moves on by no more than its own speed, it stays within
 * a round trip of travel of its real place shifted by the offset, and once it has landed the two match exactly. The
 * server sends no teleport but the test's own and the offset stays as it was.
 */
public class HardcoreElytraClientTest implements FabricClientGameTest {
    private static final float NORTH = 180.0F;
    private static final float LEVEL = 0.0F;
    private static final double TICKS_PER_SECOND = 20.0;
    private static final int HEIGHT = 60;
    private static final int ROCKETS = 4;
    private static final int LONG_TIMEOUT = 200;
    // As in YOLT Elytra's own client test: the cap as shipped, how far over it still counts as held, and how soon the
    // client must be back after first going past it, three times the 2 ticks measured there
    private static final double HELD = 20.5;
    private static final int BACK_WITHIN = 6;
    private static final int HOLD_TICKS_AFTER = 40;
    private static final int FOLLOW_TICKS = BACK_WITHIN + HOLD_TICKS_AFTER + 20;
    // The server has the client's place from a tick or two before; at most 2 ticks of a 34 m/s rocket glide
    private static final double ROUND_TRIP_TRAVEL = 4.0;
    // One tick's travel is the client's own velocity, from before or after a packet that came in that tick; a little
    // more for the rocket's push landing in the same tick
    private static final double STEP_ROOM = 0.2;
    // Long enough for a landed player's last move to reach the server
    private static final int SETTLE_TICKS = 20;
    private static final double SAME = 1.0E-6;

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!ClientTests.selected(getClass())) {
            return;
        }
        // The config outlives each test's server, and between servers nothing else reads it
        YoltConfig config = Settings.get();
        boolean coordinatesWas = config.hide.coordinates;
        boolean elytraWas = config.hardcore.elytra.enabled;
        try {
            // The test setup turns the offset off at every server start, so it goes on once the server is up and before
            // the join, whose frame it is read for
            ClientTests.withServer(ctx, server -> server.runOnServer(s -> {
                Settings.get().hide.coordinates = true;
                Settings.get().hardcore.elytra.enabled = true;
            }), (server, connection) -> {
                Vec3 home = server.computeOnServer(s -> connection.getServerPlayer().position());
                try {
                    checkCapWithOffset(ctx, server, connection, home);
                } finally {
                    ClientTests.runAll(List.of(() -> server.runOnServer(s -> {
                        ServerPlayer player = connection.getServerPlayer();
                        player.getInventory().clearContent();
                        player.teleportTo(player.level(), home.x, home.y, home.z, Set.of(), NORTH, LEVEL, true);
                    })));
                }
            });
        } finally {
            config.hide.coordinates = coordinatesWas;
            config.hardcore.elytra.enabled = elytraWas;
        }
    }

    private static void checkCapWithOffset(ClientGameTestContext ctx, TestDedicatedServerContext server,
                                           TestDedicatedServerConnection connection, Vec3 home) {
        Offset offset = server.computeOnServer(s -> CoordinateOffsets.offset(connection.getServerPlayer()));
        if (offset.isZero()) {
            throw new AssertionError("the join's frame has no offset");
        }
        server.runOnServer(s -> {
            ServerPlayer player = connection.getServerPlayer();
            // Every hardcore rule leaves creative players out
            player.setGameMode(GameType.SURVIVAL);
            player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.ELYTRA));
            player.setItemSlot(EquipmentSlot.MAINHAND, new ItemStack(Items.FIREWORK_ROCKET, ROCKETS));
        });
        ClientTests.waitOnClient(ctx, LONG_TIMEOUT, mc -> mc.player.getMainHandItem().getCount() == ROCKETS,
                mc -> "the client holds " + mc.player.getMainHandItem() + ", not " + ROCKETS + " rockets");
        int teleports = server.computeOnServer(s -> teleportCount(connection.getServerPlayer()));

        // Put up high, and the jump key held over a tick in the air with the elytra on, as a player starts a glide
        server.runOnServer(s -> {
            ServerPlayer player = connection.getServerPlayer();
            player.teleportTo(player.level(), home.x, home.y + HEIGHT, home.z, Set.of(), NORTH, LEVEL, true);
        });
        ClientTests.waitOnClient(ctx, LONG_TIMEOUT, mc -> mc.player.getY() > home.y + HEIGHT / 2.0 && !mc.player.onGround(),
                mc -> "the client is at " + mc.player.position() + ", not in the air over home");
        ctx.getInput().holdKey(options -> options.keyJump);
        try {
            ctx.waitTicks(2);
        } finally {
            ctx.getInput().releaseKey(options -> options.keyJump);
        }
        ClientTests.waitOnClient(ctx, LONG_TIMEOUT, mc -> mc.player.isFallFlying(),
                mc -> "the client doesn't glide after its jump key, at " + mc.player.position());
        ClientTests.waitOnServer(server, LONG_TIMEOUT, s -> connection.getServerPlayer().isFallFlying()
                        && !YoltElytra.pastCutoff(connection.getServerPlayer()),
                s -> "the server's player doesn't glide slowly after the client's jump key");

        ctx.getInput().pressKey(options -> options.keyUse);
        List<String> samples = new ArrayList<>();
        int pastAt = -1;
        int backAt = -1;
        List<Double> speeds = new ArrayList<>();
        Vec3 last = ctx.computeOnClient(mc -> mc.player.position());
        Vec3 lastVelocity = ctx.computeOnClient(mc -> mc.player.getDeltaMovement());
        for (int tick = 1; tick <= FOLLOW_TICKS; tick++) {
            ctx.waitTick();
            Vec3 shown = ctx.computeOnClient(mc -> mc.player.position());
            Vec3 velocity = ctx.computeOnClient(mc -> mc.player.getDeltaMovement());
            boolean gliding = ctx.computeOnClient(mc -> mc.player.isFallFlying());
            Vec3 real = server.computeOnServer(s -> connection.getServerPlayer().position());
            double speed = velocity.horizontalDistance() * TICKS_PER_SECOND;
            double step = shown.distanceTo(last);
            double apart = new Vec3(shown.x - offset.x() - real.x, shown.y - real.y, shown.z - offset.z() - real.z).length();
            samples.add(String.format(Locale.ROOT, "%d:%.2f m/s step %.3f apart %.3f%s", tick, speed, step, apart,
                    gliding ? "G" : ""));
            speeds.add(speed);
            int now = tick;
            Vec3 from = last;
            if (!gliding || step > Math.max(velocity.length(), lastVelocity.length()) + STEP_ROOM
                    || apart > ROUND_TRIP_TRAVEL) {
                throw new AssertionError("on tick " + now + " the client " + (gliding ? "glides" : "doesn't glide")
                        + ", went from " + from + " to " + shown + " at " + velocity + " a tick, and is " + apart
                        + " blocks from its real place " + real + " shifted by " + offset + ": " + samples);
            }
            if (speed > HELD && pastAt < 0) {
                pastAt = tick;
            } else if (speed <= HELD && pastAt >= 0 && backAt < 0) {
                backAt = tick;
            }
            last = shown;
            lastVelocity = velocity;
        }
        Yolt.LOGGER.info("The client's speed across the ground each tick after a rocket, with an offset: {}", samples);
        int past = pastAt;
        int back = backAt;
        if (past < 0 || back < 0 || back - past > BACK_WITHIN) {
            throw new AssertionError("the rocket took the client past " + HELD + " m/s on tick " + past + " and it was back"
                    + " on tick " + back + ", not within " + BACK_WITHIN + ": " + samples);
        }
        for (int tick = back; tick <= back + HOLD_TICKS_AFTER; tick++) {
            if (speeds.get(tick - 1) > HELD) {
                throw new AssertionError("the client was past " + HELD + " m/s on tick " + tick + ", after the cap held it on"
                        + " tick " + back + ": " + samples);
            }
        }
        CameraType was = ctx.computeOnClient(mc -> mc.options.getCameraType());
        ctx.runOnClient(mc -> mc.options.setCameraType(CameraType.THIRD_PERSON_BACK));
        try {
            ctx.waitTick();
            ClientTests.screenshot(ctx, "C-ELYTRA-cap");
        } finally {
            ctx.runOnClient(mc -> mc.options.setCameraType(was));
        }

        // Back on the ground, where the client's place is its real one shifted by the offset, exactly
        server.runOnServer(s -> {
            ServerPlayer player = connection.getServerPlayer();
            player.teleportTo(player.level(), home.x, home.y, home.z, Set.of(), NORTH, LEVEL, true);
        });
        ClientTests.waitOnClient(ctx, LONG_TIMEOUT, mc -> !mc.player.isFallFlying() && mc.player.onGround(),
                mc -> "the client still glides after it was put on the ground, at " + mc.player.position());
        ctx.waitTicks(SETTLE_TICKS);
        Vec3 real = server.computeOnServer(s -> connection.getServerPlayer().position());
        Vec3 shown = ctx.computeOnClient(mc -> mc.player.position());
        if (Math.abs(shown.x - (real.x + offset.x())) > SAME || Math.abs(shown.z - (real.z + offset.z())) > SAME
                || shown.y != real.y) {
            throw new AssertionError("the client is at " + shown + ", not at the server's " + real + " shifted by " + offset);
        }
        Offset after = server.computeOnServer(s -> CoordinateOffsets.offset(connection.getServerPlayer()));
        if (!after.equals(offset)) {
            throw new AssertionError("the glide changed the offset from " + offset + " to " + after);
        }
        // The glide's start and its landing, and nothing the cap sent
        int sent = server.computeOnServer(s -> teleportCount(connection.getServerPlayer())) - teleports;
        if (sent != 2) {
            throw new AssertionError("the server sent " + sent + " teleports, not the test's own 2");
        }
    }

    private static int teleportCount(ServerPlayer player) {
        return ((TeleportCountAccessor) player.connection).yoltTestAwaitingTeleport();
    }
}
