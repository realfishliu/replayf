package net.replayplus.mixin.accessor;

import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.unmapped.C_03562565; // Packet
import net.minecraft.unmapped.C_05587068; // NetworkManager
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

import java.net.SocketAddress;

@Mixin(C_05587068.class)
public interface IAccessorNetworkManager {
    @Accessor("f_25714849")
    void setSocketAddress(SocketAddress addr);

    @Accessor("f_32499547")
    void setChannel(Channel channel);

    @Invoker("channelRead0")
    void invokeChannelRead0(ChannelHandlerContext ctx, C_03562565<?> packet);
}
