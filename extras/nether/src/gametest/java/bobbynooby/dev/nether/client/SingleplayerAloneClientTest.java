package bobbynooby.dev.nether.client;

import bobbynooby.dev.nether.YoltNether;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.minecraft.client.gui.screens.worldselection.WorldCreationUiState;
import net.minecraft.world.level.GameType;

import java.util.List;

import static bobbynooby.dev.nether.client.ClientKit.check;

/**
 * The mod in a client's own single-player world, as a player who put the jar in their mods folder meets it. The world's
 * start reads the client's config/yolt-nether.json, which the run's first server start wrote with the defaults, Loom
 * having emptied the run folder before the run. In a survival world the same walk through a portal as on a server lands
 * at the same X and Z in the Nether.
 */
public class SingleplayerAloneClientTest implements FabricClientGameTest {
    private static final String START_LINE = "YOLT Nether on: the Nether is 1:1 with the Overworld";

    @Override
    public void runTest(ClientGameTestContext ctx) {
        TestSingleplayerContext[] opened = new TestSingleplayerContext[1];
        List<String> logged = ClientKit.logged(() -> opened[0] = ctx.worldBuilder().adjustSettings(world -> {
            world.setGameMode(WorldCreationUiState.SelectedGameMode.SURVIVAL);
            world.setAllowCommands(false);
        }).create());
        try (TestSingleplayerContext world = opened[0]) {
            check(logged.contains(START_LINE), () -> "the world's start logged " + logged + ", not \"" + START_LINE + "\"");
            check(!YoltNether.hosted(), () -> "YOLT Nether is hosted, but nothing here hosts it");
            check(world.getServer().computeOnServer(s -> world.getConnection().getServerPlayer().gameMode()) == GameType.SURVIVAL,
                    () -> "the owner isn't in survival, who waits in a portal as most players do");
            ClientKit.walkThroughPortal(ctx, world.getServer(), world.getConnection(), "nether-alone-sp-arrival");
        }
    }
}
