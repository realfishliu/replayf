package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_34399650; // WorldClient
import net.minecraft.unmapped.C_42232651; // Entity
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Set;

@Mixin(C_34399650.class)
public interface IAccessorWorldClient {
    @Accessor("f_67364092")
    Set<C_42232651> getEntityList();

    @Accessor("f_46652831")
    Set<C_42232651> getEntitySpawnQueue();
}
