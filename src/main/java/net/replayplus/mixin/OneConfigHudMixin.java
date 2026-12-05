package net.replayplus.mixin;

import net.replayplus.compat.OneClientHudBridge;
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Pseudo
@Mixin(targets = "org.polyfrost.oneconfig.api.hud.v1.Hud", remap = false)
public abstract class OneConfigHudMixin {
    @Inject(method = "getEffectivelyHidden()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void replayplus$overrideHudVisibility(CallbackInfoReturnable<Boolean> cir) {
        if (!ReplayPlayer.isPlayingReplay()) {
            return;
        }
        Boolean hiddenOverride = OneClientHudBridge.getPlaybackHiddenOverride(this);
        if (hiddenOverride != null) {
            cir.setReturnValue(hiddenOverride);
        }
    }

    @Inject(method = "getFrameHidden$hud()Z", at = @At("HEAD"), cancellable = true, remap = false)
    private void replayplus$overrideHudFrameVisibility(CallbackInfoReturnable<Boolean> cir) {
        if (!ReplayPlayer.isPlayingReplay()) {
            return;
        }
        Boolean hiddenOverride = OneClientHudBridge.getPlaybackHiddenOverride(this);
        if (hiddenOverride != null) {
            cir.setReturnValue(hiddenOverride);
            return;
        }
        // Bypass stale Hud.flagHidden cache when filters flip back to RECORDED without bumping Hud.revision
        if (OneClientHudBridge.isFilterActive()) {
            Boolean live = OneClientHudBridge.readEffectivelyHidden(this);
            if (live != null) {
                cir.setReturnValue(live);
            }
        }
    }
}
