package bobbynooby.dev.gametest.client;

import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;

import java.util.UUID;

// Proximity chat between two real players. A types a line and B, a few blocks off, gets it; A types another with B far
// off, and B never gets that one.
public class PairChatClientTest implements FabricClientGameTest {
    private static final int NEAR_BLOCKS = 4;
    private static final int FAR_BLOCKS = 200;
    private static final int RADIUS = 48;
    private static final String NEAR_LINE = "can you hear me from here";
    private static final String FAR_LINE = "and from over here";

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!Pair.runs(ctx, getClass())) {
            return;
        }
        Pair.side(() -> Pair.serve(ctx, "chat", (server, connection) -> speak(ctx, server)),
                () -> Pair.visit(ctx, "chat", () -> listen(ctx)));
    }

    // A, the leader
    private static void speak(ClientGameTestContext ctx, TestDedicatedServerContext server) {
        YoltConfig.ChatMode modeWas = server.computeOnServer(s -> Settings.get().chat.mode);
        int radiusWas = server.computeOnServer(s -> Settings.get().chat.radius);
        try {
            // As YOLT ships
            server.runOnServer(s -> {
                Settings.get().chat.mode = YoltConfig.ChatMode.PROXIMITY;
                Settings.get().chat.radius = RADIUS;
            });
            BlockPos near = Pair.place(server, NEAR_BLOCKS);
            Pair.signal("chat.near", near.toShortString());
            Pair.await(ctx, "chat.listening-near");
            say(ctx, NEAR_LINE);
            Pair.signal("chat.said-near");
            Pair.await(ctx, "chat.heard-near");
            screenshotWithChatOpen(ctx, "chat-near");

            BlockPos far = Pair.place(server, FAR_BLOCKS);
            Pair.signal("chat.far", far.toShortString());
            Pair.await(ctx, "chat.listening-far");
            say(ctx, FAR_LINE);
            // A sees its own line, so the server has sent it to everyone it went to. B is moved one block on, still far
            // off: the move reaches B after anything the server sent B before it.
            BlockPos further = Pair.place(server, FAR_BLOCKS + 1);
            Pair.signal("chat.said-far", further.toShortString());
            Pair.await(ctx, "chat.missed-far");
            screenshotWithChatOpen(ctx, "chat-far");
        } finally {
            // Static, so later client tests in this JVM would see them
            server.runOnServer(s -> {
                Settings.get().chat.mode = modeWas;
                Settings.get().chat.radius = radiusWas;
            });
        }
    }

    // B, the follower
    private static void listen(ClientGameTestContext ctx) {
        UUID speaker = Pair.id(Pair.leaderName());
        BlockPos near = Pair.spot(Pair.await(ctx, "chat.near"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, near) && mc.level.getEntity(speaker) instanceof Entity a
                        && a.distanceTo(mc.player) < RADIUS,
                mc -> "B stands at " + mc.player.blockPosition().toShortString() + " and "
                        + (mc.level.getEntity(speaker) == null ? "has no A in its world" : "has A "
                        + mc.level.getEntity(speaker).distanceTo(mc.player) + " blocks off"));
        Pair.waitForChunks(ctx);
        Pair.waitUntilSettled(ctx, speaker);
        // The server turned B to face A
        ClientTests.assertInView(ctx, speaker, "speaker");
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        Pair.signal("chat.listening-near");
        Pair.await(ctx, "chat.said-near");
        Pair.waitFor(ctx, Pair.WAIT, mc -> ChatStoryClientTest.chatLogHas(mc, mark, NEAR_LINE),
                mc -> "B never got A's line \"" + NEAR_LINE + "\" from " + NEAR_BLOCKS + " blocks away");
        screenshotWithChatOpen(ctx, "chat-near");
        Pair.signal("chat.heard-near");

        BlockPos far = Pair.spot(Pair.await(ctx, "chat.far"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, far),
                mc -> "B stands at " + mc.player.blockPosition().toShortString() + ", not at " + far.toShortString());
        Pair.waitForChunks(ctx);
        int farMark = ChatStoryClientTest.chatLogEnd(ctx);
        Pair.signal("chat.listening-far");
        BlockPos further = Pair.spot(Pair.await(ctx, "chat.said-far"));
        Pair.waitFor(ctx, Pair.WAIT, mc -> Pair.standsAt(mc, further),
                mc -> "B never got moved on to " + further.toShortString());
        if (ChatStoryClientTest.chatLogHas(ctx, farMark, FAR_LINE)) {
            throw new AssertionError("B got A's line \"" + FAR_LINE + "\" from " + FAR_BLOCKS + " blocks away");
        }
        // The near line is still in the open chat, and nothing from far under it
        screenshotWithChatOpen(ctx, "chat-far");
        Pair.signal("chat.missed-far");
    }

    // Typed into the chat box and sent with Enter, like a player would; done once the line comes back from the server
    private static void say(ClientGameTestContext ctx, String line) {
        int mark = ChatStoryClientTest.chatLogEnd(ctx);
        ctx.getInput().pressKey(options -> options.keyChat);
        ctx.waitForScreen(ChatScreen.class);
        ctx.getInput().typeChars(line);
        ctx.getInput().pressKey(InputConstants.KEY_RETURN);
        ctx.waitForScreen(null);
        Pair.waitFor(ctx, Pair.WAIT, mc -> ChatStoryClientTest.chatLogHas(mc, mark, line),
                mc -> "A's own line \"" + line + "\" never came back to it");
    }

    private static void screenshotWithChatOpen(ClientGameTestContext ctx, String name) {
        ctx.getInput().pressKey(options -> options.keyChat);
        ctx.waitForScreen(ChatScreen.class);
        Pair.screenshot(ctx, name);
        ctx.setScreen(() -> null);
    }
}
