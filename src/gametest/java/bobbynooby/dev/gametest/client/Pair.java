package bobbynooby.dev.gametest.client;

import bobbynooby.dev.core.Yolt;
import bobbynooby.dev.world.RandomSpawn;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.commands.arguments.EntityAnchorArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.UUIDUtil;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.UserWhiteListEntry;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Two real clients on one real server, for scripts/client-tests.sh --pair. Each client runs in a JVM and a game folder of
 * its own. The leader starts the server on a fixed local port, as every client test starts one, and the follower joins
 * it from the title screen, as a player would. They keep in step through files in a folder both can see: one side writes
 * a named step and the other waits for it. Every wait has a time limit, and a side that fails writes down why, so the
 * other fails at its next wait instead of waiting out its own limit.
 */
public final class Pair {
    static final String LEADER = "leader";
    static final String FOLLOWER = "follower";
    // The leader's first wait for the follower covers the follower's Gradle run and its client starting up
    static final Duration JOIN = Duration.ofMinutes(5);
    // A wait for the other side's step is longer than a wait for what this client sees, so the side that is stuck is
    // the first to fail, with its own reason
    static final Duration STEP = Duration.ofMinutes(3);
    static final Duration WAIT = Duration.ofMinutes(1);
    // The script writes this when one side's run ends badly, so the other stops too
    private static final String ABORT = "abort";
    private static final String FAILED = "failed";
    // How many columns on from the asked-for one a placement looks for ground
    private static final int PLACE_TRIES = 8;
    private static final int GRAVE_SEARCH = 3;
    private static final int SETTLE_TICKS = 10;

    // Set by the pair tasks in build.gradle; with no role this JVM is a single-client run
    private static final String ROLE = System.getProperty("yolt.pair.role");
    private static final String STEPS = System.getProperty("yolt.pair.steps", "");
    private static final int PORT = Integer.getInteger("yolt.pair.port", 0);

    private static boolean started;

    private Pair() {}

    /**
     * True when this pair test runs here. A single-client run steps past it, unless its filter names it, since then the
     * run would pass having checked nothing.
     */
    static boolean runs(ClientGameTestContext ctx, Class<?> test) {
        if (ROLE == null) {
            if (!ClientTests.filtered()) {
                Yolt.LOGGER.info("Skipping {}: it needs two clients, from scripts/client-tests.sh --pair", test.getSimpleName());
                return false;
            }
            // A filter that leaves it out says so itself
            if (ClientTests.selected(test)) {
                throw new AssertionError(test.getSimpleName() + " needs two clients: run it with scripts/client-tests.sh --pair");
            }
            return false;
        }
        if (!ClientTests.selected(test)) {
            return false;
        }
        if (!started) {
            String self = ctx.computeOnClient(mc -> mc.getGameProfile().name());
            if (!self.equals(name(ROLE))) {
                throw new AssertionError("the " + ROLE + "'s client plays as " + self + ", not " + name(ROLE));
            }
            if (PORT == 0) {
                throw new AssertionError("no yolt.pair.port: start the pair run with scripts/client-tests.sh --pair");
            }
            started = true;
            // The script starts the follower once it sees this
            signal("started", self);
        }
        return true;
    }

    static boolean leads() {
        return LEADER.equals(ROLE);
    }

    static String leaderName() {
        return name(LEADER);
    }

    static String followerName() {
        return name(FOLLOWER);
    }

    // The server is in offline mode, as Fabric's test server is, so a player's id comes from their name
    static UUID id(String name) {
        return UUIDUtil.createOfflinePlayerUUID(name);
    }

    private static String name(String role) {
        String name = System.getProperty("yolt.pair." + role);
        if (name == null) {
            throw new AssertionError("no player name for the " + role + ": start the pair run with scripts/client-tests.sh --pair");
        }
        return name;
    }

    private static String other() {
        return leads() ? FOLLOWER : LEADER;
    }

    /** Runs this client's side of a scenario. A failure is written down for the other side before it is thrown. */
    static void side(Runnable leader, Runnable follower) {
        try {
            (leads() ? leader : follower).run();
        } catch (RuntimeException | Error e) {
            if (!Files.exists(step(ROLE, FAILED))) {
                write(ROLE, FAILED, String.valueOf(e.getMessage()));
            }
            throw e;
        }
    }

    // ---- Steps ----

    static void signal(String step) {
        signal(step, "");
    }

