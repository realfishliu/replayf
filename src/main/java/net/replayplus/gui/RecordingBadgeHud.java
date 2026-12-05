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
        if (!ReplayPlusConfig.INSTANCE.enabled || !ReplayPlusConfig.INSTANCE.showRecordingHud) {
            return false;
        }
        if (ReplayPlayer.isPlayingReplay()) {
            return false;
        }
        return ReplayRecorder.isInActiveMatch()
                || MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING;
    }

    @Override
    public boolean shouldShow() {
        return HudManager.isPreviewing(this) || isActivelyVisible();
    }

    @Override
    protected List<TextRun> getTextRuns() {
        boolean preview = HudManager.isPreviewing(this) && !isActivelyVisible();
        List<TextRun> runs = new ArrayList<>(4);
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
        long ms = ReplayRecorder.getCurrentRecordingDurationMs();
        long sec = ms / 1000L;
        String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
        if (MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
            runs.add(new TextRun("● ENDING ", COL_YELLOW, true, false, false));
            runs.add(new TextRun(dur, COL_WHITE, false, false, false));
            return runs;
        }
        runs.add(new TextRun("● REC ", COL_RED, true, false, false));
        runs.add(new TextRun(dur, COL_WHITE, false, false, false));
        String game = MatchLifecycleDetector.getDetectedGameType();
        if (game != null && !game.isEmpty()) {
            runs.add(new TextRun(" · " + game, COL_GRAY, false, false, false));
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
        long sec = ReplayRecorder.getCurrentRecordingDurationMs() / 1000L;
        String dur = String.format("%02d:%02d", sec / 60L, sec % 60L);
        if (MatchLifecycleDetector.getPhase() == MatchLifecycleDetector.Phase.ENDING) {
            return "ENDING " + dur;
        }
        String game = MatchLifecycleDetector.getDetectedGameType();
        return "REC " + dur + (game != null && !game.isEmpty() ? (" · " + game) : "");
    }

    @Override
    public Hud clone() {
        return new RecordingBadgeHud();
    }
}
