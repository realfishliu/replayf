package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_34399650; // WorldClient
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_34399650.class)
public abstract class WorldClientMixin {
    @Inject(method = "m_77531466()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$gateWorldClientTick(CallbackInfo ci) {
        if (ReplayPlayer.shouldSkipNormalTick()) {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && (Object) this == mc.f_26407825) {
                ci.cancel();
            }
        }
    }
}