    /** Tells the other side this step is done, with a value it can read. A step is only ever written once. */
    static void signal(String step, String value) {
        if (Files.exists(step(ROLE, step))) {
            throw new IllegalStateException("the " + ROLE + " wrote step \"" + step + "\" twice");
        }
        write(ROLE, step, value);
        Yolt.LOGGER.info("Pair: the {} is at step {}", ROLE, step);
    }

    static String await(ClientGameTestContext ctx, String step) {
        return await(ctx, step, STEP);
    }

    /** Waits for the other side's step and returns its value. The game keeps ticking, and the leader's server with it. */
    static String await(ClientGameTestContext ctx, String step, Duration timeout) {
        Path file = step(other(), step);
        long end = System.nanoTime() + timeout.toNanos();
        while (!Files.exists(file)) {
            checkOther();
            if (System.nanoTime() > end) {
                throw failed("waited " + timeout.toSeconds() + " s for the " + other() + "'s step \"" + step + "\"");
            }
            ctx.waitTick();
        }
        Yolt.LOGGER.info("Pair: the {} saw the {} reach step {}", ROLE, other(), step);
        return read(file);
    }

    /**
     * Waits until this client shows what the other side caused, by the clock rather than by ticks: the two clients tick
     * at their own pace, and the server at the leader's.
     */
    static void waitFor(ClientGameTestContext ctx, Duration timeout, Predicate<Minecraft> condition,
                        Function<Minecraft, String> failure) {
        repeat(ctx, timeout, () -> ctx.computeOnClient(condition::test), () -> ctx.computeOnClient(failure::apply));
    }

    /**
     * The same for something this client does on its way, such as aiming and swinging: the action runs once a tick, on
     * the test thread, until it says it is done.
     */
    static void repeat(ClientGameTestContext ctx, Duration timeout, BooleanSupplier action, Supplier<String> failure) {
        long end = System.nanoTime() + timeout.toNanos();
        while (!action.getAsBoolean()) {
            checkOther();
            if (System.nanoTime() > end) {
                String why;
                // Reading what was wrong can fail too, and the timeout is still what to report
                try {
                    why = failure.get();
                } catch (RuntimeException | Error e) {
                    why = "(reading why failed: " + e + ")";
                }
                throw failed("waited " + timeout.toSeconds() + " s: " + why);
            }
            ctx.waitTick();
        }
    }

    // The other side failed, or the script stopped the run
    private static void checkOther() {
        Path theirs = step(other(), FAILED);
        if (Files.exists(theirs)) {
            throw new AssertionError("the " + other() + " failed: " + read(theirs));
        }
        Path abort = Path.of(STEPS, ABORT);
        if (Files.exists(abort)) {
            throw new AssertionError("the pair run was stopped: " + read(abort));
        }
    }

    private static AssertionError failed(String why) {
        AssertionError error = new AssertionError("the " + ROLE + " " + why);
        write(ROLE, FAILED, error.getMessage());
        return error;
    }

    private static Path step(String role, String step) {
        if (STEPS.isBlank()) {
            throw new AssertionError("no yolt.pair.steps folder: start the pair run with scripts/client-tests.sh --pair");
        }
        return Path.of(STEPS, role + "." + step);
    }

