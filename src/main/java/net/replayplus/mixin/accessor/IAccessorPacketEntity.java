package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_48216712;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(C_48216712.class)
public interface IAccessorPacketEntity {
    @Accessor("f_07982948")
    int getEntityId();
}
