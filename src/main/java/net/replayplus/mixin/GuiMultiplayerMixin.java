package net.replayplus.mixin;

import net.minecraft.unmapped.C_84978437; // GuiMultiplayer
import net.minecraft.unmapped.C_85125467; // GuiButton
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.replayplus.gui.ReplayManagerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Adds the "ReplayF" entry button to Minecraft's Multiplayer Server Selection screen.
 */
@Mixin(C_84978437.class)
public abstract class GuiMultiplayerMixin extends C_85740840 {
    private static final int REPLAY_PLUS_BTN_ID = 8420;

    @Inject(method = "m_50586450()V", at = @At("RETURN"))
    private void replayplus$addServerSelectionButton(CallbackInfo ci) {
        this.f_78519977.add(new C_85125467(
                REPLAY_PLUS_BTN_ID,
                this.f_05230747 - 82,
                6,
                74,
                20,
                "§bReplayF"
        ));
    }

    @Inject(method = "m_30778170(Lnet/minecraft/unmapped/C_85125467;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$onReplayButtonClicked(C_85125467 button, CallbackInfo ci) {
        if (button != null && button.f_92999450 == REPLAY_PLUS_BTN_ID) {
            if (this.f_78495264 != null) {
                this.f_78495264.m_52715402(new ReplayManagerScreen(this));
            }
            ci.cancel();
        }
    }
}
