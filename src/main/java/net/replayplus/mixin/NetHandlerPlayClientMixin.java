package net.replayplus.mixin;

import net.minecraft.unmapped.C_47185453; // S02PacketChat
import net.minecraft.unmapped.C_88014908; // NetHandlerPlayClient
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_88014908.class)
public abstract class NetHandlerPlayClientMixin {
    @Inject(
        method = "m_21987675(Lnet/minecraft/unmapped/C_47185453;)V",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/unmapped/C_64074579;m_11206230(Lnet/minecraft/unmapped/C_03562565;Lnet/minecraft/unmapped/C_10918870;Lnet/minecraft/unmapped/C_05113611;)V",
            shift = At.Shift.AFTER
        )
    )
    private void replayplus$beginHandleChat(C_47185453 packet, CallbackInfo ci) {
        if (!ReplayPlayer.isPlayingReplay() && ReplayRecorder.isBufferingOrRecording()) {
            ReplayRecorder.beginNetworkChatHandle();
        }
    }

    @Inject(method = "m_21987675(Lnet/minecraft/unmapped/C_47185453;)V", at = @At("RETURN"))
    private void replayplus$endHandleChat(C_47185453 packet, CallbackInfo ci) {
        ReplayRecorder.endNetworkChatHandle();
    }
}
