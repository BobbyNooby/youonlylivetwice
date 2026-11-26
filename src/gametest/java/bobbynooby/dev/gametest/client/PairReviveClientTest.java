package bobbynooby.dev.gametest.client;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.graves.GraveItems;
import bobbynooby.dev.hardcore.Curse;
import bobbynooby.dev.world.RandomSpawn;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.inventory.ContainerScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;

// A dies with a diamond on it and is locked out. B, a real player beside it, opens A's grave and takes everything, crafts
// a revive paper from A's grave head at a crafting table, and uses it. A can join again, and its client respawns by
// itself: no death screen, alive, a max heart down for the death, and nothing on it.
public class PairReviveClientTest implements FabricClientGameTest {
    private static final int GRAVE_DISTANCE = 3;
    // The crafting table goes beside A, within B's reach
    private static final int TABLE_SIDE = 2;
    private static final String REVIVED = " can come back now.";
    // As long as Fabric's own connect gives a world to load
    private static final int LOGIN_TIMEOUT = SharedConstants.TICKS_PER_MINUTE;
    // How long A is watched in the world, long enough for a late death screen to show
    private static final int WATCH_TICKS = 5 * SharedConstants.TICKS_PER_SECOND;
    private static final float ONE_HEART = 2.0F;
    // A grave's menu is a double chest over the player's inventory
    private static final int GRAVE_SLOTS = 54;
    // A crafting table's menu: the result, the 3x3 grid, then the inventory
    private static final int RESULT = 0;
    private static final int GRID = 1;
    private static final int INVENTORY = 10;
    private static final int MENU_END = 46;
    // The revive recipe: the grave head and five materials, in any slots
    private static final List<Predicate<ItemStack>> RECIPE = List.of(GraveItems::isGraveHead,
            stack -> stack.is(Items.NETHER_STAR), stack -> stack.is(Items.NETHERITE_INGOT), stack -> stack.is(Items.DIAMOND),
            stack -> stack.is(Items.GOLD_INGOT), stack -> stack.is(Items.IRON_INGOT));

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!Pair.runs(ctx, getClass())) {
            return;
        }
        Pair.side(() -> Pair.serve(ctx, "revive", (server, connection) -> die(ctx, server)),
                () -> Pair.visit(ctx, "revive", () -> revive(ctx)));
    }

    // A, the leader
    private static void die(ClientGameTestContext ctx, TestDedicatedServerContext server) {
        UUID self = Pair.id(Pair.leaderName());
        boolean lockoutWas = server.computeOnServer(s -> Settings.get().deathLockout.enabled);
        boolean curseWas = server.computeOnServer(s -> Settings.get().hardcore.curse.enabled);
        try {
            // As YOLT ships: the test world keeps the curse off
            server.runOnServer(s -> {
                Settings.get().deathLockout.enabled = true;
                Settings.get().hardcore.curse.enabled = true;
            });
            server.runOnServer(s -> {
                ServerPlayer a = Pair.player(s, Pair.leaderName());
                ServerPlayer b = Pair.player(s, Pair.followerName());
                // Deaths in creative don't count
                a.setGameMode(GameType.SURVIVAL);
                b.setGameMode(GameType.SURVIVAL);
                a.getInventory().add(new ItemStack(Items.DIAMOND));
                // What a player would have gathered for a revive, all but the grave head
                for (ItemStack material : List.of(new ItemStack(Items.NETHER_STAR), new ItemStack(Items.NETHERITE_INGOT),
                        new ItemStack(Items.DIAMOND), new ItemStack(Items.GOLD_INGOT), new ItemStack(Items.IRON_INGOT))) {
                    b.getInventory().add(material);
                }
            });
            Pair.place(server, GRAVE_DISTANCE);
            BlockPos table = server.computeOnServer(s -> {
                ServerPlayer a = Pair.player(s, Pair.leaderName());
                ServerLevel level = a.level();
                BlockPos column = a.blockPosition().relative(a.getDirection().getClockWise(), TABLE_SIDE);
                BlockPos spot = RandomSpawn.spotAt(level, column.getX(), column.getZ());
                if (spot == null) {
                    throw new AssertionError("nowhere to put the crafting table at " + column.toShortString());
                }
                level.setBlockAndUpdate(spot, Blocks.CRAFTING_TABLE.defaultBlockState());
                return spot;
            });
            Pair.signal("revive.placed", table.toShortString());
            Pair.await(ctx, "revive.watching");

            float maxBefore = ctx.computeOnClient(mc -> mc.player.getMaxHealth());
            server.runOnServer(s -> {
                ServerPlayer a = Pair.player(s, Pair.leaderName());
                a.kill(a.level());
                if (!a.isDeadOrDying()) {
                    throw new AssertionError("A did not die");
                }
            });
            // The lockout kicks once the tick of the death is over
            ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT,
                    mc -> mc.level == null && mc.gui.screen() instanceof DisconnectedScreen,
                    mc -> "A's death did not kick it: it is on " + Pair.screenName(mc));
            Pair.signal("revive.died");
            Pair.await(ctx, "revive.used");
            rejoin(ctx, server, self, maxBefore);
        } finally {
            // Static, so later client tests in this JVM would see them
            ClientTests.runAll(List.of(
                    () -> server.runOnServer(s -> Curse.set(self, 0)),
                    () -> server.runOnServer(s -> {
                        Settings.get().deathLockout.enabled = lockoutWas;
                        Settings.get().hardcore.curse.enabled = curseWas;
                    })));
        }
    }

    // From the title screen, the way a player comes back. Read every tick from the connect on, so a death screen open
    // for a single tick is seen.
    private static void rejoin(ClientGameTestContext ctx, TestDedicatedServerContext server, UUID self, float maxBefore) {
        String address = Pair.address();
        ctx.setScreen(TitleScreen::new);
        ctx.runOnClient(mc -> ConnectScreen.startConnecting(mc.gui.screen(), mc, ServerAddress.parseString(address),
                new ServerData("Pair", address, ServerData.Type.OTHER), false, null));
        int inWorld = 0;
        for (int tick = 0; inWorld < WATCH_TICKS; tick++) {
            if (ctx.computeOnClient(mc -> mc.gui.screen() instanceof DeathScreen)) {
                throw new AssertionError("A got the death screen when it joined after the revive");
            }
            if (ctx.computeOnClient(mc -> mc.gui.screen() instanceof DisconnectedScreen)) {
                throw new AssertionError("A was refused after the revive: " + ctx.computeOnClient(LockoutClientTest::shownReason));
            }
            if (ctx.computeOnClient(mc -> mc.player != null && mc.level != null)) {
                inWorld++;
            } else if (tick >= LOGIN_TIMEOUT) {
                throw new AssertionError("A is not in the world " + tick + " ticks after joining, on "
                        + ctx.computeOnClient(Pair::screenName));
            }
            ctx.waitTick();
        }
        ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT, s -> {
            ServerPlayer player = s.getPlayerList().getPlayer(self);
            return player != null && !player.isDeadOrDying();
        }, s -> "A's player is not alive on the server after it came back");
        ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT,
                mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.gui.screen() == null,
                mc -> "A is not alive in the world after it came back, on " + Pair.screenName(mc));
        ctx.runOnClient(mc -> {
            // The curse takes a heart for the death, and a revive gives none back by default
            if (mc.player.getMaxHealth() != maxBefore - ONE_HEART) {
                throw new AssertionError("A came back with " + mc.player.getMaxHealth() + " max health, not " + (maxBefore - ONE_HEART));
            }
            if (!mc.player.getInventory().isEmpty()) {
                throw new AssertionError("A came back with things on it, though B took them all from its grave");
            }
        });
        ctx.runOnClient(mc -> mc.gui.toastManager().clear());
        Pair.screenshot(ctx, "revive-back");
    }

    // B, the follower
    private static void revive(ClientGameTestContext ctx) {
        UUID a = Pair.id(Pair.leaderName());
        BlockPos table = Pair.spot(Pair.await(ctx, "revive.placed"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.level.getEntity(a) != null && mc.level.getBlockState(table).is(Blocks.CRAFTING_TABLE)
                        && RECIPE.stream().skip(1).allMatch(material -> held(mc, material) != -1),
                mc -> "B has " + (mc.level.getEntity(a) == null ? "no A in its world" : "A in its world") + ", "
                        + mc.level.getBlockState(table) + " at the table's spot, and not every material");
        Pair.waitForChunks(ctx);
        Vec3 aStood = ctx.computeOnClient(mc -> mc.level.getEntity(a).position());
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        Pair.signal("revive.watching");

        Pair.await(ctx, "revive.died");
        BlockPos grave = Pair.findGrave(ctx, aStood);
        loot(ctx, grave, a);
        // The menu's contents came after A's death and kick, so any line about them has arrived by now
        if (ChatStoryClientTest.chatLogHas(ctx, mark, Pair.leaderName())) {
            throw new AssertionError("B's chat named A after it died: death and leave lines should be gone");
        }
        craft(ctx, table);
        use(ctx);
        Pair.signal("revive.used");
    }

    // A real right-click on the grave's head opens it, and B shift-clicks everything out of it
    private static void loot(ClientGameTestContext ctx, BlockPos grave, UUID owner) {
        open(ctx, grave);
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.gui.screen() instanceof ContainerScreen && mc.player.containerMenu instanceof ChestMenu
                        && !graveSlotsWithItems(mc).isEmpty(),
                mc -> "B's right-click on the grave opened " + Pair.screenName(mc) + " with nothing in it");
        // Off the menu, so no slot is highlighted
        ctx.getInput().setCursorPos(0, 0);
        Pair.screenshot(ctx, "revive-grave");
        ctx.runOnClient(mc -> {
            AbstractContainerMenu menu = mc.player.containerMenu;
            // What a shift-click on each slot sends
            for (int slot : graveSlotsWithItems(mc)) {
                mc.gameMode.handleContainerInput(menu.containerId, slot, 0, ContainerInput.QUICK_MOVE, mc.player);
            }
        });
        // The server's answer: the emptied grave takes its head away
        Pair.waitFor(ctx, Pair.WAIT, mc -> !mc.level.getBlockState(grave).is(Blocks.PLAYER_HEAD),
                mc -> "the grave's head is still there after B took everything");
        ctx.runOnClient(mc -> {
            int head = held(mc, GraveItems::isGraveHead);
            if (head == -1 || !GraveItems.ownerId(mc.player.getInventory().getItem(head)).equals(Optional.of(owner))) {
                throw new AssertionError("B took no grave head of A's from the grave");
            }
            if (count(mc, Items.DIAMOND) != 2) {
                throw new AssertionError("B holds " + count(mc, Items.DIAMOND) + " diamonds, not its own and A's");
            }
        });
        close(ctx);
    }

    // At the crafting table, one of each into the grid, and the paper out with a shift-click
    private static void craft(ClientGameTestContext ctx, BlockPos table) {
        open(ctx, table);
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.gui.screen() instanceof CraftingScreen,
                mc -> "B's right-click on the crafting table opened " + Pair.screenName(mc));
        for (int i = 0; i < RECIPE.size(); i++) {
            int grid = GRID + i;
            Predicate<ItemStack> ingredient = RECIPE.get(i);
            ctx.runOnClient(mc -> placeOne(mc, ingredient, grid));
        }
        String name = "Revive " + Pair.leaderName();
        Pair.waitFor(ctx, Pair.WAIT, mc -> GraveItems.isReviveHead(mc.player.containerMenu.getSlot(RESULT).getItem())
                        && mc.player.containerMenu.getSlot(RESULT).getItem().getHoverName().getString().equals(name),
                mc -> "B's crafting result is " + mc.player.containerMenu.getSlot(RESULT).getItem() + " called \""
                        + mc.player.containerMenu.getSlot(RESULT).getItem().getHoverName().getString() + "\", not " + name);
        ctx.getInput().setCursorPos(0, 0);
        Pair.screenshot(ctx, "revive-crafted");
        ctx.runOnClient(mc -> mc.gameMode.handleContainerInput(mc.player.containerMenu.containerId, RESULT, 0,
                ContainerInput.QUICK_MOVE, mc.player));
        Pair.waitFor(ctx, Pair.WAIT, mc -> held(mc, GraveItems::isReviveHead) != -1 && held(mc, GraveItems::isGraveHead) == -1,
                mc -> "B has no revive paper after taking the result, or still has the grave head");
        close(ctx);
    }

    // A real right-click into the air with the paper ends A's lockout
    private static void use(ClientGameTestContext ctx) {
        int slot = ctx.computeOnClient(mc -> held(mc, GraveItems::isReviveHead));
        if (slot < 0 || slot >= Inventory.SELECTION_SIZE) {
            throw new AssertionError("B's revive paper is in slot " + slot + ", not in its hotbar");
        }
        ctx.getInput().pressKey(options -> options.keyHotbarSlots[slot]);
        Pair.waitFor(ctx, Pair.WAIT, mc -> GraveItems.isReviveHead(mc.player.getMainHandItem()),
                mc -> "B holds " + mc.player.getMainHandItem() + ", not the revive paper");
        // Away from A's grave spot and the table, so the click is a use and not a block's
        float yaw = ctx.computeOnClient(mc -> mc.player.getYRot());
        ctx.getInput().lookAt(yaw + 180.0F, 0.0F);
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.hitResult != null && mc.hitResult.getType() == HitResult.Type.MISS,
                mc -> "B looks at " + mc.hitResult + ", so its click would not be a use in the air");
        String line = Pair.leaderName() + REVIVED;
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        ctx.getInput().pressKey(options -> options.keyUse);
        // One paper is used up, and B had one
        Pair.waitFor(ctx, Pair.WAIT, mc -> ChatStoryClientTest.chatLogHas(mc, mark, line) && held(mc, GraveItems::isReviveHead) == -1,
                mc -> ChatStoryClientTest.chatLogHas(mc, mark, line) ? "B still holds the revive paper after using it"
                        : "B never got the line \"" + line + "\"");
        ctx.getInput().pressKey(options -> options.keyChat);
        ctx.waitForScreen(ChatScreen.class);
        Pair.screenshot(ctx, "revive-used");
        ctx.setScreen(() -> null);
    }

    // Looks at the block and right-clicks it, as a player opens a grave or a crafting table
    private static void open(ClientGameTestContext ctx, BlockPos block) {
        Pair.lookAt(ctx, block);
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK
                        && hit.getBlockPos().equals(block),
                mc -> "B's crosshair is on " + mc.hitResult + ", not the block at " + block.toShortString());
        ctx.getInput().pressKey(options -> options.keyUse);
    }

    // An emptied grave closes its menu itself, and then Escape would open the pause menu instead
    private static void close(ClientGameTestContext ctx) {
        if (ctx.computeOnClient(mc -> mc.gui.screen() != null)) {
            ctx.getInput().pressKey(InputConstants.KEY_ESCAPE);
        }
        ctx.waitForScreen(null);
    }

    // Picks the stack up, puts one down in the grid with a right-click, and puts the rest back: three clicks a player
    // would make
    private static void placeOne(Minecraft mc, Predicate<ItemStack> ingredient, int grid) {
        AbstractContainerMenu menu = mc.player.containerMenu;
        int from = -1;
        for (int slot = INVENTORY; slot < MENU_END; slot++) {
            if (ingredient.test(menu.getSlot(slot).getItem())) {
                from = slot;
                break;
            }
        }
        if (from == -1) {
            throw new AssertionError("B's inventory in the crafting menu has no " + ingredient);
        }
        mc.gameMode.handleContainerInput(menu.containerId, from, 0, ContainerInput.PICKUP, mc.player);
        mc.gameMode.handleContainerInput(menu.containerId, grid, 1, ContainerInput.PICKUP, mc.player);
        if (!menu.getCarried().isEmpty()) {
            mc.gameMode.handleContainerInput(menu.containerId, from, 0, ContainerInput.PICKUP, mc.player);
        }
    }

    private static List<Integer> graveSlotsWithItems(Minecraft mc) {
        AbstractContainerMenu menu = mc.player.containerMenu;
        return IntStream.range(0, GRAVE_SLOTS).filter(slot -> menu.getSlot(slot).hasItem()).boxed().toList();
    }

    // The inventory slot holding such a stack, or -1
    private static int held(Minecraft mc, Predicate<ItemStack> what) {
        Inventory inventory = mc.player.getInventory();
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (what.test(inventory.getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static int count(Minecraft mc, Item item) {
        Inventory inventory = mc.player.getInventory();
        int count = 0;
        for (int slot = 0; slot < inventory.getContainerSize(); slot++) {
            if (inventory.getItem(slot).is(item)) {
                count += inventory.getItem(slot).getCount();
            }
        }
        return count;
    }
}
