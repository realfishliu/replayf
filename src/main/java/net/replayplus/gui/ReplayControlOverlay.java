package net.replayplus.gui;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_23014920; // FontRenderer
import net.minecraft.unmapped.C_29058632; // Gui
import net.minecraft.unmapped.C_43718703; // ScaledResolution
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.detect.MatchLifecycleDetector;
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import net.replayplus.storage.ReplayMetadata;

public final class ReplayControlOverlay {
    private ReplayControlOverlay() {}

    public static void render(Minecraft mc) {
        if (mc == null || mc.f_21497584 == null) return;
        C_23014920 fr = mc.f_21497584;

        if (ReplayPlayer.isPlayingReplay()) {
            renderPlaybackBanner(mc, fr);
            return;
        }

        if (!ReplayPlusConfig.INSTANCE.enabled || !ReplayPlusConfig.INSTANCE.showRecordingHud
                || RecordingBadgeHud.isRegistered()) {
            return;
        }
        if (ReplayRecorder.isInActiveMatch() || MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
            long ms = ReplayRecorder.getCurrentRecordingDurationMs();
            long sec = ms / 1000L;
            String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
            String game = MatchLifecycleDetector.getDetectedGameType();
            String label = "§c● REC §f" + dur + (game != null && !game.isEmpty() ? (" §7· " + game) : "");
            if (MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
                label = "§e● ENDING §f" + dur;
            }
            int w = fr.m_09235706(label) + 12;
            C_29058632.m_57734177(6, 6, 6 + w, 20, 0x88000000);
            C_29058632.m_57734177(6, 6, 8, 20, 0xFFFF3344);
            fr.m_72964882(label, 12, 9, 0xFFFFFFFF);
        }
    }

    private static void renderPlaybackBanner(Minecraft mc, C_23014920 fr) {
        if (!RenderFilterManager.get().showReplayWatermark) {
            return;
        }
        C_43718703 sr = new C_43718703(mc);
        int sw = sr.m_39119333();

        ReplayMetadata meta = ReplayPlayer.getCurrentMeta();
        long curSec = ReplayPlayer.getClockMs() / 1000L;
        long totSec = Math.max(1L, ReplayPlayer.getDurationMs() / 1000L);
        String timeStr = String.format("%02d:%02d / %02d:%02d",
                curSec / 60L, curSec % 60L, totSec / 60L, totSec % 60L);

        String state = ReplayPlayer.isPaused() ? "§eII PAUSED" : "§a▶ REPLAYF";
        String spd = " §f" + String.format("%.2fx", ReplayPlayer.getPlaybackSpeed());
        String title = meta != null ? meta.getDisplayTitle() : "Replay";
        if (title.length() > 26) title = title.substring(0, 23) + "...";
        String text = state + " §f" + timeStr + spd + " §8| §7" + title + " §8(/rpf)";
        float barFrac = Math.min(1.0f, (float) curSec / (float) totSec);

        int tw = fr.m_09235706(text) + 16;
        int x = Math.max(4, (sw - tw) / 2);
        C_29058632.m_57734177(x, 6, x + tw, 22, 0x88000000);
        C_29058632.m_57734177(x, 21, x + Math.round(tw * barFrac), 22, 0xCCFFFFFF);
        fr.m_72964882(text, x + 8, 10, 0xFFFFFFFF);
    }
}
