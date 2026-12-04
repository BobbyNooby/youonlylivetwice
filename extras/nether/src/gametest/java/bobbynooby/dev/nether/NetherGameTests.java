package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.SettingsFile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.NetherPortalBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.lang.reflect.RecordComponent;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The mod on its own, with You Only Live Twice nowhere on the server: its own config file, its own command, and the
 * scale and portal search it changes. YOLT's GameTests cover the same rule hosted inside YOLT.
 * <p>
 * Each test swaps its settings in and puts them back within the same tick, and so does each test that writes the file,
 * so no other test ever sees them.
 */
public class NetherGameTests {
    @GameTest
    public void standaloneWritesAndReadsItsOwnFile(GameTestHelper helper) {
        helper.assertFalse(YoltNether.hosted(), "the mod is hosted, but nothing here hosts it");
        Path file = YoltNether.configFile();
        helper.assertTrue(Files.isRegularFile(file), "no " + file + " after the server started");
        SettingsFile.Result<NetherSettings> read = NetherConfig.load(file, NetherSettings.DEFAULTS);
        helper.assertFalse(read.failed(), "the file can't be read: " + read.notes());
        helper.assertValueEqual(read.settings(), YoltNether.settings(), "the settings in use");
        helper.assertTrue(helper.getLevel().getServer().getCommands().getDispatcher().getRoot().getChild("yolt-nether") != null,
                "no /yolt-nether on its own");
        helper.succeed();
    }

