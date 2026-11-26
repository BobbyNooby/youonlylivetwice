package bobbynooby.dev.hardcore.gametest.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The id of the last teleport the server sent the player, which a client's accept must carry. The method's name carries
// the test mod's, since every mod's accessors on a class share one namespace.
@Mixin(ServerGamePacketListenerImpl.class)
public interface TeleportCountAccessor {
    @Accessor("awaitingTeleport")
    int yoltHardcoreTestAwaitingTeleport();
}
