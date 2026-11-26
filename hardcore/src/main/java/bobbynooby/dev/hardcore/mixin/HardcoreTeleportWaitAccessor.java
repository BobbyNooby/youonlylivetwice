package bobbynooby.dev.hardcore.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Where the server waits for the client to accept a teleport, null when it waits for none. The method's name carries
// the mod's, since every mod's accessors on a class share one namespace.
@Mixin(ServerGamePacketListenerImpl.class)
public interface HardcoreTeleportWaitAccessor {
    @Accessor("awaitingPositionFromClient")
    Vec3 yoltHardcoreAwaitingPositionFromClient();
}
