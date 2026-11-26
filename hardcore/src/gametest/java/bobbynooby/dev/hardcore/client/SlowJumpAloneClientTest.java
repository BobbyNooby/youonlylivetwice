package bobbynooby.dev.hardcore.client;

import bobbynooby.dev.hardcore.ClientBridge;
import bobbynooby.dev.hardcore.Slowdowns;
import bobbynooby.dev.hardcore.mixin.HardcoreTeleportWaitAccessor;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static bobbynooby.dev.hardcore.client.ClientKit.check;

/**
 * Sprint-jumping as a real client does it, on a straight run over the flat test world: running and hopping with no
 * slowdown and with 40%, the hopping with hardcore.slow.jumps off and on. The client moves itself and adds a fixed push
 * to each sprint-jump, so with the switch off a slowed hopper goes nearly as fast as a free one. With it on, hopping
 * comes out no more than 15% faster than running with the same slowdown, every jump is as high as a free one, and a
 * player with no slowdown hops exactly as before.
 */
public class SlowJumpAloneClientTest implements FabricClientGameTest {
    private static final double SLOWED = 0.4;
    // Two jumps to get up to pace, then six whole jumps measured: a jump on flat ground takes 12 ticks
    private static final int SETTLE_TICKS = 24;
    private static final int RUN_TICKS = 72;
    private static final double TICKS_PER_SECOND = 20.0;
    private static final double AHEAD_AT_MOST = 1.15;
    private static final double APEX_CLOSE = 0.05;
    // Both runs of a free hopper are the same client arithmetic, so any difference is the hold's
    private static final double SAME_PACE = 0.001;
    private static final double SAME = 1.0E-9;
    private static final float SOUTH = 0.0F;
    private static final float LEVEL = 0.0F;
    private static final double AT_HOME = 0.01;
    private static final double STILL = 1.0E-6;
    // The id of the hold's corrections, which the server never waits for
    private static final int CORRECTION_ID = -1;
    // What the test's slowdown part gives the client's player; it gives no one else anything
    private static final double[] SHARE = {0.0};
    // About half a second each way: a round trip of a little over that, with the server's own tick
    private static final int LAG_TICKS = 10;
    // The third tick of the third jump, in the air
    private static final int STOP_AT = 27;
    private static final int STOP_FOLLOW = 40;

    // How fast the client went across the ground, how high each jump took it, and what it was told and did meanwhile
    private record Run(String name, double pace, List<Double> apexes, List<CorrectionProbe.Taken> taken,
                       List<Integer> accepted, List<String> warnings, List<String> samples) {
        double metresPerSecond() {
            return pace * TICKS_PER_SECOND;
        }
    }

