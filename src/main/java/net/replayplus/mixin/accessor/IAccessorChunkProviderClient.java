package net.replayplus.mixin.accessor;

import net.minecraft.unmapped.C_14917579; // Chunk
import net.minecraft.unmapped.C_30731159; // ChunkProviderClient
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

@Mixin(C_30731159.class)
public interface IAccessorChunkProviderClient {
    @Accessor("f_72950434")
    C_14917579 getBlankChunk();

    @Accessor("f_53233841")
    List<C_14917579> getLoadedChunks();
}
