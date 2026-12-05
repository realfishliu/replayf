package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_23708450; // KeyBinding
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_23708450.class)
public interface IAccessorKeyBinding {
    @Accessor("f_12238520")
    void setPressed(boolean pressed);
}