    @Override
    public void runTest(ClientGameTestContext ctx) {
        ClientKit.withServer(ctx, (server, connection) -> {
            Vec3 home = server.computeOnServer(s -> connection.getServerPlayer().position());
            // Last before the try, so nothing can fail between the slowdown part, the swap and what takes them back
            Runnable putBack = server.computeOnServer(s -> {
                UUID id = connection.getServerPlayer().getUUID();
                Runnable takeOff = Slowdowns.registerForTesting("client test",
                        player -> player.getUUID().equals(id) ? SHARE[0] : 0.0);
                Runnable settings = ClientBridge.use(c -> c.slow.jumps = true);
                return () -> {
                    try {
                        settings.run();
                    } finally {
                        takeOff.run();
                    }
                };
            });
            try {
                check(server.computeOnServer(s -> connection.getServerPlayer().gameMode()) == GameType.SURVIVAL,
                        () -> "the client's player isn't in survival, where slowdowns count");
                Run running = run(ctx, server, connection, home, "running, no slowdown", 0.0, true, false);
                Run hopping = run(ctx, server, connection, home, "hopping, no slowdown, switch off", 0.0, false, true);
                Run hoppingOn = run(ctx, server, connection, home, "hopping, no slowdown", 0.0, true, true);
                Run slowedRunning = run(ctx, server, connection, home, "running, 40% slower", SLOWED, true, false);
                Run slowedOff = run(ctx, server, connection, home, "hopping, 40% slower, switch off", SLOWED, false, true);
                Run slowedOn = run(ctx, server, connection, home, "hopping, 40% slower", SLOWED, true, true);
                for (Run run : List.of(running, hopping, hoppingOn, slowedRunning, slowedOff, slowedOn)) {
                    ClientKit.LOGGER.info("{}: {} m/s, {} of running 40% slower, jumps as high as {}, {} position packets",
                            run.name(), String.format(Locale.ROOT, "%.3f", run.metresPerSecond()),
                            String.format(Locale.ROOT, "%.3f", run.pace() / slowedRunning.pace()), run.apexes(),
                            run.taken().size());
                    check(run.warnings().isEmpty(), () -> "the server said this about the client's moves "
                            + run.name() + ": " + run.warnings());
                }

                // A free hopper is never held, so the switch changes nothing for them
                check(hoppingOn.taken().isEmpty(), () -> "the client took " + hoppingOn.taken() + " hopping with no slowdown");
                check(Math.abs(hoppingOn.pace() - hopping.pace()) < SAME_PACE, () -> "hopping with no slowdown went "
                        + hoppingOn.metresPerSecond() + " m/s with the switch on and " + hopping.metresPerSecond()
                        + " off");
                check(hopping.pace() > running.pace(), () -> "hopping with no slowdown, " + hopping.metresPerSecond()
                        + " m/s, was no faster than running, " + running.metresPerSecond());

                // Without the hold, hopping skips most of the slowdown: this is what the switch is for
                double limit = slowedRunning.pace() * AHEAD_AT_MOST;
                check(slowedOff.pace() > limit, () -> "hopping 40% slower with the switch off went only "
                        + slowedOff.metresPerSecond() + " m/s, to " + slowedRunning.metresPerSecond() + " running");
                check(slowedOn.pace() <= limit, () -> "hopping 40% slower went " + slowedOn.metresPerSecond()
                        + " m/s, more than " + AHEAD_AT_MOST + " times running with the slowdown, "
                        + slowedRunning.metresPerSecond() + ": " + slowedOn.samples());

                double free = hopping.apexes().getFirst();
                for (Run run : List.of(hoppingOn, slowedOff, slowedOn)) {
                    check(run.apexes().size() == hopping.apexes().size(), () -> run.name() + " jumped "
                            + run.apexes().size() + " times in the run, not " + hopping.apexes().size());
                    for (double apex : run.apexes()) {
                        check(Math.abs(apex - free) <= APEX_CLOSE, () -> run.name() + " jumped as high as " + run.apexes()
                                + ", not " + free + " as a free hopper does");
                    }
                }
                checkCorrections(slowedOn);
                checkLag(ctx, server, connection, home);
            } finally {
                server.runOnServer(s -> putBack.run());
            }
        });
    }

    // From home, facing south over the flat test world, with forward held, and sprint and jump as asked: the pace once
    // settled, from the client's own places, the top of each jump above the ground, and every position packet the
    // client took meanwhile with each accept it sent back
    private static Run run(ClientGameTestContext ctx, TestDedicatedServerContext server,
                           TestDedicatedServerConnection connection, Vec3 home, String name, double share,
                           boolean jumps, boolean hop) {
        Runnable putBack = sendHome(server, connection, home, share, jumps);
        List<Double> apexes = new ArrayList<>();
        List<String> samples = new ArrayList<>();
        Vec3[] from = new Vec3[1];
        Vec3[] to = new Vec3[1];
        List<String> warnings;
        try {
            ready(ctx, server, connection, home, name, share);
            ctx.runOnClient(mc -> CorrectionProbe.clear());
            warnings = ClientKit.serverMoves(() -> {
                ctx.getInput().holdKey(options -> options.keyUp);
                ctx.getInput().holdKey(options -> options.keySprint);
                if (hop) {
                    ctx.getInput().holdKey(options -> options.keyJump);
                }
                try {
                    Vec3 last = ctx.computeOnClient(mc -> mc.player.position());
                    double top = 0.0;
                    boolean up = false;
                    for (int tick = 1; tick <= SETTLE_TICKS + RUN_TICKS; tick++) {
                        ctx.waitTick();
                        Vec3 now = ctx.computeOnClient(mc -> mc.player.position());
                        boolean ground = ctx.computeOnClient(mc -> mc.player.onGround());
                        boolean sprinting = ctx.computeOnClient(mc -> mc.player.isSprinting());
                        boolean blocked = ctx.computeOnClient(mc -> mc.player.horizontalCollision);
                        double height = now.y - home.y;
                        samples.add(String.format(Locale.ROOT, "%d:%.3f/%.4f%s", tick,
                                now.subtract(last).horizontalDistance() * TICKS_PER_SECOND, height, ground ? "G" : ""));
                        int at = tick;
                        check(!blocked, () -> "the client ran into something " + name + " on tick " + at + ": " + samples);
                        check(sprinting || tick <= SETTLE_TICKS, () -> "the client stopped sprinting " + name + " on tick "
                                + at + ": " + samples);
                        if (tick == SETTLE_TICKS) {
                            from[0] = now;
                        }
                        if (tick > SETTLE_TICKS) {
                            if (!ground) {
                                up = true;
                                top = Math.max(top, height);
                            } else if (up) {
                                apexes.add(top);
                                top = 0.0;
                                up = false;
                            }
                        }
                        last = now;
                    }
                    to[0] = last;
                } finally {
                    // A key left held would move the player on through the rest of the run
                    ctx.getInput().releaseKey(options -> options.keyUp);
                    ctx.getInput().releaseKey(options -> options.keySprint);
                    ctx.getInput().releaseKey(options -> options.keyJump);
                }
                ClientKit.waitOnClient(ctx, ClientKit.LONG_TIMEOUT, mc -> mc.player.onGround() && still(mc),
                        mc -> "the client is still moving " + mc.player.getDeltaMovement() + " after the run " + name);
            });
        } finally {
            server.runOnServer(s -> putBack.run());
        }
        ClientKit.LOGGER.info("The client's pace in m/s and height each tick {}, G on the ground: {}", name, samples);
        double pace = to[0].subtract(from[0]).horizontalDistance() / RUN_TICKS;
        check(pace > 0.1, () -> "the client went only " + pace + " blocks a tick " + name + ": " + samples);
        check(hop == !apexes.isEmpty(), () -> "the client jumped " + apexes.size() + " times " + name);
        List<CorrectionProbe.Taken> taken = ctx.computeOnClient(mc -> CorrectionProbe.taken());
        List<Integer> accepted = ctx.computeOnClient(mc -> CorrectionProbe.accepted());
        return new Run(name, pace, List.copyOf(apexes), taken, accepted, warnings, List.copyOf(samples));
    }

