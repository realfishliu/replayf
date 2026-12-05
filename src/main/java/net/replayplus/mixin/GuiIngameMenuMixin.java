package net.replayplus.mixin;

import net.minecraft.unmapped.C_55401126; // GuiIngameMenu
import net.minecraft.unmapped.C_85125467; // GuiButton
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.replayplus.gui.ReplayManagerScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_55401126.class)
public abstract class GuiIngameMenuMixin extends C_85740840 {
    @Unique
    private static final int REPLAYPLUS_BTN_ID = 86420;

    @Inject(method = "m_41805697()V", at = @At("RETURN"))
    private void replayplus$addReplayButtonToPauseMenu(CallbackInfo ci) {
        if (this.f_78519977 != null) {
            this.f_78519977.add(new C_85125467(
                    REPLAYPLUS_BTN_ID,
                    8,
                    Math.max(4, this.f_07021018 - 28),
                    88,
                    20,
                    "ReplayF"
            ));
        }
    }

    @Inject(method = "m_30778170(Lnet/minecraft/unmapped/C_85125467;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$onPauseMenuButtonClicked(C_85125467 button, CallbackInfo ci) {
        if (button != null && button.f_92999450 == REPLAYPLUS_BTN_ID) {
            if (this.f_78495264 != null) {
                this.f_78495264.m_52715402(new ReplayManagerScreen(this));
            }
            ci.cancel();
        }
    }
}
