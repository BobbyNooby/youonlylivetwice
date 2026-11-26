package bobbynooby.dev.gametest;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.coords.CoordinateOffsets;
import bobbynooby.dev.graves.Grave;
import bobbynooby.dev.graves.GraveBlocks;
import bobbynooby.dev.graves.GraveItems;
import bobbynooby.dev.graves.GraveMenu;
import bobbynooby.dev.graves.GraveMenus;
import bobbynooby.dev.graves.GraveStore;
import bobbynooby.dev.graves.Graves;
import bobbynooby.dev.lockout.DeathLockout;
import bobbynooby.dev.lockout.DeathStore;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.commands.CommandSource;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.CommandBlockEntity;
import net.minecraft.world.phys.AABB;
import org.apache.logging.log4j.core.LogEvent;

import java.io.IOException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

// Commands run as the console; each test removes the grave it made
public class GraveCommandGameTests {
    private static final long DAY = Duration.ofDays(1).toMillis();
    private static final long HOUR = Duration.ofHours(1).toMillis();
    private static final String PURGE_REFUSED =
            "Could not purge graves: the death log can't be read to tell who is locked out; see the server log.";

    @GameTest
    public void listShowsGrave(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            List<String> out = run(helper, "yolt grave list");
            BlockPos pos = grave.pos();
            String line = "Ghost " + grave.dimension().identifier() + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                    + ", 0 days old, 3 stacks";
            helper.assertTrue(out.contains(line), "list lacks '" + line + "': " + out);
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // The first line is how many graves there are, then a line for each
    @GameTest
    public void listStartsWithTheTotal(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            List<String> out = run(helper, "yolt grave list");
            int total = GraveStore.get(helper.getLevel().getServer()).all().size();
            helper.assertValueEqual(out.get(0), total == 1 ? "1 grave:" : total + " graves:", "the first line");
            helper.assertValueEqual(out.size(), total + 1, "lines");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    @GameTest
    public void listOfOneGraveSaysGrave(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            List<String> out = withOnly(helper, List.of(grave), () -> run(helper, "yolt grave list"));
            helper.assertValueEqual(out, List.of("1 grave:", line(grave, 0)), "command output");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // A name gives only that owner's graves, by the name they died under, typed in any case: an offline-mode server
    // gives "Name" and "name" different ids, and both are listed. Neither has to be online, or to have joined at all.
    // The result is how many are listed.
    @GameTest
    public void listByOwnerNameInAnyCase(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        GraveStore store = GraveStore.get(level.getServer());
        String name = CommandGameTests.uniqueName("Owner");
        long now = System.currentTimeMillis();
        Grave first = owned(record(level.dimension(), helper.absolutePos(new BlockPos(1, 1, 1)), now - 3 * DAY - HOUR,
                new ItemStack(Items.DIAMOND)), name);
        Grave otherCase = owned(record(level.dimension(), helper.absolutePos(new BlockPos(2, 1, 1)), now - HOUR,
                new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_SWORD)), name.toLowerCase(Locale.ROOT));
        Grave someoneElse = owned(record(level.dimension(), helper.absolutePos(new BlockPos(3, 1, 1)), now - HOUR,
                new ItemStack(Items.DIAMOND)), CommandGameTests.uniqueName("Other"));
        List<Grave> graves = List.of(first, otherCase, someoneElse);
        graves.forEach(store::put);
        try {
            String typed = name.toUpperCase(Locale.ROOT);
            List<Integer> results = new ArrayList<>();
            List<String> out = CommandGameTests.run(level.getServer(), "yolt grave list " + typed, results::add);
            helper.assertValueEqual(out, List.of(typed + " has 2 graves:", at(first) + ", 3 days old, 1 stack",
                    at(otherCase) + ", 0 days old, 2 stacks"), "command output");
            helper.assertValueEqual(results, List.of(2), "command result");
        } finally {
            graves.forEach(grave -> store.remove(grave.id()));
        }
        helper.succeed();
    }

    @GameTest
    public void listByOwnerWithOneGraveSaysGrave(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        GraveStore store = GraveStore.get(level.getServer());
        String name = CommandGameTests.uniqueName("Owner");
        Grave grave = owned(record(level.dimension(), helper.absolutePos(new BlockPos(1, 1, 1)), System.currentTimeMillis(),
                new ItemStack(Items.DIAMOND)), name);
        store.put(grave);
        try {
            helper.assertValueEqual(run(helper, "yolt grave list " + name), List.of(name + " has 1 grave:", line(grave, 0)),
                    "command output");
        } finally {
            store.remove(grave.id());
        }
        helper.succeed();
    }

    // A name with no graves is still an answer, so the command succeeded
    @GameTest
    public void listByOwnerWithNoGravesSaysSo(GameTestHelper helper) {
        String name = CommandGameTests.uniqueName("Nobody");
        List<Integer> results = new ArrayList<>();
        helper.assertValueEqual(CommandGameTests.run(helper.getLevel().getServer(), "yolt grave list " + name, results::add),
                List.of(name + " has no graves."), "command output");
        helper.assertValueEqual(results, List.of(1), "command result");
        helper.succeed();
    }

    // The age is in whole days, rounded down. A grave dated ahead of the clock, as after the clock was set back, is 0
    // days old. The records only live for this tick, so they need no head.
    @GameTest
    public void listShowsEachGravesAgeAndStacks(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        GraveStore store = GraveStore.get(level.getServer());
        long now = System.currentTimeMillis();
        Grave fiveDays = record(level.dimension(), helper.absolutePos(new BlockPos(1, 1, 1)), now - 5 * DAY - HOUR,
                new ItemStack(Items.DIAMOND));
        Grave oneDay = record(level.dimension(), helper.absolutePos(new BlockPos(2, 1, 1)), now - DAY - HOUR,
                new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_SWORD));
        Grave ahead = record(level.dimension(), helper.absolutePos(new BlockPos(3, 1, 1)), now + DAY,
                new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_SWORD));
        List<Grave> graves = List.of(fiveDays, oneDay, ahead);
        graves.forEach(store::put);
        try {
            List<String> out = run(helper, "yolt grave list");
            for (String line : List.of(at(fiveDays) + ", 5 days old, 1 stack", at(oneDay) + ", 1 day old, 2 stacks",
                    at(ahead) + ", 0 days old, 2 stacks")) {
                helper.assertTrue(out.contains(line), "list lacks '" + line + "': " + out);
            }
        } finally {
            graves.forEach(grave -> store.remove(grave.id()));
        }
        helper.succeed();
    }

