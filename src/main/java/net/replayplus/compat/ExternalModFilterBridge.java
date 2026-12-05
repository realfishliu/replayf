package net.replayplus.compat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.storage.ReplayStorage;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;

/**
 * Multi-mod non-destructive filter bridge controlling non-OneClient visual mods
 * grouped per mod (Melon Loader, Lusmetics, Mellow, BlockHighlight,
 * BetterNightVision, OneConfig v1 non-HUD mods, and Forge EventBus render listeners).
 *
 * Backs up live user settings on playback start and restores them seamlessly on exit
 * without persisting temporary overrides to other mods' config files.
 */
public final class ExternalModFilterBridge {
    public static final String MOD_MELON_LOADER = "melon_loader";
    public static final String MOD_LUSMETICS = "lusmetics";
    public static final String MOD_MELLOW = "mellow";
    public static final String MOD_BLOCK_HIGHLIGHT = "blockhighlight";
    public static final String MOD_BETTER_NIGHT_VISION = "betternightvision";

    public static final class ModEntry {
        public final String id;
        public final String displayName;

        public ModEntry(String id, String displayName) {
            this.id = id;
            this.displayName = displayName;
        }
    }

    private static boolean discoveryDone = false;
    private static final Map<String, ModEntry> discoveredMods = new LinkedHashMap<>();

    // Cached soft-reflection handles
    private static boolean handlesResolved = false;

    // Melon Loader (CustomLoadingMod)
    private static Class<?> melonCfgCls;
    private static Field melonTeamMarkerF;
    private static Field melonLightPointF;
    private static Field melonEnchantHudF;
    private static Field melonLeftHandF;
    private static Class<?> melonEmoteHandlerCls;
    private static Field melonActiveEmotesF;

    // Lusmetics
    private static Class<?> lusmeticsCfgCls;
    private static Method lusmeticsGetM;
    private static Method lusmeticsSetVisM;
    private static Method lusmeticsSetEmoteVisM;
    private static Field lusmeticsVisMapF;
    private static Field lusmeticsVisRevF;
    private static Class<?> cosmeticVisCls;
    private static Object cosmeticVisNone;
    private static Class<?> cosmeticTypeCls;

    // BlockHighlight
    private static Class<?> bhCfgCls;
    private static Field bhActiveF;
    private static Field bhEnableRenderF;

    // Mellow
    private static Class<?> mellowCfgCls;
    private static Field mellowTabStatsF;
    private static Field mellowTagsF;
    private static Field mellowPrintStatsF;
    private static Field mellowStarsBracketF;
    private static Field mellowNickBracketF;

    // BetterNightVision
    private static Class<?> bnvCfgCls;
    private static Field bnvDisableF;
    private static Field bnvCleanerF;

    // OneConfig ConfigManager + Tree/Property
    private static Method ocActiveM;
    private static Method ocTreesM;
    private static Method ocTreeGetIdM;
    private static Method ocTreeGetTitleM;
    private static Method ocTreeGetPropM;
    private static Method ocPropGetM;
    private static Method ocPropSetSilentlyM;

    // Forge EventBus listeners
    private static Object forgeBusInstance;
    private static Field busListenersF;
    private static Method busRegisterM;
    private static Method busUnregisterM;
    private static Method listenerTargetM;

    // Playback backups (non-null while active)
    private static boolean playbackBackedUp = false;
    private static Boolean bkMelonTeamMarker, bkMelonLightPoint, bkMelonEnchantHud, bkMelonLeftHand;
    private static Map<String, String> bkLusmeticsVis;
    private static Object bkLusmeticsEmoteVis;
    private static Boolean bkBhEnableRender;
    private static Boolean bkMellowTabStats, bkMellowTags, bkMellowPrintStats, bkMellowStars, bkMellowNick;
    private static Boolean bkBnvDisable, bkBnvCleaner;
    private static final Map<String, Boolean> bkTreeEnabled = new LinkedHashMap<>();
    private static final Map<String, String> treeIdToModKey = new LinkedHashMap<>();
    private static final Map<String, String> forgeModPackages = new LinkedHashMap<>();
    private static final Map<String, List<Object>> mutedBusTargets = new LinkedHashMap<>();

    private ExternalModFilterBridge() {}

