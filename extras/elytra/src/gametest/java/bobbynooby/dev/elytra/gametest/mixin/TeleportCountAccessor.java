package bobbynooby.dev.elytra.gametest.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The id of the last teleport the server sent, the one whose accept it waits for, so a test can show a speed correction
// neither uses one up nor is taken for one
@Mixin(ServerGamePacketListenerImpl.class)
public interface TeleportCountAccessor {
    @Accessor("awaitingTeleport")
    int yoltElytraTestAwaitingTeleport();
}
