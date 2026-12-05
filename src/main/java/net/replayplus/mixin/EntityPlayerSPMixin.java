package net.replayplus.mixin;

import net.minecraft.unmapped.C_57778754; // EntityPlayerSP
import net.replayplus.ReplayPlusMod;
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.Locale;

@Mixin(C_57778754.class)
public abstract class EntityPlayerSPMixin {
    @Inject(method = "m_83442988(Ljava/lang/String;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$onSendChatMessage(String message, CallbackInfo ci) {
        if (message == null) return;
        String trimmed = message.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.equals("/rpf") || lower.startsWith("/rpf ")
                || lower.equals("/replayf") || lower.startsWith("/replayf ")
                || lower.equals("/rf") || lower.startsWith("/rf ")
                || lower.equals("/rp") || lower.startsWith("/rp ")
                || lower.equals("/replayplus") || lower.startsWith("/replayplus ")) {
            ci.cancel();
            ReplayPlusMod.handleCommand(trimmed);
        }
    }

    @Inject(method = "m_24884718()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$skipEntityUpdateInReplay(CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_11642923()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$skipLivingUpdateInReplay(CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_25062711()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$skipWalkingUpdateInReplay(CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay()) {
            ci.cancel();
        }
    }
}
