package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_16178213; // GuiTextField
import net.minecraft.unmapped.C_63704535; // GuiChat
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_63704535.class)
public interface IAccessorGuiChat {
    @Accessor("f_48091600")
    C_16178213 getInputField();
}
