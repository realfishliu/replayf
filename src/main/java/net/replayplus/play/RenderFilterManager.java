package net.replayplus.play;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.replayplus.storage.ReplayStorage;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/**
 * Manages ReplayF visibility filters during playback:
 * 1) Vanilla/Core layers: Chat, Tablist, Scoreboard, Titles, Hotbar/HUD
 * 2) Third-party OneConfig HUD & per-mod visibility toggles
 */
public final class RenderFilterManager {
    public enum OverrideMode {
        RECORDED("Rec"),
        FORCE_ON("Show"),
        FORCE_OFF("Hide");

        public final String shortLabel;

        OverrideMode(String shortLabel) {
            this.shortLabel = shortLabel;
        }

        public OverrideMode next() {
            OverrideMode[] vals = values();
            return vals[(ordinal() + 1) % vals.length];
        }
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final RenderFilterManager INSTANCE = new RenderFilterManager();

    public boolean showChat = true;
    public boolean showTablist = true;
    public boolean showScoreboard = true;
    public boolean showTitles = true;
    public boolean showHotbarAndHud = true;
    public boolean showOneConfigHuds = true;
    public boolean showReplayWatermark = true;
    public final Map<String, OverrideMode> oneClientHudOverrides = new LinkedHashMap<>();
    public final Map<String, Boolean> modGroupEnabled = new LinkedHashMap<>();

    private static volatile boolean loaded = false;

    private RenderFilterManager() {}

    public static RenderFilterManager get() {
        if (!loaded) {
            load();
        }
        return INSTANCE;
    }

    private static Path getFilterPath() {
        return ReplayStorage.getReplayDir().resolve("render_filters.json");
    }

    public static synchronized void load() {
        loaded = true;
        Path p = getFilterPath();
        if (!Files.exists(p)) {
            return;
        }
        try {
            String raw = new String(Files.readAllBytes(p), StandardCharsets.UTF_8);
            RenderFilterManager loadedObj = GSON.fromJson(raw, RenderFilterManager.class);
            if (loadedObj != null) {
                INSTANCE.showChat = loadedObj.showChat;
                INSTANCE.showTablist = loadedObj.showTablist;
                INSTANCE.showScoreboard = loadedObj.showScoreboard;
                INSTANCE.showTitles = loadedObj.showTitles;
                INSTANCE.showHotbarAndHud = loadedObj.showHotbarAndHud;
                INSTANCE.showOneConfigHuds = loadedObj.showOneConfigHuds;
                INSTANCE.showReplayWatermark = loadedObj.showReplayWatermark;
                INSTANCE.oneClientHudOverrides.clear();
                if (loadedObj.oneClientHudOverrides != null) {
                    INSTANCE.oneClientHudOverrides.putAll(loadedObj.oneClientHudOverrides);
                }
                INSTANCE.modGroupEnabled.clear();
                if (loadedObj.modGroupEnabled != null) {
                    INSTANCE.modGroupEnabled.putAll(loadedObj.modGroupEnabled);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized void save() {
        try {
            Path p = getFilterPath();
            if (p.getParent() != null) {
                Files.createDirectories(p.getParent());
            }
            Files.write(p, GSON.toJson(INSTANCE).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable t) {
            System.err.println("[ReplayF] Failed to save render_filters.json: " + t.getMessage());
        }
    }

    public OverrideMode getOneClientHudOverride(String hudKey) {
        if (hudKey == null) return OverrideMode.RECORDED;
        OverrideMode mode = oneClientHudOverrides.get(hudKey);
        return mode != null ? mode : OverrideMode.RECORDED;
    }

    public void cycleOneClientHudOverride(String hudKey) {
        if (hudKey == null || hudKey.isEmpty()) return;
        OverrideMode next = getOneClientHudOverride(hudKey).next();
        if (next == OverrideMode.RECORDED) {
            oneClientHudOverrides.remove(hudKey);
        } else {
            oneClientHudOverrides.put(hudKey, next);
        }
        save();
        ReplayPlayer.refreshRenderFiltersNow();
    }

    public boolean isModGroupEnabled(String modId) {
        if (modId == null) return true;
        Boolean val = modGroupEnabled.get(modId);
        return val == null || val;
    }

    public void setModGroupEnabled(String modId, boolean enabled) {
        if (modId == null || modId.isEmpty()) return;
        if (enabled) {
            modGroupEnabled.remove(modId);
        } else {
            modGroupEnabled.put(modId, Boolean.FALSE);
        }
        save();
        ReplayPlayer.refreshRenderFiltersNow();
    }

    public void toggleModGroupEnabled(String modId) {
        setModGroupEnabled(modId, !isModGroupEnabled(modId));
    }
}
