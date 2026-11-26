package bobbynooby.dev.gametest.client;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

import java.util.Collection;
import java.util.UUID;

// What two real players learn of each other, checked on both clients. Far apart, neither client has the other at all:
// no tab-list entry, tab-complete name or player. Side by side, each sees the other but no nametag, and the tab list
// stays empty. Join and leave lines never show.
public class PairHiddenClientTest implements FabricClientGameTest {
    private static final int FAR_BLOCKS = 300;
    private static final int NEAR_BLOCKS = 4;
    private static final String JOINED = "joined the game";
    private static final String LEFT = "left the game";

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!Pair.runs(ctx, getClass())) {
            return;
        }
        Pair.side(() -> lead(ctx), () -> follow(ctx));
    }

    // A, the leader
    private static void lead(ClientGameTestContext ctx) {
        // The config outlives each test's server, and between servers nothing else reads it
        YoltConfig.HideSection hide = Settings.get().hide;
        boolean[] was = {hide.tabList, hide.nametags, hide.gameMessages, hide.distantPlayers};
        int[] mark = new int[1];
        try {
            Pair.serve(ctx, "hidden", server -> {
                // Before either joins, so their join lines are what is checked. The client keeps its chat log from one
                // server to the next at the same address.
                mark[0] = ChatStoryClientTest.chatLogEnd(ctx);
                // As YOLT ships
                server.runOnServer(s -> {
                    YoltConfig.HideSection h = Settings.get().hide;
                    h.tabList = true;
                    h.nametags = true;
                    h.gameMessages = true;
                    h.distantPlayers = true;
                });
            }, (server, connection) -> watch(ctx, server, connection, mark[0]));
        } finally {
            // Only once the server is gone, so a join that failed can't leave them on for the tests after this one
            YoltConfig.HideSection h = Settings.get().hide;
            h.tabList = was[0];
            h.nametags = was[1];
            h.gameMessages = was[2];
            h.distantPlayers = was[3];
        }
    }

    private static void watch(ClientGameTestContext ctx, TestDedicatedServerContext server,
                              TestDedicatedServerConnection connection, int mark) {
        UUID b = Pair.id(Pair.followerName());
        Pair.signal("hidden.far", Pair.place(server, FAR_BLOCKS).toShortString());
        // Whatever the server has sent A by now has arrived
        connection.waitForClientboundPackets();
        checkApart(ctx, b, Pair.followerName(), mark);
        Pair.screenshot(ctx, "hidden-far");
        Pair.await(ctx, "hidden.checked-far");

        Pair.signal("hidden.near", Pair.place(server, NEAR_BLOCKS).toShortString());
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.level.getEntity(b) instanceof Player,
                mc -> "A never got B's player, " + NEAR_BLOCKS + " blocks in front of it");
        connection.waitForChunksRender();
        checkTogether(ctx, b, Pair.followerName(), mark);
        Pair.signal("hidden.checked-near");
        Pair.await(ctx, "hidden.checked-near");

        // B leaves from beside A
        Pair.await(ctx, "hidden.left");
        ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT, s -> s.getPlayerList().getPlayer(b) == null,
                s -> "the server still has B after it left");
        connection.waitForClientboundPackets();
        Pair.waitFor(ctx, Pair.WAIT, mc -> mc.level.getEntity(b) == null && mc.getConnection().getPlayerInfo(b) == null,
                mc -> "A still has B's player or entry after B left");
        if (ChatStoryClientTest.chatLogHas(ctx, mark, Pair.followerName()) || ChatStoryClientTest.chatLogHas(ctx, mark, LEFT)) {
            throw new AssertionError("A's chat told it that B left");
        }
        openChatForShot(ctx, "hidden-left");
    }

    // B, the follower
    private static void follow(ClientGameTestContext ctx) {
        UUID a = Pair.id(Pair.leaderName());
        // Before the join, so B's own join line is checked too
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        Pair.visit(ctx, "hidden", () -> {
            BlockPos far = Pair.spot(Pair.await(ctx, "hidden.far"));
            // The move comes after anything the server sent B before it
            Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, far),
                    mc -> "B stands at " + mc.player.blockPosition().toShortString() + ", not " + far.toShortString());
            Pair.waitForChunks(ctx);
            checkApart(ctx, a, Pair.leaderName(), mark);
            Pair.screenshot(ctx, "hidden-far");
            Pair.signal("hidden.checked-far");

            BlockPos near = Pair.spot(Pair.await(ctx, "hidden.near"));
            Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, near) && mc.level.getEntity(a) instanceof Player,
                    mc -> "B never got A's player, " + NEAR_BLOCKS + " blocks in front of it");
            Pair.waitForChunks(ctx);
            checkTogether(ctx, a, Pair.leaderName(), mark);
            Pair.signal("hidden.checked-near");
            // B leaves only once A has its shots of B
            Pair.await(ctx, "hidden.checked-near");
        });
    }

    // Far apart: nothing at all of the other player on this client
    private static void checkApart(ClientGameTestContext ctx, UUID other, String name, int mark) {
        ctx.runOnClient(mc -> {
            if (mc.getConnection().getPlayerInfo(other) != null || mc.level.getEntity(other) != null) {
                throw new AssertionError(self(mc) + " knows of " + name + ", " + FAR_BLOCKS + " blocks away");
            }
            checkTabList(mc);
            Collection<String> names = mc.getConnection().getSuggestionsProvider().getCustomTabSuggestions();
            if (names.contains(name)) {
                throw new AssertionError(self(mc) + "'s tab-complete offers " + name + ", " + FAR_BLOCKS + " blocks away");
            }
            checkChat(mc, name, mark);
        });
    }

    // Side by side: each sees the other, but no nametag, and no name in the tab list
    private static void checkTogether(ClientGameTestContext ctx, UUID other, String name, int mark) {
        Pair.waitUntilSettled(ctx, other);
        Pair.lookAt(ctx, other);
        ClientTests.assertInView(ctx, other, "other player");
        ctx.runOnClient(mc -> {
            Entity player = mc.level.getEntity(other);
            // The renderer's own call, with the HUD on
            EntityRenderState state = mc.getEntityRenderDispatcher().getRenderer(player).createRenderState(player, 1.0F);
            if (state.nameTag != null) {
                throw new AssertionError(self(mc) + " draws a nametag over " + name + ": " + state.nameTag.getString());
            }
            checkTabList(mc);
            checkChat(mc, name, mark);
        });
        Pair.screenshot(ctx, "hidden-near");
        ctx.getInput().holdKey(options -> options.keyPlayerList);
        try {
            Pair.screenshot(ctx, "hidden-tab");
        } finally {
            ctx.getInput().releaseKey(options -> options.keyPlayerList);
        }
    }

    // Empty, the client's own entry included
    private static void checkTabList(Minecraft mc) {
        if (!mc.getConnection().getListedOnlinePlayers().isEmpty()) {
            throw new AssertionError(self(mc) + "'s tab list shows " + mc.getConnection().getListedOnlinePlayers().stream()
                    .map(info -> info.getProfile().name()).toList());
        }
    }

    private static void checkChat(Minecraft mc, String name, int mark) {
        if (ChatStoryClientTest.chatLogHas(mc, mark, name)) {
            throw new AssertionError(self(mc) + "'s chat names " + name);
        }
        if (ChatStoryClientTest.chatLogHas(mc, mark, JOINED)) {
            throw new AssertionError(self(mc) + "'s chat has a join line");
        }
    }

    private static void openChatForShot(ClientGameTestContext ctx, String name) {
        ctx.getInput().pressKey(options -> options.keyChat);
        ctx.waitForScreen(ChatScreen.class);
        Pair.screenshot(ctx, name);
        ctx.setScreen(() -> null);
    }

    private static String self(Minecraft mc) {
        return mc.getGameProfile().name() + "'s client";
    }
}
