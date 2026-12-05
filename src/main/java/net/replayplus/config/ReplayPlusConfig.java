package net.replayplus.config;

import kotlin.Unit;
import net.replayplus.ReplayPlusMod;
import org.polyfrost.oneconfig.api.config.v1.Config;
import org.polyfrost.oneconfig.api.config.v1.Tree;
import org.polyfrost.oneconfig.api.config.v1.annotations.Keybind;
import org.polyfrost.oneconfig.api.config.v1.annotations.Slider;
import org.polyfrost.oneconfig.api.config.v1.annotations.Switch;
import org.polyfrost.oneconfig.api.ui.v1.keybind.KeybindHelper;
import org.polyfrost.oneconfig.api.ui.v1.keybind.KeybindManager;
import org.polyfrost.oneconfig.api.ui.v1.keybind.OneConfigKeybind;

import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

public class ReplayPlusConfig extends Config {
    public static final ReplayPlusConfig INSTANCE = new ReplayPlusConfig();

    private static final ScheduledExecutorService SAVE_SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ReplayPlus-ConfigSave");
        t.setDaemon(true);
        return t;
    });
    private static ScheduledFuture<?> pendingSaveTask = null;
    private static boolean listenersInstalled = false;

    @Switch(
        title = "Enable ReplayF",
        description = "Master toggle for ReplayF match detection, recording, and playback features.",
        category = "General"
    )
    public boolean enabled = true;

    @Switch(
        title = "Auto-Detect & Record Matches",
        description = "Automatically starts buffering at arena join/match start and finalizes when a Hypixel or arena match ends.",
        category = "Recording"
    )
    public boolean autoRecordMatches = true;

    @Switch(
        title = "Auto-Save Finished Matches",
        description = "Automatically saves completed match .rplus files to .minecraft/replayf when a match ends.",
        category = "Recording"
    )
    public boolean autoSaveFinished = true;

    @Switch(
        title = "Match Saved Notification",
        description = "Show a chat prompt and OneConfig notification when a match finishes saving.",
        category = "Recording"
    )
    public boolean notifyMatchSaved = true;

    @Slider(
        title = "Post-Match Tail (sec)",
        description = "Extra seconds recorded after Victory/Game Over so end screens and AutoGG are captured.",
        min = 0.0f,
        max = 10.0f,
        step = 1.0f,
        category = "Recording"
    )
    public float postMatchTailSec = 3.0f;

    @Slider(
        title = "Max Stored Auto-Replays",
        description = "Maximum number of non-pinned replays kept automatically (oldest unprotected replays are pruned).",
        min = 5.0f,
        max = 100.0f,
        step = 5.0f,
        category = "Recording"
    )
    public float maxStoredReplays = 30.0f;

    @Switch(
        title = "Record BedWars",
        description = "Automatically record BedWars matches.",
        category = "Game Filters"
    )
    public boolean recordBedwars = true;

    @Switch(
        title = "Record Duels",
        description = "Automatically record Duels matches (Classic, Sumo, Bridge, UHC, Boxing, etc.).",
        category = "Game Filters"
    )
    public boolean recordDuels = true;

    @Switch(
        title = "Record SkyWars",
        description = "Automatically record SkyWars matches.",
        category = "Game Filters"
    )
    public boolean recordSkywars = true;

    @Switch(
        title = "Record Murder Mystery",
        description = "Automatically record Murder Mystery matches.",
        category = "Game Filters"
    )
    public boolean recordMurderMystery = true;

    @Switch(
        title = "Record Arcade",
        description = "Automatically record Arcade games.",
        category = "Game Filters"
    )
    public boolean recordArcade = true;

    @Switch(
        title = "Record TNT Games",
        description = "Automatically record TNT Games matches.",
        category = "Game Filters"
    )
    public boolean recordTntGames = true;

    @Switch(
        title = "Record Build Battle",
        description = "Automatically record Build Battle matches.",
        category = "Game Filters"
    )
    public boolean recordBuildBattle = true;

    @Switch(
        title = "Record Other Modes",
        description = "Automatically record other or unrecognized game modes and custom servers.",
        category = "Game Filters"
    )
    public boolean recordOtherModes = true;

    @Switch(
        title = "Original Variable Frame Pacing",
        description = "Replays recorded frames using the exact original elapsed frame timing (frameDeltaNs + partialTicks) rather than fixed 60 FPS.",
        category = "Playback"
    )
    public boolean originalFramePacing = true;

    @Switch(
        title = "Show Recording Badge HUD",
        description = "Displays a compact REC / Match State pill in the top-left corner while actively recording.",
        category = "HUD & Filters"
    )
    public boolean showRecordingHud = true;

    @Keybind(
        title = "Open ReplayF Menu",
        description = "Open the ReplayF manager / render filter screen.",
        category = "Keybinds"
    )
    public OneConfigKeybind openMenuKey = bind(ReplayPlusMod::openManagerScreen);

    @Keybind(
        title = "Replay Play / Pause",
        description = "Toggle Pause/Resume during ReplayF playback.",
        category = "Keybinds"
    )
    public OneConfigKeybind playPauseKey = bind(ReplayPlusMod::toggleReplayPause);

    private static OneConfigKeybind bind(Runnable action) {
        return KeybindHelper.builder().action(action).build();
    }

    public ReplayPlusConfig() {
        super("replayf.json", "assets/replayf/icon.png", "ReplayF", Config.Category.QOL);
    }

    public boolean isGameTypeEnabled(String gameType) {
        if (gameType == null || gameType.trim().isEmpty()) {
            return true;
        }
        String norm = gameType.toUpperCase(Locale.ROOT).replace("_", "").replace(" ", "").replace("-", "").trim();
        if (norm.isEmpty() || "MATCH".equals(norm)) {
            return true;
        }
        if (norm.contains("BEDWARS")) return recordBedwars;
        if (norm.contains("DUEL")) return recordDuels;
        if (norm.contains("SKYWARS")) return recordSkywars;
        if (norm.contains("MURDER")) return recordMurderMystery;
        if (norm.contains("ARCADE")) return recordArcade;
        if (norm.contains("TNT")) return recordTntGames;
        if (norm.contains("BUILDBATTLE")) return recordBuildBattle;
        return recordOtherModes;
    }

    @Override
    protected void onInitialized(Tree tree) {
        super.onInitialized(tree);
        if (tree != null) {
            tree.onAllProps((id, prop) -> prop.addCallback(val -> {
                scheduleSave();
                return false;
            }));
        }
        installKeybindSaveListeners();
    }

    public void scheduleSave() {
        synchronized (SAVE_SCHEDULER) {
            if (pendingSaveTask != null && !pendingSaveTask.isDone()) {
                pendingSaveTask.cancel(false);
            }
            pendingSaveTask = SAVE_SCHEDULER.schedule(() -> {
                try {
                    if (tree != null) {
                        save();
                    }
                } catch (Throwable ignored) {}
            }, 120L, TimeUnit.MILLISECONDS);
        }
    }

    private static synchronized void installKeybindSaveListeners() {
        if (listenersInstalled) {
            return;
        }
        listenersInstalled = true;
        KeybindManager.addRebindListener((oldBind, newBind) -> {
            ReplayPlusConfig cfg = INSTANCE;
            if (oldBind == cfg.openMenuKey) cfg.openMenuKey = newBind;
            else if (oldBind == cfg.playPauseKey) cfg.playPauseKey = newBind;
            else return Unit.INSTANCE;
            cfg.scheduleSave();
            return Unit.INSTANCE;
        });
        KeybindManager.addMenuEditListener(bind -> {
            ReplayPlusConfig cfg = INSTANCE;
            if (bind == cfg.openMenuKey || bind == cfg.playPauseKey) {
                cfg.scheduleSave();
            }
            return Unit.INSTANCE;
        });
    }
}