    // A refused value keeps the one in use
    @GameTest
    public void reloadReadsTheFile(GameTestHelper helper) {
        NetherSettings before = YoltNether.swapForTesting(NetherSettings.DEFAULTS);
        Path file = YoltNether.configFile();
        String original = read(file);
        try {
            write(file, "{\"enabled\": \"yes\"}");
            SettingsFile.Result<NetherSettings> kept = YoltNether.reload();
            helper.assertFalse(kept.failed(), "the reload failed: " + kept.notes());
            helper.assertValueEqual(YoltNether.settings(), NetherSettings.DEFAULTS, "the settings after a refused value");
            helper.assertTrue(kept.notes().contains("enabled must be true or false, kept true"), "notes: " + kept.notes());

            write(file, "{\"enabled\": false}");
            SettingsFile.Result<NetherSettings> off = YoltNether.reload();
            helper.assertFalse(off.failed(), "the reload failed: " + off.notes());
            helper.assertValueEqual(YoltNether.settings(), new NetherSettings(false), "the settings after the reload");
        } finally {
            write(file, original);
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // Through the server's own dispatcher, as an op typing it would
    @GameTest
    public void theCommandShowsAndReloads(GameTestHelper helper) {
        NetherSettings before = YoltNether.swapForTesting(NetherSettings.DEFAULTS);
        Path file = YoltNether.configFile();
        String original = read(file);
        try {
            List<String> said = new ArrayList<>();
            CommandSourceStack source = source(helper.getLevel().getServer(), said);
            helper.assertValueEqual(run(helper, source, "yolt-nether"), 1, "/yolt-nether");
            helper.assertTrue(said.contains("The Nether is 1:1 with the Overworld: no fast travel"), "it said " + said);

            said.clear();
            write(file, NetherConfig.json(new NetherSettings(false)));
            helper.assertValueEqual(run(helper, source, "yolt-nether reload"), 1, "/yolt-nether reload");
            helper.assertTrue(said.contains("Reloaded yolt-nether.json. The 1:1 Nether is off: vanilla's 8:1"),
                    "it said " + said);
        } finally {
            write(file, original);
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // The same source with the permissions the server gives a player who isn't an op. The file that would turn the mod
    // off proves the refused reload read nothing, and the op's reload of it proves it would have.
    @GameTest
    public void theCommandIsForOpsOnly(GameTestHelper helper) {
        NetherSettings before = YoltNether.swapForTesting(NetherSettings.DEFAULTS);
        Path file = YoltNether.configFile();
        String original = read(file);
        try {
            List<String> said = new ArrayList<>();
            CommandSourceStack op = source(helper.getLevel().getServer(), said);
            CommandSourceStack player = op.withPermission(LevelBasedPermissionSet.forLevel(PermissionLevel.ALL));
            refused(helper, player, "yolt-nether");
            String off = NetherConfig.json(new NetherSettings(false));
            write(file, off);
            refused(helper, player, "yolt-nether reload");
            helper.assertTrue(said.isEmpty(), "it said " + said);
            helper.assertValueEqual(YoltNether.settings(), NetherSettings.DEFAULTS, "the settings after a refused reload");
            helper.assertValueEqual(read(file), off, "the file after a refused reload");

            helper.assertValueEqual(run(helper, op, "yolt-nether"), 1, "/yolt-nether as an op");
            helper.assertValueEqual(run(helper, op, "yolt-nether reload"), 1, "/yolt-nether reload as an op");
            helper.assertFalse(YoltNether.settings().enabled(), "still on after an op reloaded a file that turns it off");
        } finally {
            write(file, original);
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    @GameTest
    public void netherScaleOneWhenOn(GameTestHelper helper) {
        NetherSettings before = YoltNether.swapForTesting(new NetherSettings(true));
        try {
            helper.assertValueEqual(nether(helper).dimensionType().coordinateScale(), 1.0, "nether coordinate scale");
        } finally {
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    @GameTest
    public void netherScaleVanillaWhenOff(GameTestHelper helper) {
        NetherSettings before = YoltNether.swapForTesting(new NetherSettings(false));
        try {
            helper.assertValueEqual(nether(helper).dimensionType().coordinateScale(), 8.0, "nether coordinate scale");
        } finally {
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // At 1:1 the Overworld side looks for a portal to link to only 16 blocks around the exit, not vanilla's 128. Two
    // lone portal blocks well above the test, out of the way of other tests: one 8 blocks from the first search, one
    // 40 from the second. A new portal block reaches the search a task later, so the checks wait for both. The settings
    // are swapped and put back inside the one tick that runs the checks.
    @GameTest(maxTicks = 40)
    public void portalSearchIsNarrowAtOneToOne(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos near = helper.absolutePos(BlockPos.ZERO).above(40);
        BlockPos far = near.east(60);
        BlockPos nearSearch = near.east(8);
        BlockPos farSearch = near.east(100);
        BlockState portal = Blocks.NETHER_PORTAL.defaultBlockState().setValue(NetherPortalBlock.AXIS, Direction.Axis.X);
        AtomicBoolean cleaned = new AtomicBoolean();
        Runnable cleanUp = () -> {
            if (cleaned.compareAndSet(false, true)) {
                level.setBlock(near, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
                level.setBlock(far, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        };
        helper.runBeforeTestEnd(cleanUp);
        // No neighbour updates, so the frameless portal blocks stay
        level.setBlock(near, portal, Block.UPDATE_CLIENTS);
        level.setBlock(far, portal, Block.UPDATE_CLIENTS);
        helper.succeedWhen(() -> {
            helper.assertTrue(level.getPoiManager().existsAtPosition(PoiTypes.NETHER_PORTAL, near)
                    && level.getPoiManager().existsAtPosition(PoiTypes.NETHER_PORTAL, far), "the portals are not registered yet");
            NetherSettings before = YoltNether.swapForTesting(new NetherSettings(true));
            try {
                helper.assertValueEqual(findPortal(level, nearSearch), Optional.of(near), "1:1, a portal 8 blocks off");
                helper.assertFalse(findPortal(level, farSearch).equals(Optional.of(far)), "1:1 found a portal 40 blocks off");

                YoltNether.swapForTesting(new NetherSettings(false));
                helper.assertValueEqual(findPortal(level, farSearch), Optional.of(far), "vanilla scale, a portal 40 blocks off");
            } finally {
                YoltNether.swapForTesting(before);
            }
            cleanUp.run();
        });
    }

    // What a portal trip multiplies the position by, from the Overworld to the Nether. A real trip would build a portal in
    // the Nether, which the shared world would keep, so this is the scale vanilla's portal asks for: a portal at x 8000
    // leads to 8000 at 1:1, and to 1000 with the mod off. The client tests make a real trip.
    @GameTest
    public void portalTripLandsAtTheSameCoordinatesAtOneToOne(GameTestHelper helper) {
        DimensionType overworld = helper.getLevel().getServer().overworld().dimensionType();
        DimensionType nether = nether(helper).dimensionType();
        NetherSettings before = YoltNether.swapForTesting(new NetherSettings(true));
        try {
            helper.assertValueEqual(8000 * DimensionType.getTeleportationScale(overworld, nether), 8000.0, "the Nether x at 1:1");
            helper.assertValueEqual(8000 * DimensionType.getTeleportationScale(nether, overworld), 8000.0, "the way back at 1:1");
            YoltNether.swapForTesting(new NetherSettings(false));
            helper.assertValueEqual(8000 * DimensionType.getTeleportationScale(overworld, nether), 1000.0, "the Nether x at vanilla scale");
        } finally {
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // A modded dimension's own scale gives way too: a copy of the Nether's type with a scale of 4
    @GameTest
    public void moddedDimensionTypeScaleIsOne(GameTestHelper helper) throws ReflectiveOperationException {
        DimensionType modded = withScale(nether(helper).dimensionType(), 4.0);
        NetherSettings before = YoltNether.swapForTesting(new NetherSettings(true));
        try {
            helper.assertValueEqual(modded.coordinateScale(), 1.0, "the modded scale with the mod on");
            YoltNether.swapForTesting(new NetherSettings(false));
            helper.assertValueEqual(modded.coordinateScale(), 4.0, "the modded scale with the mod off");
        } finally {
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // /execute in scales the position it carries into the new dimension, the same scale a portal uses. Typed as an op
    // would, ending in a forceload query, which names the chunk the position is in and changes nothing: 800 and 1600
    // stay in chunk [50, 100] at 1:1, and become 100 and 200, chunk [6, 12], at vanilla scale. The position itself is
    // read off the same call the command makes.
    @GameTest
    public void executeInTheNetherKeepsXAndZ(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel nether = nether(helper);
        String command = "execute positioned 800 70 1600 in minecraft:the_nether run forceload query ~ ~";
        NetherSettings before = YoltNether.swapForTesting(new NetherSettings(true));
        try {
            List<String> said = new ArrayList<>();
            server.getCommands().performPrefixedCommand(source(server, said), command);
            helper.assertTrue(said.contains("Chunk at [50, 100] in minecraft:the_nether is not marked for force loading"),
                    "at 1:1 it said " + said);
            // The server's own source is in the Overworld
            Vec3 moved = server.createCommandSourceStack().withPosition(new Vec3(800.5, 70, 1600.5)).withLevel(nether)
                    .getPosition();
            helper.assertValueEqual(moved, new Vec3(800.5, 70, 1600.5), "the position in the Nether at 1:1");

            YoltNether.swapForTesting(new NetherSettings(false));
            said.clear();
            server.getCommands().performPrefixedCommand(source(server, said), command);
            helper.assertTrue(said.contains("Chunk at [6, 12] in minecraft:the_nether is not marked for force loading"),
                    "at vanilla scale it said " + said);
        } finally {
            YoltNether.swapForTesting(before);
        }
        helper.succeed();
    }

    // The same dimension type with another coordinate scale, as a mod's data pack would make one
    private static DimensionType withScale(DimensionType type, double scale) throws ReflectiveOperationException {
        RecordComponent[] parts = DimensionType.class.getRecordComponents();
        Object[] values = new Object[parts.length];
        Class<?>[] types = new Class<?>[parts.length];
        for (int i = 0; i < parts.length; i++) {
            types[i] = parts[i].getType();
            values[i] = parts[i].getName().equals("coordinateScale") ? scale : parts[i].getAccessor().invoke(type);
        }
        return DimensionType.class.getDeclaredConstructor(types).newInstance(values);
    }

    private static Optional<BlockPos> findPortal(ServerLevel overworld, BlockPos exit) {
        return overworld.getPortalForcer().findClosestPortalPosition(exit, false, overworld.getWorldBorder());
    }

    private static ServerLevel nether(GameTestHelper helper) {
        ServerLevel level = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(level != null, "the test server has no Nether");
        return level;
    }

    // The server's own op source, with what it says caught in a list
    private static CommandSourceStack source(MinecraftServer server, List<String> said) {
        return server.createCommandSourceStack().withSource(new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                said.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        });
    }

    private static int run(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            return helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
        } catch (CommandSyntaxException e) {
            throw helper.assertionException("/" + command + " didn't parse: " + e.getMessage());
        }
    }

    // The dispatcher skips a node the source may not use, so the command is unknown to it, as vanilla answers any
    // command a player may not use
    private static void refused(GameTestHelper helper, CommandSourceStack source, String command) {
        try {
            int result = helper.getLevel().getServer().getCommands().getDispatcher().execute(command, source);
            throw helper.assertionException("/" + command + " ran without op permission and returned " + result);
        } catch (CommandSyntaxException e) {
            helper.assertTrue(e.getType() == CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand(),
                    "/" + command + " was refused as " + e.getMessage() + ", not as an unknown command");
        }
    }

    private static String read(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static void write(Path file, String text) {
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
