package bobbynooby.dev.gametest.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The id of the last teleport the server sent, the one whose accept it waits for
@Mixin(ServerGamePacketListenerImpl.class)
public interface TeleportCountAccessor {
    @Accessor("awaitingTeleport")
    int yoltTestAwaitingTeleport();
}