    // Written whole and then moved into place, so the other side never reads half a step
    private static void write(String role, String step, String value) {
        Path file = step(role, step);
        Path partial = file.resolveSibling(file.getFileName() + ".partial");
        try {
            Files.writeString(partial, value);
            Files.move(partial, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    // ---- Server and joins ----

    /**
     * The leader's side of a scenario: its server, open to the follower on the pair's port. The body runs once both
     * clients are in, and the server only stops once the follower has left again.
     */
    static void serve(ClientGameTestContext ctx, String scenario,
                      BiConsumer<TestDedicatedServerContext, TestDedicatedServerConnection> body) {
        serve(ctx, scenario, server -> {}, body);
    }

    // beforeJoin runs once the server is up and before either client joins, for settings that count at a join
    static void serve(ClientGameTestContext ctx, String scenario, Consumer<TestDedicatedServerContext> beforeJoin,
                      BiConsumer<TestDedicatedServerContext, TestDedicatedServerConnection> body) {
        Properties properties = new Properties();
        // Only this machine can reach it
        properties.setProperty("server-ip", "127.0.0.1");
        properties.setProperty("server-port", String.valueOf(PORT));
        // Fabric's test server has a single slot
        properties.setProperty("max-players", "4");
        // The leader leaves in some scenarios, and an empty server would stop ticking
        properties.setProperty("pause-when-empty-seconds", "0");
        try (TestDedicatedServerContext server = ctx.worldBuilder().createServer(properties)) {
            // Fabric lets only its own client past the whitelist
            server.runOnServer(s -> s.getPlayerList().getWhiteList()
                    .add(new UserWhiteListEntry(new NameAndId(id(followerName()), followerName()))));
            beforeJoin.accept(server);
            boolean done = false;
            try {
                // Not closed by a try: a scenario can leave and come back another way, and closing a connection the
                // client has left throws
                TestDedicatedServerConnection connection = server.connect();
                connection.waitForChunksRender();
                ctx.runOnClient(mc -> mc.gui.toastManager().clear());
                signal(scenario + ".server", address());
                await(ctx, scenario + ".joined", JOIN);
                ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT,
                        s -> s.getPlayerList().getPlayer(id(followerName())) != null,
                        s -> "the server has no " + followerName() + " though the follower says it joined");
                body.accept(server, connection);
                done = true;
            } finally {
                List<Runnable> steps = new ArrayList<>();
                // Only after a clean run: a follower that failed may never come to leave
                if (done) {
                    steps.add(() -> await(ctx, scenario + ".left"));
                }
                steps.add(() -> leave(ctx));
                ClientTests.runAll(steps);
            }
        }
    }

    /** The follower's side: joins the leader's server once it is up, runs the body, and leaves again. */
    static void visit(ClientGameTestContext ctx, String scenario, Runnable body) {
        String address = await(ctx, scenario + ".server", JOIN);
        try {
            join(ctx, address);
            signal(scenario + ".joined");
            body.run();
        } finally {
            leave(ctx);
        }
        signal(scenario + ".left");
    }

    static String address() {
        return "127.0.0.1:" + PORT;
    }

    // From the title screen, as a player joins, rather than through Fabric's connect, which only reaches its own server
    static void join(ClientGameTestContext ctx, String address) {
        ctx.setScreen(TitleScreen::new);
        ctx.runOnClient(mc -> ConnectScreen.startConnecting(mc.gui.screen(), mc, ServerAddress.parseString(address),
                new ServerData("Pair", address, ServerData.Type.OTHER), false, null));
        waitFor(ctx, WAIT, mc -> mc.player != null && mc.level != null && mc.gui.screen() == null,
                mc -> "the client never got into the world at " + address + ": it is on " + screenName(mc));
        // Join toasts (offline chat warning, social tutorial) would cover the top right of every screenshot
        ctx.runOnClient(mc -> mc.gui.toastManager().clear());
    }

    // As Fabric's own close does it, and back to the title screen, where every client test has to end
    static void leave(ClientGameTestContext ctx) {
        if (ctx.computeOnClient(mc -> mc.level != null)) {
            ctx.runOnClient(mc -> {
                mc.level.disconnect(Component.literal("Disconnecting"));
                mc.disconnectWithSavingScreen();
            });
            ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT, mc -> mc.level == null,
                    mc -> "the client is still in its world, on " + screenName(mc));
        }
        ctx.setScreen(TitleScreen::new);
    }

    /** A pair player on the leader's server, looked up each time, since a player who leaves and comes back is new. */
    static ServerPlayer player(MinecraftServer server, String name) {
        ServerPlayer player = server.getPlayerList().getPlayer(id(name));
        if (player == null) {
            throw new AssertionError("the server has no " + name);
        }
        return player;
    }

    /**
     * Server-side setup a player's hands would be slow at: the follower is put on the ground a number of blocks in front
     * of the leader, and the two face each other. Returns where the follower now stands.
     */
    static BlockPos place(TestDedicatedServerContext server, int blocks) {
        return server.computeOnServer(s -> {
            ServerPlayer leader = player(s, leaderName());
            ServerPlayer follower = player(s, followerName());
            ServerLevel level = leader.level();
            Direction facing = leader.getDirection();
            // The first column with room to stand, in case that one is water or a tree
            for (int step = 0; step < PLACE_TRIES; step++) {
                BlockPos column = leader.blockPosition().relative(facing, blocks + step);
                BlockPos spot = RandomSpawn.spotAt(level, column.getX(), column.getZ());
                if (spot != null) {
                    Vec3 at = Vec3.atBottomCenterOf(spot);
                    follower.teleportTo(level, at.x, at.y, at.z, Set.of(), follower.getYRot(), follower.getXRot(), true);
                    follower.lookAt(EntityAnchorArgument.Anchor.EYES, leader.getEyePosition());
                    leader.lookAt(EntityAnchorArgument.Anchor.EYES, follower.getEyePosition());
                    return spot;
                }
            }
            throw new AssertionError("nowhere to stand " + blocks + " blocks " + facing + " of the leader");
        });
    }

    /** A spot as a step carries it, written by BlockPos.toShortString. */
    static BlockPos spot(String value) {
        String[] parts = value.split(", ");
        return new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
    }

    /**
     * As Fabric's waitForChunksRender, which only works for its own connection: every chunk in this client's view has
     * come and every section is built, so a screenshot after a move shows the world rather than the sky.
     */
    static void waitForChunks(ClientGameTestContext ctx) {
        waitFor(ctx, WAIT, mc -> chunksLoaded(mc) && mc.levelRenderer.hasRenderedAllSections(),
                mc -> "the client's world around " + mc.player.blockPosition().toShortString() + " never finished loading");
    }

    private static boolean chunksLoaded(Minecraft mc) {
        int radius = mc.options.getEffectiveRenderDistance();
        ChunkPos center = mc.player.chunkPosition();
        for (int x = center.x() - radius; x <= center.x() + radius; x++) {
            for (int z = center.z() - radius; z <= center.z() + radius; z++) {
                if (mc.level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) == null) {
                    return false;
                }
            }
        }
        return true;
    }

