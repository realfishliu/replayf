package net.replayplus.mixin;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_15815210; // IBlockState
import net.minecraft.unmapped.C_28786548; // EnumFacing
import net.minecraft.unmapped.C_32594356; // BlockPos
import net.minecraft.unmapped.C_34267874; // PlayerControllerMP
import net.minecraft.unmapped.C_34399650; // WorldClient
import net.minecraft.unmapped.C_40996800; // EntityPlayer
import net.minecraft.unmapped.C_57778754; // EntityPlayerSP
import net.minecraft.unmapped.C_81592558; // Block
import net.minecraft.unmapped.C_88708284; // ItemStack
import net.minecraft.unmapped.C_94584382; // Vec3
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(C_34267874.class)
public abstract class PlayerControllerMPMixin {
    @Unique
    private C_15815210 replayplus$prevPosState;
    @Unique
    private C_15815210 replayplus$prevTargetState;
    @Unique
    private C_32594356 replayplus$targetPos;
    @Unique
    private C_15815210 replayplus$destroyPrevState;

    @Inject(
        method = "m_10759796(Lnet/minecraft/unmapped/C_57778754;Lnet/minecraft/unmapped/C_34399650;Lnet/minecraft/unmapped/C_88708284;Lnet/minecraft/unmapped/C_32594356;Lnet/minecraft/unmapped/C_28786548;Lnet/minecraft/unmapped/C_94584382;)Z",
        at = @At("HEAD")
    )
    private void replayplus$beforeRightClick(C_57778754 player, C_34399650 world, C_88708284 stack,
                                             C_32594356 pos, C_28786548 facing, C_94584382 hitVec,
                                             CallbackInfoReturnable<Boolean> cir) {
        if (world == null || pos == null || facing == null || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            replayplus$targetPos = null;
            return;
        }
        replayplus$prevPosState = world.m_77852500(pos);
        replayplus$targetPos = pos.m_39481470(facing);
        replayplus$prevTargetState = world.m_77852500(replayplus$targetPos);
    }

    @Inject(
        method = "m_10759796(Lnet/minecraft/unmapped/C_57778754;Lnet/minecraft/unmapped/C_34399650;Lnet/minecraft/unmapped/C_88708284;Lnet/minecraft/unmapped/C_32594356;Lnet/minecraft/unmapped/C_28786548;Lnet/minecraft/unmapped/C_94584382;)Z",
        at = @At("RETURN")
    )
    private void replayplus$afterRightClick(C_57778754 player, C_34399650 world, C_88708284 stack,
                                            C_32594356 pos, C_28786548 facing, C_94584382 hitVec,
                                            CallbackInfoReturnable<Boolean> cir) {
        if (replayplus$targetPos == null || world == null || pos == null) return;
        C_32594356 tPos = replayplus$targetPos;
        replayplus$targetPos = null;
        if (!Boolean.TRUE.equals(cir.getReturnValue()) || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        if (world.m_77852500(pos) != replayplus$prevPosState) {
            ReplayRecorder.onClientBlockChange(world, pos);
        }
        if (world.m_77852500(tPos) != replayplus$prevTargetState) {
            ReplayRecorder.onClientBlockChange(world, tPos);
        }
    }

    @Inject(
        method = "m_01117962(IIIILnet/minecraft/unmapped/C_40996800;)Lnet/minecraft/unmapped/C_88708284;",
        at = @At("HEAD"),
        cancellable = true
    )
    private void replayplus$blockWindowClickInReplay(int windowId, int slotId, int mouseButton, int mode,
                                                     C_40996800 player, CallbackInfoReturnable<C_88708284> cir) {
        if (ReplayPlayer.isPlayingReplay() && !ReplayPlayer.isInternalWindowClick()) {
            cir.setReturnValue(null);
        }
    }

    @Inject(
        method = "m_01117962(IIIILnet/minecraft/unmapped/C_40996800;)Lnet/minecraft/unmapped/C_88708284;",
        at = @At("RETURN")
    )
    private void replayplus$recordWindowClick(int windowId, int slotId, int mouseButton, int mode,
                                              C_40996800 player, CallbackInfoReturnable<C_88708284> cir) {
        if (!ReplayPlayer.isPlayingReplay() && ReplayRecorder.isBufferingOrRecording()) {
            ReplayRecorder.onClientWindowClick(windowId, slotId, mouseButton, mode);
        }
    }

    @Inject(
        method = "m_30410395(Lnet/minecraft/unmapped/C_32594356;Lnet/minecraft/unmapped/C_28786548;)Z",
        at = @At("HEAD")
    )
    private void replayplus$beforeDestroyBlock(C_32594356 pos, C_28786548 side, CallbackInfoReturnable<Boolean> cir) {
        replayplus$destroyPrevState = null;
        if (pos == null || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        Minecraft mc = Minecraft.m_20213497();
        if (mc != null && mc.f_26407825 != null) {
            replayplus$destroyPrevState = mc.f_26407825.m_77852500(pos);
        }
    }

    @Inject(
        method = "m_30410395(Lnet/minecraft/unmapped/C_32594356;Lnet/minecraft/unmapped/C_28786548;)Z",
        at = @At("RETURN")
    )
    private void replayplus$afterDestroyBlock(C_32594356 pos, C_28786548 side, CallbackInfoReturnable<Boolean> cir) {
        C_15815210 prevState = replayplus$destroyPrevState;
        replayplus$destroyPrevState = null;
        if (!Boolean.TRUE.equals(cir.getReturnValue()) || pos == null
                || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        Minecraft mc = Minecraft.m_20213497();
        if (mc != null && mc.f_26407825 != null) {
            if (mc.f_28396371 != null) {
                ReplayRecorder.onLocalBlockBreakProgress(mc.f_28396371.m_27036738(), pos, -1);
            }
            ReplayRecorder.onClientBlockChange(mc.f_26407825, pos);
            if (prevState != null) {
                ReplayRecorder.onLocalBlockBreakEffect(pos, C_81592558.m_27505127(prevState));
            }
        }
    }
}
