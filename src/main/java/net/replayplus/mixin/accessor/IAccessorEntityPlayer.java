package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_40996800; // EntityPlayer
import net.minecraft.unmapped.C_88708284; // ItemStack
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_40996800.class)
public interface IAccessorEntityPlayer {
    @Accessor("f_80874821")
    void setItemInUse(C_88708284 stack);

    @Accessor("f_28438659")
    void setItemInUseCount(int count);

    @Accessor("f_50213638")
    float getPrevCameraYaw();

    @Accessor("f_50213638")
    void setPrevCameraYaw(float v);

    @Accessor("f_03780072")
    float getCameraYaw();

    @Accessor("f_03780072")
    void setCameraYaw(float v);
}
