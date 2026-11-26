package bobbynooby.dev.gametest.client;

import bobbynooby.dev.bodies.BodyRecord;
import bobbynooby.dev.bodies.BodyStore;
import bobbynooby.dev.config.Settings;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import java.util.UUID;

// A logs out and leaves a body. B, a real player beside it, sees the body where A stood, in A's skin and chestplate with
// no nametag, and kills it with a sword. A's next login is refused: the body's death was A's.
public class PairBodyClientTest implements FabricClientGameTest {
    private static final int BODY_DISTANCE = 2;
    // How far the body may lie from where B last saw A stand
    private static final double WHERE_A_STOOD = 1.0;
    // Around the body, where its grave goes
    private static final int GRAVE_SEARCH = 3;
    private static final String AWAY = "Killed while away";
    private static final String WAIT_LINE = "Try again in";

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!Pair.runs(ctx, getClass())) {
            return;
        }
        Pair.side(() -> Pair.serve(ctx, "body", (server, connection) -> logOut(ctx, server)),
                () -> Pair.visit(ctx, "body", () -> killBody(ctx)));
    }

    // A, the leader
    private static void logOut(ClientGameTestContext ctx, TestDedicatedServerContext server) {
        boolean bodiesWas = server.computeOnServer(s -> Settings.get().bodies.enabled);
        boolean lockoutWas = server.computeOnServer(s -> Settings.get().deathLockout.enabled);
        UUID self = Pair.id(Pair.leaderName());
        try {
            // As YOLT ships: the test world keeps bodies off
            server.runOnServer(s -> {
                Settings.get().bodies.enabled = true;
                Settings.get().deathLockout.enabled = true;
            });
            server.runOnServer(s -> {
                ServerPlayer a = Pair.player(s, Pair.leaderName());
                ServerPlayer b = Pair.player(s, Pair.followerName());
                // Deaths in creative don't count
                a.setGameMode(GameType.SURVIVAL);
                b.setGameMode(GameType.SURVIVAL);
                a.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.IRON_CHESTPLATE));
                b.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.NETHERITE_SWORD));
            });
            BlockPos spot = Pair.place(server, BODY_DISTANCE);
            Pair.signal("body.placed", spot.toShortString());
            Pair.await(ctx, "body.watching");

            // The way a player leaves, from inside the world
            Pair.leave(ctx);
            ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT, s -> s.getPlayerList().getPlayer(self) == null,
                    s -> "the server still has A after it left");
            UUID body = server.computeOnServer(s -> {
                BodyRecord record = BodyStore.get(s).byOwner(self)
                        .orElseThrow(() -> new AssertionError("A's logout left no body record"));
                return record.bodyEntity();
            });
            Pair.signal("body.logged-out", body.toString());
            Pair.await(ctx, "body.killed");
            showRefused(ctx, server, self);
        } finally {
            // Static, so later client tests in this JVM would see them
            server.runOnServer(s -> {
                Settings.get().bodies.enabled = bodiesWas;
                Settings.get().deathLockout.enabled = lockoutWas;
            });
        }
    }

    // From the title screen, as A would try to come back
    private static void showRefused(ClientGameTestContext ctx, TestDedicatedServerContext server, UUID self) {
        String address = Pair.address();
        ctx.setScreen(TitleScreen::new);
        ctx.runOnClient(mc -> ConnectScreen.startConnecting(mc.gui.screen(), mc, ServerAddress.parseString(address),
                new ServerData("Pair", address, ServerData.Type.OTHER), false, null));
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.gui.screen() instanceof DisconnectedScreen,
                mc -> "A's login was not refused: it is on " + Pair.screenName(mc) + (mc.level == null ? "" : ", in a world"));
        if (server.computeOnServer(s -> s.getPlayerList().getPlayer(self) != null)) {
            throw new AssertionError("the server let A in after its body died");
        }
        ctx.runOnClient(mc -> {
            // Only a refusal during login has this title
            Component title = mc.gui.screen().getTitle();
            if (!title.equals(CommonComponents.CONNECT_FAILED)) {
                throw new AssertionError("A's disconnect screen says \"" + title.getString() + "\", not a refused login");
            }
            String reason = LockoutClientTest.shownReason(mc);
            // The body's death is told as A's, with who killed it
            if (!reason.contains(AWAY) || !reason.contains(Pair.followerName())) {
                throw new AssertionError("A was told \"" + reason + "\", not that " + Pair.followerName()
                        + " killed it while it was away");
            }
            if (!reason.contains(WAIT_LINE)) {
                throw new AssertionError("A was told \"" + reason + "\", which leaves out how long to wait");
            }
        });
        Pair.screenshot(ctx, "body-refused");
    }

    // B, the follower
    private static void killBody(ClientGameTestContext ctx) {
        UUID a = Pair.id(Pair.leaderName());
        BlockPos spot = Pair.spot(Pair.await(ctx, "body.placed"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, spot) && mc.level.getEntity(a) != null
                        && mc.player.getMainHandItem().is(Items.NETHERITE_SWORD),
                mc -> "B stands at " + mc.player.blockPosition().toShortString() + " with "
                        + mc.player.getMainHandItem() + (mc.level.getEntity(a) == null ? " and has no A in its world" : ""));
        Pair.waitForChunks(ctx);
        Vec3 aStood = ctx.computeOnClient(mc -> mc.level.getEntity(a).position());
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        Pair.signal("body.watching");

        UUID body = UUID.fromString(Pair.await(ctx, "body.logged-out"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.level.getEntity(body) instanceof Mannequin && mc.level.getEntity(a) == null,
                mc -> mc.level.getEntity(a) != null ? "B still has A's player in its world"
                        : "B has no body for A: " + mc.level.getEntity(body));
        ClientTests.waitUntilProne(ctx, body);
        Pair.lookAt(ctx, body);
        ClientTests.assertInView(ctx, body, "body");
        ctx.runOnClient(mc -> checkBody(mc, (Mannequin) mc.level.getEntity(body), aStood));
        Pair.screenshot(ctx, "body-seen");

        Vec3 died = hitUntilDead(ctx, body);
        // Once its death is over the body is gone for good
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.level.getEntity(body) == null, mc -> "B still has the dead body in its world");
        BlockPos grave = findGrave(ctx, died);
        // A death line would have come before the grave's block, and the body's death names A
        if (ChatStoryClientTest.chatLogHas(ctx, mark, Pair.leaderName())) {
            throw new AssertionError("B's chat named A after A left: death and leave lines should be gone");
        }
        Pair.lookAt(ctx, grave);
        Pair.screenshot(ctx, "body-grave");
        Pair.signal("body.killed");
    }

    // What the docs promise B sees: a body where A stood, in A's skin and armour, with no nametag
    private static void checkBody(Minecraft mc, Mannequin body, Vec3 aStood) {
        double off = body.position().distanceTo(aStood);
        if (off > WHERE_A_STOOD) {
            throw new AssertionError("the body lies " + off + " blocks from where A stood");
        }
        Optional<String> name = body.getProfile().name();
        UUID id = body.getProfile().partialProfile().id();
        if (!name.equals(Optional.of(Pair.leaderName())) || !Pair.id(Pair.leaderName()).equals(id)) {
            throw new AssertionError("the body wears the profile of " + name + " (" + id + "), not A's");
        }
        if (!body.getItemBySlot(EquipmentSlot.CHEST).is(Items.IRON_CHESTPLATE)) {
            throw new AssertionError("the body wears " + body.getItemBySlot(EquipmentSlot.CHEST) + ", not A's chestplate");
        }
        // As the renderer decides it, with the HUD on
        EntityRenderState state = mc.getEntityRenderDispatcher().getRenderer(body).createRenderState(body, 1.0F);
        if (state.nameTag != null || state.scoreText != null) {
            throw new AssertionError("B's client draws a nametag over the body: " + state.nameTag + " / " + state.scoreText);
        }
    }

    // Real swings with the attack key, each once the sword has fully charged, until the body is dead on B's client. A hit
    // knocks the body back, so B steps up to it again when it is out of reach, as a player would. Returns where B last
    // saw the body.
    private static Vec3 hitUntilDead(ClientGameTestContext ctx, UUID body) {
        Vec3[] last = {ctx.computeOnClient(mc -> mc.level.getEntity(body).position())};
        Pair.repeat(ctx, Pair.WAIT, () -> {
            if (!ctx.computeOnClient(mc -> alive(mc, body))) {
                return true;
            }
            last[0] = ctx.computeOnClient(mc -> mc.level.getEntity(body).position());
            Pair.lookAt(ctx, body);
            if (!ctx.computeOnClient(mc -> mc.hitResult instanceof EntityHitResult hit && hit.getEntity().getUUID().equals(body))) {
                ctx.getInput().holdKeyFor(options -> options.keyUp, 1);
            } else if (ctx.computeOnClient(mc -> mc.player.getAttackStrengthScale(0.0F) >= 1.0F)) {
                ctx.getInput().pressKey(options -> options.keyAttack);
            }
            return false;
        }, () -> ctx.computeOnClient(mc -> "B's hits never killed the body: it has "
                + ((LivingEntity) mc.level.getEntity(body)).getHealth() + " health, and B's crosshair is on " + mc.hitResult));
        return last[0];
    }

    private static boolean alive(Minecraft mc, UUID body) {
        return mc.level.getEntity(body) instanceof LivingEntity living && !living.isDeadOrDying();
    }

    // A player head on B's client, in the few blocks around where the body lay
    private static BlockPos findGrave(ClientGameTestContext ctx, Vec3 near) {
        BlockPos[] found = new BlockPos[1];
        Pair.waitFor(ctx, Pair.WAIT, mc -> {
            for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(near).offset(-GRAVE_SEARCH, -GRAVE_SEARCH, -GRAVE_SEARCH),
                    BlockPos.containing(near).offset(GRAVE_SEARCH, GRAVE_SEARCH, GRAVE_SEARCH))) {
                if (mc.level.getBlockState(pos).is(Blocks.PLAYER_HEAD)) {
                    found[0] = pos.immutable();
                    return true;
                }
            }
            return false;
        }, mc -> "B sees no grave head near where the body died");
        return found[0];
    }
}
