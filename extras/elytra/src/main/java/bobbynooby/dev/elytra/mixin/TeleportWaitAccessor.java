package bobbynooby.dev.elytra.mixin;

import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Where the server waits for the client to accept a teleport, null when it waits for none. A speed correction sent
// after a teleport would set the speed the teleport just set, so the cap waits for the accept. The method's name carries
// the mod's, since every mod's accessors on a class share one namespace.
@Mixin(ServerGamePacketListenerImpl.class)
public interface TeleportWaitAccessor {
    @Accessor("awaitingPositionFromClient")
    Vec3 yoltElytraAwaitingPositionFromClient();
}
