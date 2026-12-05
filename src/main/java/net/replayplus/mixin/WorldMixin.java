package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_32594356; // BlockPos
import net.minecraft.unmapped.C_64041439; // World
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_64041439.class)
public abstract class WorldMixin {
    @Inject(method = "m_57128635()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$gateWorldEntityTick(CallbackInfo ci) {
        if (ReplayPlayer.shouldSkipNormalTick()) {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && (Object) this == mc.f_26407825) {
                ci.cancel();
            }
        }
    }

    @Inject(method = "m_97254881(ILnet/minecraft/unmapped/C_32594356;I)V", at = @At("HEAD"))
    private void replayplus$recordLocalBlockBreakProgress(int breakerId, C_32594356 pos, int progress, CallbackInfo ci) {
        if (pos == null || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        Minecraft mc = Minecraft.m_20213497();
        if (mc != null && (Object) this == mc.f_26407825 && mc.f_28396371 != null && breakerId == mc.f_28396371.m_27036738()) {
            ReplayRecorder.onLocalBlockBreakProgress(breakerId, pos, progress);
        }
    }
}
