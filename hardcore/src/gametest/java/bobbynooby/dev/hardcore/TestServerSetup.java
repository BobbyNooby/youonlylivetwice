package bobbynooby.dev.hardcore;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.minecraft.gametest.framework.GameTestServer;
import net.minecraft.world.level.gamerules.GameRules;

/**
 * For the tests: the test world as YOLT's own tests have it. A monster that wanders near a bed makes vanilla refuse to
 * sleep there, so none spawn on their own. Tests that need one make it.
 */
public class TestServerSetup implements ModInitializer {
    @Override
    public void onInitialize() {
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            if (server instanceof GameTestServer) {
                server.getGameRules().set(GameRules.SPAWN_MONSTERS, false, server);
            }
        });
    }
}
