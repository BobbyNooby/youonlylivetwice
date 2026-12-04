package bobbynooby.dev.nether.client;

import bobbynooby.dev.nether.ClientBridge;
import bobbynooby.dev.nether.NetherSettings;
import bobbynooby.dev.nether.YoltNether;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.world.level.GameType;

import java.util.List;

import static bobbynooby.dev.nether.client.ClientKit.check;

// A real client on a server with only YOLT Nether, with the setting as shipped, walks through a Nether portal: where it
// lands is in ClientKit.walkThroughPortal
public class PortalAloneClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext ctx) {
        // The client and its in-process server share one loader, so these are the mods the server runs
        FabricLoader loader = FabricLoader.getInstance();
        check(loader.isModLoaded(YoltNether.MOD_ID), () -> "yolt-nether isn't loaded");
        check(!loader.isModLoaded("you-only-live-twice"), () -> "you-only-live-twice is loaded");
        ClientKit.withServer(ctx, (server, connection) -> {
            // Last before the try, so nothing can fail between the swap and what puts it back
            Runnable putBack = server.computeOnServer(s -> ClientBridge.use(NetherSettings.DEFAULTS));
            try {
                check(!YoltNether.hosted(), () -> "YOLT Nether is hosted, but nothing here hosts it");
                check(server.computeOnServer(s -> connection.getServerPlayer().gameMode()) == GameType.SURVIVAL,
                        () -> "the client's player isn't in survival, who waits in a portal as most players do");
                ClientKit.walkThroughPortal(ctx, server, connection, "nether-alone-arrival");
            } finally {
                ClientKit.runAll(List.of(() -> server.runOnServer(s -> putBack.run())));
            }
        });
    }
}
