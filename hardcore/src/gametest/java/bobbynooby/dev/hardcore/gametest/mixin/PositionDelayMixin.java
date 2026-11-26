package bobbynooby.dev.hardcore.gametest.mixin;

import bobbynooby.dev.hardcore.client.PositionDelay;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Past the handler's hand-over to the client thread, so a position packet is only ever held back there, before the
// client applies it or answers it
@Mixin(ClientPacketListener.class)
public abstract class PositionDelayMixin {
    private static final String ON_CLIENT_THREAD = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread("
            + "Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;"
            + "Lnet/minecraft/network/PacketProcessor;)V";

    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = ON_CLIENT_THREAD, shift = At.Shift.AFTER),
            cancellable = true)
    private void yoltHardcoreTestDelayPosition(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        if (PositionDelay.hold(packet)) {
            ci.cancel();
        }
    }
}
