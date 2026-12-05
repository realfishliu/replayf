package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_70759607;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_70759607.class)
public interface IAccessorS38PacketPlayerListItem {
    @Accessor("f_22834756")
    void setAction(C_70759607.C_20916865 action);
}
