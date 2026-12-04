package bobbynooby.dev.nether;

import bobbynooby.dev.nether.shared.SettingsFile;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import net.minecraft.server.permissions.PermissionLevel;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * The mod on its own, with You Only Live Twice nowhere on the server: its own config file and its own command. YOLT's
 * GameTests cover the same rule hosted inside YOLT.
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
