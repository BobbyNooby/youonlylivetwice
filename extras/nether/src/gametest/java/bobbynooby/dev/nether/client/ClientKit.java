package bobbynooby.dev.nether.client;

import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.PortalShape;
import net.minecraft.world.phys.Vec3;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.core.LogEvent;
import org.apache.logging.log4j.core.Logger;
import org.apache.logging.log4j.core.appender.AbstractAppender;
import org.apache.logging.log4j.core.config.LoggerConfig;
import org.apache.logging.log4j.core.config.Property;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * What the mod's client tests share: a real dedicated server in the client's process with the client joined to it, the
 * walk through a Nether portal both tests make, and screenshots. Nothing here comes from You Only Live Twice, which
 * isn't loaded.
 */
final class ClientKit {
    // A survival player waits 80 ticks in a portal, then the Nether around the exit is made
    static final int LONG_TIMEOUT = 600;
    // The name the mod logs under, which TinyMod gives it
    private static final String MOD_LOGGER = "YOLT Nether";
    // Where the portal stands in the Overworld: far enough out that vanilla's 8:1 would lead hundreds of blocks away, and
    // X and Z apart, so a swapped pair shows. The floor is high in the air, so no terrain is in the way.
    private static final int PORTAL_X = 800;
    private static final int PORTAL_Z = 1600;
    private static final int FLOOR_Y = 200;
    // A portal made in the Nether goes on the nearest good spot up to 16 blocks from the X and Z the trip asks for, and
    // the player steps out of it up to 2 blocks further
    private static final double ARRIVAL_RANGE = 18;
    // Long enough to walk the 2 blocks into the portal, after which the wall behind it holds the player inside
    private static final int WALK_TICKS = 30;

    // Not the mod's own logger, whose lines a test reads
    static final org.slf4j.Logger LOGGER = LoggerFactory.getLogger("YOLT Nether client tests");

    private ClientKit() {}

    /**
     * The server runs inside the client process, but it is a real dedicated server, with this mod and nothing of YOLT's.
     * The client joins once the server is up.
     */
    static void withServer(ClientGameTestContext ctx, BiConsumer<TestDedicatedServerContext, TestDedicatedServerConnection> body) {
        try (TestDedicatedServerContext server = ctx.worldBuilder().createServer()) {
            try (TestDedicatedServerConnection connection = server.connect()) {
                connection.waitForChunksRender();
                ctx.runOnClient(mc -> mc.gui.toastManager().clear());
                body.accept(server, connection);
            }
        }
    }

    /**
     * The trip both tests make. A lit portal stands on a floor high above the Overworld at X 800, Z 1600, with a wall
     * right behind its opening. The player is put on the floor two blocks in front of it, facing it, and the client
     * walks in, as a player holding the forward key does, until the wall stops it inside the portal. The player then
     * waits there as long as the server says, and the trip lands in the Nether at the same X and Z, where vanilla's
     * 8:1 would land at X 100, Z 200. The shot, of the client in the Nether with the debug screen showing where, is
     * named with the prefix.
     */
    static void walkThroughPortal(ClientGameTestContext ctx, TestServerContext server, TestServerConnection connection,
                                  String shot) {
        Vec3 start = new Vec3(PORTAL_X + 1.0, FLOOR_Y + 1, PORTAL_Z - 1.5);
        server.runOnServer(s -> {
            ServerLevel overworld = s.overworld();
            buildPortal(overworld);
            ServerPlayer player = connection.getServerPlayer();
            player.teleportTo(overworld, start.x, start.y, start.z, Set.of(), 0, 0, true);
        });
        waitOnClient(ctx, LONG_TIMEOUT, mc -> mc.level.dimension() == Level.OVERWORLD && mc.player.position().equals(start),
                mc -> "the client is at " + mc.player.position() + " in " + mc.level.dimension().identifier()
                        + ", not in front of the portal at " + start);
        connection.waitForChunksRender();
        // Yaw 0 faces south, into the portal
        ctx.getInput().lookAt(0, 0);
        ctx.getInput().holdKeyFor(options -> options.keyUp, WALK_TICKS);

        waitOnServer(server, LONG_TIMEOUT, s -> connection.getServerPlayer().level().dimension() == Level.NETHER,
                s -> "the player is still in " + connection.getServerPlayer().level().dimension().identifier() + " at "
                        + connection.getServerPlayer().position());
        waitOnClient(ctx, LONG_TIMEOUT, mc -> mc.level.dimension() == Level.NETHER && mc.gui.screen() == null,
                mc -> "the client is in " + mc.level.dimension().identifier() + " with " + mc.gui.screen() + " open");
        connection.waitForClientboundPackets();
        Vec3 onServer = server.computeOnServer(s -> connection.getServerPlayer().position());
        Vec3 onClient = ctx.computeOnClient(mc -> mc.player.position());
        LOGGER.info("The trip from {} landed in the Nether at {} on the server and {} on the client", start, onServer, onClient);
        check(near(onServer), () -> "the trip landed at " + onServer + " in the Nether, not near X " + PORTAL_X + ", Z " + PORTAL_Z);
        check(near(onClient), () -> "the client is at " + onClient + " in the Nether, not near X " + PORTAL_X + ", Z " + PORTAL_Z);

        connection.waitForChunksRender();
        ctx.runOnClient(mc -> mc.debugEntries.setOverlayVisible(true));
        try {
            screenshot(ctx, shot);
        } finally {
            ctx.runOnClient(mc -> mc.debugEntries.setOverlayVisible(false));
        }
    }

