package bobbynooby.dev.gametest;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.coords.CoordinateOffsets;
import bobbynooby.dev.coords.Frame;
import bobbynooby.dev.coords.Offset;
import bobbynooby.dev.visibility.AdminView;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundBundlePacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket;
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.LodestoneTracker;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LevelEvent;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.util.List;
import java.util.Optional;
import java.util.Set;

// A new frame at every respawn and dimension change. Each test joins a player whose packets it reads, so the class has a
// batch of its own. Creative, so a leave makes no body. Respawns go to a spot beside the test, so no random one is
// searched; a player that must start in another frame joins near the world's centre, since frames in the test area
// usually clamp to one offset.
public class CoordinateOffsetFrameGameTests {
    private static final String FRAMES = "you-only-live-twice-gametest:coordinate_offset_frames";
    private static final BlockPos RESPAWN = new BlockPos(2, 1, 2);
    // Where the trips to the nether and the End land, near 0, 0 in real numbers
    private static final Vec3 ARRIVAL = new Vec3(37.5, 64.0, -50.5);
    private static final Vec3 IN_THE_END = new Vec3(41.5, 64.0, 23.5);

    @GameTest(environment = FRAMES)
    public void deathRespawnStartsAFrameAtTheSpawn(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.joinNearTheCentre(helper, "cfdeath", GameType.CREATIVE, new BlockPos(200, 80, 300));
        ServerPlayer current = player;
        try {
            Offset before = CoordinateOffsets.offset(player);
            GlobalPos death = GlobalPos.of(Level.OVERWORLD, new BlockPos(-500, 70, 1_200));
            player.setLastDeathLocation(Optional.of(death));
            int mark = OffsetTestKit.mark(player);
            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), false);
            Offset offset = CoordinateOffsets.offset(current);
            helper.assertValueEqual(offset, OffsetTestKit.startAt(current.getX(), current.getZ()), "offset at the respawn");
            helper.assertFalse(offset.equals(before), "the respawn kept the old frame's offset " + before);
            int respawn = OffsetTestKit.lastIndex(helper, current, mark, ClientboundRespawnPacket.class);
            ClientboundRespawnPacket packet = (ClientboundRespawnPacket) TestPlayers.sentPackets(current).get(respawn);
            helper.assertValueEqual(packet.commonPlayerSpawnInfo().lastDeathLocation(), Optional.of(offset.shift(death)),
                    "death spot in the respawn");
            Vec3 sent = OffsetTestKit.first(helper, current, respawn + 1, ClientboundPlayerPositionPacket.class)
                    .change().position();
            helper.assertValueEqual(sent, offset.shift(current.position()), "the respawn's teleport");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // Vanilla forgets nothing for a dead player, and a respawn in the same dimension keeps the client's level, so every
    // chunk it holds would sit in the new frame at its old-frame spot
    @GameTest(environment = FRAMES)
    public void sameDimensionRespawnForgetsEveryHeldChunkFirst(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.joinNearTheCentre(helper, "cfforget", GameType.CREATIVE, new BlockPos(-150, 80, 90));
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            ServerLevel level = helper.getLevel();
            LevelChunk chunk = level.getChunkAt(helper.absolutePos(new BlockPos(1, 1, 1)));
            ChunkPos first = chunk.getPos();
            ChunkPos second = new ChunkPos(first.x() + 1, first.z());
            ClientboundLevelChunkWithLightPacket packet =
                    new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null);
            player.connection.send(packet);
            player.connection.send(new ClientboundLevelChunkWithLightPacket(second.x(), second.z(), packet.chunkData(),
                    packet.lightData()));
            // As after a death, which is when vanilla sends no forgets
            player.setHealth(0.0F);
            int mark = OffsetTestKit.mark(player);
            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), false);
            Offset offset = CoordinateOffsets.offset(current);
            helper.assertFalse(offset.equals(old), "the respawn kept the old frame's offset " + old);

            int respawn = OffsetTestKit.lastIndex(helper, current, mark, ClientboundRespawnPacket.class);
            List<ChunkPos> before = OffsetTestKit.sent(current, mark, respawn, ClientboundForgetLevelChunkPacket.class).stream()
                    .map(ClientboundForgetLevelChunkPacket::pos).toList();
            helper.assertValueEqual(before.size(), 2, "chunks forgotten before the respawn, " + before);
            helper.assertValueEqual(Set.copyOf(before), Set.of(old.shift(first), old.shift(second)),
                    "chunks forgotten before the respawn");
            Set<ChunkPos> those = Set.of(old.shift(first), old.shift(second), offset.shift(first), offset.shift(second));
            helper.assertTrue(OffsetTestKit.sent(current, respawn + 1, ClientboundForgetLevelChunkPacket.class).stream()
                    .noneMatch(forget -> those.contains(forget.pos())), "a held chunk was forgotten after the respawn");
            helper.assertFalse(CoordinateOffsets.holdsChunk(current, first), "the forgotten chunk is still held");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // The same dimension and the same offset, as a respawn far out gets, or one in the same chunk with the same picks: the
    // client keeps its chunks where they are, so none is forgotten, and each stays held for a later frame to forget
    @GameTest(environment = FRAMES)
    public void sameFrameRespawnKeepsTheHeldChunks(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfkeep", GameType.CREATIVE);
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            ServerLevel level = helper.getLevel();
            LevelChunk chunk = level.getChunkAt(player.blockPosition());
            player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
            // As after a death, which is when vanilla sends no forgets
            player.setHealth(0.0F);
            int mark = OffsetTestKit.mark(player);
            // Back to the spot of the join, so the new frame, anchored in the same chunk with the kit's picks, gets its offset
            current = OffsetTestKit.respawn(helper, player, player.blockPosition(), false);
            helper.assertValueEqual(CoordinateOffsets.offset(current), old, "offset after a respawn in the same chunk");
            helper.assertTrue(OffsetTestKit.sent(current, mark, ClientboundForgetLevelChunkPacket.class).isEmpty(),
                    "a chunk was forgotten");
            helper.assertTrue(CoordinateOffsets.holdsChunk(current, chunk.getPos()), "the chunk is no longer held");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // The client moves in the old frame until it has the respawn's teleport. Calling the respawn leaves the connection
    // holding the old player, as only the real client's path hands it the new one, so only the frame is checked here.
    @GameTest(environment = FRAMES)
    public void movesBeforeTheAcceptUseTheOldFrame(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.joinNearTheCentre(helper, "cfmove", GameType.CREATIVE, new BlockPos(310, 80, -260));
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            Connection connection = OffsetTestKit.connection(player);
            double oldClientX = player.getX() + old.x();
            int mark = OffsetTestKit.mark(player);
            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), false);
            Offset offset = CoordinateOffsets.offset(current);
            helper.assertFalse(offset.equals(old), "the respawn kept the old frame's offset " + old);

            ServerboundMovePlayerPacket early = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(connection,
                    new ServerboundMovePlayerPacket.Pos(oldClientX, 80.0, 0.5, false, false));
            helper.assertValueEqual(early.getX(0.0), oldClientX - old.x(), "x of a move sent before the accept");

            int respawn = OffsetTestKit.lastIndex(helper, current, mark, ClientboundRespawnPacket.class);
            ClientboundPlayerPositionPacket teleport =
                    OffsetTestKit.first(helper, current, respawn + 1, ClientboundPlayerPositionPacket.class);
            Vec3 client = teleport.change().position();
            ServerboundAcceptTeleportationPacket accept = (ServerboundAcceptTeleportationPacket) CoordinateOffsets.incoming(
                    connection, new ServerboundAcceptTeleportationPacket(teleport.id(), client.x, client.y, client.z, 0.0F, 0.0F));
            helper.assertValueEqual(accept.x(), client.x - offset.x(), "x of the accept");
            helper.assertValueEqual(accept.z(), client.z - offset.z(), "z of the accept");

            ServerboundMovePlayerPacket late = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(connection,
                    new ServerboundMovePlayerPacket.Pos(client.x + 1, client.y, client.z, false, false));
            helper.assertValueEqual(late.getX(0.0), client.x + 1 - offset.x(), "x of a move sent after the accept");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // The nether gets a frame of its own, anchored at the arrival. The client starts a new level, so nothing is forgotten
    // first, and the old level's chunks forgotten after would show in the new frame where the player came from.
    @GameTest(environment = FRAMES)
    public void dimensionChangeStartsAFrameAtTheArrival(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfnether", GameType.CREATIVE);
        try {
            ServerLevel level = helper.getLevel();
            LevelChunk chunk = level.getChunkAt(helper.absolutePos(new BlockPos(1, 1, 1)));
            player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
            int mark = OffsetTestKit.mark(player);
            OffsetTestKit.withCoordinates(() -> player.teleportTo(nether, ARRIVAL.x, ARRIVAL.y, ARRIVAL.z, Set.of(), 0.0F, 0.0F, true));
            helper.assertTrue(player.level() == nether, "the player did not reach the nether");
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertValueEqual(offset, OffsetTestKit.startAt(ARRIVAL.x, ARRIVAL.z), "offset at the arrival");

            int respawn = OffsetTestKit.lastIndex(helper, player, mark, ClientboundRespawnPacket.class);
            helper.assertTrue(OffsetTestKit.sent(player, mark, respawn, ClientboundForgetLevelChunkPacket.class).isEmpty(),
                    "a chunk was forgotten before the respawn");
            Vec3 sent = OffsetTestKit.first(helper, player, respawn + 1, ClientboundPlayerPositionPacket.class)
                    .change().position();
            helper.assertValueEqual(sent, offset.shift(ARRIVAL), "the arrival's teleport");
            OffsetTestKit.assertNearZero(helper, sent, "the arrival's start");

            player.connection.send(new ClientboundForgetLevelChunkPacket(chunk.getPos()));
            helper.assertTrue(OffsetTestKit.sent(player, mark, ClientboundForgetLevelChunkPacket.class).isEmpty(),
                    "a chunk of the old level was forgotten in the new frame");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // Every packet sent reads the frame, which is kept until the offset or its dimension changes: a dimension change
    // makes a new one, in the new dimension, and the other dimensions keep their away amounts. A packet with no
    // translator goes on as the very packet, while one with a translator is shifted by the frame of the moment.
    @GameTest(environment = FRAMES)
    public void sentFrameIsKeptUntilTheFrameChanges(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfkept", GameType.CREATIVE);
        try {
            Frame first = OffsetTestKit.assertDistinctOffsets(helper, player);
            helper.assertFalse(first.isZero(), "the join got no offset");
            helper.assertTrue(CoordinateOffsets.frame(player) == first, "the frame was made again though nothing changed");
            helper.assertValueEqual(first.dimension(), helper.getLevel().dimension(), "the first frame's dimension");
            helper.assertValueEqual(first.offsetIn(Level.NETHER), CoordinateOffsets.awayOffset(player, Level.NETHER),
                    "the nether's away amount in the first frame");
            assertSentAsFramed(helper, player, first);

            OffsetTestKit.withCoordinates(() -> player.teleportTo(nether, ARRIVAL.x, ARRIVAL.y, ARRIVAL.z, Set.of(), 0.0F, 0.0F, true));
            helper.assertTrue(player.level() == nether, "the player did not reach the nether");
            Frame arrived = OffsetTestKit.assertDistinctOffsets(helper, player);
            helper.assertTrue(arrived != first, "the frame was kept across a dimension change");
            helper.assertValueEqual(arrived.dimension(), Level.NETHER, "the new frame's dimension");
            helper.assertValueEqual(arrived.offset(), OffsetTestKit.startAt(ARRIVAL.x, ARRIVAL.z), "the new frame's offset");
            helper.assertValueEqual(arrived.offsetIn(Level.OVERWORLD), CoordinateOffsets.awayOffset(player, Level.OVERWORLD),
                    "the overworld's away amount in the new frame");
            helper.assertTrue(CoordinateOffsets.frame(player) == arrived, "the new frame was made again though nothing changed");
            assertSentAsFramed(helper, player, arrived);
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // Each dimension has its own amount, which an item naming a spot there is sent in: a lodestone compass for each of
    // the three, held in the Overworld, goes out with each target shifted by its own dimension's amount. The amounts are
    // checked apart first, so a target read through the wrong one can't pass by being equal.
    @GameTest(environment = FRAMES)
    public void distinctOffsetPerDimension(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfdistinct", GameType.CREATIVE);
        try {
            Frame frame = OffsetTestKit.assertDistinctOffsets(helper, player);
            helper.assertValueEqual(frame.dimension(), helper.getLevel().dimension(), "the frame's dimension");
            BlockPos real = new BlockPos(1_000, 70, -2_000);
            List<ResourceKey<Level>> dimensions = List.of(Level.OVERWORLD, Level.NETHER, Level.END);
            for (int i = 0; i < dimensions.size(); i++) {
                ItemStack compass = new ItemStack(Items.COMPASS);
                compass.set(DataComponents.LODESTONE_TRACKER, new LodestoneTracker(Optional.of(GlobalPos.of(dimensions.get(i), real)), false));
                player.getInventory().setItem(9 + i, compass);
            }
            int mark = OffsetTestKit.mark(player);
            player.inventoryMenu.sendAllDataToRemote();

            List<ItemStack> sent = OffsetTestKit.last(helper, player, mark, ClientboundContainerSetContentPacket.class).items();
            for (int i = 0; i < dimensions.size(); i++) {
                ResourceKey<Level> dimension = dimensions.get(i);
                helper.assertValueEqual(sent.get(9 + i).get(DataComponents.LODESTONE_TRACKER).target(),
                        Optional.of(GlobalPos.of(dimension, frame.offsetIn(dimension).shift(real))), "target in " + dimension.identifier());
            }
            helper.assertValueEqual(frame.offsetIn(Level.NETHER), CoordinateOffsets.awayOffset(player, Level.NETHER), "the Nether's amount");
            helper.assertValueEqual(frame.offsetIn(Level.END), CoordinateOffsets.awayOffset(player, Level.END), "the End's amount");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // The offset only changes when a frame starts. Two hundred ticks of teleports that take the player 500 blocks east
    // start none: every position still goes out in the join's offset, and no respawn packet is sent.
    @GameTest(environment = FRAMES, maxTicks = 240)
    public void offsetNeverChangesOnATimer(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cftimer", GameType.CREATIVE);
        Runnable cleanUp = BodyTestKit.once(() -> TestPlayers.leave(player));
        helper.runBeforeTestEnd(cleanUp);
        Frame frame = CoordinateOffsets.frame(player);
        helper.assertFalse(frame.isZero(), "the join got no offset");
        int mark = OffsetTestKit.mark(player);
        Vec3 start = player.position();
        int[] moves = {0};
        helper.onEachTick(() -> {
            if (moves[0] < 200) {
                moves[0]++;
                player.teleportTo(start.x + 2.5 * moves[0], start.y, start.z);
            }
        });
        helper.runAfterDelay(205, () -> {
            try {
                helper.assertValueEqual(moves[0], 200, "moves made");
                helper.assertTrue(CoordinateOffsets.frame(player) == frame, "the frame changed while the player moved");
                helper.assertTrue(OffsetTestKit.sent(player, mark, ClientboundRespawnPacket.class).isEmpty(), "a respawn packet was sent");
                Vec3 last = OffsetTestKit.last(helper, player, mark, ClientboundPlayerPositionPacket.class).change().position();
                helper.assertValueEqual(last, frame.offset().shift(new Vec3(start.x + 500, start.y, start.z)), "the last teleport sent");
            } finally {
                cleanUp.run();
            }
            helper.succeed();
        });
    }

    // Admin view changes nothing mid-stretch: the offset stays until the next frame starts, which has none. Turned off,
    // real coordinates likewise stay until a frame starts again, which has an offset.
    @GameTest(environment = FRAMES)
    public void adminViewToggleMidStretchKeepsTheFrame(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfadmintoggle", GameType.CREATIVE);
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            helper.assertFalse(old.isZero(), "the join got no offset");
            TestPlayers.op(player);
            AdminView.set(player, true);
            helper.assertValueEqual(CoordinateOffsets.offset(player), old, "offset right after admin view came on");
            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), false);
            helper.assertValueEqual(CoordinateOffsets.offset(current), Offset.ZERO, "offset after a respawn in admin view");

            AdminView.set(current, false);
            helper.assertValueEqual(CoordinateOffsets.offset(current), Offset.ZERO, "offset right after admin view went off");
            current = OffsetTestKit.respawn(helper, current, helper.absolutePos(RESPAWN), false);
            helper.assertFalse(CoordinateOffsets.offset(current).isZero(), "the respawn after admin view went off got no offset");
        } finally {
            AdminView.set(current, false);
            TestPlayers.deop(current);
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // A dimension change starts a frame too: in admin view it has no offset, and once admin view is off the way back has one
    @GameTest(environment = FRAMES)
    public void adminViewDimensionChangeGivesRealCoordinates(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfadminnether", GameType.CREATIVE);
        try {
            helper.assertFalse(CoordinateOffsets.offset(player).isZero(), "the join got no offset");
            TestPlayers.op(player);
            AdminView.set(player, true);
            OffsetTestKit.withCoordinates(() -> player.teleportTo(nether, 37.5, 64.0, -50.5, Set.of(), 0.0F, 0.0F, true));
            helper.assertTrue(player.level() == nether, "the player did not reach the nether");
            helper.assertValueEqual(CoordinateOffsets.offset(player), Offset.ZERO, "offset in the nether with admin view on");

            AdminView.set(player, false);
            BlockPos back = helper.absolutePos(RESPAWN);
            OffsetTestKit.withCoordinates(() -> player.teleportTo(helper.getLevel(), back.getX() + 0.5, back.getY(), back.getZ() + 0.5,
                    Set.of(), 0.0F, 0.0F, true));
            helper.assertTrue(player.level() == helper.getLevel(), "the player did not come back");
            helper.assertFalse(CoordinateOffsets.offset(player).isZero(), "the way back with admin view off got no offset");
        } finally {
            AdminView.set(player, false);
            TestPlayers.deop(player);
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // A /yolt config that turns the switch on starts no frame: the player keeps real coordinates, and the very packets go
    // out, until their next respawn, which has an offset. The command writes the config file, so it runs with the other
    // tests that do.
    @GameTest(environment = CommandGameTests.CONFIG_COMMAND)
    public void switchOnMidStretchWaitsForTheNextFrame(GameTestHelper helper) throws IOException {
        MinecraftServer server = helper.getLevel().getServer();
        byte[] fileBefore = Files.readAllBytes(Settings.path());
        ServerPlayer player = TestPlayers.join(helper, "cfswitchon", GameType.CREATIVE, new BlockPos(1, 1, 1));
        ServerPlayer current = player;
        try {
            helper.assertValueEqual(CoordinateOffsets.offset(player), Offset.ZERO, "offset at a join with the switch off");
            helper.assertValueEqual(CommandGameTests.run(server, "yolt config hide.coordinates true"), List.of("hide.coordinates changed"
                    + " from false to true (applies when a player next joins, respawns or changes dimension)."), "command output");
            helper.assertValueEqual(CoordinateOffsets.offset(player), Offset.ZERO, "offset right after the switch came on");
            int mark = OffsetTestKit.mark(player);
            ClientboundSetChunkCacheCenterPacket centre = new ClientboundSetChunkCacheCenterPacket(3, 4);
            player.connection.send(centre);
            helper.assertTrue(OffsetTestKit.last(helper, player, mark, ClientboundSetChunkCacheCenterPacket.class) == centre,
                    "a copy went out before the next frame");

            player.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(helper.getLevel().dimension(), helper.absolutePos(RESPAWN), 0.0F, 0.0F), true), false);
            current = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            helper.assertFalse(CoordinateOffsets.offset(current).isZero(), "the respawn after the switch came on got no offset");
        } finally {
            ConfigCommandGameTests.restore(server, fileBefore);
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    private static void assertSentAsFramed(GameTestHelper helper, ServerPlayer player, Frame frame) {
        int mark = OffsetTestKit.mark(player);
        ClientboundSetHealthPacket health = new ClientboundSetHealthPacket(7.0F, 3, 1.0F);
        player.connection.send(health);
        helper.assertTrue(OffsetTestKit.last(helper, player, mark, ClientboundSetHealthPacket.class) == health,
                "a packet with nothing to shift was not sent as itself");
        BlockPos real = new BlockPos(1000, 70, -2000);
        player.connection.send(new ClientboundBlockUpdatePacket(real, Blocks.STONE.defaultBlockState()));
        helper.assertValueEqual(OffsetTestKit.last(helper, player, mark, ClientboundBlockUpdatePacket.class).getPos(),
                frame.offset().shift(real), "the block update's spot");
    }

    // A dimension change whose teleport keeps an axis relative, as "/execute in minecraft:the_nether run tp @s ~ ~ ~"
    // does: the arrival's teleport sends that axis as the step it is, unshifted, and the other axis in the new frame
    @GameTest(environment = FRAMES)
    public void relativeAxisOfADimensionChangeStaysAStep(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfrelative", GameType.CREATIVE);
        try {
            int mark = OffsetTestKit.mark(player);
            OffsetTestKit.withCoordinates(() -> player.teleportTo(nether, 5.0, 64.0, -50.5, Set.of(Relative.X), 0.0F, 0.0F,
                    true));
            helper.assertTrue(player.level() == nether, "the player did not reach the nether");
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertFalse(offset.isZero(), "the arrival got no offset");
            int respawn = OffsetTestKit.lastIndex(helper, player, mark, ClientboundRespawnPacket.class);
            ClientboundPlayerPositionPacket arrival = OffsetTestKit.first(helper, player, respawn + 1,
                    ClientboundPlayerPositionPacket.class);
            helper.assertTrue(arrival.relatives().contains(Relative.X), "the arrival's x is no longer relative");
            helper.assertValueEqual(arrival.change().position().x, 5.0, "the arrival's relative x");
            helper.assertValueEqual(arrival.change().position().z, -50.5 + offset.z(), "the arrival's absolute z");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // The portal sound comes at the zero position, which the client ignores: shifted, it would hand out the new offset
    @GameTest(environment = FRAMES)
    public void portalTripSendsThePortalSoundAsItIs(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfportal", GameType.CREATIVE);
        try {
            int mark = OffsetTestKit.mark(player);
            TeleportTransition trip = new TeleportTransition(nether, new Vec3(37.5, 64.0, -50.5), Vec3.ZERO, 0.0F, 0.0F,
                    Set.of(), TeleportTransition.PLAY_PORTAL_SOUND);
            OffsetTestKit.withCoordinates(() -> player.teleport(trip));
            helper.assertTrue(player.level() == nether, "the player did not reach the nether");
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertFalse(offset.isZero(), "the trip got no offset");

            List<ClientboundLevelEventPacket> events = OffsetTestKit.sent(player, mark, ClientboundLevelEventPacket.class);
            List<ClientboundLevelEventPacket> sounds =
                    events.stream().filter(event -> event.getType() == LevelEvent.SOUND_PORTAL_TRAVEL).toList();
            helper.assertValueEqual(sounds.size(), 1, "portal sounds");
            helper.assertValueEqual(sounds.getFirst().getPos(), BlockPos.ZERO, "portal sound spot");
            helper.assertTrue(events.stream().noneMatch(event -> event.getPos().getX() == offset.x()
                    && event.getPos().getZ() == offset.z()), "a level event carries the offset " + offset);

            // Another sender's spot would be real, so it goes at zero too, with its data kept
            int handMark = OffsetTestKit.mark(player);
            player.connection.send(new ClientboundLevelEventPacket(LevelEvent.SOUND_PORTAL_TRAVEL, new BlockPos(900, 70, -400), 7, false));
            ClientboundLevelEventPacket hand = OffsetTestKit.last(helper, player, handMark, ClientboundLevelEventPacket.class);
            helper.assertValueEqual(hand.getPos(), BlockPos.ZERO, "spot of a portal sound sent at a real spot");
            helper.assertValueEqual(hand.getData(), 7, "data of that portal sound");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    @GameTest(environment = FRAMES)
    public void endArrivalAndExitEachStartAFrame(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        helper.assertTrue(end != null, "no End to go to");
        ServerPlayer player = OffsetTestKit.join(helper, "cfend", GameType.CREATIVE);
        ServerPlayer current = player;
        try {
            int mark = OffsetTestKit.mark(player);
            OffsetTestKit.withCoordinates(() -> player.teleportTo(end, IN_THE_END.x, IN_THE_END.y, IN_THE_END.z, Set.of(), 0.0F,
                    0.0F, true));
            helper.assertTrue(player.level() == end, "the player did not reach the End");
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertValueEqual(offset, OffsetTestKit.startAt(IN_THE_END.x, IN_THE_END.z), "offset at the End");
            int respawn = OffsetTestKit.lastIndex(helper, player, mark, ClientboundRespawnPacket.class);
            Vec3 sent = OffsetTestKit.first(helper, player, respawn + 1, ClientboundPlayerPositionPacket.class)
                    .change().position();
            helper.assertValueEqual(sent, offset.shift(IN_THE_END), "the End's teleport");
            OffsetTestKit.assertNearZero(helper, sent, "the End's start");

            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), true);
            helper.assertTrue(current.level() == helper.getLevel(), "the way back from the End did not reach the overworld");
            helper.assertValueEqual(CoordinateOffsets.offset(current), OffsetTestKit.startAt(current.getX(), current.getZ()),
                    "offset on the way back from the End");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // A Respawn packet sent by anything but a respawn or a dimension change has no spot to go by
    @GameTest(environment = FRAMES)
    public void respawnWithoutAnAnchorGetsARandomFrame(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfrandom", GameType.CREATIVE);
        try {
            ServerLevel level = helper.getLevel();
            OffsetTestKit.withCoordinates(() -> {
                player.connection.send(new ClientboundRespawnPacket(player.createCommonSpawnInfo(level), (byte) 0));
                return null;
            });
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertTrue(offset.x() % 16 == 0 && offset.z() % 16 == 0, "offset off the grid: " + offset);
            helper.assertTrue(Math.abs(offset.x()) <= Offset.LIMIT && Math.abs(offset.z()) <= Offset.LIMIT,
                    "offset past the limit: " + offset);
            helper.assertFalse(offset.isZero(), "the respawn packet got no offset");
            int mark = OffsetTestKit.mark(player);
            player.connection.teleport(player.getX(), player.getY(), player.getZ(), 0.0F, 0.0F);
            Vec3 sent = OffsetTestKit.last(helper, player, mark, ClientboundPlayerPositionPacket.class).change().position();
            helper.assertValueEqual(sent, offset.shift(player.position()), "the teleport after the respawn packet");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // The frames' own markers are negative, as no teleport id is, so an accept a client makes up with one switches nothing
    @GameTest(environment = FRAMES)
    public void madeUpAcceptKeepsTheOldFrame(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfmarker", GameType.CREATIVE);
        try {
            Offset old = CoordinateOffsets.offset(player);
            Connection connection = OffsetTestKit.connection(player);
            ServerLevel level = helper.getLevel();
            // A new frame with no teleport yet, which waits for the next one
            OffsetTestKit.withCoordinates(() -> {
                player.connection.send(new ClientboundRespawnPacket(player.createCommonSpawnInfo(level), (byte) 0));
                return null;
            });
            helper.assertFalse(CoordinateOffsets.offset(player).equals(old), "the respawn packet kept the old frame's offset " + old);
            CoordinateOffsets.incoming(connection, new ServerboundAcceptTeleportationPacket(-1, 0.5, 80.0, 0.5, 0.0F, 0.0F));
            ServerboundMovePlayerPacket move = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(connection,
                    new ServerboundMovePlayerPacket.Pos(0.5, 80.0, 0.5, false, false));
            helper.assertValueEqual(move.getX(0.0), 0.5 - old.x(), "x of a move after the made-up accept");
            helper.assertValueEqual(move.getZ(0.0), 0.5 - old.z(), "z of a move after the made-up accept");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // A teleport sent in a bundle names the accept that moves the client's moves to the new frame, as one on its own does
    @GameTest(environment = FRAMES)
    public void teleportInABundleNamesTheSwitch(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfbundle", GameType.CREATIVE);
        try {
            Offset old = CoordinateOffsets.offset(player);
            Connection connection = OffsetTestKit.connection(player);
            ServerLevel level = helper.getLevel();
            OffsetTestKit.withCoordinates(() -> {
                player.connection.send(new ClientboundRespawnPacket(player.createCommonSpawnInfo(level), (byte) 0));
                return null;
            });
            Offset offset = CoordinateOffsets.offset(player);
            helper.assertFalse(offset.equals(old), "the respawn packet kept the old frame's offset " + old);
            int mark = OffsetTestKit.mark(player);
            player.connection.send(new ClientboundBundlePacket(List.<Packet<? super ClientGamePacketListener>>of(
                    new ClientboundSetChunkCacheCenterPacket(0, 0),
                    new ClientboundPlayerPositionPacket(4_321, PositionMoveRotation.of(player), Set.of()))));

            Vec3 client = OffsetTestKit.last(helper, player, mark, ClientboundPlayerPositionPacket.class).change().position();
            ServerboundAcceptTeleportationPacket accept = (ServerboundAcceptTeleportationPacket) CoordinateOffsets.incoming(
                    connection, new ServerboundAcceptTeleportationPacket(4_321, client.x, client.y, client.z, 0.0F, 0.0F));
            helper.assertValueEqual(accept.x(), client.x - offset.x(), "x of the accept");
            helper.assertValueEqual(accept.z(), client.z - offset.z(), "z of the accept");
            ServerboundMovePlayerPacket late = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(connection,
                    new ServerboundMovePlayerPacket.Pos(client.x + 1, client.y, client.z, false, false));
            helper.assertValueEqual(late.getX(0.0), client.x + 1 - offset.x(), "x of a move sent after the accept");
        } finally {
            TestPlayers.leave(player);
        }
        helper.succeed();
    }

    // The switch is read as a frame starts, so a respawn with it off goes back to real coordinates
    @GameTest(environment = FRAMES)
    public void switchOffAtRespawnGivesRealCoordinatesAndForgets(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerPlayer player = OffsetTestKit.join(helper, "cfswitch", GameType.CREATIVE);
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            helper.assertFalse(old.isZero(), "the join got no offset");
            ServerLevel level = helper.getLevel();
            LevelChunk chunk = level.getChunkAt(helper.absolutePos(new BlockPos(1, 1, 1)));
            player.connection.send(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null));
            // Dead, so the only forget is the frame's own
            player.setHealth(0.0F);
            player.setRespawnPosition(new ServerPlayer.RespawnConfig(
                    LevelData.RespawnData.of(level.dimension(), helper.absolutePos(RESPAWN), 0.0F, 0.0F), true), false);
            int mark = OffsetTestKit.mark(player);
            current = TestPlayers.respawn(player, false, Entity.RemovalReason.KILLED);
            helper.assertValueEqual(CoordinateOffsets.offset(current), Offset.ZERO, "offset after a respawn with the switch off");

            int respawn = OffsetTestKit.lastIndex(helper, current, mark, ClientboundRespawnPacket.class);
            List<ChunkPos> forgotten = OffsetTestKit.sent(current, mark, respawn, ClientboundForgetLevelChunkPacket.class).stream()
                    .map(ClientboundForgetLevelChunkPacket::pos).toList();
            helper.assertValueEqual(forgotten, List.of(old.shift(chunk.getPos())), "chunks forgotten before the respawn");
            Vec3 sent = OffsetTestKit.first(helper, current, respawn + 1, ClientboundPlayerPositionPacket.class)
                    .change().position();
            helper.assertValueEqual(sent, current.position(), "the respawn's teleport");
        } finally {
            TestPlayers.leave(current);
        }
        helper.succeed();
    }

    // Nothing is added from the respawn on, so the very packets go out, while what the client sends is read in the old
    // frame until it accepts the respawn's teleport
    @GameTest(environment = FRAMES)
    public void adminViewAtRespawnGivesRealCoordinates(GameTestHelper helper) {
        ServerPlayer player = OffsetTestKit.join(helper, "cfadmin", GameType.CREATIVE);
        ServerPlayer current = player;
        try {
            Offset old = CoordinateOffsets.offset(player);
            helper.assertFalse(old.isZero(), "the join got no offset");
            Connection connection = OffsetTestKit.connection(player);
            TestPlayers.op(player);
            AdminView.set(player, true);
            int mark = OffsetTestKit.mark(player);
            current = OffsetTestKit.respawn(helper, player, helper.absolutePos(RESPAWN), false);
            helper.assertValueEqual(CoordinateOffsets.offset(current), Offset.ZERO, "offset after a respawn with admin view on");
            int respawn = OffsetTestKit.lastIndex(helper, current, mark, ClientboundRespawnPacket.class);
            ClientboundPlayerPositionPacket teleport =
                    OffsetTestKit.first(helper, current, respawn + 1, ClientboundPlayerPositionPacket.class);
            helper.assertValueEqual(teleport.change().position(), current.position(), "the respawn's teleport");

            ClientboundSetChunkCacheCenterPacket centre = new ClientboundSetChunkCacheCenterPacket(3, 4);
            current.connection.send(centre);
            helper.assertTrue(OffsetTestKit.last(helper, current, mark, ClientboundSetChunkCacheCenterPacket.class) == centre,
                    "a copy went out with no offset");
            ServerboundMovePlayerPacket early = (ServerboundMovePlayerPacket) CoordinateOffsets.incoming(connection,
                    new ServerboundMovePlayerPacket.Pos(0.5, 80.0, 0.5, false, false));
            helper.assertValueEqual(early.getX(0.0), 0.5 - old.x(), "x of a move sent before the accept");
            Vec3 at = teleport.change().position();
            ServerboundAcceptTeleportationPacket accept =
                    new ServerboundAcceptTeleportationPacket(teleport.id(), at.x, at.y, at.z, 0.0F, 0.0F);
            helper.assertTrue(CoordinateOffsets.incoming(connection, accept) == accept, "the accept was not taken as it is");
            ServerboundMovePlayerPacket late = new ServerboundMovePlayerPacket.Pos(at.x + 1, at.y, at.z, false, false);
            helper.assertTrue(CoordinateOffsets.incoming(connection, late) == late, "a move after the accept was not taken as it is");

            // A dimension change starts a frame too, and with admin view still on it has no offset either
            ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
            helper.assertTrue(nether != null, "no nether to go to");
            ServerPlayer admin = current;
            OffsetTestKit.withCoordinates(() -> admin.teleportTo(nether, 37.5, 64.0, -50.5, Set.of(), 0.0F, 0.0F, true));
            helper.assertTrue(admin.level() == nether, "the admin did not reach the nether");
            helper.assertValueEqual(CoordinateOffsets.offset(admin), Offset.ZERO, "offset after a dimension change with admin view on");
        } finally {
            AdminView.set(current, false);
            TestPlayers.deop(current);
            TestPlayers.leave(current);
        }
        helper.succeed();
    }
}
