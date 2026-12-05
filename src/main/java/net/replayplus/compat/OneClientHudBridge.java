package net.replayplus.compat;

import net.replayplus.play.RenderFilterManager;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.*;

/**
 * Reflection bridge into OneConfig v1 HudManager (controlling all OneClient HUDs:
 * EvergreenHUD, VanillaHUD, HyBedWars HUDs, LegacyHuds, etc.) using OneConfig's
 * non-destructive AutoCloseable suppression API so user profiles are never altered.
 */
public final class OneClientHudBridge {
    public static final class HudEntry {
        public final String key;
        public final String displayName;

        public HudEntry(String key, String displayName) {
            this.key = key;
            this.displayName = displayName;
        }
    }

    private static boolean lookupAttempted = false;
    private static Object hudManagerInstance = null;
    private static Method mInstances = null;
    private static Method mInvalidate = null;
    private static Method mBumpRevision = null;
    private static Method mGetEffectivelyHidden = null;
    private static Field fConfigId = null;
    private static Field fConfigTitle = null;

    private static volatile boolean filterActive = false;
    private static volatile boolean activeMasterShowOneConfig = true;
    private static volatile boolean activeShowTablist = true;
    private static volatile boolean activeShowScoreboard = true;
    private static volatile Map<String, RenderFilterManager.OverrideMode> activeOverrides = Collections.emptyMap();

    private OneClientHudBridge() {}

    private static synchronized void ensureInit() {
        if (lookupAttempted) return;
        lookupAttempted = true;
        try {
            Class<?> hmCls = Class.forName("org.polyfrost.oneconfig.api.hud.v1.HudManager");
            Class<?> hudCls = Class.forName("org.polyfrost.oneconfig.api.hud.v1.Hud");
            Class<?> cfgCls = Class.forName("org.polyfrost.oneconfig.api.config.v1.Config");
            hudManagerInstance = hmCls.getField("INSTANCE").get(null);
            mInstances = hmCls.getMethod("instances");
            try { mInvalidate = hmCls.getMethod("invalidate"); } catch (Throwable ignored) {}
            try {
                mBumpRevision = hudCls.getDeclaredMethod("bumpRevision");
                mBumpRevision.setAccessible(true);
            } catch (Throwable ignored) {}
            try { mGetEffectivelyHidden = hudCls.getMethod("getEffectivelyHidden"); } catch (Throwable ignored) {}
            fConfigId = cfgCls.getField("id");
            fConfigTitle = cfgCls.getField("title");
        } catch (Throwable ignored) {
            hudManagerInstance = null;
        }
    }

    public static boolean isAvailable() {
        ensureInit();
        return hudManagerInstance != null && mInstances != null;
    }

    public static List<HudEntry> listAllHuds() {
        ensureInit();
        List<HudEntry> out = new ArrayList<>();
        if (!isAvailable()) return out;
        try {
            Object raw = mInstances.invoke(null);
            if (!(raw instanceof List<?>)) return out;
            Map<String, Integer> titleCounts = new HashMap<>();
            List<Object> items = new ArrayList<>((List<?>) raw);
            for (Object h : items) {
                if (h == null) continue;
                String t = readTitle(h);
                titleCounts.put(t, titleCounts.getOrDefault(t, 0) + 1);
            }
            Set<String> seenKeys = new HashSet<>();
            for (Object h : items) {
                if (h == null) continue;
                String id = readId(h);
                String title = readTitle(h);
                String key = !id.isEmpty() ? id : title;
                if (key.isEmpty() || !seenKeys.add(key)) continue;
                String label = title.isEmpty() ? key : (titleCounts.getOrDefault(title, 0) > 1 && !id.isEmpty() ? title + " (" + id + ")" : title);
                out.add(new HudEntry(key, label));
            }
            out.sort(Comparator.comparing(e -> e.displayName, String.CASE_INSENSITIVE_ORDER));
        } catch (Throwable ignored) {}
        return out;
    }

    public static synchronized void applyPlaybackFilters(boolean masterShowOneConfig,
                                                         Map<String, RenderFilterManager.OverrideMode> overrides) {
        RenderFilterManager rf = RenderFilterManager.get();
        applyPlaybackFilters(masterShowOneConfig, rf.showTablist, rf.showScoreboard, overrides);
    }

    public static synchronized void applyPlaybackFilters(boolean masterShowOneConfig,
                                                         boolean showTablist,
                                                         boolean showScoreboard,
                                                         Map<String, RenderFilterManager.OverrideMode> overrides) {
        activeMasterShowOneConfig = masterShowOneConfig;
        activeShowTablist = showTablist;
        activeShowScoreboard = showScoreboard;
        activeOverrides = (overrides != null && !overrides.isEmpty())
                ? Collections.unmodifiableMap(new HashMap<>(overrides))
                : Collections.emptyMap();
        filterActive = true;
        invalidateHudCaches();
    }

    public static boolean isFilterActive() {
        return filterActive;
    }

    public static Boolean readEffectivelyHidden(Object hud) {
        if (hud == null || mGetEffectivelyHidden == null) {
            return null;
        }
        try {
            Object v = mGetEffectivelyHidden.invoke(hud);
            return (v instanceof Boolean) ? (Boolean) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static Boolean getPlaybackHiddenOverride(Object hud) {
        if (!filterActive || hud == null) {
            return null;
        }
        String id = readId(hud);
        String title = readTitle(hud);
        Map<String, RenderFilterManager.OverrideMode> map = activeOverrides;
        RenderFilterManager.OverrideMode mode = null;
        if (!map.isEmpty()) {
            if (!id.isEmpty()) mode = map.get(id);
            if (mode == null && !title.isEmpty()) mode = map.get(title);
        }
        if (mode == RenderFilterManager.OverrideMode.FORCE_OFF) {
            return Boolean.TRUE;
        }
        if (mode == RenderFilterManager.OverrideMode.FORCE_ON) {
            return Boolean.FALSE;
        }
        if ("vanillahud-tab.json".equalsIgnoreCase(id) && !activeShowTablist) {
            return Boolean.TRUE;
        }
        if ("vanillahud-scoreboard.json".equalsIgnoreCase(id) && !activeShowScoreboard) {
            return Boolean.TRUE;
        }
        return !activeMasterShowOneConfig ? Boolean.TRUE : null;
    }

    public static synchronized void restoreAll() {
        filterActive = false;
        activeMasterShowOneConfig = true;
        activeShowTablist = true;
        activeShowScoreboard = true;
        activeOverrides = Collections.emptyMap();
        invalidateHudCaches();
    }

    private static void invalidateHudCaches() {
        if (!isAvailable()) {
            return;
        }
        if (mBumpRevision != null && mInstances != null) {
            try {
                Object raw = mInstances.invoke(null);
                if (raw instanceof List<?>) {
                    for (Object h : (List<?>) raw) {
                        if (h != null) {
                            try { mBumpRevision.invoke(h); } catch (Throwable ignored) {}
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (mInvalidate != null) {
            try { mInvalidate.invoke(null); } catch (Throwable ignored) {}
        }
    }

    private static String readId(Object hud) {
        try {
            Object v = fConfigId.get(hud);
            return v != null ? v.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String readTitle(Object hud) {
        try {
            Object v = fConfigTitle.get(hud);
            return v != null ? v.toString().trim() : "";
        } catch (Throwable ignored) {
            return "";
        }
    }
}
