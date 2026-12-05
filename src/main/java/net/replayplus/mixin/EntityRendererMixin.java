package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_03140863; // EntityRenderer
import net.minecraft.unmapped.C_42232651; // Entity
import net.minecraft.unmapped.C_74425583; // EntityLivingBase
import net.minecraft.unmapped.C_81592558; // Block
import net.minecraft.unmapped.C_89604096; // Material
import net.minecraft.unmapped.C_93577926; // ActiveRenderInfo
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

@Mixin(value = C_03140863.class, priority = 2000)
public abstract class EntityRendererMixin {
    @Shadow
    private Minecraft f_61271335;
    @Shadow
    private boolean f_03957374;
    @Shadow
    private float f_40701228;
    @Shadow
    private float f_94566859;

    @Unique
    private static boolean replayplus$polyZoomProbed = false;
    @Unique
    private static Method replayplus$pzInstanceMethod = null;
    @Unique
    private static Field replayplus$pzDivisorField = null;

    @Inject(method = "m_68068742(FZ)F", at = @At("RETURN"), cancellable = true)
    private void replayplus$onGetFovModifier(float partialTicks, boolean useFOVSetting,
                                             CallbackInfoReturnable<Float> cir) {
        if (!useFOVSetting) {
            return;
        }
        Float retVal = cir.getReturnValue();
        if (retVal == null) {
            return;
        }
        if (ReplayPlayer.isPlayingReplay()) {
            float zoomMul = ReplayPlayer.getInterpolatedZoomFactor();
            if (zoomMul > 0.01f && Math.abs(zoomMul - 1.0f) > 0.002f) {
                cir.setReturnValue(Math.max(1.0f, Math.min(170.0f, retVal * zoomMul)));
            }
            return;
        }
        if (!ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        float baseFov = replayplus$computeVanillaBaseFov(partialTicks);
        float zoomRatio = 1.0f;
        if (baseFov > 1.0f && Math.abs(retVal - baseFov) > 0.25f) {
            zoomRatio = Math.max(0.05f, Math.min(2.0f, retVal / baseFov));
        } else {
            double pzDiv = replayplus$readPolyZoomDivisor();
            if (pzDiv > 1.005) {
                zoomRatio = (float) Math.max(0.05, Math.min(2.0, 1.0 / pzDiv));
            }
        }
        ReplayRecorder.updateObservedZoomFactor(zoomRatio);
    }

    @Unique
    private float replayplus$computeVanillaBaseFov(float partialTicks) {
        if (f_03957374) return 90.0f;
        if (f_61271335 == null || f_61271335.f_58088711 == null) return 70.0f;
        C_42232651 view = f_61271335.m_67314413();
        float fov = f_61271335.f_58088711.f_24379561;
        fov *= (f_40701228 + (f_94566859 - f_40701228) * partialTicks);
        if (view instanceof C_74425583) {
            C_74425583 living = (C_74425583) view;
            if (living.m_09697920() <= 0.0f) {
                float d = living.f_74213954 + partialTicks;
                fov /= ((1.0f - 500.0f / (d + 500.0f)) * 2.0f + 1.0f);
            }
        }
        try {
            if (f_61271335.f_26407825 != null && view != null) {
                C_81592558 b = C_93577926.m_96885764(f_61271335.f_26407825, view, partialTicks);
                if (b != null && b.m_80029306() == C_89604096.f_99458234) {
                    fov = fov * 60.0f / 70.0f;
                }
            }
        } catch (Throwable ignored) {}
        return fov;
    }

    @Unique
    private static double replayplus$readPolyZoomDivisor() {
        if (!replayplus$polyZoomProbed) {
            replayplus$polyZoomProbed = true;
            try {
                Class<?> pzClass = Class.forName("org.polyfrost.polyzoom.PolyZoom");
                replayplus$pzInstanceMethod = pzClass.getMethod("instance");
                replayplus$pzDivisorField = pzClass.getDeclaredField("divisor");
                replayplus$pzDivisorField.setAccessible(true);
            } catch (Throwable ignored) {
                replayplus$pzInstanceMethod = null;
                replayplus$pzDivisorField = null;
            }
        }
        if (replayplus$pzInstanceMethod != null && replayplus$pzDivisorField != null) {
            try {
                Object inst = replayplus$pzInstanceMethod.invoke(null);
                if (inst != null) {
                    return replayplus$pzDivisorField.getDouble(inst);
                }
            } catch (Throwable ignored) {}
        }
        return 1.0;
    }
}