    static void lookAt(ClientGameTestContext ctx, UUID entity) {
        Vec3 target = ctx.computeOnClient(mc -> {
            Entity found = mc.level.getEntity(entity);
            if (found == null) {
                throw new AssertionError("the client has no entity " + entity + " to look at");
            }
            return found.getBoundingBox().getCenter();
        });
        lookAt(ctx, target);
    }

    static void lookAt(ClientGameTestContext ctx, BlockPos block) {
        lookAt(ctx, Vec3.atCenterOf(block));
    }

    // Turns the camera the way the mouse would
    static void lookAt(ClientGameTestContext ctx, Vec3 target) {
        float[] angles = ctx.computeOnClient(mc -> {
            Vec3 to = target.subtract(mc.player.getEyePosition());
            double flat = Math.sqrt(to.x * to.x + to.z * to.z);
            return new float[] {(float) Math.toDegrees(Math.atan2(to.z, to.x)) - 90.0F,
                    (float) -Math.toDegrees(Math.atan2(to.y, flat))};
        });
        ctx.getInput().lookAt(angles[0], angles[1]);
    }

    /**
     * Waits until this client has had the entity for a few ticks of its own. A player that has only just come into view
     * can be missing from the next frame, which a screenshot would show.
     */
    static void waitUntilSettled(ClientGameTestContext ctx, UUID entity) {
        waitFor(ctx, WAIT, mc -> mc.level.getEntity(entity) != null && mc.level.getEntity(entity).tickCount >= SETTLE_TICKS,
                mc -> mc.level.getEntity(entity) == null ? "the client has no entity " + entity
                        : "the client's entity " + entity + " is still new: " + mc.level.getEntity(entity).tickCount + " ticks");
    }

    /** A grave head on this client in the few blocks around where someone died: a grave goes on the spot or close by. */
    static BlockPos findGrave(ClientGameTestContext ctx, Vec3 died) {
        BlockPos middle = BlockPos.containing(died);
        BlockPos[] found = new BlockPos[1];
        waitFor(ctx, WAIT, mc -> {
            for (BlockPos pos : BlockPos.betweenClosed(middle.offset(-GRAVE_SEARCH, -GRAVE_SEARCH, -GRAVE_SEARCH),
                    middle.offset(GRAVE_SEARCH, GRAVE_SEARCH, GRAVE_SEARCH))) {
                if (mc.level.getBlockState(pos).is(Blocks.PLAYER_HEAD)) {
                    found[0] = pos.immutable();
                    return true;
                }
            }
            return false;
        }, mc -> "the client sees no grave head within " + GRAVE_SEARCH + " blocks of " + middle.toShortString());
        return found[0];
    }

    /** Whether this client stands in the column the server put it in. */
    static boolean standsAt(Minecraft mc, BlockPos spot) {
        return mc.player.blockPosition().getX() == spot.getX() && mc.player.blockPosition().getZ() == spot.getZ();
    }

    /** Named for the scenario and this client's player, so both clients' shots can sit in one folder. */
    static void screenshot(ClientGameTestContext ctx, String name) {
        ClientTests.screenshot(ctx, "pair-" + name + "-" + (leads() ? "a" : "b"));
    }

    static String screenName(Minecraft mc) {
        Screen screen = mc.gui.screen();
        return screen == null ? "no screen" : screen.getClass().getSimpleName();
    }
}
