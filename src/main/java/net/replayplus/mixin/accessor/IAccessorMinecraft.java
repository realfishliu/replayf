package net.replayplus.mixin.accessor;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_82837181; // Timer
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Minecraft.class)
public interface IAccessorMinecraft {
    @Accessor("f_45385386")
    C_82837181 getTimer();

    @Accessor("f_91843158")
    void setGamePaused(boolean paused);
}
