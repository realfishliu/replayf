package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_42232651; // Entity
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_42232651.class)
public abstract class EntityMixin {
    @Inject(method = "m_74052865(FF)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$blockCameraTurnInReplay(float yaw, float pitch, CallbackInfo ci) {
        if (!ReplayPlayer.isPlayingReplay()) return;
        Minecraft mc = Minecraft.m_20213497();
        if (mc != null && (Object) this == mc.f_28396371) {
            ci.cancel();
        }
    }
}
