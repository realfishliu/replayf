package net.replayplus.mixin;

import net.minecraft.unmapped.C_35412243; // ItemRenderer
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_35412243.class)
public abstract class ItemRendererMixin {
    @Inject(method = "m_99321066()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$gateEquippedItemTick(CallbackInfo ci) {
        if (ReplayPlayer.shouldSkipNormalTick()) {
            ci.cancel();
        }
    }
}