    // Back home with full food, as fast as the share leaves it, with the switch as asked; returns what puts the switch
    // back
    private static Runnable sendHome(TestDedicatedServerContext server, TestDedicatedServerConnection connection, Vec3 home,
                                     double share, boolean jumps) {
        SHARE[0] = share;
        return server.computeOnServer(s -> {
            ServerPlayer player = connection.getServerPlayer();
            // A sprint needs food, and hopping burns it
            player.getFoodData().setFoodLevel(20);
            player.teleportTo(player.level(), home.x, home.y, home.z, Set.of(), SOUTH, LEVEL, true);
            return ClientBridge.use(c -> c.slow.jumps = jumps);
        });
    }

    // Standing still at home facing south, slowed as the server says, with the teleport home taken
    private static void ready(ClientGameTestContext ctx, TestDedicatedServerContext server,
                              TestDedicatedServerConnection connection, Vec3 home, String name, double share) {
        // The teleport home is taken before the run, so it can't land in it
        ClientKit.waitOnServer(server, ClientKit.LONG_TIMEOUT, s -> ((HardcoreTeleportWaitAccessor)
                        connection.getServerPlayer().connection).yoltHardcoreAwaitingPositionFromClient() == null,
                s -> "the server still waits for the client to take the teleport home " + name);
        ClientKit.waitOnServer(server, ClientKit.LONG_TIMEOUT,
                s -> Math.abs(Slowdowns.applied(connection.getServerPlayer()) - share) < SAME,
                s -> "the server slows the player by " + Slowdowns.applied(connection.getServerPlayer()) + ", not "
                        + share + " " + name);
        ClientKit.waitOnClient(ctx, ClientKit.LONG_TIMEOUT, mc -> Math.abs(speed(mc) - baseSpeed(mc) * (1.0 - share)) < SAME
                        && mc.player.position().distanceTo(home) < AT_HOME && mc.player.onGround() && still(mc),
                mc -> "the client is at " + mc.player.position() + ", moving " + mc.player.getDeltaMovement()
                        + " at speed " + speed(mc) + ", not standing at " + home + " " + name);
        ctx.getInput().lookAt(SOUTH, LEVEL);
    }

    // How far the client went after it let go of every key, the corrections it took in all and after that, and its
    // pace each tick from then
    private record Stop(String name, double drift, int corrections, int afterStop, List<String> samples) {}

    /**
     * Hopping 40% slower with every position packet LAG_TICKS client ticks late, as on a connection with lag, or with
     * none: every key let go mid-jump, and how far the client goes from there. The numbers are logged. With lag no more
     * than one correction reaches the client once it has let go.
     */
    private static void checkLag(ClientGameTestContext ctx, TestDedicatedServerContext server,
                                 TestDedicatedServerConnection connection, Vec3 home) {
        List<Stop> stops = List.of(
                stop(ctx, server, connection, home, "hold on, lag 0", true, 0),
                stop(ctx, server, connection, home, "hold on, lag " + LAG_TICKS, true, LAG_TICKS),
                stop(ctx, server, connection, home, "hold off, lag " + LAG_TICKS, false, LAG_TICKS));
        for (Stop stop : stops) {
            ClientKit.LOGGER.info("Stop mid-jump {}: went {} blocks after letting go, {} corrections taken, {} of them after",
                    stop.name(), String.format(Locale.ROOT, "%.3f", stop.drift()), stop.corrections(), stop.afterStop());
        }
        // Only one correction is ever on its way, so at most one pushes the client on the old way once it has stopped.
        // With a correction for every move, 10 did here, and held it at the hold's pace for 11 ticks.
        Stop lagged = stops.get(1);
        check(lagged.afterStop() <= 1, () -> "with lag the client took " + lagged.afterStop()
                + " corrections after letting go: " + lagged.samples());
    }