    private static boolean near(Vec3 position) {
        return Math.abs(position.x - PORTAL_X) <= ARRIVAL_RANGE && Math.abs(position.z - PORTAL_Z) <= ARRIVAL_RANGE;
    }

    // The floor, the frame and the wall go up first, and the portal is lit last, as fire in the frame lights it
    private static void buildPortal(ServerLevel level) {
        BlockState stone = Blocks.STONE.defaultBlockState();
        BlockState obsidian = Blocks.OBSIDIAN.defaultBlockState();
        // The floor, from 4 blocks in front of the portal to the wall behind it
        for (int x = PORTAL_X - 3; x <= PORTAL_X + 4; x++) {
            for (int z = PORTAL_Z - 4; z <= PORTAL_Z + 1; z++) {
                level.setBlock(new BlockPos(x, FLOOR_Y, z), stone, Block.UPDATE_CLIENTS);
            }
        }
        // The frame, 4 wide and 5 high round an opening 2 wide and 3 high
        for (int x = PORTAL_X - 1; x <= PORTAL_X + 2; x++) {
            for (int y = FLOOR_Y; y <= FLOOR_Y + 4; y++) {
                boolean opening = x >= PORTAL_X && x <= PORTAL_X + 1 && y > FLOOR_Y && y < FLOOR_Y + 4;
                if (!opening) {
                    level.setBlock(new BlockPos(x, y, PORTAL_Z), obsidian, Block.UPDATE_CLIENTS);
                }
            }
        }
        for (int x = PORTAL_X; x <= PORTAL_X + 1; x++) {
            for (int y = FLOOR_Y + 1; y < FLOOR_Y + 4; y++) {
                level.setBlock(new BlockPos(x, y, PORTAL_Z + 1), stone, Block.UPDATE_CLIENTS);
            }
        }
        PortalShape.findEmptyPortalShape(level, new BlockPos(PORTAL_X, FLOOR_Y + 1, PORTAL_Z), Direction.Axis.X)
                .orElseThrow(() -> new AssertionError("the frame at X " + PORTAL_X + ", Z " + PORTAL_Z + " can't be lit"))
                .createPortalBlocks(level);
        check(level.getBlockState(new BlockPos(PORTAL_X, FLOOR_Y + 1, PORTAL_Z)).is(Blocks.NETHER_PORTAL),
                () -> "the portal at X " + PORTAL_X + ", Z " + PORTAL_Z + " didn't light");
    }

    static void screenshot(ClientGameTestContext ctx, String name) {
        ctx.runOnClient(mc -> mc.gui.toastManager().clear());
        // No counter prefix, so each file keeps its plain name from run to run
        ctx.takeScreenshot(TestScreenshotOptions.of(name).disableCounterPrefix());
    }

    /** Each line the mod's own logger logs while the task runs, which on a world's start is the server thread's. */
    static List<String> logged(Runnable task) {
        LoggerConfig config = ((Logger) LogManager.getLogger(MOD_LOGGER)).get();
        List<String> lines = new CopyOnWriteArrayList<>();
        // The appender joins the config the logger already uses, which other loggers may use too, so it keeps the
        // mod's lines only
        AbstractAppender appender = new AbstractAppender("yolt-nether-client-test", null, null, false, Property.EMPTY_ARRAY) {
            @Override
            public void append(LogEvent event) {
                if (MOD_LOGGER.equals(event.getLoggerName())) {
                    lines.add(event.getMessage().getFormattedMessage());
                }
            }
        };
        appender.start();
        config.addAppender(appender, null, null);
        try {
            task.run();
        } finally {
            config.removeAppender(appender.getName());
            appender.stop();
        }
        return List.copyOf(lines);
    }

    static void check(boolean condition, Supplier<String> failure) {
        if (!condition) {
            throw new AssertionError(failure.get());
        }
    }

    // Like waitFor, but a timeout says what was wrong at the end, read on the server
    static void waitOnServer(TestServerContext server, int timeout, Predicate<MinecraftServer> condition,
                             Function<MinecraftServer, String> failure) {
        try {
            server.waitFor(condition, timeout);
        } catch (AssertionError e) {
            throw explained(e, () -> server.computeOnServer(failure::apply));
        }
    }

    static void waitOnClient(ClientGameTestContext ctx, int timeout, Predicate<Minecraft> condition,
                             Function<Minecraft, String> failure) {
        try {
            ctx.waitFor(condition, timeout);
        } catch (AssertionError e) {
            throw explained(e, () -> ctx.computeOnClient(failure::apply));
        }
    }

    // Reading what was wrong can fail too, say when the player it reads has gone. The wait's own failure is kept.
    private static AssertionError explained(AssertionError failed, Supplier<String> message) {
        try {
            return new AssertionError(message.get(), failed);
        } catch (RuntimeException | Error e) {
            failed.addSuppressed(e);
            return failed;
        }
    }

    /**
     * Runs every step even when one fails, so one broken clean-up step can't leave the rest undone for the tests after
     * it in this JVM. The first failure is thrown at the end, with any later ones attached.
     */
    static void runAll(List<Runnable> steps) {
        Throwable first = null;
        for (Runnable step : steps) {
            try {
                step.run();
            } catch (RuntimeException | Error e) {
                LOGGER.error("A client test step failed", e);
                if (first == null) {
                    first = e;
                } else {
                    first.addSuppressed(e);
                }
            }
        }
        if (first instanceof RuntimeException e) {
            throw e;
        }
        if (first instanceof Error e) {
            throw e;
        }
    }
}
