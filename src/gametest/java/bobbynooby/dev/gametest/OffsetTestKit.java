package bobbynooby.dev.gametest;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.coords.CoordinateOffsets;
import bobbynooby.dev.coords.Frame;
import bobbynooby.dev.coords.Offset;
import bobbynooby.dev.coords.mixin.ServerCommonPacketListenerAccessor;
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundChatCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Supplier;
import java.util.random.RandomGenerator;

// Joins with hide.coordinates on and reads back what the player's client was sent, for the coordinate offset tests. The
// frames each call here starts take their random picks from a source of their own with one seed, so a frame anchored in
// a chunk gets the same offset in every call and every run, and frames anchored in other chunks get other ones.
final class OffsetTestKit {
    private static final BlockPos SPOT = new BlockPos(1, 1, 1);
    private static final long SEED = 26L;
    // Where each call's frames take their picks from. A scene whose places are laid out ahead puts in a source of its own.
    private static Supplier<RandomGenerator> picks = () -> new Random(SEED);

    private OffsetTestKit() {}

    // The offset the first frame a call here starts gives a player at this real spot
    static Offset startAt(double realX, double realZ) {
        return Offset.start(realX, realZ, new Random(SEED));
    }

    // Until the step this returns runs, every frame a call here starts takes its picks from this source instead
    static Runnable pickFrom(RandomGenerator source) {
        Supplier<RandomGenerator> before = picks;
        picks = () -> source;
        return () -> picks = before;
    }

    // The client is shown this spot within 100,000 blocks of 0, 0 on X and Z, where every stretch that starts within
    // 900,000 blocks of 0, 0 is shown to start
    static void assertNearZero(GameTestHelper helper, Vec3 shown, String what) {
        helper.assertTrue(Math.abs(Math.floor(shown.x) + 0.5) < Offset.START_REACH && Math.abs(Math.floor(shown.z) + 0.5) < Offset.START_REACH,
                what + " " + shown + " is more than " + Offset.START_REACH + " blocks from 0, 0");
    }

    // The switch is read as the frame starts, at the login, so it is on for the join only
    static ServerPlayer join(GameTestHelper helper, String name, GameType mode) {
        return withCoordinates(() -> TestPlayers.join(helper, name, mode, SPOT));
    }

    static TestPlayers.Recording joinRecording(GameTestHelper helper, String name, GameType mode) {
        return withCoordinates(() -> TestPlayers.joinRecording(helper, name, mode, SPOT));
    }

    // Puts the switch and the picks back in the same call, so a test sharing the server never sees them
    static <T> T withCoordinates(Supplier<T> body) {
        YoltConfig.HideSection hide = Settings.get().hide;
        boolean before = hide.coordinates;
        hide.coordinates = true;
        RandomGenerator picksBefore = CoordinateOffsets.swapRandomForTesting(picks.get());
        try {
            return body.get();
        } finally {
            CoordinateOffsets.swapRandomForTesting(picksBefore);
            hide.coordinates = before;
        }
    }

    // As the player's client sends a typed command, which is all that is read in their frame
    static void type(ServerPlayer player, String command) {
        player.connection.handleChatCommand(new ServerboundChatCommandPacket(command));
    }

    // How many packets the player has been sent so far, to read only what comes after
    static int mark(ServerPlayer player) {
        return TestPlayers.sentPackets(player).size();
    }

    // At a fixed spot near the world's centre, as the test area is usually so far out that any spot near it clamps to the
    // same offset as every other: a frame anchored here differs from one anchored by the test
    static ServerPlayer joinNearTheCentre(GameTestHelper helper, String name, GameType mode, BlockPos spot) {
        return withCoordinates(() -> TestPlayers.join(helper.getLevel().getServer(), name, mode, spot));
    }

