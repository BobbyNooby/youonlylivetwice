package bobbynooby.dev.gametest.client;

import bobbynooby.dev.bodies.Kills;
import bobbynooby.dev.config.Settings;
import bobbynooby.dev.config.YoltConfig;
import bobbynooby.dev.hardcore.Curse;
import bobbynooby.dev.lockout.DeathLockout;
import bobbynooby.dev.lockout.DeathLog;
import bobbynooby.dev.lockout.DeathStore;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerConnection;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestDedicatedServerContext;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.world.level.gamerules.GameRules;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

// A player the lockout kept out joins still dead once it is over, and with immediate respawn on, as YOLT ships, a
// vanilla client respawns by itself: the death screen never opens. Checked after a lockout that ran out, after a
// revive, and after a death while away.
public class DeadRejoinClientTest implements FabricClientGameTest {
    // As long as Fabric's own connect gives a world to load
    private static final int LOGIN_TIMEOUT = SharedConstants.TICKS_PER_MINUTE;
    // How long the client is watched in the world, long enough for a late death screen to show
    private static final int WATCH_TICKS = 5 * SharedConstants.TICKS_PER_SECOND;

    @Override
    public void runTest(ClientGameTestContext ctx) {
        if (!ClientTests.selected(getClass())) {
            return;
        }
        UUID self = ctx.computeOnClient(mc -> mc.getGameProfile().id());
        String name = ctx.computeOnClient(mc -> mc.getGameProfile().name());
        // Its own server, since the client is thrown off it and comes back
        try (TestDedicatedServerContext server = ctx.worldBuilder().createServer()) {
            String address = "localhost:" + server.computeOnServer(MinecraftServer::getPort);
            // The switches are static, so later client tests in this JVM would see them
            boolean[] was = server.computeOnServer(s -> {
                YoltConfig c = Settings.get();
                return new boolean[] {c.deathLockout.enabled, c.hide.coordinates, c.hardcore.curse.enabled,
                        c.bodies.enabled};
            });
            try {
                // Back to what ships: the test world pins these off
                server.runOnServer(s -> {
                    YoltConfig c = Settings.get();
                    c.deathLockout.enabled = true;
                    c.hide.coordinates = true;
                    c.hardcore.curse.enabled = true;
                    c.bodies.enabled = true;
                });
                if (!server.computeOnServer(s -> s.getGameRules().get(GameRules.IMMEDIATE_RESPAWN))) {
                    throw new AssertionError("the server has immediate_respawn off, though YOLT ships it on");
                }

                // Fabric's connect for the first join. Not closed by a try: the kick ends it, and closing a connection
                // the server has ended throws.
                TestDedicatedServerConnection first = server.connect();
                first.waitForChunksRender();
                dieAndGetKicked(ctx, server, self);
                server.runOnServer(s -> expire(self, name));
                rejoin(ctx, server, self, address, "expired");

                // From the world the rejoin left the client in
                dieAndGetKicked(ctx, server, self);
                revive(server, self, name);
                rejoin(ctx, server, self, address, "revived");

                // The client leaves a body, the body is killed, and a revive lets it back
                leaveWorld(ctx);
                ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT,
                        s -> s.getPlayerList().getPlayer(self) == null,
                        s -> "the server still has the client's player after it left");
                Kills.Result killed = server.computeOnServer(s -> Kills.kill(s, new NameAndId(self, name)));
                if (killed != Kills.Result.KILLED_OFFLINE) {
                    throw new AssertionError("killing the client's body gave " + killed);
                }
                revive(server, self, name);
                rejoin(ctx, server, self, address, "away");
            } finally {
                ClientTests.runAll(List.of(
                        () -> server.runOnServer(s -> Curse.set(self, 0)),
                        () -> server.runOnServer(s -> {
                            YoltConfig c = Settings.get();
                            c.deathLockout.enabled = was[0];
                            c.hide.coordinates = was[1];
                            c.hardcore.curse.enabled = was[2];
                            c.bodies.enabled = was[3];
                        }),
                        () -> leaveWorld(ctx),
                        // Every client test has to end on the title screen
                        () -> ctx.setScreen(TitleScreen::new)));
            }
        }
    }

    private static void dieAndGetKicked(ClientGameTestContext ctx, TestDedicatedServerContext server, UUID self) {
        server.runOnServer(s -> {
            ServerPlayer player = s.getPlayerList().getPlayer(self);
            player.kill(player.level());
            if (!player.isDeadOrDying()) {
                throw new AssertionError("the client's player did not die");
            }
        });
        // The lockout kicks once the tick of the death is over
        ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT,
                mc -> mc.level == null && mc.gui.screen() instanceof DisconnectedScreen,
                mc -> "the death did not kick the client, which is on " + screenName(mc));
        ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT,
                s -> s.getPlayerList().getPlayer(self) == null, s -> "the server still has the kicked player");
    }

    // A newer row for the same death, dated past its cooldown, as if the days had gone by. The store has no getter,
    // so it is swapped out and straight back to get hold of it.
    private static void expire(UUID self, String name) {
        DeathStore store = DeathLockout.swapStoreForTesting(null);
        DeathLockout.swapStoreForTesting(store);
        DeathLog newest = DeathLockout.newestDeath(self);
        long past = System.currentTimeMillis() - Duration.ofDays(newest.cooldownDays() + 1L).toMillis();
        store.recordDeath(self, name, past, newest.cooldownDays(), newest.deathMessage());
        if (DeathLockout.refusal(self, name) != null) {
            throw new AssertionError("the lockout is not over after backdating: " + DeathLockout.newestDeath(self));
        }
    }

    private static void revive(TestDedicatedServerContext server, UUID self, String name) {
        DeathLockout.ReviveResult revived = server.computeOnServer(s -> DeathLockout.revive(self, name, "console"));
        if (revived != DeathLockout.ReviveResult.REVIVED) {
            throw new AssertionError("the revive gave " + revived);
        }
    }

    // From the title screen, the way a player comes back, rather than through Fabric's connect, which waits for a
    // world. Read every tick from the connect on, so a death screen open for a single tick is seen.
    private static void rejoin(ClientGameTestContext ctx, TestDedicatedServerContext server, UUID self, String address,
                               String after) {
        ctx.setScreen(TitleScreen::new);
        ctx.runOnClient(mc -> ConnectScreen.startConnecting(mc.gui.screen(), mc, ServerAddress.parseString(address),
                new ServerData("localhost", address, ServerData.Type.OTHER), false, null));
        int inWorld = 0;
        for (int tick = 0; inWorld < WATCH_TICKS; tick++) {
            String state = ctx.computeOnClient(DeadRejoinClientTest::clientState);
            if (ctx.computeOnClient(mc -> mc.gui.screen() instanceof DeathScreen)) {
                throw new AssertionError("the client rejoining " + after + " got the death screen: " + state);
            }
            if (ctx.computeOnClient(mc -> mc.gui.screen() instanceof DisconnectedScreen)) {
                throw new AssertionError("the client rejoining " + after + " was refused or dropped: " + state);
            }
            if (ctx.computeOnClient(mc -> mc.player != null && mc.level != null)) {
                inWorld++;
            } else if (tick >= LOGIN_TIMEOUT) {
                throw new AssertionError("the client rejoining " + after + " is not in the world after " + tick
                        + " ticks: " + state);
            }
            ctx.waitTick();
        }
        ClientTests.waitOnServer(server, ClientGameTestContext.DEFAULT_TIMEOUT, s -> {
            ServerPlayer player = s.getPlayerList().getPlayer(self);
            return player != null && !player.isDeadOrDying();
        }, s -> "the client's player is not alive on the server after rejoining " + after);
        ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT,
                mc -> mc.player != null && !mc.player.isDeadOrDying() && mc.gui.screen() == null,
                mc -> "the client is not alive in the world after rejoining " + after + ": " + clientState(mc));
        ClientTests.screenshot(ctx, "06-lockout-rejoin-" + after);
    }

    private static String clientState(Minecraft mc) {
        if (mc.player == null) {
            return "on " + screenName(mc) + ", " + (mc.level == null ? "no world" : "a world but no player");
        }
        return "on " + screenName(mc) + ", health " + mc.player.getHealth();
    }

    // As Fabric's own close does it
    private static void leaveWorld(ClientGameTestContext ctx) {
        if (ctx.computeOnClient(mc -> mc.level == null)) {
            return;
        }
        ctx.runOnClient(mc -> {
            mc.level.disconnect(Component.literal("Disconnecting"));
            mc.disconnectWithSavingScreen();
        });
        ClientTests.waitOnClient(ctx, ClientGameTestContext.DEFAULT_TIMEOUT, mc -> mc.level == null,
                mc -> "the client is still in its world, on " + screenName(mc));
    }

    private static String screenName(Minecraft mc) {
        Screen screen = mc.gui.screen();
        return screen == null ? "no screen" : screen.getClass().getSimpleName();
    }
}
