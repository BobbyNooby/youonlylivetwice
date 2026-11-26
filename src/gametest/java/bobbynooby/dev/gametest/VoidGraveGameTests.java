package bobbynooby.dev.gametest;

import bobbynooby.dev.bodies.Bodies;
import bobbynooby.dev.bodies.BodyExpiry;
import bobbynooby.dev.bodies.BodyRecord;
import bobbynooby.dev.bodies.BodySnapshot;
import bobbynooby.dev.bodies.BodyStore;
import bobbynooby.dev.bodies.Kills;
import bobbynooby.dev.config.BodyDuration;
import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.graves.Grave;
import bobbynooby.dev.graves.GraveBlocks;
import bobbynooby.dev.graves.GraveItems;
import bobbynooby.dev.graves.GravePlacement;
import bobbynooby.dev.graves.GraveStore;
import bobbynooby.dev.graves.Graves;
import bobbynooby.dev.graves.LastGround;
import bobbynooby.dev.offline.OfflinePlayerData;
import com.mojang.authlib.GameProfile;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ResolvableProfile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.dimension.end.EnderDragonFight;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;

// Deaths over the void. The test world is flat and solid to the bottom in every dimension, so each test digs its own
// hole down through the world and puts every block back in finally. Positions are absolute.
public class VoidGraveGameTests {
    // The world spawn is moved to the Nether, so the test runs apart from the others
    private static final String VOID_SPAWN = "you-only-live-twice-gametest:void_spawn";