    private static Stop stop(ClientGameTestContext ctx, TestDedicatedServerContext server,
                             TestDedicatedServerConnection connection, Vec3 home, String name, boolean jumps, int lag) {
        Runnable putBack = sendHome(server, connection, home, SLOWED, jumps);
        List<String> samples = new ArrayList<>();
        Vec3 from;
        Vec3 to;
        int before;
        try {
            ready(ctx, server, connection, home, name, SLOWED);
            ctx.runOnClient(mc -> {
                CorrectionProbe.clear();
                PositionDelay.set(lag);
            });
            ctx.getInput().holdKey(options -> options.keyUp);
            ctx.getInput().holdKey(options -> options.keySprint);
            ctx.getInput().holdKey(options -> options.keyJump);
            try {
                ctx.waitTicks(STOP_AT);
            } finally {
                ctx.getInput().releaseKey(options -> options.keyUp);
                ctx.getInput().releaseKey(options -> options.keySprint);
                ctx.getInput().releaseKey(options -> options.keyJump);
            }
            from = ctx.computeOnClient(mc -> mc.player.position());
            before = ctx.computeOnClient(mc -> CorrectionProbe.taken().size());
            Vec3 last = from;
            for (int tick = 1; tick <= STOP_FOLLOW; tick++) {
                ctx.waitTick();
                Vec3 now = ctx.computeOnClient(mc -> mc.player.position());
                boolean ground = ctx.computeOnClient(mc -> mc.player.onGround());
                samples.add(String.format(Locale.ROOT, "%d:%.3f%s", tick,
                        now.subtract(last).horizontalDistance() * TICKS_PER_SECOND, ground ? "G" : ""));
                last = now;
            }
            to = last;
        } finally {
            ctx.runOnClient(mc -> PositionDelay.set(0));
            ctx.waitTicks(2);
            server.runOnServer(s -> putBack.run());
        }
        int corrections = ctx.computeOnClient(mc -> CorrectionProbe.taken().size());
        ClientKit.LOGGER.info("The client's pace in m/s each tick after letting go mid-jump {}, G on the ground: {}", name,
                samples);
        return new Stop(name, to.subtract(from).horizontalDistance(), corrections, corrections - before,
                List.copyOf(samples));
    }

    // Every correction the client took kept its place and vertical speed exactly and only slowed it across the ground,
    // and the client answered each with an accept of its id, which the server dropped
    private static void checkCorrections(Run run) {
        ClientKit.LOGGER.info("Corrections the client took {}: {}", run.name(), run.taken().stream()
                .map(t -> String.format(Locale.ROOT, "tick %d %.3f->%.3f m/s across, %.4f->%.4f m/s up", t.tick(),
                        t.movementBefore().horizontalDistance() * TICKS_PER_SECOND,
                        t.movementAfter().horizontalDistance() * TICKS_PER_SECOND,
                        t.movementBefore().y * TICKS_PER_SECOND, t.movementAfter().y * TICKS_PER_SECOND)).toList());
        check(!run.taken().isEmpty(), () -> "the client took no correction " + run.name());
        for (CorrectionProbe.Taken correction : run.taken()) {
            check(correction.id() == CORRECTION_ID, () -> "the client took a teleport " + run.name() + ": " + correction);
            check(correction.placeAfter().equals(correction.placeBefore()), () -> "a correction moved the client "
                    + run.name() + ": " + correction);
            check(correction.movementAfter().y == correction.movementBefore().y, () -> "a correction changed the client's "
                    + "vertical speed " + run.name() + ": " + correction);
            check(correction.movementAfter().horizontalDistance() <= correction.movementBefore().horizontalDistance() + SAME,
                    () -> "a correction sped the client up " + run.name() + ": " + correction);
        }
        check(run.accepted().equals(Collections.nCopies(run.taken().size(), CORRECTION_ID)), () -> "the client answered "
                + run.taken().size() + " corrections " + run.name() + " with the accepts " + run.accepted());
    }

    private static boolean still(Minecraft mc) {
        return mc.player.getDeltaMovement().horizontalDistanceSqr() < STILL;
    }

    private static double speed(Minecraft mc) {
        return mc.player.getAttributeValue(Attributes.MOVEMENT_SPEED);
    }

    private static double baseSpeed(Minecraft mc) {
        return mc.player.getAttributeBaseValue(Attributes.MOVEMENT_SPEED);
    }
}
