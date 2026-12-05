package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_06007608; // WorldSettings
import net.minecraft.unmapped.C_40996800; // EntityPlayer
import net.minecraft.unmapped.C_71252617; // RendererLivingEntity
import net.minecraft.unmapped.C_74425583; // EntityLivingBase
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_71252617.class)
public abstract class RendererLivingEntityMixin {
    @Inject(method = "m_27449623(Lnet/minecraft/unmapped/C_74425583;FFFFFFF)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$hideSpectatorArmorAndLayers(C_74425583 entity, float limbSwing, float limbSwingAmount,
                                                        float partialTicks, float ageInTicks, float netHeadYaw,
                                                        float headPitch, float scale, CallbackInfo ci) {
        if (!(entity instanceof C_40996800)) {
            return;
        }
        C_40996800 player = (C_40996800) (Object) entity;
        if (player.m_13836848()) { // isSpectator()
            ci.cancel();
            return;
        }
        if (ReplayPlayer.isPlayingReplay()) {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && player == mc.f_28396371) {
                boolean pcSpectator = mc.f_17639899 != null
                        && mc.f_17639899.m_01999747() == C_06007608.C_36868821.m_02741293(3);
                // Hypixel BedWars death/spectator state keeps GameType SURVIVAL while setting isInvisible + allowFlying/isFlying
                boolean bwSpectator = player.m_69151229() && player.f_77844715 != null
                        && (player.f_77844715.f_77637162 || player.f_77844715.f_86452611);
                if (pcSpectator || bwSpectator) {
                    ci.cancel();
                }
            }
        }
    }
}
