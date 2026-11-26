package bobbynooby.dev.elytra.mixin;

import bobbynooby.dev.elytra.YoltElytra;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class KnownMovementMixin {
    // The packet handlers set this for each move a client sends, and for each client tick with none, so a move that
    // came after a correction's answer is told apart from one before it
    @Inject(method = "setKnownMovement", at = @At("TAIL"))
    private void yoltElytraAfterKnownMovement(CallbackInfo ci) {
        YoltElytra.onMove((ServerPlayer) (Object) this);
    }
}
