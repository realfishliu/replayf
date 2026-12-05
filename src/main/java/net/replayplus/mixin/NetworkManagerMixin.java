package net.replayplus.mixin;

import io.netty.channel.ChannelHandlerContext;
import io.netty.util.concurrent.Future;
import io.netty.util.concurrent.GenericFutureListener;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.*;
import net.replayplus.detect.MatchLifecycleDetector;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;

@Mixin(C_05587068.class) // NetworkManager
public abstract class NetworkManagerMixin {
    private boolean isReplaySocket() {
        return ReplayPlayer.isPlayingReplay()
                && (Object) this == ReplayPlayer.getReplayNetworkManager();
    }

    private boolean isLiveActivePlayConnection() {
        if (ReplayPlayer.isPlayingReplay()) {
            return false;
        }
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null) return false;
        C_88014908 nh = mc.m_55181026();
        return nh != null && (Object) this == nh.m_35397109();
    }

    @Inject(method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/unmapped/C_03562565;)V", at = @At("HEAD"))
    private void replayplus$onPacketReceive(ChannelHandlerContext ctx, C_03562565<?> packet, CallbackInfo ci) {
        if (!isLiveActivePlayConnection() || packet == null) {
            return;
        }
        if (packet instanceof C_47185453) { // S02PacketChat
            C_95231345 comp = ((C_47185453) packet).m_02570234();
            if (comp != null) {
                ReplayRecorder.markNetworkChatText(comp.m_42269114());
                net.replayplus.detect.ClientThreadDetectionQueue.enqueueChat(comp.m_30058393());
            }
        } else if (packet instanceof C_10931475) { // S45PacketTitle
            C_95231345 comp = ((C_10931475) packet).m_10572881();
            if (comp != null) {
                net.replayplus.detect.ClientThreadDetectionQueue.enqueueTitle(comp.m_30058393());
            }
        }
        ReplayRecorder.onPacketReceived(packet);
    }

    @Inject(method = "m_89401393()Z", at = @At("HEAD"), cancellable = true)
    private void replayplus$isChannelOpen(CallbackInfoReturnable<Boolean> cir) {
        if (isReplaySocket()) {
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_70300325()Z", at = @At("HEAD"), cancellable = true)
    private void replayplus$hasNoChannel(CallbackInfoReturnable<Boolean> cir) {
        if (isReplaySocket()) {
            cir.setReturnValue(false);
        }
    }

    @Inject(method = "m_82295725()Z", at = @At("HEAD"), cancellable = true)
    private void replayplus$isEncrypted(CallbackInfoReturnable<Boolean> cir) {
        if (isReplaySocket()) {
            // GuiPlayerTabOverlay only draws player skin head avatars when NetHandlerPlayClient.getNetworkManager().getIsencrypted() is true.
            cir.setReturnValue(true);
        }
    }

    @Inject(method = "m_48086380(Lnet/minecraft/unmapped/C_03562565;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$swallowSendPacket1(C_03562565<?> packet, CallbackInfo ci) {
        if (isReplaySocket()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_00234283(Lnet/minecraft/unmapped/C_03562565;Lio/netty/util/concurrent/GenericFutureListener;[Lio/netty/util/concurrent/GenericFutureListener;)V",
            at = @At("HEAD"), cancellable = true)
    private void replayplus$swallowSendPacket2(C_03562565<?> packet,
                                               GenericFutureListener<? extends Future<? super Void>> listener,
                                               GenericFutureListener<? extends Future<? super Void>>[] listeners,
                                               CallbackInfo ci) {
        if (isReplaySocket()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_81049378()V", at = @At("HEAD"), cancellable = true)
    private void replayplus$swallowProcessQueue(CallbackInfo ci) {
        if (isReplaySocket()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_13595665(Lnet/minecraft/unmapped/C_95231345;)V", at = @At("HEAD"), cancellable = true)
    private void replayplus$swallowCloseChannel(C_95231345 reason, CallbackInfo ci) {
        if (isReplaySocket()) {
            ci.cancel();
        }
    }

    @Inject(method = "m_13069039()Ljava/net/SocketAddress;", at = @At("HEAD"), cancellable = true)
    private void replayplus$getRemoteAddress(CallbackInfoReturnable<SocketAddress> cir) {
        if (isReplaySocket()) {
            cir.setReturnValue(new InetSocketAddress(InetAddress.getLoopbackAddress(), 25565));
        }
    }
}
