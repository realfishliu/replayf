package net.replayplus.mixin;

import net.minecraft.unmapped.C_03111506; // SoundManager
import net.minecraft.unmapped.C_22168528; // ResourceLocation
import net.minecraft.unmapped.C_53396390; // ISound
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = C_03111506.class, priority = 500)
public abstract class SoundManagerMixin {
    @Inject(method = "m_38883552(Lnet/minecraft/unmapped/C_53396390;)V", at = @At("HEAD"))
    private void replayplus$onPlaySound(C_53396390 sound, CallbackInfo ci) {
        recordSound(sound, 0);
    }

    @Inject(method = "m_54409615(Lnet/minecraft/unmapped/C_53396390;I)V", at = @At("HEAD"))
    private void replayplus$onPlayDelayedSound(C_53396390 sound, int delayTicks, CallbackInfo ci) {
        recordSound(sound, delayTicks);
    }

    private static void recordSound(C_53396390 sound, int delayTicks) {
        if (sound == null || ReplayPlayer.isPlayingReplay() || !ReplayRecorder.isBufferingOrRecording()) {
            return;
        }
        C_22168528 loc = sound.m_45862396();
        if (loc == null) return;
        String name = loc.toString();
        if (name.startsWith("minecraft:music.")) {
            return;
        }
        int att = sound.m_85273192() != null ? sound.m_85273192().m_36013492() : 2;
        long delayNs = delayTicks > 0 ? (long) delayTicks * 50_000_000L : 0L;
        ReplayRecorder.onClientSoundPlayed(
                name,
                sound.m_25912748(),
                sound.m_37489221(),
                sound.m_34342839(),
                sound.m_92241271(),
                sound.m_58504185(),
                att,
                delayNs
        );
    }
}
