package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_30593188; // ScoreObjective
import net.minecraft.unmapped.C_43718703; // ScaledResolution
import net.minecraft.unmapped.C_97866173; // GuiIngame
import net.replayplus.gui.ReplayControlOverlay;
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(C_97866173.class)
public abstract class GuiIngameMixin {
    @Inject(method = "m_68540463(Lnet/minecraft/unmapped/C_30593188;Lnet/minecraft/unmapped/C_43718703;)V",
            at = @At("HEAD"), cancellable = true)
    private void replayplus$filterScoreboard(C_30593188 obj, C_43718703 sr, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showScoreboard) {
            ci.cancel();
        }
    }

    @Inject(method = "m_54933694()Z", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterCrosshair(CallbackInfoReturnable<Boolean> cir) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showHotbarAndHud) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "m_17482805(Lnet/minecraft/unmapped/C_43718703;F)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterHotbar(C_43718703 sr, float partialTicks, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showHotbarAndHud) {
            ci.cancel();
        }
    }

    @Inject(method = "m_24393454(Lnet/minecraft/unmapped/C_43718703;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterStats(C_43718703 sr, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showHotbarAndHud) {
            ci.cancel();
        }
    }

    @Inject(method = "m_33306183(Lnet/minecraft/unmapped/C_43718703;I)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterExp(C_43718703 sr, int x, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showHotbarAndHud) {
            ci.cancel();
        }
    }

    @Inject(method = "m_19807489()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterBossBar(CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showTitles) {
            ci.cancel();
        }
    }

    @Inject(method = "m_94668477(F)V", at = @At("RETURN"))
    private void replayplus$renderOverlay(float partialTicks, CallbackInfo ci) {
        Minecraft mc = Minecraft.m_20213497();
        if (mc != null && mc.f_70816363 == null) {
            ReplayControlOverlay.render(mc);
        }
    }
}
