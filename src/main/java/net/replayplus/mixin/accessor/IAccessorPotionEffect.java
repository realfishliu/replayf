package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_30281404; // PotionEffect
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_30281404.class)
public interface IAccessorPotionEffect {
    @Accessor("f_27731489")
    int getDuration();

    @Accessor("f_27731489")
    void setDuration(int duration);
}
