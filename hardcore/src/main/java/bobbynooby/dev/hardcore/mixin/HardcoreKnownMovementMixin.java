package bobbynooby.dev.hardcore.mixin;

import bobbynooby.dev.hardcore.SlowJumps;
import net.minecraft.server.level.ServerPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ServerPlayer.class)
public abstract class HardcoreKnownMovementMixin {
    // The move handler sets this once it has taken a move, after the player's place and whether they are on the ground,
    // so a held jump is answered the moment its move is in
    @Inject(method = "setKnownMovement", at = @At("TAIL"))
    private void afterKnownMovement(CallbackInfo ci) {
        SlowJumps.onMove((ServerPlayer) (Object) this);
    }
}
