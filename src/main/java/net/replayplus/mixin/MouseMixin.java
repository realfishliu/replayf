package net.replayplus.mixin;

import net.minecraft.unmapped.C_49760106; // Mouse / MouseHelper
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_49760106.class)
public abstract class MouseMixin {
    @Shadow
    public int f_95796491; // deltaX

    @Shadow
    public int f_78011092; // deltaY

    @Inject(method = "m_33715851()V", at = @At("RETURN"))
    private void replayplus$zeroMouseDeltaInReplay(CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay()) {
            this.f_95796491 = 0;
            this.f_78011092 = 0;
        }
    }
}