    // Through the server's own respawn with the switch on, at a spot of the test's, so no random spot is searched. From
    // the End it is the way back, which keeps everything.
    static ServerPlayer respawn(GameTestHelper helper, ServerPlayer player, BlockPos spot, boolean fromEnd) {
        player.setRespawnPosition(new ServerPlayer.RespawnConfig(
                LevelData.RespawnData.of(helper.getLevel().dimension(), spot, 0.0F, 0.0F), true), false);
        return withCoordinates(() -> fromEnd
                ? TestPlayers.respawn(player, true, Entity.RemovalReason.CHANGED_DIMENSION)
                : TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED));
    }

    // The player's frame, checked to shift the Overworld, the Nether and the End each by an amount of its own, none of
    // them zero. A check that reads a spot through the wrong dimension's amount would pass unseen if two were equal.
    static Frame assertDistinctOffsets(GameTestHelper helper, ServerPlayer player) {
        Frame frame = CoordinateOffsets.frame(player);
        List<Offset> amounts = List.of(frame.offsetIn(Level.OVERWORLD), frame.offsetIn(Level.NETHER), frame.offsetIn(Level.END));
        helper.assertFalse(amounts.contains(Offset.ZERO), "a dimension is not shifted: " + amounts);
        helper.assertValueEqual(Set.copyOf(amounts).size(), 3, "distinct amounts for the Overworld, the Nether and the End " + amounts);
        return frame;
    }

    // What a real client does once it has joined: it says the world has loaded and accepts the join's teleport. Until it
    // accepts, the server refuses to place a block.
    static void settle(GameTestHelper helper, ServerPlayer player) {
        TestPlayers.markLoaded(player);
        // What each tick does first, so the accept's move is measured from where the player is
        player.connection.resetPosition();
        ClientboundPlayerPositionPacket teleport = last(helper, player, 0, ClientboundPlayerPositionPacket.class);
        Vec3 client = teleport.change().position();
        TestPlayers.receive(player,
                new ServerboundAcceptTeleportationPacket(teleport.id(), client.x, client.y, client.z, 0.0F, 0.0F));
    }

    // The connection holds the frames, and lives on across a respawn
    static Connection connection(ServerPlayer player) {
        return ((ServerCommonPacketListenerAccessor) player.connection).yoltConnection();
    }

    // Where the last packet of the type sent from packet "from" on is, to read what came before or after it
    static int lastIndex(GameTestHelper helper, ServerPlayer player, int from, Class<?> type) {
        List<Packet<?>> packets = TestPlayers.sentPackets(player);
        for (int i = packets.size() - 1; i >= from; i--) {
            if (type.isInstance(packets.get(i))) {
                return i;
            }
        }
        helper.fail("no " + type.getSimpleName() + " was sent");
        return -1;
    }

    // Every packet of the type sent from packet "from" on, oldest first, with a bundle's parts in their place after it
    static <T> List<T> sent(ServerPlayer player, int from, Class<T> type) {
        return sent(player, from, TestPlayers.sentPackets(player).size(), type);
    }

    // The same, up to packet "to"
    static <T> List<T> sent(ServerPlayer player, int from, int to, Class<T> type) {
        List<Packet<?>> packets = TestPlayers.sentPackets(player);
        List<T> found = new ArrayList<>();
        for (Packet<?> packet : packets.subList(from, to)) {
            if (type.isInstance(packet)) {
                found.add(type.cast(packet));
            }
            if (packet instanceof ClientboundBundlePacket bundle) {
                for (Packet<?> part : bundle.subPackets()) {
                    if (type.isInstance(part)) {
                        found.add(type.cast(part));
                    }
                }
            }
        }
        return found;
    }

    static <T> T first(GameTestHelper helper, ServerPlayer player, int from, Class<T> type) {
        List<T> found = sent(player, from, type);
        helper.assertFalse(found.isEmpty(), "no " + type.getSimpleName() + " was sent");
        return found.getFirst();
    }

    static <T> T last(GameTestHelper helper, ServerPlayer player, int from, Class<T> type) {
        List<T> found = sent(player, from, type);
        helper.assertFalse(found.isEmpty(), "no " + type.getSimpleName() + " was sent");
        return found.getLast();
    }
}