    private static synchronized void ensureHandles() {
        if (handlesResolved) return;
        handlesResolved = true;

        try {
            melonCfgCls = Class.forName("com.example.loadingmod.config.ModConfig");
            melonTeamMarkerF = melonCfgCls.getField("enableTeamMarker");
            melonLightPointF = melonCfgCls.getField("enableLightPoint");
            melonEnchantHudF = melonCfgCls.getField("enableEnchantHud");
            melonLeftHandF = melonCfgCls.getField("leftHand");
            try {
                melonEmoteHandlerCls = Class.forName("com.example.loadingmod.handlers.EmoteHandler");
                melonActiveEmotesF = melonEmoteHandlerCls.getDeclaredField("activeEmotes");
                melonActiveEmotesF.setAccessible(true);
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {
            melonCfgCls = null;
        }

        try {
            lusmeticsCfgCls = Class.forName("com.example.lunarforge.config.LunarCosmeticsConfig");
            lusmeticsGetM = lusmeticsCfgCls.getMethod("get");
            cosmeticVisCls = Class.forName("com.example.lunarforge.cosmetics.CosmeticVisibility");
            cosmeticTypeCls = Class.forName("com.example.lunarforge.cosmetics.CosmeticType");
            cosmeticVisNone = Enum.valueOf((Class) cosmeticVisCls, "NONE");
            lusmeticsSetVisM = lusmeticsCfgCls.getMethod("setVisibility", cosmeticTypeCls, cosmeticVisCls);
            lusmeticsSetEmoteVisM = lusmeticsCfgCls.getMethod("setEmoteVisibility", cosmeticVisCls);
            lusmeticsVisMapF = lusmeticsCfgCls.getField("visibility");
            lusmeticsVisRevF = lusmeticsCfgCls.getField("visibilityRevision");
        } catch (Throwable ignored) {
            lusmeticsCfgCls = null;
        }

        try {
            bhCfgCls = Class.forName("tektonikal.customblockhighlight.config.BlockHighlightConfig");
            bhActiveF = bhCfgCls.getField("ACTIVE_INSTANCE");
            bhEnableRenderF = bhCfgCls.getField("enableModRendering");
        } catch (Throwable ignored) {
            bhCfgCls = null;
        }

        try {
            mellowCfgCls = Class.forName("com.roxiun.mellow.config.MellowOneConfig");
            mellowTabStatsF = mellowCfgCls.getField("tabStats");
            mellowTagsF = mellowCfgCls.getField("tags");
            mellowPrintStatsF = mellowCfgCls.getField("printStats");
            mellowStarsBracketF = mellowCfgCls.getField("showStarsWithBrackets");
            mellowNickBracketF = mellowCfgCls.getField("showNickWithBrackets");
        } catch (Throwable ignored) {
            mellowCfgCls = null;
        }

        try {
            bnvCfgCls = Class.forName("dev.microcontrollers.betternightvision.config.BetterNightVisionConfig");
            bnvDisableF = bnvCfgCls.getField("disableNightVision");
            bnvCleanerF = bnvCfgCls.getField("cleanerNightVision");
        } catch (Throwable ignored) {
            bnvCfgCls = null;
        }

        try {
            Class<?> cmCls = Class.forName("org.polyfrost.oneconfig.api.config.v1.ConfigManager");
            Class<?> treeCls = Class.forName("org.polyfrost.oneconfig.api.config.v1.Tree");
            Class<?> propCls = Class.forName("org.polyfrost.oneconfig.api.config.v1.Property");
            ocActiveM = cmCls.getMethod("active");
            ocTreesM = cmCls.getMethod("trees");
            ocTreeGetIdM = treeCls.getMethod("getID");
            ocTreeGetTitleM = treeCls.getMethod("getTitle");
            ocTreeGetPropM = treeCls.getMethod("getProp", String.class);
            ocPropGetM = propCls.getMethod("get");
            ocPropSetSilentlyM = propCls.getMethod("setAsSilently", Object.class);
        } catch (Throwable ignored) {
            ocActiveM = null;
        }

        try {
            Class<?> mfCls = Class.forName("net.minecraftforge.common.MinecraftForge");
            forgeBusInstance = mfCls.getField("EVENT_BUS").get(null);
            Class<?> busCls = forgeBusInstance.getClass();
            busListenersF = busCls.getDeclaredField("listeners");
            busListenersF.setAccessible(true);
            busRegisterM = busCls.getMethod("register", Object.class);
            busUnregisterM = busCls.getMethod("unregister", Object.class);
            Class<?> lCls = Class.forName("net.minecraftforge.fml.common.eventhandler.EventBus$Listener");
            listenerTargetM = lCls.getDeclaredMethod("target");
            listenerTargetM.setAccessible(true);
        } catch (Throwable ignored) {
            forgeBusInstance = null;
        }
    }

    public static synchronized List<ModEntry> listAllExternalMods() {
        ensureHandles();
        discoveredMods.clear();
        treeIdToModKey.clear();

        if (melonCfgCls != null) {
            discoveredMods.put(MOD_MELON_LOADER, new ModEntry(MOD_MELON_LOADER, "Melon Loader"));
        }
        if (lusmeticsCfgCls != null) {
            discoveredMods.put(MOD_LUSMETICS, new ModEntry(MOD_LUSMETICS, "Lusmetics"));
        }
        if (mellowCfgCls != null) {
            discoveredMods.put(MOD_MELLOW, new ModEntry(MOD_MELLOW, "Mellow"));
        }
        if (bhCfgCls != null) {
            discoveredMods.put(MOD_BLOCK_HIGHLIGHT, new ModEntry(MOD_BLOCK_HIGHLIGHT, "BlockHighlight"));
        }
        if (bnvCfgCls != null) {
            discoveredMods.put(MOD_BETTER_NIGHT_VISION, new ModEntry(MOD_BETTER_NIGHT_VISION, "BetterNightVision"));
        }

        discoverOneConfigNonHudMods();
        discoverForgeMods();
        discoveryDone = true;
        List<ModEntry> sorted = new ArrayList<>(discoveredMods.values());
        sorted.sort(Comparator.comparing(e -> e.displayName != null ? e.displayName : "", String.CASE_INSENSITIVE_ORDER));
        return sorted;
    }

    private static void discoverForgeMods() {
        forgeModPackages.clear();
        Set<String> claimedPrefixes = new HashSet<>(Arrays.asList(
                "net.minecraft.", "net.minecraftforge.", "net.replayplus.", "net.fabricmc.",
                "org.polyfrost.", "com.example.loadingmod.", "com.example.lunarforge.",
                "com.roxiun.mellow.", "tektonikal.customblockhighlight.", "dev.microcontrollers.betternightvision.",
                "java.", "sun.", "javax.", "kotlin.", "kotlinx.", "io.netty.",
                "com.google.", "org.apache.", "org.lwjgl.", "org.spongepowered.", "scala.", "com.mojang."
        ));

        // Collect all active MinecraftForge.EVENT_BUS listener class names first so library/JiJ jars are excluded
        Set<String> activeBusClasses = new LinkedHashSet<>();
        if (forgeBusInstance != null && busListenersF != null && listenerTargetM != null) {
            try {
                Object rawList = busListenersF.get(forgeBusInstance);
                if (rawList instanceof List<?>) {
                    for (Object l : new ArrayList<>((List<?>) rawList)) {
                        if (l == null) continue;
                        Object target = listenerTargetM.invoke(l);
                        if (target != null) {
                            activeBusClasses.add(target.getClass().getName());
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }

        if (activeBusClasses.isEmpty()) {
            return;
        }

        try {
            Class<?> loaderCls = Class.forName("net.minecraftforge.fml.common.Loader");
            Object loaderInst = loaderCls.getMethod("instance").invoke(null);
            Object modListObj = loaderInst != null ? loaderCls.getMethod("getModList").invoke(loaderInst) : null;
            if (modListObj instanceof Collection<?>) {
                for (Object mc : (Collection<?>) modListObj) {
                    if (mc == null) continue;
                    String modId = safeStr(mc.getClass().getMethod("getModId").invoke(mc));
                    String modName = safeStr(mc.getClass().getMethod("getName").invoke(mc));
                    if (modId.isEmpty()) continue;
                    String idLow = modId.toLowerCase(Locale.ROOT);
                    if ("mcp".equals(idLow) || "fml".equals(idLow) || "forge".equals(idLow)
                            || "minecraft".equals(idLow) || "replayplus".equals(idLow)
                            || "oneconfig".equals(idLow) || "forgecompat".equals(idLow)
                            || "customloadingmod".equals(idLow) || "mellow".equals(idLow)
                            || "lusmetics".equals(idLow) || "blockhighlight".equals(idLow)
                            || "betternightvision".equals(idLow)) {
                        continue;
                    }
                    String pkgPrefix = null;
                    try {
                        Object modObj = mc.getClass().getMethod("getMod").invoke(mc);
                        if (modObj != null) {
                            pkgPrefix = extractRootPackage(modObj.getClass().getName());
                        }
                    } catch (Throwable ignored) {}
                    if ((pkgPrefix == null || pkgPrefix.isEmpty())) {
                        try {
                            Object ownedObj = mc.getClass().getMethod("getOwnedPackages").invoke(mc);
                            if (ownedObj instanceof Collection<?>) {
                                for (Object p : (Collection<?>) ownedObj) {
                                    if (p != null && !p.toString().isEmpty()) {
                                        pkgPrefix = extractRootPackage(p.toString() + ".X");
                                        if (pkgPrefix != null) break;
                                    }
                                }
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (pkgPrefix == null || pkgPrefix.isEmpty() || startsWithAnyPrefix(pkgPrefix, claimedPrefixes)) {
                        continue;
                    }
                    if (!hasAnyClassWithPrefix(activeBusClasses, pkgPrefix)) {
                        continue;
                    }
                    String key = "forge:" + idLow;
                    String label = !modName.isEmpty() ? modName : modId;
                    if (!discoveredMods.containsKey(key)) {
                        discoveredMods.put(key, new ModEntry(key, label));
                    }
                    forgeModPackages.put(key, pkgPrefix);
                    claimedPrefixes.add(pkgPrefix);
                }
            }
        } catch (Throwable ignored) {}

        // Fallback: surface remaining active Forge EVENT_BUS listener packages not covered by ModContainer metadata
        for (String clsName : activeBusClasses) {
            if (startsWithAnyPrefix(clsName, claimedPrefixes)) {
                continue;
            }
            String root = extractRootPackage(clsName);
            if (root == null || root.isEmpty() || startsWithAnyPrefix(root, claimedPrefixes)) {
                continue;
            }
            claimedPrefixes.add(root);
            String rawId = root.endsWith(".") ? root.substring(0, root.length() - 1) : root;
            String key = "bus:" + rawId;
            if (!discoveredMods.containsKey(key)) {
                String label = Character.toUpperCase(rawId.charAt(0)) + rawId.substring(1);
                discoveredMods.put(key, new ModEntry(key, label));
                forgeModPackages.put(key, root);
            }
        }
    }

    private static boolean startsWithAnyPrefix(String target, Collection<String> prefixes) {
        for (String p : prefixes) {
            if (target.startsWith(p)) return true;
        }
        return false;
    }

    private static boolean hasAnyClassWithPrefix(Collection<String> classes, String prefix) {
        for (String c : classes) {
            if (c.startsWith(prefix)) return true;
        }
        return false;
    }

    private static String extractRootPackage(String className) {
        if (className == null || className.isEmpty()) return null;
        String[] parts = className.split("\\.");
        if (parts.length <= 1) return null;
        if (("com".equals(parts[0]) || "net".equals(parts[0]) || "org".equals(parts[0]) || "dev".equals(parts[0])
                || "io".equals(parts[0]) || "me".equals(parts[0])) && parts.length >= 4) {
            return parts[0] + "." + parts[1] + "." + parts[2] + ".";
        }
        return parts[0] + ".";
    }

    private static void discoverOneConfigNonHudMods() {
        if (ocActiveM == null || ocTreesM == null) return;
        try {
            Object cm = ocActiveM.invoke(null);
            Object rawTrees = cm != null ? ocTreesM.invoke(cm) : null;
            if (!(rawTrees instanceof Collection<?>)) return;

            Set<String> hudKeys = new HashSet<>();
            for (OneClientHudBridge.HudEntry he : OneClientHudBridge.listAllHuds()) {
                if (he.key != null) hudKeys.add(he.key.toLowerCase(Locale.ROOT));
            }

            List<ModEntry> dynamic = new ArrayList<>();
            for (Object tree : (Collection<?>) rawTrees) {
                if (tree == null) continue;
                String id = safeStr(ocTreeGetIdM.invoke(tree));
                String title = safeStr(ocTreeGetTitleM.invoke(tree));
                if (id.isEmpty()) continue;
                String idLower = id.toLowerCase(Locale.ROOT);
                if (idLower.contains("replayplus") || idLower.contains("oneconfig")
                        || hudKeys.contains(idLower)
                        || idLower.startsWith("vanillahud-")
                        || idLower.startsWith("evergreenhud-")
                        || idLower.startsWith("legacyhuds-")
                        || "mellow.json".equals(idLower)
                        || "customloadingmod.json".equals(idLower)
                        || "betternightvision.json".equals(idLower)) {
                    continue;
                }

                Object enabledProp = null;
                try {
                    enabledProp = ocTreeGetPropM.invoke(tree, "enabled");
                } catch (Throwable ignored) {}
                if (enabledProp == null) {
                    continue;
                }
                Object curVal = ocPropGetM.invoke(enabledProp);
                if (!(curVal instanceof Boolean)) {
                    continue;
                }

                String key = "oc:" + id;
                treeIdToModKey.put(id, key);
                if (!discoveredMods.containsKey(key)) {
                    String label = title.isEmpty() ? stripExt(id) : title;
                    dynamic.add(new ModEntry(key, label));
                }
            }
            dynamic.sort(Comparator.comparing(e -> e.displayName, String.CASE_INSENSITIVE_ORDER));
            for (ModEntry e : dynamic) {
                discoveredMods.put(e.id, e);
            }
        } catch (Throwable ignored) {}
    }

    private static String stripExt(String id) {
        int dot = id.lastIndexOf('.');
        return dot > 0 ? id.substring(0, dot) : id;
    }

    private static String safeStr(Object o) {
        return o == null ? "" : o.toString().trim();
    }

    public static synchronized void backupUserStates() {
        ensureHandles();
        if (!discoveryDone) {
            listAllExternalMods();
        }
        if (playbackBackedUp) return;
        playbackBackedUp = true;

        if (melonCfgCls != null) {
            try {
                bkMelonTeamMarker = melonTeamMarkerF.getBoolean(null);
                bkMelonLightPoint = melonLightPointF.getBoolean(null);
                bkMelonEnchantHud = melonEnchantHudF.getBoolean(null);
                bkMelonLeftHand = melonLeftHandF.getBoolean(null);
            } catch (Throwable ignored) {}
        }

        if (lusmeticsCfgCls != null) {
            try {
                Object cfg = lusmeticsGetM.invoke(null);
                if (cfg != null) {
                    Object rawMap = lusmeticsVisMapF.get(cfg);
                    if (rawMap instanceof Map<?, ?>) {
                        bkLusmeticsVis = new LinkedHashMap<>();
                        for (Map.Entry<?, ?> en : ((Map<?, ?>) rawMap).entrySet()) {
                            if (en.getKey() != null && en.getValue() != null) {
                                bkLusmeticsVis.put(en.getKey().toString(), en.getValue().toString());
                            }
                        }
                    }
                    Method mGetEmote = lusmeticsCfgCls.getMethod("getEmoteVisibility");
                    bkLusmeticsEmoteVis = mGetEmote.invoke(cfg);
                }
            } catch (Throwable ignored) {}
        }

        if (bhCfgCls != null) {
            try {
                Object inst = bhActiveF.get(null);
                if (inst != null) {
                    bkBhEnableRender = bhEnableRenderF.getBoolean(inst);
                }
            } catch (Throwable ignored) {}
        }

        if (bnvCfgCls != null) {
            try {
                bkBnvDisable = bnvDisableF.getBoolean(null);
                bkBnvCleaner = bnvCleanerF.getBoolean(null);
            } catch (Throwable ignored) {}
        }

        bkMellowTabStats = bkMellowTags = bkMellowPrintStats = bkMellowStars = bkMellowNick = null;
        if (mellowCfgCls != null) {
            Object mellowTree = findTreeById("mellow.json");
            if (mellowTree != null) {
                bkMellowTabStats = readTreeBool(mellowTree, "tabStats");
                bkMellowTags = readTreeBool(mellowTree, "tags");
                bkMellowPrintStats = readTreeBool(mellowTree, "printStats");
                bkMellowStars = readTreeBool(mellowTree, "showStarsWithBrackets");
                bkMellowNick = readTreeBool(mellowTree, "showNickWithBrackets");
            }
        }

        bkTreeEnabled.clear();
        for (String treeId : treeIdToModKey.keySet()) {
            Object tree = findTreeById(treeId);
            Boolean b = readTreeBool(tree, "enabled");
            if (b != null) {
                bkTreeEnabled.put(treeId, b);
            }
        }
        persistBackupSnapshot(getBackupFile());
    }

    public static synchronized void applyPlaybackFilters(RenderFilterManager rf) {
        if (rf == null) return;
        ensureHandles();
        if (!playbackBackedUp) {
            backupUserStates();
        }

        boolean melonOn = rf.isModGroupEnabled(MOD_MELON_LOADER);
        if (melonCfgCls != null) {
            try {
                if (bkMelonTeamMarker != null) melonTeamMarkerF.setBoolean(null, melonOn && bkMelonTeamMarker);
                if (bkMelonLightPoint != null) melonLightPointF.setBoolean(null, melonOn && bkMelonLightPoint);
                if (bkMelonEnchantHud != null) melonEnchantHudF.setBoolean(null, melonOn && bkMelonEnchantHud);
                if (bkMelonLeftHand != null) melonLeftHandF.setBoolean(null, melonOn && bkMelonLeftHand);
                if (!melonOn && melonActiveEmotesF != null) {
                    Object m = melonActiveEmotesF.get(null);
                    if (m instanceof Map<?, ?>) ((Map<?, ?>) m).clear();
                }
            } catch (Throwable ignored) {}
        }
        setForgeListenersMuted(MOD_MELON_LOADER, "com.example.loadingmod.", !melonOn);

        boolean lusmeticsOn = rf.isModGroupEnabled(MOD_LUSMETICS);
        applyLusmeticsEnabled(lusmeticsOn);
        setForgeListenersMuted(MOD_LUSMETICS, "com.example.lunarforge.", !lusmeticsOn);

        boolean mellowOn = rf.isModGroupEnabled(MOD_MELLOW);
        if (mellowCfgCls != null) {
            Object mellowTree = findTreeById("mellow.json");
            if (mellowTree != null) {
                writeTreeBoolSilently(mellowTree, "tabStats", mellowOn ? bkMellowTabStats : Boolean.FALSE);
                writeTreeBoolSilently(mellowTree, "tags", mellowOn ? bkMellowTags : Boolean.FALSE);
                writeTreeBoolSilently(mellowTree, "printStats", mellowOn ? bkMellowPrintStats : Boolean.FALSE);
                writeTreeBoolSilently(mellowTree, "showStarsWithBrackets", mellowOn ? bkMellowStars : Boolean.FALSE);
                writeTreeBoolSilently(mellowTree, "showNickWithBrackets", mellowOn ? bkMellowNick : Boolean.FALSE);
            }
        }
        setForgeListenersMuted(MOD_MELLOW, "com.roxiun.mellow.", !mellowOn);

        boolean bhOn = rf.isModGroupEnabled(MOD_BLOCK_HIGHLIGHT);
        if (bhCfgCls != null && bkBhEnableRender != null) {
            try {
                Object inst = bhActiveF.get(null);
                if (inst != null) {
                    bhEnableRenderF.setBoolean(inst, bhOn && bkBhEnableRender);
                }
            } catch (Throwable ignored) {}
        }
        setForgeListenersMuted(MOD_BLOCK_HIGHLIGHT, "tektonikal.customblockhighlight.", !bhOn);

        boolean bnvOn = rf.isModGroupEnabled(MOD_BETTER_NIGHT_VISION);
        if (bnvCfgCls != null) {
            try {
                if (bkBnvDisable != null) bnvDisableF.setBoolean(null, bnvOn && bkBnvDisable);
                if (bkBnvCleaner != null) bnvCleanerF.setBoolean(null, bnvOn && bkBnvCleaner);
            } catch (Throwable ignored) {}
        }

        for (Map.Entry<String, String> en : treeIdToModKey.entrySet()) {
            String treeId = en.getKey();
            String modKey = en.getValue();
            Boolean orig = bkTreeEnabled.get(treeId);
            if (orig == null) continue;
            Object tree = findTreeById(treeId);
            boolean groupOn = rf.isModGroupEnabled(modKey);
            writeTreeBoolSilently(tree, "enabled", groupOn && orig);
        }

        for (Map.Entry<String, String> en : forgeModPackages.entrySet()) {
            String modKey = en.getKey();
            String pkgPrefix = en.getValue();
            boolean groupOn = rf.isModGroupEnabled(modKey);
            setForgeListenersMuted(modKey, pkgPrefix, !groupOn);
        }
    }

    public static synchronized void restoreAll() {
        restoreAllInternal(true);
    }

    private static void restoreAllInternal(boolean deleteBackup) {
        if (!playbackBackedUp) return;
        playbackBackedUp = false;

        if (melonCfgCls != null) {
            try {
                if (bkMelonTeamMarker != null) melonTeamMarkerF.setBoolean(null, bkMelonTeamMarker);
                if (bkMelonLightPoint != null) melonLightPointF.setBoolean(null, bkMelonLightPoint);
                if (bkMelonEnchantHud != null) melonEnchantHudF.setBoolean(null, bkMelonEnchantHud);
                if (bkMelonLeftHand != null) melonLeftHandF.setBoolean(null, bkMelonLeftHand);
            } catch (Throwable ignored) {}
        }
        bkMelonTeamMarker = bkMelonLightPoint = bkMelonEnchantHud = bkMelonLeftHand = null;

        applyLusmeticsEnabled(true);
        bkLusmeticsVis = null;
        bkLusmeticsEmoteVis = null;

        if (mellowCfgCls != null) {
            Object mellowTree = findTreeById("mellow.json");
            if (mellowTree != null) {
                writeTreeBoolSilently(mellowTree, "tabStats", bkMellowTabStats);
                writeTreeBoolSilently(mellowTree, "tags", bkMellowTags);
                writeTreeBoolSilently(mellowTree, "printStats", bkMellowPrintStats);
                writeTreeBoolSilently(mellowTree, "showStarsWithBrackets", bkMellowStars);
                writeTreeBoolSilently(mellowTree, "showNickWithBrackets", bkMellowNick);
            }
        }
        bkMellowTabStats = bkMellowTags = bkMellowPrintStats = bkMellowStars = bkMellowNick = null;

        if (bhCfgCls != null && bkBhEnableRender != null) {
            try {
                Object inst = bhActiveF.get(null);
                if (inst != null) {
                    bhEnableRenderF.setBoolean(inst, bkBhEnableRender);
                }
            } catch (Throwable ignored) {}
        }
        bkBhEnableRender = null;

        if (bnvCfgCls != null) {
            try {
                if (bkBnvDisable != null) bnvDisableF.setBoolean(null, bkBnvDisable);
                if (bkBnvCleaner != null) bnvCleanerF.setBoolean(null, bkBnvCleaner);
            } catch (Throwable ignored) {}
        }
        bkBnvDisable = bkBnvCleaner = null;

        for (Map.Entry<String, Boolean> en : bkTreeEnabled.entrySet()) {
            Object tree = findTreeById(en.getKey());
            writeTreeBoolSilently(tree, "enabled", en.getValue());
        }
        bkTreeEnabled.clear();

        // Restore any temporarily muted Forge EventBus listeners
        for (String group : new ArrayList<>(mutedBusTargets.keySet())) {
            setForgeListenersMuted(group, null, false);
        }
        mutedBusTargets.clear();
        if (deleteBackup) {
            deleteBackupSnapshot(getBackupFile());
        }
    }

    @SuppressWarnings("unchecked")
    private static void applyLusmeticsEnabled(boolean enabled) {
        if (lusmeticsCfgCls == null) return;
        try {
            Object cfg = lusmeticsGetM.invoke(null);
            if (cfg == null) return;
            if (!enabled) {
                Object[] types = cosmeticTypeCls.getEnumConstants();
                if (types != null) {
                    for (Object ct : types) {
                        lusmeticsSetVisM.invoke(cfg, ct, cosmeticVisNone);
                    }
                }
                lusmeticsSetEmoteVisM.invoke(cfg, cosmeticVisNone);
            } else {
                if (bkLusmeticsVis != null) {
                    Object rawMap = lusmeticsVisMapF.get(cfg);
                    if (rawMap instanceof Map<?, ?>) {
                        Map<String, String> map = (Map<String, String>) rawMap;
                        map.clear();
                        map.putAll(bkLusmeticsVis);
                    }
                }
                if (bkLusmeticsEmoteVis != null) {
                    lusmeticsSetEmoteVisM.invoke(cfg, bkLusmeticsEmoteVis);
                }
            }
            lusmeticsVisRevF.setInt(cfg, lusmeticsVisRevF.getInt(cfg) + 1);
        } catch (Throwable ignored) {}
    }

    private static void setForgeListenersMuted(String groupKey, String packagePrefix, boolean mute) {
        if (forgeBusInstance == null || busListenersF == null || listenerTargetM == null) return;
        if (mute) {
            if (packagePrefix == null || mutedBusTargets.containsKey(groupKey)) return;
            try {
                Object rawList = busListenersF.get(forgeBusInstance);
                if (!(rawList instanceof List<?>)) return;
                Set<Object> targetsToMute = new LinkedHashSet<>();
                for (Object l : new ArrayList<>((List<?>) rawList)) {
                    if (l == null) continue;
                    Object target = listenerTargetM.invoke(l);
                    if (target == null) continue;
                    String pkg = target.getClass().getName();
                    if (pkg.startsWith(packagePrefix) && !pkg.contains("ReplayPlus")) {
                        targetsToMute.add(target);
                    }
                }
                if (!targetsToMute.isEmpty()) {
                    List<Object> stored = new ArrayList<>(targetsToMute);
                    for (Object t : stored) {
                        try { busUnregisterM.invoke(forgeBusInstance, t); } catch (Throwable ignored) {}
                    }
                    mutedBusTargets.put(groupKey, stored);
                }
            } catch (Throwable ignored) {}
        } else {
            List<Object> stored = mutedBusTargets.remove(groupKey);
            if (stored != null) {
                for (Object t : stored) {
                    try { busRegisterM.invoke(forgeBusInstance, t); } catch (Throwable ignored) {}
                }
            }
        }
    }

    private static Object findTreeById(String treeId) {
        if (ocActiveM == null || ocTreesM == null || treeId == null) return null;
        try {
            Object cm = ocActiveM.invoke(null);
            Object raw = cm != null ? ocTreesM.invoke(cm) : null;
            if (!(raw instanceof Collection<?>)) return null;
            for (Object t : (Collection<?>) raw) {
                if (t != null && treeId.equalsIgnoreCase(safeStr(ocTreeGetIdM.invoke(t)))) {
                    return t;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Boolean readTreeBool(Object tree, String propKey) {
        if (tree == null || ocTreeGetPropM == null) return null;
        try {
            Object prop = ocTreeGetPropM.invoke(tree, propKey);
            if (prop == null) return null;
            Object v = ocPropGetM.invoke(prop);
            return (v instanceof Boolean) ? (Boolean) v : null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void writeTreeBoolSilently(Object tree, String propKey, Boolean val) {
        if (tree == null || val == null || ocTreeGetPropM == null || ocPropSetSilentlyM == null) return;
        try {
            Object prop = ocTreeGetPropM.invoke(tree, propKey);
            if (prop != null) {
                ocPropSetSilentlyM.invoke(prop, val);
            }
        } catch (Throwable ignored) {}
    }

    private static final Gson BACKUP_GSON = new GsonBuilder().setPrettyPrinting().create();

    static final class BackupSnapshot {
        Boolean melonTeamMarker;
        Boolean melonLightPoint;
        Boolean melonEnchantHud;
        Boolean melonLeftHand;
        Map<String, String> lusmeticsVis;
        String lusmeticsEmoteVisName;
        Boolean bhEnableRender;
        Boolean bnvDisable;
        Boolean bnvCleaner;
        Boolean mellowTabStats;
        Boolean mellowTags;
        Boolean mellowPrintStats;
        Boolean mellowStars;
        Boolean mellowNick;
        Map<String, Boolean> treeEnabled;
    }

    public static Path getBackupFile() {
        return ReplayStorage.getReplayDir().resolve(".external_mod_backup.json");
    }

    public static synchronized void restorePendingBackupOnStartup() {
        if (playbackBackedUp || ReplayPlayer.isPlayingReplay()) return;
        Path file = getBackupFile();
        if (!Files.exists(file)) return;
        ensureHandles();
        if (!discoveryDone) {
            listAllExternalMods();
        }
        boolean fullyRestored = restoreSnapshotFromDisk(file);
        if (fullyRestored) {
            deleteBackupSnapshot(file);
        }
    }

    static synchronized boolean persistBackupSnapshot(Path file) {
        if (file == null) return false;
        BackupSnapshot snap = new BackupSnapshot();
        snap.melonTeamMarker = bkMelonTeamMarker;
        snap.melonLightPoint = bkMelonLightPoint;
        snap.melonEnchantHud = bkMelonEnchantHud;
        snap.melonLeftHand = bkMelonLeftHand;
        snap.lusmeticsVis = bkLusmeticsVis != null ? new LinkedHashMap<>(bkLusmeticsVis) : null;
        snap.lusmeticsEmoteVisName = bkLusmeticsEmoteVis != null ? bkLusmeticsEmoteVis.toString() : null;
        snap.bhEnableRender = bkBhEnableRender;
        snap.bnvDisable = bkBnvDisable;
        snap.bnvCleaner = bkBnvCleaner;
        snap.mellowTabStats = bkMellowTabStats;
        snap.mellowTags = bkMellowTags;
        snap.mellowPrintStats = bkMellowPrintStats;
        snap.mellowStars = bkMellowStars;
        snap.mellowNick = bkMellowNick;
        snap.treeEnabled = !bkTreeEnabled.isEmpty() ? new LinkedHashMap<>(bkTreeEnabled) : null;
        Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
        try {
            if (file.getParent() != null) {
                Files.createDirectories(file.getParent());
            }
            Files.write(tmp, BACKUP_GSON.toJson(snap).getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Throwable ignored) {
            try { Files.deleteIfExists(tmp); } catch (Throwable ignored2) {}
            return false;
        }
    }

    static synchronized boolean restoreSnapshotFromDisk(Path file) {
        if (file == null || !Files.exists(file)) return true;
        BackupSnapshot snap;
        try {
            String json = new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
            snap = BACKUP_GSON.fromJson(json, BackupSnapshot.class);
        } catch (Throwable t) {
            return true; // Corrupt backup file; delete so it doesn't stick forever
        }
        if (snap == null) return true;

        bkMelonTeamMarker = snap.melonTeamMarker;
        bkMelonLightPoint = snap.melonLightPoint;
        bkMelonEnchantHud = snap.melonEnchantHud;
        bkMelonLeftHand = snap.melonLeftHand;
        bkLusmeticsVis = snap.lusmeticsVis != null ? new LinkedHashMap<>(snap.lusmeticsVis) : null;
        bkLusmeticsEmoteVis = resolveLusmeticsEmoteEnum(snap.lusmeticsEmoteVisName);
        bkBhEnableRender = snap.bhEnableRender;
        bkBnvDisable = snap.bnvDisable;
        bkBnvCleaner = snap.bnvCleaner;
        bkMellowTabStats = snap.mellowTabStats;
        bkMellowTags = snap.mellowTags;
        bkMellowPrintStats = snap.mellowPrintStats;
        bkMellowStars = snap.mellowStars;
        bkMellowNick = snap.mellowNick;
        bkTreeEnabled.clear();
        if (snap.treeEnabled != null) {
            bkTreeEnabled.putAll(snap.treeEnabled);
        }

        boolean needOneConfigTrees = (snap.treeEnabled != null && !snap.treeEnabled.isEmpty())
                || (mellowCfgCls != null && (snap.mellowTabStats != null || snap.mellowTags != null
                || snap.mellowPrintStats != null || snap.mellowStars != null || snap.mellowNick != null));
        boolean treesReady = !needOneConfigTrees || hasAnyOneConfigTrees();

        playbackBackedUp = true;
        restoreAllInternal(false);
        return treesReady;
    }

    private static boolean hasAnyOneConfigTrees() {
        if (ocActiveM == null || ocTreesM == null) return false;
        try {
            Object cm = ocActiveM.invoke(null);
            Object raw = cm != null ? ocTreesM.invoke(cm) : null;
            return (raw instanceof Collection<?>) && !((Collection<?>) raw).isEmpty();
        } catch (Throwable ignored) {
            return false;
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Object resolveLusmeticsEmoteEnum(String name) {
        if (name == null || name.isEmpty() || lusmeticsCfgCls == null) return null;
        try {
            Method mGetEmote = lusmeticsCfgCls.getMethod("getEmoteVisibility");
            Class<?> retType = mGetEmote.getReturnType();
            if (retType.isEnum()) {
                return Enum.valueOf((Class<? extends Enum>) retType, name);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    static void deleteBackupSnapshot(Path file) {
        if (file == null) return;
        try {
            Files.deleteIfExists(file);
        } catch (Throwable ignored) {}
    }
}
