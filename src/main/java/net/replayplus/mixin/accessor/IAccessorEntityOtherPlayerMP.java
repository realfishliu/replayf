package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_54810664; // EntityOtherPlayerMP
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_54810664.class)
public interface IAccessorEntityOtherPlayerMP {
    @Accessor("f_00652100")
    int getOtherPlayerMPPosRotationIncrements();

    @Accessor("f_00652100")
    void setOtherPlayerMPPosRotationIncrements(int value);

    @Accessor("f_13718234")
    double getOtherPlayerMPX();

    @Accessor("f_98729689")
    double getOtherPlayerMPY();

    @Accessor("f_25686687")
    double getOtherPlayerMPZ();

    @Accessor("f_97942722")
    double getOtherPlayerMPYaw();

    @Accessor("f_64630394")
    double getOtherPlayerMPPitch();
}