    // A shaft through the floor; the death is below the world in it
    @GameTest(skyAccess = true)
    public void overworldVoidDeathUsesNeighbourSurface(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            dig(level, shaft, before);
            BlockPos result = GravePlacement.find(level, belowWorld(level, shaft), store(level));
            // Straight beside the shaft is the nearest land; a corner of it is further
            helper.assertValueEqual(flatDistanceSqr(result, shaft), 1L, "grave's distance from the shaft, squared");
            helper.assertValueEqual(result.getY(), shaft.getY(), "grave height");
            assertOnSolid(helper, level, result);
        } finally {
            putBack(level, before);
        }
        helper.succeed();
    }

    // A 3 by 3 hole through the End's floor, with the death under its middle. The test's structure is millions out, so
    // a box check that squares in ints would take every spot there and leave only the last resort.
    @GameTest(dimension = "minecraft:the_end", skyAccess = true)
    public void endVoidDeathNearLandLandsOnLand(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos middle = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    dig(level, middle.offset(dx, 0, dz), before);
                }
            }
            BlockPos result = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            helper.assertTrue(Math.abs(result.getX() - middle.getX()) > 1 || Math.abs(result.getZ() - middle.getZ()) > 1,
                    "grave in the hole at " + result);
            // One of the four floor blocks straight out from the middle; the hole's corners are further
            helper.assertValueEqual(flatDistanceSqr(result, middle), 4L, "grave's distance from the hole's middle, squared");
            helper.assertValueEqual(result.getY(), middle.getY(), "grave height");
            assertOnSolid(helper, level, result);
        } finally {
            putBack(level, before);
        }
        helper.succeed();
    }

    // A 7 by 7 hole, so the nearest land is 4 out from the middle. graves.voidSearchRadius 16 finds it; at 3 the search
    // stays inside the hole and the grave goes to the End's fixed spot beside the exit portal instead.
    @GameTest(dimension = "minecraft:the_end", skyAccess = true)
    public void voidSearchRadiusLimitsTheLandSearch(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos middle = helper.absolutePos(new BlockPos(3, 0, 3));
        YoltConfig.GravesSection graves = Settings.get().graves;
        int radiusBefore = graves.voidSearchRadius;
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    dig(level, middle.offset(dx, 0, dz), before);
                }
            }
            BlockPos near = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            helper.assertValueEqual(flatDistanceSqr(near, middle), 16L, "grave's distance from the hole's middle, squared, at 16");

            graves.voidSearchRadius = 3;
            BlockPos fixed = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            long fromPortal = flatDistanceSqr(fixed, EnderDragonFight.getPodiumLocation(BlockPos.ZERO));
            helper.assertTrue(fromPortal <= 49, "grave not beside the exit portal at 3: " + fixed);
            assertOnSolid(helper, level, fixed);
        } finally {
            graves.voidSearchRadius = radiusBefore;
            putBack(level, before);
        }
        helper.succeed();
    }

    // Far out over the End's void, in a chunk loaded for this test alone and dug out wherever the land search reads,
    // with a block of land on one side of the death's column at a time. graves.voidSearchRadius 2 finds the land 2 out
    // on each side, and not 3 out, where the grave goes beside the exit portal instead. Each side on its own, so a
    // bound that is off on one side only fails too; 2, so every column the search reads stays inside the chunk. Set and
    // put back in this tick.
    @GameTest
    public void voidSearchRadiusReachesLandExactlyAtItOnEachSide(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(0, 312);
        BlockPos column = new BlockPos(chunk.getMiddleBlockX(), 64, chunk.getMiddleBlockZ());
        BlockPos death = belowWorld(end, column);
        BlockPos podium = EnderDragonFight.getPodiumLocation(BlockPos.ZERO);
        YoltConfig.GravesSection graves = Settings.get().graves;
        int radiusBefore = graves.voidSearchRadius;
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            emptyLoneChunk(helper, end, chunk, before);
            graves.voidSearchRadius = 2;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos land = column.relative(side, 2);
                setRemembered(end, land, Blocks.OBSIDIAN, before);
                BlockPos atRadius = withoutLastResort(helper, () -> GravePlacement.find(end, death, store(end)));
                helper.assertValueEqual(atRadius, land.above(), "grave position with land 2 out to the " + side);
                end.setBlock(land, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);

                BlockPos further = column.relative(side, 3);
                setRemembered(end, further, Blocks.OBSIDIAN, before);
                BlockPos fixed = withoutLastResort(helper, () -> GravePlacement.find(end, death, store(end)));
                helper.assertTrue(flatDistanceSqr(fixed, podium) <= 49,
                        "grave not beside the exit portal with land 3 out to the " + side + ": " + fixed);
                end.setBlock(further, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        } finally {
            graves.voidSearchRadius = radiusBefore;
            putBack(end, before);
        }
        helper.succeed();
    }

    // A block in the End's top layer over the void, far out, in a chunk loaded for this test alone and dug out wherever
    // the wide search reads, with a block of land under that layer on one side at a time. graves.searchRadius 4 reaches
    // the spot over the land 4 out on each side, and not 5 out, where the grave goes beside the exit portal instead.
    // Each side on its own, so a bound that is off on one side only fails too. voidSearchRadius 3 keeps the land
    // search short of the land. Set and put back in this tick.
    @GameTest
    public void searchRadiusReachesLandExactlyAtItOnEachSide(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(0, -312);
        BlockPos block = new BlockPos(chunk.getMiddleBlockX(), end.getMaxY(), chunk.getMiddleBlockZ());
        BlockPos podium = EnderDragonFight.getPodiumLocation(BlockPos.ZERO);
        YoltConfig.GravesSection graves = Settings.get().graves;
        int searchBefore = graves.searchRadius;
        int voidBefore = graves.voidSearchRadius;
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            emptyLoneChunk(helper, end, chunk, before, 1);
            setRemembered(end, block, Blocks.OBSIDIAN, before);
            graves.searchRadius = 4;
            graves.voidSearchRadius = 3;
            for (Direction side : Direction.Plane.HORIZONTAL) {
                BlockPos land = block.relative(side, 4).below();
                setRemembered(end, land, Blocks.OBSIDIAN, before);
                // Standing on the block, so the death is above the build height
                BlockPos atRadius = withoutLastResort(helper, () -> GravePlacement.find(end, block.above(), store(end)));
                helper.assertValueEqual(atRadius, land.above(), "grave position with land 4 out to the " + side);
                end.setBlock(land, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);

                BlockPos further = block.relative(side, 5).below();
                setRemembered(end, further, Blocks.OBSIDIAN, before);
                BlockPos fixed = withoutLastResort(helper, () -> GravePlacement.find(end, block.above(), store(end)));
                helper.assertTrue(flatDistanceSqr(fixed, podium) <= 49,
                        "grave not beside the exit portal with land 5 out to the " + side + ": " + fixed);
                end.setBlock(further, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            }
        } finally {
            graves.searchRadius = searchBefore;
            graves.voidSearchRadius = voidBefore;
            putBack(end, before);
        }
        helper.succeed();
    }

    // Tracked on a ledge across the test, then dead below the world down a shaft whose side is nearer land
    @GameTest(skyAccess = true)
    public void voidDeathUsesLastGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player = TestPlayers.join(helper, "Ledge", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            standOnGround(player);
            helper.assertValueEqual(LastGround.in(player.getUUID(), level.dimension()), Optional.of(onLedge), "last ground");

            dieBelowWorld(helper, level, player, shaft);
            Grave grave = onlyGrave(helper, level, player.getUUID());
            helper.assertValueEqual(grave.pos(), onLedge, "grave position");
            helper.assertValueEqual(GraveAsserts.count(grave.items(), Items.DIAMOND), 3, "diamonds in the grave");
            helper.assertTrue(GraveBlocks.isOwnHead(level, grave.pos(), grave), "no grave head at " + grave.pos());
        } finally {
            if (player != null) {
                cleanUp(level, player);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    // The Nether's floor dug out at the death, and a bedrock roof at the roof's height over it. The heightmap tops
    // there are the roof, which nobody can reach.
    @GameTest(dimension = "minecraft:the_nether", skyAccess = true)
    public void netherVoidDeathStaysUnderRoof(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        int roofY = level.getMinY() + level.getLogicalHeight() - 1;
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            dig(level, shaft, before);
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    setRemembered(level, shaft.offset(dx, 0, dz).atY(roofY), Blocks.BEDROCK, before);
                }
            }
            BlockPos result = GravePlacement.find(level, belowWorld(level, shaft), store(level));
            helper.assertTrue(result.getY() < roofY, "grave on or in the roof at " + result);
            helper.assertValueEqual(result.getY(), shaft.getY(), "grave height");
            helper.assertValueEqual(flatDistanceSqr(result, shaft), 1L, "grave's distance from the shaft, squared");
            assertOnSolid(helper, level, result);
        } finally {
            putBack(level, before);
        }
        helper.succeed();
    }

    // Far out over the End's void, in a chunk loaded for this test alone and dug out wherever the search reads, so no
    // land is near. The grave goes beside the exit portal, then the first kill's egg goes where vanilla puts it.
    @GameTest
    public void endVoidFallbackIsNotTheEggSpot(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(312, 312);
        BlockPos death = new BlockPos(chunk.getMiddleBlockX(), end.getMinY() - 70, chunk.getMiddleBlockZ());
        BlockPos podium = EnderDragonFight.getPodiumLocation(BlockPos.ZERO);
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        Grave grave = null;
        BlockPos egg = null;
        try {
            emptyLoneChunk(helper, end, chunk, before);
            grave = graveFor(end, death);
            long fromPodium = flatDistanceSqr(grave.pos(), podium);
            helper.assertTrue(fromPodium >= 13, "grave inside the exit portal's ring at " + grave.pos());
            helper.assertTrue(fromPodium <= 49, "grave not beside the exit portal: " + grave.pos());
            assertOnSolid(helper, end, grave.pos());

            egg = end.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, podium);
            end.setBlockAndUpdate(egg, Blocks.DRAGON_EGG.defaultBlockState());
            helper.assertTrue(GraveBlocks.isOwnHead(end, grave.pos(), grave), "the egg took the grave's head at " + grave.pos());
        } finally {
            if (egg != null && end.getBlockState(egg).is(Blocks.DRAGON_EGG)) {
                end.setBlock(egg, Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
            }
            if (grave != null) {
                removeGrave(end, grave);
            }
            putBack(end, before);
        }
        helper.succeed();
    }

    // A block in the End's top layer over the void, far out, in a chunk loaded for this test alone and dug out wherever
    // the searches read. No head fits on the block and nothing near holds items, so the grave goes beside the exit
    // portal as for a death over the void, not under the block by the last resort.
    @GameTest
    public void topLayerBlockOverEndVoidGraveBesideExitPortal(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(-312, 312);
        BlockPos block = new BlockPos(chunk.getMiddleBlockX(), end.getMaxY(), chunk.getMiddleBlockZ());
        BlockPos podium = EnderDragonFight.getPodiumLocation(BlockPos.ZERO);
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        List<Grave> made = new ArrayList<>();
        try {
            emptyLoneChunk(helper, end, chunk, before, 1);
            setRemembered(end, block, Blocks.OBSIDIAN, before);
            // Standing on the block, so the death is above the build height
            withoutLastResort(helper, () -> made.add(graveFor(end, block.above())));
            Grave grave = made.getFirst();
            long fromPodium = flatDistanceSqr(grave.pos(), podium);
            helper.assertTrue(fromPodium >= 13, "grave inside the exit portal's ring at " + grave.pos());
            helper.assertTrue(fromPodium <= 49, "grave not beside the exit portal: " + grave.pos());
            assertOnSolid(helper, end, grave.pos());
        } finally {
            made.forEach(grave -> removeGrave(end, grave));
            putBack(end, before);
        }
        helper.succeed();
    }

    // The same, with a ledge two columns away under a block of its own in the top layer, so nothing in that layer takes
    // the grave. The nearest land comes before the exit portal: the grave goes on the ledge, under that block.
    @GameTest
    public void topLayerBlockOverEndVoidGraveOnNearLedge(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(-312, -312);
        BlockPos block = new BlockPos(chunk.getMiddleBlockX(), end.getMaxY(), chunk.getMiddleBlockZ());
        // Inside the columns the land search reads, which stay 4 in from the chunk's edges
        BlockPos ledge = block.offset(2, -2, 0);
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        List<Grave> made = new ArrayList<>();
        try {
            emptyLoneChunk(helper, end, chunk, before, 1);
            setRemembered(end, block, Blocks.OBSIDIAN, before);
            setRemembered(end, ledge, Blocks.OBSIDIAN, before);
            setRemembered(end, ledge.above(2), Blocks.OBSIDIAN, before);
            withoutLastResort(helper, () -> made.add(graveFor(end, block.above())));
            helper.assertValueEqual(made.getFirst().pos(), ledge.above(), "grave position");
        } finally {
            made.forEach(grave -> removeGrave(end, grave));
            putBack(end, before);
        }
        helper.succeed();
    }

    // The same block, in a chunk of its own. The wide search's outer rings reach the chunks beside it, where the test
    // world's land under open air would take a grave, but reading them would load them on the server thread. So they
    // stay unloaded, and the grave goes beside the exit portal.
    @GameTest
    public void wideSearchLeavesUnloadedChunksAlone(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(-312, 0);
        BlockPos block = new BlockPos(chunk.getMiddleBlockX(), end.getMaxY(), chunk.getMiddleBlockZ());
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        List<Grave> made = new ArrayList<>();
        try {
            emptyLoneChunk(helper, end, chunk, before, 1);
            setRemembered(end, block, Blocks.OBSIDIAN, before);
            withoutLastResort(helper, () -> made.add(graveFor(end, block.above())));
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx != 0 || dz != 0) {
                        helper.assertTrue(end.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null,
                                "the placement loaded the chunk beside " + chunk + " at " + dx + ", " + dz);
                    }
                }
            }
            long fromPodium = flatDistanceSqr(made.getFirst().pos(), EnderDragonFight.getPodiumLocation(BlockPos.ZERO));
            helper.assertTrue(fromPodium <= 49, "grave not beside the exit portal: " + made.getFirst().pos());
        } finally {
            made.forEach(grave -> removeGrave(end, grave));
            putBack(end, before);
        }
        helper.succeed();
    }

    // The same, with a torch on the ledge, which no head may replace. The grave still moves to the ledge, but no search
    // from there finds a spot, so the last resort runs from the ledge, not from the block the death was on: the grave
    // goes under the ledge, in its column.
    @GameTest
    public void topLayerBlockOverEndVoidLastResortFromLedge(GameTestHelper helper) {
        ServerLevel end = level(helper, Level.END);
        ChunkPos chunk = new ChunkPos(312, -312);
        BlockPos block = new BlockPos(chunk.getMiddleBlockX(), end.getMaxY(), chunk.getMiddleBlockZ());
        BlockPos ledge = block.offset(2, -2, 0);
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        List<Grave> made = new ArrayList<>();
        try {
            emptyLoneChunk(helper, end, chunk, before, 1);
            setRemembered(end, block, Blocks.OBSIDIAN, before);
            setRemembered(end, ledge, Blocks.OBSIDIAN, before);
            setRemembered(end, ledge.above(2), Blocks.OBSIDIAN, before);
            setRemembered(end, ledge.above(), Blocks.TORCH, before);
            List<String> log = OfflineGameTests.yoltLog(() -> made.add(graveFor(end, block.above())));
            helper.assertValueEqual(made.getFirst().pos(), ledge.below(), "grave position");
            List<String> lastResort = log.stream().filter(line -> line.startsWith("No spot near")).toList();
            helper.assertValueEqual(lastResort.size(), 1, "last resort lines: " + lastResort);
            helper.assertTrue(lastResort.getFirst().startsWith("No spot near " + end.dimension().identifier() + " " + ledge.above() + " "),
                    "the last resort did not start from the ledge: " + lastResort.getFirst());
            helper.assertTrue(end.getBlockState(ledge.above()).is(Blocks.TORCH), "the torch is gone");
        } finally {
            made.forEach(grave -> removeGrave(end, grave));
            putBack(end, before);
        }
        helper.succeed();
    }

    // The same in the Nether, with the fallback column at 0, 0 filled up to a bedrock roof, so it has no room under the
    // roof. The columns beside it have, so the grave goes there and not up on the roof.
    @GameTest
    public void netherVoidFallbackStaysUnderRoof(GameTestHelper helper) {
        ServerLevel nether = level(helper, Level.NETHER);
        int roofY = nether.getMinY() + nether.getLogicalHeight() - 1;
        ChunkPos chunk = new ChunkPos(312, 312);
        BlockPos death = new BlockPos(chunk.getMiddleBlockX(), nether.getMinY() - 70, chunk.getMiddleBlockZ());
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            emptyLoneChunk(helper, nether, chunk, before);
            // A chunk that isn't loaded reads as the bottom of the world in the heightmap
            nether.getChunk(BlockPos.ZERO);
            int floorY = nether.getHeight(Heightmap.Types.MOTION_BLOCKING, 0, 0);
            for (int x = -2; x <= 2; x++) {
                for (int z = -2; z <= 2; z++) {
                    setRemembered(nether, new BlockPos(x, roofY, z), Blocks.BEDROCK, before);
                }
            }
            for (int y = floorY; y < roofY; y++) {
                setRemembered(nether, new BlockPos(0, y, 0), Blocks.STONE, before);
            }
            BlockPos result = withoutLastResort(helper, () -> GravePlacement.find(nether, death, store(nether)));
            helper.assertTrue(result.getY() < roofY, "grave on or in the roof at " + result);
            helper.assertValueEqual(flatDistanceSqr(result, BlockPos.ZERO), 1L, "grave's distance from 0, 0, squared");
            helper.assertValueEqual(result.getY(), floorY, "grave height");
            assertOnSolid(helper, nether, result);
        } finally {
            putBack(nether, before);
        }
        helper.succeed();
    }

    // The same, in the overworld, with the world spawn set in the Nether: those x and z mean nothing here. Set and put
    // back in this tick.
    @GameTest(environment = VOID_SPAWN)
    public void overworldVoidFallbackIgnoresSpawnInOtherDimension(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        ChunkPos chunk = ChunkPos.containing(helper.absolutePos(BlockPos.ZERO).offset(-4000, 0, -4000));
        BlockPos death = new BlockPos(chunk.getMiddleBlockX(), level.getMinY() - 70, chunk.getMiddleBlockZ());
        BlockPos netherSpawn = new BlockPos(death.getX() + 200, 64, death.getZ() + 200);
        LevelData.RespawnData spawnBefore = server.getWorldData().overworldData().getRespawnData();
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            emptyLoneChunk(helper, level, chunk, before);
            server.setRespawnData(LevelData.RespawnData.of(Level.NETHER, netherSpawn, 0.0F, 0.0F));
            helper.assertValueEqual(level.getRespawnData().dimension(), Level.NETHER, "spawn's dimension");

            BlockPos result = GravePlacement.find(level, death, store(level));
            helper.assertTrue(flatDistanceSqr(result, netherSpawn) > 16 * 16, "grave at the Nether spawn's x and z: " + result);
            helper.assertTrue(flatDistanceSqr(result, BlockPos.ZERO) <= 3 * 3 * 2, "grave not at the overworld's 0, 0: " + result);
            assertOnSolid(helper, level, result);
        } finally {
            server.setRespawnData(spawnBefore);
            putBack(level, before);
        }
        helper.succeed();
    }

    // The void kills through a totem, so the totem goes into the grave with the rest
    @GameTest(skyAccess = true)
    public void voidDeathTotemGoesToGrave(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            player = TestPlayers.join(helper, "Totem", GameType.SURVIVAL, new BlockPos(1, 1, 1));
            String name = player.getGameProfile().name();
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.TOTEM_OF_UNDYING));
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));

            dieBelowWorld(helper, level, player, shaft);
            Grave grave = onlyGrave(helper, level, player.getUUID());
            helper.assertValueEqual(GraveAsserts.count(grave.items(), Items.TOTEM_OF_UNDYING), 1, "totems in the grave");
            helper.assertValueEqual(GraveAsserts.count(grave.items(), Items.DIAMOND), 3, "diamonds in the grave");
            helper.assertFalse(sameColumn(grave.pos(), shaft), "grave in the shaft at " + grave.pos());
            assertOnSolid(helper, level, grave.pos());
            String refusal = LockoutGameTests.refusalText(player.getUUID());
            helper.assertTrue(refusal.startsWith("You died: " + name + " fell out of the world\nTry again in "),
                    "lockout: " + refusal);
        } finally {
            if (player != null) {
                cleanUp(level, player);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    // Tracked on a ledge, then saved over the void. The test server keeps bodies off, so the logout leaves no body and
    // forgets the ledge, and the kill starts from the save.
    @GameTest(skyAccess = true)
    public void offlineKillInVoidGoesToLand(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        UUID owner = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            ServerPlayer player = TestPlayers.join(helper, "VoidSave", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            NameAndId who = player.nameAndId();
            owner = who.id();
            try {
                player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
                standOnGround(player);
                player.setOnGround(false);
                player.snapTo(shaft.getX() + 0.5, belowWorld(level, shaft).getY(), shaft.getZ() + 0.5);
            } finally {
                TestPlayers.leave(player);
            }
            helper.assertTrue(LastGround.in(owner, level.dimension()).isEmpty(), "the logout kept the last ground");

            helper.assertValueEqual(Kills.kill(server, who), Kills.Result.KILLED_OFFLINE, "kill result");
            Grave grave = onlyGrave(helper, level, owner);
            helper.assertValueEqual(flatDistanceSqr(grave.pos(), shaft), 1L, "grave's distance from the shaft, squared");
            helper.assertValueEqual(grave.pos().getY(), shaft.getY(), "grave height");
            helper.assertValueEqual(GraveAsserts.count(grave.items(), Items.DIAMOND), 3, "diamonds in the grave");
            CompoundTag saved = OfflinePlayerData.load(server, who).orElseThrow();
            helper.assertTrue(OfflinePlayerData.takeInventory(saved, server.registryAccess(), who.name()).isEmpty(),
                    "save still has items");
            helper.assertValueEqual(saved.getFloatOr("Health", -1.0F), 0.0F, "saved health");
        } finally {
            if (owner != null) {
                removeGraves(level, owner);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    // Ender chest into the grave: 41 stacks on the player and 27 in the chest, so two graves, the second on the first
    @GameTest(skyAccess = true)
    public void voidDeathTwoGravesStackOnLand(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        Map<EquipmentSlot, Item> worn = Map.of(EquipmentSlot.HEAD, Items.IRON_HELMET, EquipmentSlot.CHEST, Items.IRON_CHESTPLATE,
                EquipmentSlot.LEGS, Items.IRON_LEGGINGS, EquipmentSlot.FEET, Items.IRON_BOOTS, EquipmentSlot.OFFHAND, Items.SHIELD);
        ServerPlayer player = null;
        YoltConfig.GravesSection graves = Settings.get().graves;
        YoltConfig.EnderChestMode modeBefore = graves.enderChestOnDeath;
        try {
            dig(level, shaft, before);
            player = TestPlayers.join(helper, "Stacks", GameType.SURVIVAL, new BlockPos(1, 1, 1));
            Inventory inventory = player.getInventory();
            for (int i = 0; i < Inventory.INVENTORY_SIZE; i++) {
                inventory.setItem(i, new ItemStack(Items.COBBLESTONE));
            }
            for (Map.Entry<EquipmentSlot, Item> slot : worn.entrySet()) {
                player.setItemSlot(slot.getKey(), new ItemStack(slot.getValue()));
            }
            PlayerEnderChestContainer enderChest = player.getEnderChestInventory();
            for (int i = 0; i < enderChest.getContainerSize(); i++) {
                enderChest.setItem(i, new ItemStack(Items.EMERALD));
            }
            graves.enderChestOnDeath = YoltConfig.EnderChestMode.GRAVE;
            try {
                dieBelowWorld(helper, level, player, shaft);
            } finally {
                graves.enderChestOnDeath = modeBefore;
            }

            List<Grave> made = gravesOf(level, player.getUUID());
            helper.assertValueEqual(made.size(), 2, "graves for the player");
            helper.assertValueEqual(GraveAsserts.countInGraves(made, Items.COBBLESTONE), Inventory.INVENTORY_SIZE, "cobblestone");
            helper.assertValueEqual(GraveAsserts.countInGraves(made, Items.EMERALD), enderChest.getContainerSize(), "emeralds");
            for (Item item : worn.values()) {
                helper.assertValueEqual(GraveAsserts.countInGraves(made, item), 1, item + " in the graves");
            }
            helper.assertValueEqual(made.get(0).items().size() + made.get(1).items().size(), 69, "stacks with the grave head");
            for (Grave grave : made) {
                helper.assertFalse(sameColumn(grave.pos(), shaft), "grave in the shaft at " + grave.pos());
                helper.assertTrue(GraveBlocks.isOwnHead(level, grave.pos(), grave), "no grave head at " + grave.pos());
            }
            assertOnSolid(helper, level, made.get(0).pos());
            helper.assertValueEqual(made.get(1).pos(), made.get(0).pos().above(), "second grave's position");
        } finally {
            graves.enderChestOnDeath = modeBefore;
            if (player != null) {
                cleanUp(level, player);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    // The border's east edge runs through a hole 3 wide, and the death is just past it. Beside the hole the nearest land
    // is past the border too, so only the border check keeps the grave in. Set and put back in this tick.
    @GameTest(skyAccess = true)
    public void voidDeathAtBorderStaysInside(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        WorldBorder border = level.getWorldBorder();
        double size = border.getSize();
        double centerX = border.getCenterX();
        double centerZ = border.getCenterZ();
        BlockPos edge = helper.absolutePos(new BlockPos(6, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            for (int x = 3; x <= 5; x++) {
                for (int z = 2; z <= 4; z++) {
                    dig(level, helper.absolutePos(new BlockPos(x, 0, z)), before);
                }
            }
            // Inside reaches up to, not into, the edge's column
            border.setCenter(edge.getX() - 20, edge.getZ());
            border.setSize(40);
            BlockPos death = belowWorld(level, edge);
            helper.assertFalse(border.isWithinBounds(death), "death spot inside the border");
            helper.assertTrue(border.isWithinBounds(edge.west()), "the hole's east column is outside the border");

            BlockPos result = GravePlacement.find(level, death, store(level));
            helper.assertTrue(border.isWithinBounds(result), "grave outside the border at " + result);
            helper.assertTrue(result.getX() < edge.getX() - 3 || result.getX() >= edge.getX()
                    || Math.abs(result.getZ() - edge.getZ()) > 1, "grave in the hole at " + result);
            // Two out from the hole's inside edge, where the death was moved in to
            helper.assertValueEqual(flatDistanceSqr(result, edge.west()), 4L, "grave's distance from the hole's edge, squared");
            helper.assertValueEqual(result.getY(), edge.getY(), "grave height");
            assertOnSolid(helper, level, result);
        } finally {
            border.setSize(size);
            border.setCenter(centerX, centerZ);
            putBack(level, before);
        }
        helper.succeed();
    }

    // A body tracked on a ledge, pushed off down a shaft whose side is nearer land, and killed by the void below
    @GameTest(skyAccess = true, maxTicks = 40)
    public void bodyPushedIntoVoidGraveOnLand(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = TestPlayers.join(helper, "Pushed", GameType.SURVIVAL, new BlockPos(6, 1, 6));
        UUID owner = player.getUUID();
        YoltConfig.BodiesSection bodiesBefore = BodyTestKit.useDefaultBodies();
        Runnable cleanUp = () -> {
            BodyTestKit.cleanUp(helper, owner, bodiesBefore);
            LastGround.forget(owner);
            putBack(level, before);
        };
        boolean waiting = false;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            Mannequin body = BodyTestKit.leaveBody(helper, player);
            // The switches only matter while the body spawns
            Settings.get().bodies = bodiesBefore;
            // The body ticks on the ledge, and the server tick notes where it stands
            helper.runAfterDelay(5, () -> {
                try {
                    helper.assertValueEqual(LastGround.in(owner, level.dimension()), Optional.of(onLedge), "body's last ground");
                    body.snapTo(shaft.getX() + 0.5, belowWorld(level, shaft).getY(), shaft.getZ() + 0.5);
                    body.hurtServer(level, level.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
                    helper.assertTrue(body.isDeadOrDying(), "body did not die");

                    List<Grave> made = BodyTestKit.gravesOf(helper, owner);
                    helper.assertValueEqual(made.size(), 1, "graves for the owner");
                    helper.assertValueEqual(made.get(0).pos(), onLedge, "grave position");
                    helper.assertValueEqual(GraveAsserts.countInGraves(made, Items.DIAMOND), 3, "diamonds in the grave");
                    helper.assertTrue(BodyTestKit.store(helper).byOwner(owner).isEmpty(), "body record kept");
                } finally {
                    cleanUp.run();
                }
                helper.succeed();
            });
            waiting = true;
        } finally {
            Settings.get().bodies = bodiesBefore;
            if (!waiting) {
                cleanUp.run();
            }
        }
    }

    // Tracked on a ledge, then out in mid-air over a shaft: the body keeps the ledge though it never stands anywhere, so
    // its death in the void below puts the grave there. The ledge goes with the body.
    @GameTest(skyAccess = true)
    public void logoutMidFallHandsLastGroundToBody(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = TestPlayers.join(helper, "Falling", GameType.SURVIVAL, new BlockPos(6, 1, 6));
        UUID owner = player.getUUID();
        YoltConfig.BodiesSection bodiesBefore = BodyTestKit.useDefaultBodies();
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            standOnGround(player);
            player.setOnGround(false);
            player.snapTo(shaft.getX() + 0.5, shaft.getY() + 3, shaft.getZ() + 0.5);
            Mannequin body = BodyTestKit.leaveBody(helper, player);
            Settings.get().bodies = bodiesBefore;
            helper.assertValueEqual(LastGround.in(owner, level.dimension()), Optional.of(onLedge), "body's last ground");

            body.snapTo(shaft.getX() + 0.5, belowWorld(level, shaft).getY(), shaft.getZ() + 0.5);
            body.hurtServer(level, level.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
            helper.assertTrue(body.isDeadOrDying(), "body did not die");
            List<Grave> made = BodyTestKit.gravesOf(helper, owner);
            helper.assertValueEqual(made.size(), 1, "graves for the owner");
            helper.assertValueEqual(made.get(0).pos(), onLedge, "grave position");
            helper.assertValueEqual(GraveAsserts.countInGraves(made, Items.DIAMOND), 3, "diamonds in the grave");
            helper.assertTrue(LastGround.in(owner, level.dimension()).isEmpty(), "the body's death kept its last ground");
        } finally {
            BodyTestKit.cleanUp(helper, owner, bodiesBefore);
            LastGround.forget(owner);
            putBack(level, before);
        }
        helper.succeed();
    }

    // Only the loaded bodies are walked each tick, and the ground noted must be what the old walk over every record
    // noted: the standing bodies', not one taken over, in the air, gone or never loaded. A body whose tag is gone
    // still counts, whether it lost it while loaded or loaded without it.
    @GameTest(maxTicks = 40)
    public void loadedBodiesNoteTheGroundEveryRecordDid(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BodyStore store = BodyTestKit.store(helper);
        List<UUID> owners = new ArrayList<>();
        List<Entity> spawned = new ArrayList<>();
        Runnable cleanUp = BodyTestKit.once(() -> {
            for (UUID owner : owners) {
                store.remove(owner);
                LastGround.forget(owner);
            }
            spawned.forEach(Entity::discard);
        });
        helper.runBeforeTestEnd(cleanUp);
        Mannequin standing = recordedBody(helper, store, owners, spawned, new BlockPos(1, 0, 1), true);
        Mannequin takenOver = recordedBody(helper, store, owners, spawned, new BlockPos(3, 0, 1), true);
        Mannequin untaggedSince = recordedBody(helper, store, owners, spawned, new BlockPos(5, 0, 1), true);
        Mannequin loadedUntagged = recordedBody(helper, store, owners, spawned, new BlockPos(1, 0, 3), false);
        Mannequin gone = recordedBody(helper, store, owners, spawned, new BlockPos(3, 0, 3), true);
        Mannequin inTheAir = recordedBody(helper, store, owners, spawned, new BlockPos(5, 3, 3), true);
        inTheAir.setNoGravity(true);
        UUID neverLoaded = UUID.randomUUID();
        owners.add(neverLoaded);
        store.put(new BodyRecord(neverLoaded, "Ground", UUID.randomUUID(), YoltConfig.BodyType.MANNEQUIN,
                System.currentTimeMillis(), false, BodySnapshot.of(standing)));
        helper.startSequence()
                // Long enough for each body to land and pass its load check
                .thenIdle(5)
                .thenExecute(() -> {
                    store.byOwner(ownerOf(store, takenOver)).ifPresent(record -> store.put(record.withPendingRemoval(true)));
                    untaggedSince.removeTag(Bodies.TAG);
                    gone.discard();
                    owners.forEach(LastGround::forget);
                })
                // The server tick notes the ground after this one
                .thenIdle(1)
                .thenExecute(() -> {
                    for (UUID owner : owners) {
                        helper.assertValueEqual(LastGround.in(owner, level.dimension()), groundEveryRecordNotes(level, store, owner),
                                "last ground of body " + owners.indexOf(owner));
                    }
                    // Each case came out as it should, so the comparison can't pass on nothing
                    for (Mannequin noted : List.of(standing, untaggedSince, loadedUntagged)) {
                        helper.assertTrue(LastGround.in(ownerOf(store, noted), level.dimension()).isPresent(),
                                "no ground noted for the body at " + noted.blockPosition());
                    }
                    for (UUID owner : List.of(ownerOf(store, takenOver), ownerOf(store, gone), ownerOf(store, inTheAir), neverLoaded)) {
                        helper.assertTrue(LastGround.in(owner, level.dimension()).isEmpty(),
                                "ground noted for body " + owners.indexOf(owner));
                    }
                })
                .thenExecute(cleanUp)
                .thenSucceed();
    }

    // A mannequin body with a record, put before the body loads so its load check finds it. Untagged, it stands for a
    // body whose tag an admin took off before its chunk loaded again.
    private static Mannequin recordedBody(GameTestHelper helper, BodyStore store, List<UUID> owners, List<Entity> spawned,
                                          BlockPos at, boolean tagged) {
        ServerLevel level = helper.getLevel();
        Mannequin body = new Mannequin(EntityTypes.MANNEQUIN, level);
        if (tagged) {
            body.addTag(Bodies.TAG);
        }
        Vec3 pos = helper.absoluteVec(Vec3.atBottomCenterOf(at));
        body.snapTo(pos.x, pos.y, pos.z);
        UUID owner = UUID.randomUUID();
        owners.add(owner);
        store.put(new BodyRecord(owner, "Ground", body.getUUID(), YoltConfig.BodyType.MANNEQUIN, System.currentTimeMillis(),
                false, BodySnapshot.of(body)));
        level.addFreshEntity(body);
        spawned.add(body);
        return body;
    }

    private static UUID ownerOf(BodyStore store, Entity body) {
        return store.byEntity(body.getUUID()).orElseThrow().owner();
    }

    // What the walk over every record, loaded or not, noted for this owner
    private static Optional<BlockPos> groundEveryRecordNotes(ServerLevel level, BodyStore store, UUID owner) {
        Optional<BodyRecord> record = store.byOwner(owner).filter(found -> !found.pendingRemoval());
        if (record.isPresent() && level.getServer().overworld().getEntityInAnyDimension(record.get().bodyEntity()) instanceof LivingEntity body
                && body.level() == level && body.onGround() && !body.isInLiquid()) {
            return Optional.of(body.getOnPos().above());
        }
        return Optional.empty();
    }

    // The body keeps its owner's ledge until the owner comes back and takes it over. They stand where the body stood,
    // so the ledge is theirs from then on.
    @GameTest(skyAccess = true)
    public void ownerLoginTakesBodyLastGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = TestPlayers.join(helper, "Back", GameType.SURVIVAL, new BlockPos(6, 1, 6));
        UUID owner = player.getUUID();
        YoltConfig.BodiesSection bodiesBefore = BodyTestKit.useDefaultBodies();
        try {
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            standOnGround(player);
            BodyTestKit.leaveBody(helper, player);
            helper.assertValueEqual(LastGround.in(owner, level.dimension()), Optional.of(onLedge), "body's last ground");

            TestPlayers.rejoin(helper, player.getGameProfile(), GameType.SURVIVAL, new BlockPos(6, 1, 6));
            helper.assertTrue(BodyTestKit.store(helper).byOwner(owner).isEmpty(), "body record kept");
            helper.assertValueEqual(LastGround.in(owner, level.dimension()), Optional.of(onLedge), "owner's last ground after the login");
        } finally {
            BodyTestKit.cleanUp(helper, owner, bodiesBefore);
            LastGround.forget(owner);
            putBack(level, before);
        }
        helper.succeed();
    }

    // The same, with the body's time up instead. The expiry runs over every body, so the test runs apart.
    @GameTest(environment = PlayerBodyGameTests.BODY_EXPIRY, skyAccess = true)
    public void bodyExpiryForgetsLastGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = TestPlayers.join(helper, "Expired", GameType.SURVIVAL, new BlockPos(6, 1, 6));
        UUID owner = player.getUUID();
        YoltConfig.BodiesSection bodiesBefore = BodyTestKit.useDefaultBodies();
        try {
            Settings.get().bodies.duration = new BodyDuration(1);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            standOnGround(player);
            Mannequin body = BodyTestKit.leaveBody(helper, player);
            helper.assertValueEqual(LastGround.in(owner, level.dimension()), Optional.of(onLedge), "body's last ground");
            BodyBehaviourGameTests.expiredLogout(helper, owner);

            BodyExpiry.tick(level.getServer());
            helper.assertTrue(body.isRemoved(), "body still in the world");
            helper.assertTrue(LastGround.in(owner, level.dimension()).isEmpty(), "the expiry kept the body's last ground");
        } finally {
            BodyTestKit.cleanUp(helper, owner, bodiesBefore);
            LastGround.forget(owner);
            putBack(level, before);
        }
        helper.succeed();
    }

    // With graves off a new death is vanilla's, though old graves keep working: the items drop where the player died,
    // below the world, and the void takes them a tick later. The lockout still starts. Off only for the death itself.
    @GameTest(maxTicks = 20)
    public void voidDeathWithGravesOffDropsLikeVanilla(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos column = helper.absolutePos(new BlockPos(3, 0, 3));
        BlockPos death = belowWorld(level, column);
        YoltConfig.GravesSection graves = Settings.get().graves;
        boolean gravesBefore = graves.enabled;
        ServerPlayer player = TestPlayers.join(helper, "Unburied", GameType.SURVIVAL, new BlockPos(1, 1, 1));
        UUID owner = player.getUUID();
        String name = player.getGameProfile().name();
        List<ItemEntity> drops;
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            graves.enabled = false;
            try {
                dieBelowWorld(helper, level, player, column);
            } finally {
                graves.enabled = gravesBefore;
            }
            drops = level.getEntitiesOfClass(ItemEntity.class, new AABB(death).inflate(3.0), Entity::isAlive);
            helper.assertValueEqual(drops.stream().filter(drop -> drop.getItem().is(Items.DIAMOND))
                    .mapToInt(drop -> drop.getItem().getCount()).sum(), 3, "diamonds dropped below the world");
            helper.assertTrue(gravesOf(level, owner).isEmpty(), "a grave was made with graves off");
            String refusal = LockoutGameTests.refusalText(owner);
            helper.assertTrue(refusal.startsWith("You died: " + name + " fell out of the world\nTry again in "), "lockout: " + refusal);
        } finally {
            cleanUp(level, player);
        }
        helper.runAfterDelay(2, () -> {
            try {
                helper.assertTrue(drops.stream().allMatch(Entity::isRemoved), "drops below the world are still there");
            } finally {
                drops.forEach(Entity::discard);
            }
            helper.succeed();
        });
    }

    // A void death's grave goes to land far from where the player died, so an online-mode server's login refusal says
    // where it is. A grave where its owner died says nothing, since the default only tells when the grave went far.
    @GameTest(environment = LockoutGameTests.LOGIN_CHECK, skyAccess = true)
    public void refusalNamesGraveWhenMovedFar(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        MinecraftServer server = level.getServer();
        BlockPos shaft = helper.absolutePos(new BlockPos(3, 0, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        List<UUID> owners = new ArrayList<>();
        try {
            helper.assertValueEqual(Settings.get().graves.tellLocation, YoltConfig.TellLocation.WHEN_MOVED, "tellLocation");
            helper.assertValueEqual(Settings.get().graves.tellLocationDistance, 16, "tellLocationDistance");
            dig(level, shaft, before);
            NameAndId far = savedAt(helper, "FarGrave", belowWorld(level, shaft), owners);
            NameAndId near = savedAt(helper, "NearGrave", helper.absolutePos(new BlockPos(1, 0, 1)), owners);
            helper.assertValueEqual(Kills.kill(server, far), Kills.Result.KILLED_OFFLINE, "far kill result");
            helper.assertValueEqual(Kills.kill(server, near), Kills.Result.KILLED_OFFLINE, "near kill result");

            BlockPos farGrave = onlyGrave(helper, level, far.id()).pos();
            helper.assertFalse(sameColumn(farGrave, shaft), "grave in the shaft at " + farGrave);
            // The wait in the middle line is CooldownTest's
            String farText = onlineLoginRefusalText(server, far);
            String[] farLines = farText.split("\n", -1);
            helper.assertTrue(farLines.length == 3 && farLines[0].equals("You died: Killed while away")
                            && farLines[1].startsWith("Try again in ") && farLines[2].equals("Your grave is at " + farGrave.getX() + ", "
                            + farGrave.getY() + ", " + farGrave.getZ() + " in the Overworld."),
                    "far grave's login refusal: " + farText);
            BlockPos nearGrave = onlyGrave(helper, level, near.id()).pos();
            helper.assertValueEqual(nearGrave, helper.absolutePos(new BlockPos(1, 0, 1)), "near grave's spot");
            String nearText = onlineLoginRefusalText(server, near);
            helper.assertTrue(nearText.startsWith("You died: Killed while away\nTry again in ") && !nearText.contains("Your grave"),
                    "near grave's login refusal: " + nearText);
        } finally {
            owners.forEach(owner -> removeGraves(level, owner));
            putBack(level, before);
        }
        helper.succeed();
    }

    // A menu whose close throws fails the grave, so the items drop instead. Vanilla would drop them where the player
    // died, below the world, where they'd be gone at once; they drop where the grave would have gone: the ledge.
    @GameTest(skyAccess = true)
    public void failedGraveDropsItemsOnLastGround(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player = TestPlayers.join(helper, "Unmade", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            player.getInventory().add(new ItemStack(Items.DIAMOND, 3));
            standOnGround(player);
            helper.assertValueEqual(LastGround.in(player.getUUID(), level.dimension()), Optional.of(onLedge), "last ground");
            player.containerMenu = new BrokenMenu();

            dieBelowWorld(helper, level, player, shaft);
            helper.assertTrue(gravesOf(level, player.getUUID()).isEmpty(), "a grave was made though its menu failed");
            helper.assertTrue(player.getInventory().isEmpty(), "items left in the inventory");
            helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, Items.DIAMOND, onLedge, 1.0), 3, "diamonds on the ledge");
            helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, Items.DIAMOND, belowWorld(level, shaft), 3.0), 0,
                    "diamonds below the world");
        } finally {
            if (player != null) {
                cleanUp(level, player);
            }
            level.getEntitiesOfClass(ItemEntity.class, new AABB(onLedge).inflate(3.0)).forEach(Entity::discard);
            putBack(level, before);
        }
        helper.succeed();
    }

    // The same failure with a full inventory, sticks in the crafting grid and gold on the broken menu's cursor. Handed
    // back, the menu items would find no room and drop at the player, below the world; left in the grid and on the
    // cursor, they would drop there when the player is removed. Every stack ends on the ledge, once.
    @GameTest(skyAccess = true)
    public void failedGraveDropsMenuItemsOnLastGroundToo(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player = TestPlayers.join(helper, "Overfull", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            for (int slot = 0; slot < Inventory.INVENTORY_SIZE; slot++) {
                player.getInventory().setItem(slot, new ItemStack(Items.COBBLESTONE, 64));
            }
            player.inventoryMenu.getSlot(InventoryMenu.CRAFT_SLOT_START).set(new ItemStack(Items.STICK, 2));
            standOnGround(player);
            BrokenMenu menu = new BrokenMenu();
            menu.setCarried(new ItemStack(Items.GOLD_INGOT, 3));
            player.containerMenu = menu;

            dieBelowWorld(helper, level, player, shaft);
            helper.assertTrue(gravesOf(level, player.getUUID()).isEmpty(), "a grave was made though its menu failed");
            helper.assertTrue(player.getInventory().isEmpty(), "items left in the inventory");
            helper.assertFalse(player.inventoryMenu.getSlot(InventoryMenu.CRAFT_SLOT_START).hasItem(), "sticks left in the crafting grid");
            helper.assertTrue(menu.getCarried().isEmpty(), "gold left on the broken menu's cursor");
            Map<Item, Integer> expected = Map.of(Items.COBBLESTONE, Inventory.INVENTORY_SIZE * 64, Items.STICK, 2, Items.GOLD_INGOT, 3);
            for (Map.Entry<Item, Integer> entry : expected.entrySet()) {
                String what = entry.getKey().toString();
                helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, entry.getKey(), onLedge, 1.0), entry.getValue(),
                        what + " on the ledge");
                helper.assertValueEqual(GraveDeathGameTests.itemsNear(helper, entry.getKey(), belowWorld(level, shaft), 3.0), 0,
                        what + " below the world");
            }
        } finally {
            if (player != null) {
                cleanUp(level, player);
            }
            level.getEntitiesOfClass(ItemEntity.class, new AABB(onLedge).inflate(3.0)).forEach(Entity::discard);
            putBack(level, before);
        }
        helper.succeed();
    }

    // A modded menu with a fault: its first close throws, and later ones work
    private static final class BrokenMenu extends AbstractContainerMenu {
        private boolean thrown;

        private BrokenMenu() {
            super(null, 1);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int slotIndex) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }

        @Override
        public void removed(Player player) {
            if (!thrown) {
                thrown = true;
                throw new IllegalStateException("a broken menu, thrown on purpose by the test");
            }
            super.removed(player);
        }
    }

    // A player saved standing at pos and logged out, ready for an offline kill there
    private static NameAndId savedAt(GameTestHelper helper, String name, BlockPos pos, List<UUID> owners) {
        ServerPlayer player = TestPlayers.join(helper, name, GameType.SURVIVAL, new BlockPos(1, 1, 1));
        owners.add(player.getUUID());
        try {
            player.getInventory().add(new ItemStack(Items.DIAMOND));
            player.setOnGround(false);
            player.snapTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5);
        } finally {
            TestPlayers.leave(player);
        }
        return player.nameAndId();
    }

    // Where the owner last stood is kept per dimension: ground noted in the Overworld means nothing to a death over the
    // End's void, whose grave goes to land in the End or beside its exit portal. Far out, in a chunk loaded for this
    // test alone and dug out wherever the land search reads. The grave is made the way the death makes it, for the
    // owner whose ground was noted.
    @GameTest(skyAccess = true)
    public void voidDeathIgnoresLastGroundInAnotherDimension(GameTestHelper helper) {
        ServerLevel overworld = helper.getLevel();
        ServerLevel end = level(helper, Level.END);
        BlockPos onLedge = helper.absolutePos(new BlockPos(3, 1, 3));
        ChunkPos chunk = new ChunkPos(312, -312);
        BlockPos death = new BlockPos(chunk.getMiddleBlockX(), end.getMinY() - 70, chunk.getMiddleBlockZ());
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        Map<BlockPos, BlockState> endBefore = new LinkedHashMap<>();
        ServerPlayer player = null;
        Grave grave = null;
        try {
            setRemembered(overworld, onLedge.below(), Blocks.STONE, before);
            player = TestPlayers.join(helper, "Elsewhere", GameType.SURVIVAL, new BlockPos(3, 1, 3));
            standOnGround(player);
            helper.assertValueEqual(LastGround.in(player.getUUID(), Level.OVERWORLD), Optional.of(onLedge), "last ground in the Overworld");
            helper.assertValueEqual(LastGround.in(player.getUUID(), Level.END), Optional.empty(), "last ground in the End");

            emptyLoneChunk(helper, end, chunk, endBefore);
            ResolvableProfile profile = ResolvableProfile.createResolved(player.getGameProfile());
            grave = Graves.create(end, death, profile, player.getUUID(), player.nameAndId().name(),
                    List.of(GraveItems.graveHead(profile))).getFirst();
            helper.assertValueEqual(grave.dimension(), Level.END, "the grave's dimension");
            helper.assertFalse(sameColumn(grave.pos(), onLedge), "the End grave took the Overworld ground's column at " + grave.pos());
            assertOnSolid(helper, end, grave.pos());
        } finally {
            if (grave != null) {
                removeGrave(end, grave);
            }
            putBack(end, endBefore);
            if (player != null) {
                cleanUp(overworld, player);
            }
            putBack(overworld, before);
        }
        helper.succeed();
    }

    // The void search keeps the columns it reaches for the radius it was built for. Down to 3 the 7 by 7 hole's rim is
    // out of reach; back up to 16 it is found again, so the columns were built again for the larger radius.
    @GameTest(dimension = "minecraft:the_end", skyAccess = true)
    public void voidSearchRadiusRaisedAgainRebuildsTheColumns(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos middle = helper.absolutePos(new BlockPos(3, 0, 3));
        YoltConfig.GravesSection graves = Settings.get().graves;
        int radiusBefore = graves.voidSearchRadius;
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        try {
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    dig(level, middle.offset(dx, 0, dz), before);
                }
            }
            graves.voidSearchRadius = 16;
            BlockPos first = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            helper.assertValueEqual(flatDistanceSqr(first, middle), 16L, "grave's distance from the hole's middle, squared, at 16");
            graves.voidSearchRadius = 3;
            BlockPos fixed = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            helper.assertTrue(flatDistanceSqr(fixed, EnderDragonFight.getPodiumLocation(BlockPos.ZERO)) <= 49,
                    "grave not beside the exit portal at 3: " + fixed);
            graves.voidSearchRadius = 16;
            BlockPos again = withoutLastResort(helper, () -> GravePlacement.find(level, belowWorld(level, middle), store(level)));
            helper.assertValueEqual(flatDistanceSqr(again, middle), 16L,
                    "grave's distance from the hole's middle, squared, at 16 again");
        } finally {
            graves.voidSearchRadius = radiusBefore;
            putBack(level, before);
        }
        helper.succeed();
    }

    // Standing in water is no ground: a player who stood on a ledge, then stood on the bottom of a pool, still has the
    // ledge as their last ground, and a death down a shaft puts the grave there
    @GameTest(skyAccess = true)
    public void lastGroundSkipsStandingInWater(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        BlockPos inPool = helper.absolutePos(new BlockPos(3, 1, 3));
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            setRemembered(level, inPool.below(), Blocks.STONE, before);
            setRemembered(level, inPool, Blocks.WATER, before);
            setRemembered(level, inPool.above(), Blocks.WATER, before);
            player = TestPlayers.join(helper, "Wader", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            standOnGround(player);
            helper.assertValueEqual(LastGround.in(player.getUUID(), level.dimension()), Optional.of(onLedge), "last ground on the ledge");

            player.snapTo(inPool.getX() + 0.5, inPool.getY(), inPool.getZ() + 0.5);
            // What the player's own tick does first: notice the water it stands in
            player.baseTick();
            helper.assertTrue(player.isInLiquid(), "the player is not in the pool");
            standOnGround(player);
            helper.assertValueEqual(LastGround.in(player.getUUID(), level.dimension()), Optional.of(onLedge),
                    "last ground after standing in the pool");

            dieBelowWorld(helper, level, player, shaft);
            helper.assertValueEqual(onlyGrave(helper, level, player.getUUID()).pos(), onLedge, "grave position");
        } finally {
            if (player != null) {
                cleanUp(level, player);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    // Ground is only noted while graves are on, since only a grave uses it: a player who stood on a ledge with graves
    // off has no last ground once they are on again, so a death down a shaft doesn't go back to the ledge. The switch
    // goes back in this tick.
    @GameTest(skyAccess = true)
    public void lastGroundNotKeptWhileGravesOff(GameTestHelper helper) {
        ServerLevel level = helper.getLevel();
        BlockPos shaft = helper.absolutePos(new BlockPos(1, 0, 1));
        BlockPos onLedge = helper.absolutePos(new BlockPos(6, 1, 6));
        YoltConfig.GravesSection graves = Settings.get().graves;
        boolean gravesBefore = graves.enabled;
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        ServerPlayer player = null;
        try {
            dig(level, shaft, before);
            setRemembered(level, onLedge.below(), Blocks.STONE, before);
            player = TestPlayers.join(helper, "Unnoted", GameType.SURVIVAL, new BlockPos(6, 1, 6));
            LastGround.forget(player.getUUID());
            graves.enabled = false;
            try {
                standOnGround(player);
            } finally {
                graves.enabled = gravesBefore;
            }
            helper.assertValueEqual(LastGround.in(player.getUUID(), level.dimension()), Optional.empty(), "last ground noted with graves off");

            dieBelowWorld(helper, level, player, shaft);
            helper.assertFalse(onlyGrave(helper, level, player.getUUID()).pos().equals(onLedge), "the grave went to the ledge");
        } finally {
            graves.enabled = gravesBefore;
            if (player != null) {
                cleanUp(level, player);
            }
            putBack(level, before);
        }
        helper.succeed();
    }

    private static String onlineLoginRefusalText(MinecraftServer server, NameAndId who) {
        Component refusal = LockoutGameTests.onlineLoginRefusal(server, who);
        return refusal == null ? "" : refusal.getString();
    }

    // Notes each block before it goes, so putBack can set back exactly what was there
    static void setRemembered(ServerLevel level, BlockPos pos, Block block, Map<BlockPos, BlockState> before) {
        before.putIfAbsent(pos.immutable(), level.getBlockState(pos));
        level.setBlock(pos, block.defaultBlockState(), Block.UPDATE_CLIENTS);
    }

    // Every block of the column under the given open block, down to the bottom of the world. Without neighbour updates,
    // so nothing beside it reacts before putBack.
    static void dig(ServerLevel level, BlockPos open, Map<BlockPos, BlockState> before) {
        for (int y = level.getMinY(); y < open.getY(); y++) {
            setRemembered(level, open.atY(y), Blocks.AIR, before);
        }
    }

    static void putBack(ServerLevel level, Map<BlockPos, BlockState> before) {
        before.forEach((pos, state) -> {
            if (!level.getBlockState(pos).equals(state)) {
                level.setBlock(pos, state, Block.UPDATE_CLIENTS);
            }
        });
    }

    // A chunk far from every test, loaded on its own, with every column a search could read in it dug out: those whose
    // search reaches no further than the chunk itself. That is 4 in from the edges for the void search, which reads
    // the rings round a column, and 1 in for the wide search, which only reads the blocks beside each spot.
    private static void emptyLoneChunk(GameTestHelper helper, ServerLevel level, ChunkPos chunk, Map<BlockPos, BlockState> before) {
        emptyLoneChunk(helper, level, chunk, before, 4);
    }

    private static void emptyLoneChunk(GameTestHelper helper, ServerLevel level, ChunkPos chunk, Map<BlockPos, BlockState> before,
                                       int margin) {
        level.getChunk(chunk.x(), chunk.z());
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) {
                    helper.assertTrue(level.getChunkSource().getChunkNow(chunk.x() + dx, chunk.z() + dz) == null,
                            "the chunk beside " + chunk + " is loaded");
                }
            }
        }
        for (int x = margin; x <= 15 - margin; x++) {
            for (int z = margin; z <= 15 - margin; z++) {
                BlockPos column = chunk.getBlockAt(x, 0, z);
                dig(level, column.atY(level.getHeight(Heightmap.Types.MOTION_BLOCKING, column.getX(), column.getZ())), before);
            }
        }
    }

    // Down the shaft to below the world, where the void's own damage kills, totems or not
    private static void dieBelowWorld(GameTestHelper helper, ServerLevel level, ServerPlayer player, BlockPos shaft) {
        player.setOnGround(false);
        player.snapTo(shaft.getX() + 0.5, belowWorld(level, shaft).getY(), shaft.getZ() + 0.5);
        TestPlayers.markLoaded(player);
        player.hurtServer(level, level.damageSources().fellOutOfWorld(), Float.MAX_VALUE);
        helper.assertTrue(player.isDeadOrDying(), "player did not die");
    }

    // Test players get no living tick, so this stands in for the one that would note where they stand
    private static void standOnGround(ServerPlayer player) {
        player.setOnGround(true);
        LastGround.update(player.getUUID(), player);
    }

    private static BlockPos belowWorld(ServerLevel level, BlockPos column) {
        return column.atY(level.getMinY() - 70);
    }

    // A grave for a death at pos, made the way a death makes one. A static profile, so the head never looks anything up.
    static Grave graveFor(ServerLevel level, BlockPos death) {
        UUID owner = UUID.randomUUID();
        ResolvableProfile profile = ResolvableProfile.createResolved(new GameProfile(owner, "Ghost"));
        List<Grave> made = Graves.create(level, death, profile, owner, "Ghost",
                List.of(GraveItems.graveHead(profile), new ItemStack(Items.DIAMOND)));
        return made.getFirst();
    }

    // In longs: the tests compare spots millions apart, whose distance squared an int can't hold
    static long flatDistanceSqr(BlockPos a, BlockPos b) {
        long dx = a.getX() - b.getX();
        long dz = a.getZ() - b.getZ();
        return dx * dx + dz * dz;
    }

    // The placement, failing the test if it fell back on the last resort, which logs why
    static <T> T withoutLastResort(GameTestHelper helper, Supplier<T> placement) {
        List<T> result = new ArrayList<>(1);
        List<String> log = OfflineGameTests.yoltLog(() -> result.add(placement.get()));
        List<String> lastResort = log.stream().filter(line -> line.startsWith("No spot near")).toList();
        helper.assertTrue(lastResort.isEmpty(), "the grave came from the last resort: " + lastResort);
        return result.getFirst();
    }

    private static boolean sameColumn(BlockPos a, BlockPos b) {
        return a.getX() == b.getX() && a.getZ() == b.getZ();
    }

    static void assertOnSolid(GameTestHelper helper, ServerLevel level, BlockPos grave) {
        BlockPos below = grave.below();
        helper.assertFalse(level.getBlockState(below).getCollisionShape(level, below).isEmpty(),
                "nothing solid under the grave at " + grave);
    }

    private static GraveStore store(ServerLevel level) {
        return GraveStore.get(level.getServer());
    }

    private static ServerLevel level(GameTestHelper helper, ResourceKey<Level> dimension) {
        ServerLevel level = helper.getLevel().getServer().getLevel(dimension);
        helper.assertTrue(level != null, "test server has no level " + dimension);
        return level;
    }

    private static List<Grave> gravesOf(ServerLevel level, UUID owner) {
        return store(level).all().stream().filter(grave -> grave.owner().equals(owner)).toList();
    }

    private static Grave onlyGrave(GameTestHelper helper, ServerLevel level, UUID owner) {
        List<Grave> found = gravesOf(level, owner);
        helper.assertValueEqual(found.size(), 1, "graves for the player");
        return found.getFirst();
    }

    // In the grave's own dimension, so a grave in the End is cleared from a test in the overworld
    static void removeGrave(ServerLevel anyLevel, Grave grave) {
        store(anyLevel).remove(grave.id());
        ServerLevel level = anyLevel.getServer().getLevel(grave.dimension());
        if (level != null && GraveBlocks.isOwnHead(level, grave.pos(), grave)) {
            level.setBlock(grave.pos(), Blocks.AIR.defaultBlockState(), Block.UPDATE_ALL);
        }
    }

    private static void removeGraves(ServerLevel level, UUID owner) {
        gravesOf(level, owner).forEach(grave -> removeGrave(level, grave));
    }

    // Leaving first means the queued death kick finds nobody; the graves and the last ground go too
    private static void cleanUp(ServerLevel level, ServerPlayer player) {
        TestPlayers.leave(player);
        LastGround.forget(player.getUUID());
        removeGraves(level, player.getUUID());
    }
}
