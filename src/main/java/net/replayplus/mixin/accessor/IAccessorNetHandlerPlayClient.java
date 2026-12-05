package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_88014908; // NetHandlerPlayClient
import net.minecraft.unmapped.C_97147141; // NetworkPlayerInfo
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.UUID;

@Mixin(C_88014908.class)
public interface IAccessorNetHandlerPlayClient {
    @Accessor("f_62094986")
    Map<UUID, C_97147141> getPlayerInfoMap();
}
