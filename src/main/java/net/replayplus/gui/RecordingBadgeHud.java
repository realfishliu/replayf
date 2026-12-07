package net.replayplus.gui;

import kotlin.Pair;
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.detect.MatchLifecycleDetector;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import org.polyfrost.compose.render.PolyColor;
import org.polyfrost.oneconfig.api.hud.v1.Hud;
import org.polyfrost.oneconfig.api.hud.v1.HudManager;
import org.polyfrost.oneconfig.api.hud.v1.TextHud;
import org.polyfrost.oneconfig.api.hud.v1.TextRun;

import java.util.ArrayList;
import java.util.List;

/**
 * Native OneConfig v1 HUD element for ReplayF's active-match Recording Badge,
 * allowing users to freely drag position and adjust size/scale/style inside OneClient's HUD editor.
 */
public class RecordingBadgeHud extends TextHud {
    private static final PolyColor COL_RED = new PolyColor(0xFFFF3344);
    private static final PolyColor COL_YELLOW = new PolyColor(0xFFFFD147);
    private static final PolyColor COL_WHITE = new PolyColor(0xFFFFFFFF);
    private static final PolyColor COL_GRAY = new PolyColor(0xFFB0B8C5);

    private static volatile boolean registered = false;

    public RecordingBadgeHud() {
        super("replayf_rec_hud", "ReplayF Recording", Hud.Category.getINFO(), "", "");
    }

    public static void tryRegister() {
        if (registered) return;
        try {
            HudManager.register(new RecordingBadgeHud(), "replayf", "/assets/replayf/icon.png");
            registered = true;
        } catch (Throwable t) {
            t.printStackTrace();
            registered = false;
        }
    }

    public static boolean isRegistered() {
        return registered;
    }

    @Override
    public String getDescription() {
        return "Displays the ReplayF recording badge & match timer while recording.";
    }

    @Override
    public long updateFrequency() {
        return 100_000_000L; // 100ms
    }

    @Override
    public Pair<Float, Float> defaultPosition() {
        return new Pair<>(10.0f, 10.0f);
    }

    @Override
    public boolean showByDefault() {
        return true;
    }

    @Override
    public boolean multipleInstancesAllowed() {
        return false;
    }

    @Override
    public boolean deletable() {
        return false;
    }

    @Override
    public boolean hasBackground() {
        return true;
    }

    private boolean isActivelyVisible() {
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        if (!cfg.enabled || ReplayPlayer.isPlayingReplay()) {
            return false;
        }
        boolean manualActive = ReplayRecorder.isManualRecording();
        boolean autoActive = !manualActive && (ReplayRecorder.isInActiveMatch()
                || MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING);
        boolean clipActive = ReplayRecorder.isClipBufferActive() && !ReplayRecorder.isClipPausedByDisconnect();
        return (manualActive && cfg.showManualRecordingHud)
                || (autoActive && cfg.showAutoRecordingHud)
                || (clipActive && cfg.showClipRecordingHud);
    }

    @Override
    public boolean shouldShow() {
        return HudManager.isPreviewing(this) || isActivelyVisible();
    }

    @Override
    protected List<TextRun> getTextRuns() {
        boolean preview = HudManager.isPreviewing(this) && !isActivelyVisible();
        List<TextRun> runs = new ArrayList<>(5);
        if (preview) {
            runs.add(new TextRun("● ", COL_RED, true, false, false));
            runs.add(new TextRun("REC ", COL_RED, true, false, false));
            runs.add(new TextRun("01:23", COL_WHITE, false, false, false));
            runs.add(new TextRun(" · BEDWARS", COL_GRAY, false, false, false));
            return runs;
        }
        if (!isActivelyVisible()) {
            return runs;
        }
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        boolean showManual = ReplayRecorder.isManualRecording() && cfg.showManualRecordingHud;
        boolean showAuto = !ReplayRecorder.isManualRecording()
                && (ReplayRecorder.isInActiveMatch() || MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING)
                && cfg.showAutoRecordingHud;
        boolean showClip = ReplayRecorder.isClipBufferActive()
                && !ReplayRecorder.isClipPausedByDisconnect()
                && cfg.showClipRecordingHud;

        if (showManual) {
            long sec = ReplayRecorder.getCurrentRecordingDurationMs() / 1000L;
            String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
            runs.add(new TextRun("● MANUAL ", COL_RED, true, false, false));
            runs.add(new TextRun(dur, COL_WHITE, false, false, false));
            if (showClip) {
                runs.add(new TextRun(" · CLIP", COL_GRAY, false, false, false));
            }
            return runs;
        }
        if (showAuto) {
            long sec = ReplayRecorder.getCurrentRecordingDurationMs() / 1000L;
            String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
            if (MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
                runs.add(new TextRun("● ENDING ", COL_YELLOW, true, false, false));
                runs.add(new TextRun(dur, COL_WHITE, false, false, false));
                if (showClip) {
                    runs.add(new TextRun(" · CLIP", COL_GRAY, false, false, false));
                }
                return runs;
            }
            runs.add(new TextRun("● REC ", COL_RED, true, false, false));
            runs.add(new TextRun(dur, COL_WHITE, false, false, false));
            String game = MatchLifecycleDetector.getDetectedGameType();
            if (game != null && !game.isEmpty()) {
                runs.add(new TextRun(" · " + game, COL_GRAY, false, false, false));
            }
            if (showClip) {
                runs.add(new TextRun(" · CLIP", COL_GRAY, false, false, false));
            }
            return runs;
        }
        if (showClip) {
            runs.add(new TextRun("● CLIP", COL_GRAY, true, false, false));
        }
        return runs;
    }

    @Override
    protected String getText() {
        if (HudManager.isPreviewing(this) && !isActivelyVisible()) {
            return "REC 01:23 · BEDWARS";
        }
        if (!isActivelyVisible()) {
            return "";
        }
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        boolean showManual = ReplayRecorder.isManualRecording() && cfg.showManualRecordingHud;
        boolean showAuto = !ReplayRecorder.isManualRecording()
                && (ReplayRecorder.isInActiveMatch() || MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING)
                && cfg.showAutoRecordingHud;
        boolean showClip = ReplayRecorder.isClipBufferActive()
                && !ReplayRecorder.isClipPausedByDisconnect()
                && cfg.showClipRecordingHud;
        String clipSuffix = showClip ? " · CLIP" : "";

        if (showManual) {
            long sec = ReplayRecorder.getCurrentRecordingDurationMs() / 1000L;
            return String.format("MANUAL %02d:%02d", sec / 60L, sec % 60L) + clipSuffix;
        }
        if (showAuto) {
            long sec = ReplayRecorder.getCurrentRecordingDurationMs() / 1000L;
            String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
            if (MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
                return "ENDING " + dur + clipSuffix;
            }
            String game = MatchLifecycleDetector.getDetectedGameType();
            return "REC " + dur + (game != null && !game.isEmpty() ? (" · " + game) : "") + clipSuffix;
        }
        if (showClip) {
            return "CLIP";
        }
        return "";
    }

    @Override
    public Hud clone() {
        return new RecordingBadgeHud();
    }
}
