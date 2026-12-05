package net.replayplus.mixin;

import net.minecraft.unmapped.C_16311865; // GuiPlayerTabOverlay
import net.minecraft.unmapped.C_30593188; // ScoreObjective
import net.minecraft.unmapped.C_73166169; // Scoreboard
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_16311865.class)
public abstract class GuiPlayerTabOverlayMixin {
    @Inject(method = "m_35336664(ILnet/minecraft/unmapped/C_73166169;Lnet/minecraft/unmapped/C_30593188;)V",
            at = @At("HEAD"), cancellable = true)
    private void replayplus$filterTablist(int width, C_73166169 sb, C_30593188 obj, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showTablist) {
            ci.cancel();
        }
    }
}
