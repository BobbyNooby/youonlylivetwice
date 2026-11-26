package bobbynooby.dev.hardcore.gametest.mixin;

import bobbynooby.dev.hardcore.client.CorrectionProbe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Around the call that applies a position packet to the client's own player, and on the accept the client sends back.
// The handler first runs on the network thread and only hands itself to the client thread, so these points, past that
// hand-over, only ever run on the client thread.
@Mixin(ClientPacketListener.class)
public abstract class CorrectionProbeMixin {
    private static final String SET_VALUES = "Lnet/minecraft/client/multiplayer/ClientPacketListener;setValuesFromPositionPacket("
            + "Lnet/minecraft/world/entity/PositionMoveRotation;Ljava/util/Set;Lnet/minecraft/world/entity/Entity;Z)Z";

    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = SET_VALUES))
    private void yoltHardcoreTestBeforePosition(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        LocalPlayer self = Minecraft.getInstance().player;
        if (self != null) {
            CorrectionProbe.before(self);
        }
    }

    @Inject(method = "handleMovePlayer", at = @At(value = "INVOKE", target = SET_VALUES, shift = At.Shift.AFTER))
    private void yoltHardcoreTestAfterPosition(ClientboundPlayerPositionPacket packet, CallbackInfo ci) {
        LocalPlayer self = Minecraft.getInstance().player;
        if (self != null) {
            CorrectionProbe.after(self, packet.id());
        }
    }

    @ModifyArg(method = "handleMovePlayer", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/network/Connection;send(Lnet/minecraft/network/protocol/Packet;)V"))
    private Packet<?> yoltHardcoreTestSeeAccept(Packet<?> packet) {
        if (packet instanceof ServerboundAcceptTeleportationPacket accept) {
            CorrectionProbe.accepted(accept.id());
        }
        return packet;
    }
}
