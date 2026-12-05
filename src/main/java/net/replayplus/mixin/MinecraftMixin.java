package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_16190149; // EffectRenderer
import net.minecraft.unmapped.C_34399650; // WorldClient
import net.minecraft.unmapped.C_43496149; // GuiConnecting
import net.minecraft.unmapped.C_82920792; // TextureManager
import net.minecraft.unmapped.C_84978437; // GuiMultiplayer
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.minecraft.unmapped.C_97866173; // GuiIngame
import net.replayplus.ReplayPlusMod;
import net.replayplus.detect.MatchLifecycleDetector;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
    @Inject(method = "m_97212553()V", at = @At("HEAD"))
    private void replayplus$onRenderLoopStart(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        ReplayPlayer.onRenderFrameStart(mc);
    }

    @Inject(
        method = "m_97212553()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/unmapped/C_27154081;m_31706472(Ljava/lang/String;)V",
            ordinal = 1
        )
    )
    private void replayplus$onAfterTimerUpdate(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        ReplayPlayer.onAfterTimerUpdate(mc);
    }

    @Inject(
        method = "m_97212553()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/unmapped/C_03140863;m_08357947(FJ)V"
        )
    )
    private void replayplus$onBeforeRenderWorld(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        ReplayPlayer.onBeforeRenderWorld(mc);
    }

    @Inject(
        method = "m_97212553()V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/Minecraft;m_66101954()V"
        )
    )
    private void replayplus$onRenderLoopEnd(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        ReplayRecorder.onRenderFrame(mc);
        ReplayPlayer.onRenderFrameEnd(mc);
    }

    @Inject(method = "m_67975642()V", at = @At("RETURN"))
    private void replayplus$onClientTick(CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        ReplayPlusMod.processPendingTasks(mc);
        net.replayplus.detect.ClientThreadDetectionQueue.drainOnClientThread();
        MatchLifecycleDetector.onClientTick();
        ReplayPlayer.onClientTick(mc);
    }

    @Redirect(
        method = "m_67975642()V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/unmapped/C_97866173;m_74507790()V")
    )
    private void replayplus$gateIngameGuiTick(C_97866173 ingameGui) {
        if (!ReplayPlayer.isPlayingReplay()) {
            ingameGui.m_74507790();
        }
    }

    @Redirect(
        method = "m_67975642()V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/unmapped/C_82920792;m_45373406()V")
    )
    private void replayplus$gateTextureManagerTick(C_82920792 texMgr) {
        if (!ReplayPlayer.isPlayingReplay()) {
            texMgr.m_45373406();
        }
    }

    @Redirect(
        method = "m_67975642()V",
        at = @At(value = "INVOKE", target = "Lnet/minecraft/unmapped/C_16190149;m_13941108()V")
    )
    private void replayplus$gateEffectRendererTick(C_16190149 effectRenderer) {
        if (!ReplayPlayer.isPlayingReplay()) {
            effectRenderer.m_13941108();
        }
    }

    @Inject(method = "m_49232044(Lnet/minecraft/unmapped/C_34399650;Ljava/lang/String;)V", at = @At("HEAD"))
    private void replayplus$onLoadWorld(C_34399650 world, String loadingMessage, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !ReplayPlayer.isInternalWorldChange()) {
            ReplayPlayer.stopPlayback(false);
        }
        MatchLifecycleDetector.onWorldLoad(world);
    }

    @Inject(method = "m_52715402(Lnet/minecraft/unmapped/C_85740840;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$onDisplayGuiScreen(C_85740840 screen, CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        if (!ReplayPlayer.isPlayingReplay()) {
            return;
        }
        C_85740840 current = mc.f_70816363;
        boolean curIsReplayMenu = isReplayMenuScreen(current);
        boolean nextIsReplayMenu = isReplayMenuScreen(screen);

        if (ReplayPlayer.isInternalWorldChange()) {
            if (curIsReplayMenu && !nextIsReplayMenu) {
                ci.cancel();
            }
            return;
        }
        if (screen instanceof C_43496149 || screen instanceof C_84978437) {
            ReplayPlayer.stopPlayback(false);
            return;
        }
        if (!curIsReplayMenu && nextIsReplayMenu) {
            ReplayPlayer.onReplayMenuOpened();
        } else if (curIsReplayMenu && screen == null) {
            ReplayPlayer.onReplayMenuClosedToWorld();
        }
    }

    private static boolean isReplayMenuScreen(C_85740840 screen) {
        return screen instanceof net.replayplus.gui.ReplayManagerScreen
                || screen instanceof net.replayplus.gui.ReplayFilterScreen;
    }
}
