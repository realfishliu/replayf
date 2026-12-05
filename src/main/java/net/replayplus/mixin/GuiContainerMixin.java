package net.replayplus.mixin;

import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.minecraft.unmapped.C_87711245; // GuiContainer
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(C_87711245.class)
public abstract class GuiContainerMixin {
    @ModifyVariable(method = "m_93956703(IIF)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int replayplus$overrideMouseX(int mouseX) {
        return ReplayPlayer.overrideGuiMouseX((C_85740840) (Object) this, mouseX);
    }

    @ModifyVariable(method = "m_93956703(IIF)V", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private int replayplus$overrideMouseY(int mouseY) {
        return ReplayPlayer.overrideGuiMouseY((C_85740840) (Object) this, mouseY);
    }

    @Inject(method = "m_93956703(IIF)V", at = @At("RETURN"))
    private void replayplus$drawRecordedCursorOnTop(int mouseX, int mouseY, float partialTicks, CallbackInfo ci) {
        if (ReplayPlayer.isPlayingReplay()) {
            ReplayPlayer.renderRecordedGuiCursor((C_85740840) (Object) this);
        }
    }
}
