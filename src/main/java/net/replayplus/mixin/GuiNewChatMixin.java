package net.replayplus.mixin;

import net.minecraft.unmapped.C_51094326; // GuiNewChat
import net.minecraft.unmapped.C_95231345; // IChatComponent
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_51094326.class)
public abstract class GuiNewChatMixin {
    @Inject(method = "m_16106529(I)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$filterChatDraw(int updateCounter, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay() && !RenderFilterManager.get().showChat) {
            ci.cancel();
        }
    }

    @Inject(method = "m_21304075(Lnet/minecraft/unmapped/C_95231345;I)V", at = @At("HEAD"))
    private void replayplus$captureLocalChat(C_95231345 component, int chatLineId, CallbackInfo ci) {
        if (component == null || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        String formatted = component.m_42269114();
        if (formatted != null && !formatted.contains("[ReplayF]") && !formatted.contains("[Replay+]")) {
            ReplayRecorder.onClientOnlyChat(formatted);
        }
    }
}