    @GameTest
    public void removeDropsItemsAndDeletes(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            BlockPos pos = grave.pos();
            List<String> out = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(out, List.of("Removed Ghost's grave and dropped 3 stacks."), "command output");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isEmpty(), "record still there");
            helper.assertTrue(helper.getLevel().getBlockState(pos).isAir(), "head still there");
            helper.assertTrue(dropped(helper, grave, Items.DIAMOND) == 1, "diamond not dropped once");
            helper.assertTrue(dropped(helper, grave, Items.IRON_SWORD) == 1, "sword not dropped once");

            List<String> again = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(again, List.of("No grave at " + pos.getX() + " " + pos.getY() + " " + pos.getZ() + "."), "second output");
        } finally {
            cleanUp(helper, grave);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    // Removing a grave must never delete its items, so the stacks it drops never despawn
    @GameTest
    public void removedGraveItemsNeverDespawn(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            BlockPos pos = grave.pos();
            run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            List<ItemEntity> drops = dropsAt(helper, grave);
            helper.assertValueEqual(drops.size(), 3, "dropped stacks");
            for (ItemEntity drop : drops) {
                // ItemEntity.setUnlimitedLifetime sets this age, which the item's tick never counts up from
                helper.assertValueEqual(drop.getAge(), (int) Short.MIN_VALUE, drop.getItem() + "'s age");
            }
        } finally {
            cleanUp(helper, grave);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    @GameTest
    public void removeOneStackSaysStack(GameTestHelper helper) {
        // Only the grave head, so the reply has one stack to count
        Grave grave = makeGrave(helper, GraveItems.graveHead(ResolvableProfile.createUnresolved("Ghost")));
        try {
            BlockPos pos = grave.pos();
            List<String> out = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(out, List.of("Removed Ghost's grave and dropped 1 stack."), "command output");
        } finally {
            cleanUp(helper, grave);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    @GameTest
    public void removeWhileOpenDoesNotDuplicate(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        ServerPlayer player = TestPlayers.join(helper, "Looter", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        try {
            GraveMenus.open(player, grave);
            helper.assertTrue(player.containerMenu instanceof GraveMenu, "menu did not open");
            BlockPos pos = grave.pos();
            run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());

            helper.assertFalse(player.containerMenu instanceof GraveMenu, "menu still open");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isEmpty(), "record came back");
            helper.assertTrue(GraveMenus.containerFor(grave) == null, "shared container still registered");
            int diamonds = dropped(helper, grave, Items.DIAMOND) + player.getInventory().countItem(Items.DIAMOND);
            helper.assertValueEqual(diamonds, 1, "diamonds in the world");
        } finally {
            cleanUp(helper, grave, player);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    // Lava has reached the floor under and around the grave since it was made, and a stone rim keeps it there.
    // Burning takes a few ticks, so the count waits two seconds. No ceiling, which the search would take as a floor.
    @GameTest(maxTicks = 60, skyAccess = true)
    public void graveRemoveNeverDropsIntoLava(GameTestHelper helper) {
        Grave grave = makeGraveOverPool(helper);
        List<BlockPos> pool = new ArrayList<>();
        boolean waiting = false;
        try {
            for (int x = 0; x <= 4; x++) {
                for (int z = 0; z <= 4; z++) {
                    BlockPos pos = new BlockPos(x, 0, z);
                    boolean rim = x == 0 || x == 4 || z == 0 || z == 4;
                    helper.setBlock(pos, rim ? Blocks.STONE : Blocks.LAVA);
                    pool.add(pos);
                }
            }
            BlockPos pos = grave.pos();
            helper.assertTrue(helper.getLevel().getFluidState(pos.below()).is(FluidTags.LAVA), "no lava under the grave");
            List<String> out = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(out, List.of("Removed Ghost's grave and dropped 3 stacks."), "command output");

            helper.runAfterDelay(40, () -> {
                try {
                    List<ItemEntity> drops = helper.getEntities(EntityTypes.ITEM);
                    for (ItemEntity drop : drops) {
                        helper.assertFalse(drop.isInLava(), drop.getItem() + " is in lava at " + drop.blockPosition());
                    }
                    helper.assertValueEqual(drops.size(), 3, "dropped stacks left after two seconds");
                    helper.assertValueEqual(count(drops, stack -> stack.is(Items.DIAMOND)), 1, "diamonds left");
                    helper.assertValueEqual(count(drops, stack -> stack.is(Items.IRON_SWORD)), 1, "swords left");
                    helper.assertValueEqual(count(drops, GraveItems::isGraveHead), 1, "grave heads left");
                } finally {
                    removePool(helper, grave, pool);
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            if (!waiting) {
                removePool(helper, grave, pool);
            }
        }
    }

    // Lava covers the floor as far as the search looks, with the barrier walls and a stone rim around it
    @GameTest(skyAccess = true)
    public void graveRemoveRefusesWhenNoSpotIsSafe(GameTestHelper helper) {
        Grave grave = makeGraveOverPool(helper);
        List<BlockPos> pool = new ArrayList<>();
        try {
            for (int x = 0; x <= 6; x++) {
                for (int z = 0; z <= 6; z++) {
                    BlockPos pos = new BlockPos(x, 0, z);
                    helper.setBlock(pos, x == 6 || z == 6 ? Blocks.STONE : Blocks.LAVA);
                    pool.add(pos);
                }
            }
            BlockPos pos = grave.pos();
            List<String> out = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(out, List.of("Could not remove Ghost's grave: there is nowhere near it to drop its items safely."),
                    "command output");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isPresent(), "record removed");
            helper.assertTrue(helper.getLevel().getBlockState(pos).is(Blocks.PLAYER_HEAD), "head removed");
            helper.assertTrue(helper.getEntities(EntityTypes.ITEM).isEmpty(), "items dropped");
        } finally {
            removePool(helper, grave, pool);
        }
        helper.succeed();
    }

    // The command only takes a loaded spot, so a grave in a chunk nobody has loaded keeps its record, and the command
    // doesn't load the chunk to look. Only the record is there, as for a grave whose chunk unloaded.
    @GameTest
    public void removeRefusesUnloadedChunk(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        GraveStore store = GraveStore.get(level.getServer());
        ChunkPos chunk = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO).offset(-4000, 0, 4000));
        helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null, "the far chunk is loaded already");
        Grave grave = record(level.dimension(), chunk.getMiddleBlockPosition(64));
        store.put(grave);
        try {
            BlockPos pos = grave.pos();
            List<String> out = run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ());
            helper.assertValueEqual(out, List.of(Component.translatable("argument.pos.unloaded").getString()), "command output");
            helper.assertValueEqual(store.byId(grave.id()).map(stored -> stored.items().size()), Optional.of(2),
                    "stacks in the grave record");
            helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x(), chunk.z()) == null, "the command loaded the far chunk");
        } finally {
            store.remove(grave.id());
        }
        helper.succeed();
    }

    // A grave in a dimension the server doesn't have, as after the datapack that added it went. The command can't
    // name one, since it removes in its own dimension, so the removal is called as the command calls it. The record
    // stays for when the dimension is back.
    @GameTest
    public void removeLeavesGraveInMissingDimension(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        GraveStore store = GraveStore.get(server);
        ResourceKey<Level> missing = ResourceKey.create(Registries.DIMENSION,
                Identifier.fromNamespaceAndPath("you-only-live-twice-gametest", "nowhere"));
        helper.assertTrue(server.getLevel(missing) == null, "the made-up dimension is loaded");
        Grave grave = record(missing, new BlockPos(1, 64, 1));
        store.put(grave);
        try {
            List<Graves.Removal> result = new ArrayList<>(1);
            List<String> log = OfflineGameTests.yoltLog(() -> result.add(Graves.removeAndDrop(server, grave)));
            helper.assertTrue(result.get(0) instanceof Graves.Removal.DimensionNotLoaded, "removal result: " + result.get(0));
            helper.assertValueEqual(store.byId(grave.id()).map(stored -> stored.items().size()), Optional.of(2),
                    "stacks in the grave record");
            String line = "Could not remove Ghost's grave at " + missing.identifier() + " " + grave.pos()
                    + ": that dimension is not loaded";
            helper.assertValueEqual(log.stream().filter(entry -> entry.startsWith("Could not remove Ghost's grave")).toList(),
                    List.of(line), "the removal's log lines");
        } finally {
            store.remove(grave.id());
        }
        helper.succeed();
    }

    // The grave commands are for ops: a player without the level, typing them as a client does, can't list the graves,
    // remove one or purge them, and the grave stays as it was. The same typed list from an op does list it, so the typing
    // reaches the command.
    @GameTest
    public void nonOpCannotRunGraveCommands(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        TestPlayers.Recording player = TestPlayers.joinRecording(helper, "Nosy", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        BlockPos pos = grave.pos();
        String line = line(grave, 0);
        try {
            for (String command : List.of("yolt grave list", "yolt grave list Ghost",
                    "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ(), "yolt grave purge 0 confirm")) {
                helper.assertTrue(Commands.getParseException(helper.getLevel().getServer().getCommands().getDispatcher()
                        .parse(command, player.createCommandSourceStack())) != null, "'" + command + "' parses for a non-op");
                int from = player.messages.size();
                SkinGameTests.type(player, command);
                List<String> said = player.messages.subList(from, player.messages.size()).stream().map(Component::getString).toList();
                helper.assertFalse(said.contains(line), "'" + command + "' listed the grave to a non-op: " + said);
                helper.assertTrue(said.stream().noneMatch(text -> text.startsWith("Removed ") || text.startsWith("Deleted ")),
                        "'" + command + "' removed: " + said);
            }
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isPresent(), "the grave record went");
            helper.assertTrue(helper.getLevel().getBlockState(pos).is(Blocks.PLAYER_HEAD), "the grave head went");

            TestPlayers.op(player);
            int from = player.messages.size();
            SkinGameTests.type(player, "yolt grave list");
            helper.assertTrue(player.messages.subList(from, player.messages.size()).stream().map(Component::getString).toList()
                    .contains(line), "the op's typed list doesn't show the grave");
        } finally {
            TestPlayers.deop(player);
            cleanUp(helper, grave, player);
        }
        helper.succeed();
    }

    // The removal looks in the command's own dimension: from the console, which is in the Overworld, the Nether grave's
    // position finds nothing, and the same command run in the Nether removes it
    @GameTest
    public void removeUsesTheCommandsDimension(GameTestHelper helper) {
        ServerLevel nether = helper.getLevel().getServer().getLevel(Level.NETHER);
        helper.assertTrue(nether != null, "no nether");
        ResolvableProfile profile = ResolvableProfile.createUnresolved("Ghost");
        List<Grave> made = Graves.create(nether, helper.absolutePos(new BlockPos(2, 1, 2)), profile, UUID.randomUUID(), "Ghost",
                List.of(GraveItems.graveHead(profile), new ItemStack(Items.DIAMOND)));
        helper.assertValueEqual(made.size(), 1, "graves made");
        Grave grave = made.get(0);
        BlockPos pos = grave.pos();
        String at = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        // The console's own level must have the spot loaded, or the position is refused before any grave is looked for
        helper.getLevel().getChunk(pos);
        try {
            helper.assertValueEqual(run(helper, "yolt grave remove " + at), List.of("No grave at " + at + "."),
                    "output from the Overworld");
            helper.assertTrue(GraveStore.get(nether.getServer()).byId(grave.id()).isPresent(), "the Nether grave went");
            helper.assertValueEqual(run(helper, "execute in minecraft:the_nether run yolt grave remove " + at),
                    List.of("Removed Ghost's grave and dropped 2 stacks."), "output from the Nether");
            helper.assertTrue(GraveStore.get(nether.getServer()).byId(grave.id()).isEmpty(), "the Nether grave is still there");
            helper.assertTrue(nether.getBlockState(pos).isAir(), "the Nether grave's head is still there");
        } finally {
            GraveStore.get(nether.getServer()).remove(grave.id());
            nether.setBlock(pos, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            nether.getEntitiesOfClass(ItemEntity.class, new AABB(pos).inflate(3.0)).forEach(ItemEntity::discard);
        }
        helper.succeed();
    }

    // The list gives real positions, also to an op whose client sees shifted ones, as docs/commands.md says. Typed back
    // as that op, they are read in the op's own frame, which is somewhere else, so the grave stays.
    @GameTest
    public void listShowsRealPositionsToAnOpWithAnOffset(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        ServerPlayer op = OffsetTestKit.join(helper, "Shifted", GameType.SURVIVAL);
        BlockPos pos = grave.pos();
        String real = pos.getX() + " " + pos.getY() + " " + pos.getZ();
        try {
            helper.assertFalse(CoordinateOffsets.offset(op).isZero(), "the op has no offset");
            TestPlayers.op(op);
            int mark = OffsetTestKit.mark(op);
            OffsetTestKit.type(op, "yolt grave list");
            List<String> listed = chat(op, mark);
            helper.assertTrue(listed.contains(line(grave, 0)), "the op's client wasn't sent the real position: " + listed);

            mark = OffsetTestKit.mark(op);
            OffsetTestKit.type(op, "yolt grave remove " + real);
            List<String> removed = chat(op, mark);
            helper.assertTrue(removed.stream().noneMatch(text -> text.startsWith("Removed ")), "the typed real position removed: " + removed);
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isPresent(), "the grave record went");
            helper.assertTrue(helper.getLevel().getBlockState(pos).is(Blocks.PLAYER_HEAD), "the grave head went");
        } finally {
            TestPlayers.deop(op);
            cleanUp(helper, grave, op);
        }
        helper.succeed();
    }

    // Relative coordinates are read from where the op stands
    @GameTest
    public void removeWithRelativeCoordinatesFromAPlayer(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        ServerPlayer op = TestPlayers.join(helper, "Standing", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        try {
            TestPlayers.op(op);
            BlockPos pos = grave.pos();
            op.teleportTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
            helper.assertValueEqual(SkinGameTests.console(op.createCommandSourceStack(), "yolt grave remove ~ ~ ~"),
                    List.of("Removed Ghost's grave and dropped 3 stacks."), "command output");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isEmpty(), "the grave is still there");
        } finally {
            TestPlayers.deop(op);
            cleanUp(helper, grave, op);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    // With no grave anywhere the list still answers, and counts as done. Every record is taken out and put back in this
    // tick, so no other test sees the store empty.
    @GameTest
    public void emptyListSaysNoGraves(GameTestHelper helper) {
        GraveStore store = GraveStore.get(helper.getLevel().getServer());
        List<Grave> all = List.copyOf(store.all());
        List<Integer> results = new ArrayList<>();
        List<String> output;
        try {
            all.forEach(grave -> store.remove(grave.id()));
            output = CommandGameTests.run(helper.getLevel().getServer(), "yolt grave list", results::add);
        } finally {
            all.forEach(store::put);
        }
        helper.assertValueEqual(output, List.of("No graves."), "command output");
        helper.assertValueEqual(results, List.of(1), "command result");
        helper.succeed();
    }

    // The list's result is how many graves there are, which execute store and a command block read
    @GameTest
    public void listResultIsTheGraveCount(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            List<Integer> results = new ArrayList<>();
            CommandGameTests.run(helper.getLevel().getServer(), "yolt grave list", results::add);
            helper.assertValueEqual(results, List.of(GraveStore.get(helper.getLevel().getServer()).all().size()), "command result");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // A command block is an admin's too: it runs the list, which counts as one success, and its last output line is the
    // grave. A command block counts each successful run once, whatever the command returns, so only this grave is in the
    // store while it runs: another test's graves would change the lines, not the count.
    @GameTest
    public void commandBlockCanListGraves(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        BlockPos blockAt = new BlockPos(4, 1, 4);
        try {
            helper.setBlock(blockAt, Blocks.COMMAND_BLOCK);
            CommandBlockEntity block = (CommandBlockEntity) helper.getBlockEntity(blockAt, CommandBlockEntity.class);
            block.getCommandBlock().setTrackOutput(true);
            block.getCommandBlock().setCommand("yolt grave list");
            helper.assertTrue(withOnly(helper, List.of(grave), () -> block.getCommandBlock().performCommand(helper.getLevel())),
                    "the command block did not run");
            helper.assertValueEqual(block.getCommandBlock().getSuccessCount(), 1, "the command block's success count");
            String last = block.getCommandBlock().getLastOutput().getString();
            helper.assertTrue(last.endsWith(line(grave, 0)), "the last output isn't the grave's line: " + last);
        } finally {
            helper.setBlock(blockAt, Blocks.AIR);
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // The log says who removed which grave, where, and how much it dropped
    @GameTest
    public void removeIsLoggedWithWhoAndHowMany(GameTestHelper helper) {
        Grave grave = makeGrave(helper);
        try {
            BlockPos pos = grave.pos();
            List<String> log = OfflineGameTests.yoltLog(() ->
                    run(helper, "yolt grave remove " + pos.getX() + " " + pos.getY() + " " + pos.getZ()));
            helper.assertValueEqual(log.stream().filter(line -> line.contains(" removed ")).toList(),
                    List.of("Server removed Ghost's grave at " + grave.dimension().identifier() + " " + pos + " and dropped 3 stacks"),
                    "the removal's log lines");
        } finally {
            cleanUp(helper, grave);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    // Without confirm the purge only says what would go: how many graves are older than the days given, and whose. An
    // owner with two is named once. Nothing changes.
    @GameTest
    public void purgeWithoutConfirmOnlySaysWhatWouldGo(GameTestHelper helper) {
        Grave old = aged(helper, makeGrave(helper, new BlockPos(1, 1, 1), "Ghost"), 40);
        Grave older = aged(helper, makeGrave(helper, new BlockPos(4, 1, 1), "Wisp"), 400);
        Grave alsoOld = aged(helper, makeGrave(helper, new BlockPos(1, 1, 4), "Ghost"), 31);
        Grave recent = aged(helper, makeGrave(helper, new BlockPos(4, 1, 4), "Shade"), 10);
        List<Grave> graves = List.of(old, older, alsoOld, recent);
        GraveStore store = GraveStore.get(helper.getLevel().getServer());
        try {
            int writes = store.writes();
            List<Integer> results = new ArrayList<>();
            List<String> out = withOnly(helper, graves,
                    () -> CommandGameTests.run(helper.getLevel().getServer(), "yolt grave purge 30", results::add));
            helper.assertValueEqual(out, List.of("3 graves older than 30 days would be deleted with their items: Ghost, Wisp."
                    + " Add confirm to the command to do it."), "command output");
            helper.assertValueEqual(results, List.of(3), "command result");
            for (Grave grave : graves) {
                helper.assertTrue(store.byId(grave.id()).isPresent(), grave.ownerName() + "'s grave record went");
                helper.assertTrue(GraveBlocks.isOwnHead(helper.getLevel(), grave.pos(), grave), grave.ownerName() + "'s head went");
            }
            helper.assertValueEqual(store.writes(), writes, "grave file saves");
        } finally {
            graves.forEach(grave -> cleanUp(helper, grave));
        }
        helper.succeed();
    }

    // With confirm the old graves go for good: record, head and items, with nothing dropped. A newer grave stays. The
    // grave file is saved once, at the end, and holds the purge.
    @GameTest
    public void purgeWithConfirmDeletesOldGravesForGood(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        Grave old = aged(helper, makeGrave(helper, new BlockPos(1, 1, 1), "Ghost"), 40);
        Grave older = aged(helper, makeGrave(helper, new BlockPos(4, 1, 1), "Wisp"), 400);
        Grave recent = aged(helper, makeGrave(helper, new BlockPos(4, 1, 4), "Shade"), 10);
        List<Grave> graves = List.of(old, older, recent);
        GraveStore store = GraveStore.get(server);
        try {
            int writes = store.writes();
            List<Integer> results = new ArrayList<>();
            List<String> out = withOnly(helper, graves, () -> CommandGameTests.run(server, "yolt grave purge 30 confirm", results::add));
            helper.assertValueEqual(out, List.of("Deleted 2 graves older than 30 days with their items: Ghost, Wisp."),
                    "command output");
            helper.assertValueEqual(results, List.of(2), "command result");
            for (Grave gone : List.of(old, older)) {
                helper.assertTrue(store.byId(gone.id()).isEmpty(), gone.ownerName() + "'s grave record is still there");
                helper.assertTrue(helper.getLevel().getBlockState(gone.pos()).isAir(), gone.ownerName() + "'s head is still there");
            }
            helper.assertTrue(store.byId(recent.id()).isPresent(), "the newer grave's record went");
            helper.assertTrue(GraveBlocks.isOwnHead(helper.getLevel(), recent.pos(), recent), "the newer grave's head went");
            helper.assertTrue(helper.getEntities(EntityTypes.ITEM).isEmpty(), "the purge dropped items");
            helper.assertValueEqual(store.writes(), writes + 1, "grave file saves");
            List<UUID> onDisk = GraveStoreGameTests.onDisk(server).stream().map(Grave::id).toList();
            helper.assertFalse(onDisk.contains(old.id()) || onDisk.contains(older.id()), "a purged grave is still in the grave file");
            helper.assertTrue(onDisk.contains(recent.id()), "the newer grave is not in the grave file");
        } finally {
            graves.forEach(grave -> cleanUp(helper, grave));
            helper.getEntities(EntityTypes.ITEM).forEach(ItemEntity::discard);
        }
        helper.succeed();
    }

    // Nothing old enough: both forms say so, count as done and save nothing. One day is a day.
    @GameTest
    public void purgeWithNothingOldEnoughChangesNothing(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        Grave grave = aged(helper, makeGrave(helper, new BlockPos(2, 1, 2), "Ghost"), 10);
        GraveStore store = GraveStore.get(server);
        try {
            int writes = store.writes();
            List<Integer> results = new ArrayList<>();
            List<String> out = withOnly(helper, List.of(grave), () -> {
                List<String> said = new ArrayList<>(CommandGameTests.run(server, "yolt grave purge 30", results::add));
                said.addAll(CommandGameTests.run(server, "yolt grave purge 30 confirm", results::add));
                said.addAll(CommandGameTests.run(server, "yolt grave purge 1", results::add));
                return said;
            });
            helper.assertValueEqual(out, List.of("No grave older than 30 days would be deleted.",
                    "No grave older than 30 days was deleted.",
                    "1 grave older than 1 day would be deleted with its items: Ghost. Add confirm to the command to do it."),
                    "command output");
            helper.assertValueEqual(results, List.of(1, 1, 1), "command results");
            helper.assertTrue(store.byId(grave.id()).isPresent(), "the grave record went");
            helper.assertValueEqual(store.writes(), writes, "grave file saves");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // A locked-out owner's grave holds the head a revive paper is made from, so the purge leaves it, and says so
    @GameTest
    public void purgeLeavesGravesOfLockedOutOwners(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        String name = CommandGameTests.uniqueName("Locked");
        Grave locked = aged(helper, makeGrave(helper, new BlockPos(1, 1, 1), name), 40);
        Grave free = aged(helper, makeGrave(helper, new BlockPos(4, 1, 4), "Ghost"), 40);
        List<Grave> graves = List.of(locked, free);
        DeathLockout.recordDeath(locked.owner(), name);
        try {
            helper.assertTrue(DeathLockout.refusal(locked.owner(), name) != null, "the death did not lock " + name + " out");
            List<String> out = withOnly(helper, graves, () -> {
                List<String> said = new ArrayList<>(CommandGameTests.run(server, "yolt grave purge 30"));
                said.addAll(CommandGameTests.run(server, "yolt grave purge 30 confirm"));
                return said;
            });
            String stays = " 1 grave stays because the owner is locked out: " + name + ".";
            helper.assertValueEqual(out, List.of(
                    "1 grave older than 30 days would be deleted with its items: Ghost." + stays + " Add confirm to the command to do it.",
                    "Deleted 1 grave older than 30 days with its items: Ghost." + stays), "command output");
            GraveStore store = GraveStore.get(server);
            helper.assertTrue(store.byId(locked.id()).isPresent(), "the locked-out owner's grave record went");
            helper.assertTrue(GraveBlocks.isOwnHead(helper.getLevel(), locked.pos(), locked), "the locked-out owner's head went");
            helper.assertTrue(store.byId(free.id()).isEmpty(), "the other grave is still there");
        } finally {
            DeathLockout.revive(locked.owner(), name, "console");
            graves.forEach(grave -> cleanUp(helper, grave));
        }
        helper.succeed();
    }

    // A grave also holds another player's way back when it has their grave head or a revive paper for them, loose, in a
    // shulker box or in a bundle. While that player is locked out the purge leaves it, and names it in a sentence of its
    // own with whose way back it holds. One with the head of a player who isn't locked out goes as any other does.
    @GameTest
    public void purgeLeavesGravesHoldingALockedOutPlayersWayBack(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        String name = CommandGameTests.uniqueName("Held");
        UUID held = UUID.randomUUID();
        ResolvableProfile locked = ResolvableProfile.createResolved(new GameProfile(held, name));
        ResolvableProfile free = ResolvableProfile.createResolved(new GameProfile(UUID.randomUUID(), "Freed"));
        ItemStack box = new ItemStack(Items.SHULKER_BOX);
        box.set(DataComponents.CONTAINER, ItemContainerContents.fromItems(List.of(ReviveGameTests.reviveHead(locked, 1))));
        ItemStack bundle = new ItemStack(Items.BUNDLE);
        bundle.set(DataComponents.BUNDLE_CONTENTS, new BundleContents(List.of(
                ItemStackTemplate.fromNonEmptyStack(GraveItems.graveHead(locked)))));
        Grave withHead = aged(helper, makeGrave(helper, new BlockPos(1, 1, 1), "Ghost", GraveItems.graveHead(locked)), 40);
        Grave inBundle = aged(helper, makeGrave(helper, new BlockPos(4, 1, 1), "Kai", bundle), 40);
        Grave inBox = aged(helper, makeGrave(helper, new BlockPos(1, 1, 4), "Wisp", box), 40);
        Grave other = aged(helper, makeGrave(helper, new BlockPos(4, 1, 4), "Shade", GraveItems.graveHead(free)), 40);
        List<Grave> graves = List.of(withHead, inBundle, inBox, other);
        DeathLockout.recordDeath(held, name);
        try {
            helper.assertTrue(DeathLockout.refusal(held, name) != null, "the death did not lock " + name + " out");
            List<String> out = withOnly(helper, graves, () -> {
                List<String> said = new ArrayList<>(CommandGameTests.run(server, "yolt grave purge 30"));
                said.addAll(CommandGameTests.run(server, "yolt grave purge 30 confirm"));
                return said;
            });
            String stay = " 3 graves stay because they hold a locked-out player's grave head or revive paper: Ghost (" + name
                    + "), Kai (" + name + "), Wisp (" + name + ").";
            helper.assertValueEqual(out, List.of(
                    "1 grave older than 30 days would be deleted with its items: Shade." + stay
                            + " Add confirm to the command to do it.",
                    "Deleted 1 grave older than 30 days with its items: Shade." + stay), "command output");
            GraveStore store = GraveStore.get(server);
            for (Grave kept : List.of(withHead, inBundle, inBox)) {
                helper.assertTrue(store.byId(kept.id()).isPresent(), kept.ownerName() + "'s grave record went");
            }
            helper.assertTrue(store.byId(other.id()).isEmpty(), "the grave with a free player's head is still there");
        } finally {
            DeathLockout.revive(held, name, "console");
            graves.forEach(grave -> cleanUp(helper, grave));
        }
        helper.succeed();
    }

    // Whose way back a grave holds is asked of the death log as its owner is, and before them: when the log can't tell,
    // nothing changes and the log names that player
    @GameTest
    public void purgeRefusesWhenItCannotTellWhetherAHeldHeadsPlayerIsLockedOut(GameTestHelper helper) {
        String name = CommandGameTests.uniqueName("Held");
        ResolvableProfile profile = ResolvableProfile.createResolved(new GameProfile(UUID.randomUUID(), name));
        Grave grave = aged(helper, makeGrave(helper, new BlockPos(2, 1, 2), "Ghost", GraveItems.graveHead(profile)), 40);
        DeathStore real = DeathLockout.swapStoreForTesting(null);
        List<String> log;
        List<String> out = new ArrayList<>();
        List<Integer> results = new ArrayList<>();
        int writes = GraveStore.get(helper.getLevel().getServer()).writes();
        try {
            log = OfflineGameTests.yoltLog(() -> out.addAll(purgeBothWays(helper, grave, results)));
        } finally {
            DeathLockout.swapStoreForTesting(real);
        }
        try {
            helper.assertValueEqual(out, List.of(PURGE_REFUSED, PURGE_REFUSED), "command output");
            helper.assertValueEqual(results, List.of(0, 0), "command results");
            helper.assertValueEqual(log.stream().filter(line -> line.contains("locked out")).toList(),
                    List.of("Death store is closed, could not tell whether " + name + " is locked out",
                            "Death store is closed, could not tell whether " + name + " is locked out"), "the purge's log lines");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isPresent(), "the grave record went");
            helper.assertValueEqual(GraveStore.get(helper.getLevel().getServer()).writes(), writes, "grave file saves");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // The lockout is on but its death store isn't open, so the purge can't tell whose grave holds a revive token. A login
    // would let the player in then; a purge changes nothing, in either form, says so and logs why.
    @GameTest
    public void purgeRefusesWhileTheDeathStoreIsNotOpen(GameTestHelper helper) {
        Grave grave = aged(helper, makeGrave(helper), 40);
        DeathStore real = DeathLockout.swapStoreForTesting(null);
        List<String> log;
        List<String> out = new ArrayList<>();
        List<Integer> results = new ArrayList<>();
        int writes = GraveStore.get(helper.getLevel().getServer()).writes();
        try {
            log = OfflineGameTests.yoltLog(() -> out.addAll(purgeBothWays(helper, grave, results)));
        } finally {
            DeathLockout.swapStoreForTesting(real);
        }
        try {
            helper.assertValueEqual(out, List.of(PURGE_REFUSED, PURGE_REFUSED), "command output");
            helper.assertValueEqual(results, List.of(0, 0), "command results");
            helper.assertValueEqual(log.stream().filter(line -> line.contains("locked out")).toList(),
                    List.of("Death store is closed, could not tell whether Ghost is locked out",
                            "Death store is closed, could not tell whether Ghost is locked out"), "the purge's log lines");
            assertUntouched(helper, grave, writes);
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // The same when the death store is open but every read of it fails
    @GameTest
    public void purgeRefusesWhenTheDeathLogCannotBeRead(GameTestHelper helper) throws IOException {
        Grave grave = aged(helper, makeGrave(helper), 40);
        List<LogEvent> log;
        List<String> out = new ArrayList<>();
        List<Integer> results = new ArrayList<>();
        int writes = GraveStore.get(helper.getLevel().getServer()).writes();
        try (LockoutGameTests.OwnStore own = new LockoutGameTests.OwnStore()) {
            own.store().close();
            log = OfflineGameTests.yoltEvents(() -> out.addAll(purgeBothWays(helper, grave, results)));
        }
        try {
            helper.assertValueEqual(out, List.of(PURGE_REFUSED, PURGE_REFUSED), "command output");
            helper.assertValueEqual(results, List.of(0, 0), "command results");
            List<LogEvent> errors = log.stream().filter(event -> event.getLevel() == org.apache.logging.log4j.Level.ERROR).toList();
            helper.assertValueEqual(errors.stream().map(event -> event.getMessage().getFormattedMessage()).toList(),
                    List.of("Could not read the death log of Ghost to tell whether they are locked out",
                            "Could not read the death log of Ghost to tell whether they are locked out"), "the purge's error lines");
            helper.assertTrue(errors.stream().allMatch(event -> event.getThrown() != null), "an error line came without its cause");
            assertUntouched(helper, grave, writes);
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // With the lockout off nobody is locked out, so a purge needs no death store and goes ahead
    @GameTest
    public void purgeWithTheLockoutOffNeedsNoDeathStore(GameTestHelper helper) {
        Grave grave = aged(helper, makeGrave(helper), 40);
        YoltConfig config = Settings.get();
        boolean lockoutBefore = config.deathLockout.enabled;
        DeathStore real = DeathLockout.swapStoreForTesting(null);
        List<String> out;
        try {
            config.deathLockout.enabled = false;
            out = withOnly(helper, List.of(grave), () -> run(helper, "yolt grave purge 30 confirm"));
        } finally {
            config.deathLockout.enabled = lockoutBefore;
            DeathLockout.swapStoreForTesting(real);
        }
        try {
            helper.assertValueEqual(out, List.of("Deleted 1 grave older than 30 days with its items: Ghost."), "command output");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isEmpty(), "the grave record is still there");
            helper.assertTrue(helper.getLevel().getBlockState(grave.pos()).isAir(), "the grave head is still there");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // A grave in a dimension the server doesn't have, as after the datapack that added it went, is skipped and named. Its
    // record stays for when the dimension is back.
    @GameTest
    public void purgeSkipsGravesInDimensionsNotLoaded(GameTestHelper helper) {
        MinecraftServer server = helper.getLevel().getServer();
        GraveStore store = GraveStore.get(server);
        ResourceKey<Level> missing = ResourceKey.create(Registries.DIMENSION,
                Identifier.fromNamespaceAndPath("you-only-live-twice-gametest", "nowhere"));
        helper.assertTrue(server.getLevel(missing) == null, "the made-up dimension is loaded");
        Grave grave = record(missing, new BlockPos(1, 64, 1), System.currentTimeMillis() - 40 * DAY,
                new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_SWORD));
        store.put(grave);
        try {
            int writes = store.writes();
            List<String> out = withOnly(helper, List.of(grave), () -> {
                List<String> said = new ArrayList<>(CommandGameTests.run(server, "yolt grave purge 30"));
                said.addAll(CommandGameTests.run(server, "yolt grave purge 30 confirm"));
                return said;
            });
            String skipped = " 1 grave is skipped because the dimension is not loaded: Ghost in " + missing.identifier() + ".";
            helper.assertValueEqual(out, List.of("No grave older than 30 days would be deleted." + skipped,
                    "No grave older than 30 days was deleted." + skipped), "command output");
            helper.assertValueEqual(store.byId(grave.id()).map(stored -> stored.items().size()), Optional.of(2),
                    "stacks in the grave record");
            helper.assertValueEqual(store.writes(), writes, "grave file saves");
        } finally {
            store.remove(grave.id());
        }
        helper.succeed();
    }

    // A looter with the grave open when it goes is left with nothing to take: the menu closes, and the container it showed
    // is emptied, as for a removal
    @GameTest
    public void purgeClosesMenusOnTheGravesItDeletes(GameTestHelper helper) {
        Grave grave = aged(helper, makeGrave(helper), 40);
        ServerPlayer player = TestPlayers.join(helper, "Looter", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        try {
            GraveMenus.open(player, grave);
            helper.assertTrue(player.containerMenu instanceof GraveMenu, "menu did not open");
            Container shown = GraveMenus.containerFor(grave);
            helper.assertTrue(shown != null && !shown.isEmpty(), "the open grave shows nothing");
            withOnly(helper, List.of(grave), () -> run(helper, "yolt grave purge 30 confirm"));

            helper.assertFalse(player.containerMenu instanceof GraveMenu, "menu still open");
            helper.assertTrue(GraveMenus.containerFor(grave) == null, "shared container still registered");
            helper.assertTrue(shown.isEmpty(), "the container the menu showed still holds items");
            helper.assertTrue(GraveStore.get(helper.getLevel().getServer()).byId(grave.id()).isEmpty(), "record still there");
            helper.assertValueEqual(player.getInventory().countItem(Items.DIAMOND) + dropped(helper, grave, Items.DIAMOND), 0,
                    "diamonds in the world");
        } finally {
            cleanUp(helper, grave, player);
            discardDrops(helper, grave);
        }
        helper.succeed();
    }

    // The log says who purged which grave, where, and how much went with it
    @GameTest
    public void purgeLogsEachGraveItDeletes(GameTestHelper helper) {
        Grave grave = aged(helper, makeGrave(helper), 40);
        try {
            List<String> log = OfflineGameTests.yoltLog(() ->
                    withOnly(helper, List.of(grave), () -> run(helper, "yolt grave purge 30 confirm")));
            helper.assertValueEqual(log.stream().filter(line -> line.contains(" purged ")).toList(),
                    List.of("Server purged Ghost's grave at " + grave.dimension().identifier() + " " + grave.pos()
                            + " and deleted 3 stacks"), "the purge's log lines");
        } finally {
            cleanUp(helper, grave);
        }
        helper.succeed();
    }

    // What the player's client was shown in chat since packet "from"
    private static List<String> chat(ServerPlayer player, int from) {
        return OffsetTestKit.sent(player, from, ClientboundSystemChatPacket.class).stream()
                .map(packet -> packet.content().getString())
                .toList();
    }

    // Only a record, with no head block, holding the grave head and a diamond
    private static Grave record(ResourceKey<Level> dimension, BlockPos pos) {
        ResolvableProfile profile = ResolvableProfile.createUnresolved("Ghost");
        return new Grave(UUID.randomUUID(), UUID.randomUUID(), "Ghost", profile, dimension, pos,
                List.of(GraveItems.graveHead(profile), new ItemStack(Items.DIAMOND)), 1L);
    }

    // Only a record of Ghost's, made at createdAt
    private static Grave record(ResourceKey<Level> dimension, BlockPos pos, long createdAt, ItemStack... items) {
        return new Grave(UUID.randomUUID(), UUID.randomUUID(), "Ghost", ResolvableProfile.createUnresolved("Ghost"), dimension, pos,
                List.of(items), createdAt);
    }

    // The preview, then the purge itself, with only this grave in the store
    private static List<String> purgeBothWays(GameTestHelper helper, Grave grave, List<Integer> results) {
        MinecraftServer server = helper.getLevel().getServer();
        return withOnly(helper, List.of(grave), () -> {
            List<String> said = new ArrayList<>(CommandGameTests.run(server, "yolt grave purge 30", results::add));
            said.addAll(CommandGameTests.run(server, "yolt grave purge 30 confirm", results::add));
            return said;
        });
    }

    // The grave is whole, and the grave file wasn't saved for it
    private static void assertUntouched(GameTestHelper helper, Grave grave, int writes) {
        GraveStore store = GraveStore.get(helper.getLevel().getServer());
        helper.assertValueEqual(store.byId(grave.id()).map(stored -> stored.items().size()), Optional.of(3), "stacks in the grave record");
        helper.assertTrue(GraveBlocks.isOwnHead(helper.getLevel(), grave.pos(), grave), "the grave head went");
        helper.assertTrue(dropsAt(helper, grave).isEmpty(), "the purge dropped items");
        helper.assertValueEqual(store.writes(), writes, "grave file saves");
    }

    // The grave as if made that many days ago, and an hour, stored in place of the one just made
    private static Grave aged(GameTestHelper helper, Grave grave, long days) {
        Grave old = new Grave(grave.id(), grave.owner(), grave.ownerName(), grave.profile(), grave.dimension(), grave.pos(),
                grave.items(), System.currentTimeMillis() - days * DAY - HOUR, grave.deathPos(), grave.compassPending());
        GraveStore.get(helper.getLevel().getServer()).put(old);
        return old;
    }

    // The same record under another owner, with an id of their own
    private static Grave owned(Grave grave, String owner) {
        return new Grave(grave.id(), UUID.randomUUID(), owner, ResolvableProfile.createUnresolved(owner), grave.dimension(),
                grave.pos(), grave.items(), grave.createdAt());
    }

    // The owner, dimension and real position, as a list line starts
    private static String at(Grave grave) {
        BlockPos pos = grave.pos();
        return grave.ownerName() + " " + grave.dimension().identifier() + " " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
    }

    // The grave's line in the list, for a grave that many whole days old
    private static String line(Grave grave, long days) {
        int stacks = grave.items().size();
        return at(grave) + ", " + (days == 1 ? "1 day" : days + " days") + " old, " + (stacks == 1 ? "1 stack" : stacks + " stacks");
    }

    // Its line as listed now
    private static String line(Grave grave) {
        return line(grave, Math.max(0, System.currentTimeMillis() - grave.createdAt()) / DAY);
    }

    // Runs the action with only these graves in the store. Every other record is taken out and put back in this tick, so
    // no other test sees it gone, and nothing the action does can reach another test's graves.
    private static <T> T withOnly(GameTestHelper helper, List<Grave> graves, Supplier<T> action) {
        GraveStore store = GraveStore.get(helper.getLevel().getServer());
        Set<UUID> ours = new HashSet<>();
        graves.forEach(grave -> ours.add(grave.id()));
        List<Grave> others = store.all().stream().filter(grave -> !ours.contains(grave.id())).toList();
        try {
            others.forEach(grave -> store.remove(grave.id()));
            return action.get();
        } finally {
            others.forEach(store::put);
        }
    }

    private static int count(List<ItemEntity> drops, Predicate<ItemStack> which) {
        return drops.stream().map(ItemEntity::getItem).filter(which).mapToInt(ItemStack::getCount).sum();
    }

    private static void removePool(GameTestHelper helper, Grave grave, List<BlockPos> pool) {
        cleanUp(helper, grave);
        helper.getEntities(EntityTypes.ITEM).forEach(ItemEntity::discard);
        for (BlockPos pos : pool) {
            helper.setBlock(pos, Blocks.AIR);
        }
    }

    private static Grave makeGrave(GameTestHelper helper) {
        ResolvableProfile profile = ResolvableProfile.createUnresolved("Ghost");
        return makeGrave(helper, GraveItems.graveHead(profile), new ItemStack(Items.DIAMOND), new ItemStack(Items.IRON_SWORD));
    }

    // Made on a block that the pool then replaces, since a grave made in open air would drop to the floor
    private static Grave makeGraveOverPool(GameTestHelper helper) {
        helper.setBlock(new BlockPos(2, 0, 2), Blocks.STONE);
        return makeGrave(helper);
    }

    // The owner's grave near the spot, with their grave head, a diamond, a sword and anything else given
    private static Grave makeGrave(GameTestHelper helper, BlockPos near, String owner, ItemStack... more) {
        ResolvableProfile profile = ResolvableProfile.createUnresolved(owner);
        List<ItemStack> items = new ArrayList<>(List.of(GraveItems.graveHead(profile), new ItemStack(Items.DIAMOND),
                new ItemStack(Items.IRON_SWORD)));
        items.addAll(List.of(more));
        List<Grave> made = Graves.create(helper.getLevel(), helper.absolutePos(near), profile, UUID.randomUUID(), owner, items);
        helper.assertValueEqual(made.size(), 1, "graves made");
        return made.get(0);
    }

    private static Grave makeGrave(GameTestHelper helper, ItemStack... items) {
        ResolvableProfile profile = ResolvableProfile.createUnresolved("Ghost");
        List<ItemStack> stacks = List.of(items);
        List<Grave> made = Graves.create(helper.getLevel(), helper.absolutePos(new BlockPos(2, 1, 2)), profile,
                UUID.randomUUID(), "Ghost", stacks);
        helper.assertValueEqual(made.size(), 1, "graves made");
        return made.get(0);
    }

    private static List<ItemEntity> dropsAt(GameTestHelper helper, Grave grave) {
        return helper.getLevel().getEntitiesOfClass(ItemEntity.class, new net.minecraft.world.phys.AABB(grave.pos()).inflate(2));
    }

    private static int dropped(GameTestHelper helper, Grave grave, net.minecraft.world.item.Item item) {
        return dropsAt(helper, grave).stream().filter(e -> e.getItem().is(item)).mapToInt(e -> e.getItem().getCount()).sum();
    }

    private static void discardDrops(GameTestHelper helper, Grave grave) {
        dropsAt(helper, grave).forEach(ItemEntity::discard);
    }

    private static void cleanUp(GameTestHelper helper, Grave grave, ServerPlayer... players) {
        for (ServerPlayer player : players) {
            TestPlayers.leave(player);
        }
        GraveStore.get(helper.getLevel().getServer()).remove(grave.id());
        helper.getLevel().setBlock(grave.pos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
    }

    private static List<String> run(GameTestHelper helper, String command) {
        MinecraftServer server = helper.getLevel().getServer();
        ServerLevel level = helper.getLevel();
        List<String> output = new ArrayList<>();
        CommandSource capture = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                output.add(message.getString());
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
        };
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(capture).withLevel(level), command);
        return output;
    }
}
