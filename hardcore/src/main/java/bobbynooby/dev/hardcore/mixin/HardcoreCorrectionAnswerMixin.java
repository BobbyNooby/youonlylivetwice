package bobbynooby.dev.hardcore.mixin;

import bobbynooby.dev.hardcore.SlowJumps;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class HardcoreCorrectionAnswerMixin {
    private static final String ON_SERVER_THREAD = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread("
            + "Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;"
            + "Lnet/minecraft/server/level/ServerLevel;)V";

    @Shadow
    public ServerPlayer player;

    // The handler first runs on the network thread and only hands itself to the server thread, so this point, past
    // that hand-over, only runs there, in the order the client's packets came. Before vanilla drops an id it doesn't
    // wait for, which a correction's always is.
    @Inject(method = "handleAcceptTeleportPacket", at = @At(value = "INVOKE", target = ON_SERVER_THREAD, shift = At.Shift.AFTER))
    private void yoltHardcoreCorrectionAnswered(ServerboundAcceptTeleportationPacket packet, CallbackInfo ci) {
        SlowJumps.onAccept(player, packet.id());
    }
}
