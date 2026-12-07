package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_74425583; // EntityLivingBase
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_74425583.class)
public interface IAccessorEntityLivingBase {
    @Accessor("f_14416847")
    float getPrevRenderYawOffset();

    @Accessor("f_14416847")
    void setPrevRenderYawOffset(float v);

    @Accessor("f_28781883")
    float getPrevRotationYawHead();

    @Accessor("f_28781883")
    void setPrevRotationYawHead(float v);

    @Accessor("f_67244135")
    float getPrevSwingProgress();

    @Accessor("f_67244135")
    void setPrevSwingProgress(float v);

    @Accessor("f_47083104")
    float getPrevLimbSwingAmount();

    @Accessor("f_47083104")
    void setPrevLimbSwingAmount(float v);

    @Accessor("f_18020014")
    float getLimbSwingAmount();

    @Accessor("f_18020014")
    void setLimbSwingAmount(float v);

    @Accessor("f_00715684")
    float getLimbSwing();

    @Accessor("f_00715684")
    void setLimbSwing(float v);

    @Accessor("f_30673679")
    int getNewPosRotationIncrements();

    @Accessor("f_30673679")
    void setNewPosRotationIncrements(int v);

    @Accessor("f_50328601")
    double getNewPosX();

    @Accessor("f_76898687")
    double getNewPosY();

    @Accessor("f_20716028")
    double getNewPosZ();

    @Accessor("f_78195516")
    double getNewRotationYaw();

    @Accessor("f_88095020")
    double getNewRotationPitch();
}
