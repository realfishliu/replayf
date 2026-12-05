package net.replayplus.mixin;

import net.minecraft.unmapped.C_85589673; // GuiInventory
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.replayplus.play.ReplayPlayer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(C_85589673.class)
public abstract class GuiInventoryMixin {
    @ModifyVariable(method = "m_93956703(IIF)V", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int replayplus$overrideInventoryMouseX(int mouseX) {
        return ReplayPlayer.overrideGuiMouseX((C_85740840) (Object) this, mouseX);
    }

    @ModifyVariable(method = "m_93956703(IIF)V", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private int replayplus$overrideInventoryMouseY(int mouseY) {
        return ReplayPlayer.overrideGuiMouseY((C_85740840) (Object) this, mouseY);
    }
}
