package net.replayplus.detect;

import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_34399650; // WorldClient
import net.minecraft.unmapped.C_73166169; // Scoreboard
import net.replayplus.ReplayPlusMod;
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;

import java.lang.reflect.Method;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Unified match lifecycle detector referencing HyBedWars/HyInfo (HypixelModAPI),
 * HyChatter (AutoGL/AutoGG start/end rules), and Hypixel scoreboard heuristics.
 */
public final class MatchLifecycleDetector {
    public enum Phase {
        IDLE,
        LOBBY,
        ARENA_PREGAME,
        IN_GAME,
        ENDING
    }

    private static final Pattern END_CHAT_PATTERN = Pattern.compile(
            "(?i).*(Reward Summary|1st Killer|1st Place|Winning Team|Winner\\(s\\):|- Winner\\(s\\) -|"
                    + "Damage Dealt|Overall Stats|Victory!|VICTORY!|GAME OVER!|DEFEAT!|"
                    + "won the game!|Won the round|You won!|獎勵總結|遊戲結束|獲勝者|勝利!).*"
    );

    private static final Pattern START_CHAT_PATTERN = Pattern.compile(
            "(?i)^\\s*(?:The game starts in 1 second!|The game has started!|"
                    + "Protect your bed and destroy the enemy beds!|"
                    + "Opponent:|Opponents:|Eliminate your opponents!|"
                    + "Match has started!|Round 1|遊戲開始!|保護你的床).*$"
    );

    private static final Pattern END_TITLE_PATTERN = Pattern.compile(
            "(?i).*(VICTORY|GAME OVER|DEFEAT|YOU WIN|MATCH COMPLETE|遊戲結束|勝利).*"
    );

    private static volatile Phase currentPhase = Phase.IDLE;
    private static volatile String detectedGameType = "";
    private static volatile String detectedMode = "";
    private static volatile String detectedMap = "";
    private static volatile String detectedOutcome = "";
    private static volatile long endingDeadlineMs = -1L;
    private static volatile int tickCounter = 0;
    private static volatile boolean modApiHooked = false;
    private static volatile Boolean modApiInLobby = null;
    private static volatile String modApiServerType = "";
    private static volatile String modApiMode = "";
    private static volatile String modApiMap = "";
    private static volatile boolean postGameLockout = false;
    private static volatile long modApiUpdatedAtNs = 0L;

    private MatchLifecycleDetector() {}

    public static Phase getPhase() {
        return currentPhase;
    }

    public static String getDetectedGameType() {
        return detectedGameType;
    }

    public static String getDetectedMode() {
        return detectedMode;
    }

    public static String getDetectedMap() {
        return detectedMap;
    }

    public static String getDetectedOutcome() {
        return detectedOutcome;
    }

    public static void ensureHypixelModApiHook() {
        if (modApiHooked) return;
        modApiHooked = true;
        try {
            Class<?> apiCls = Class.forName("net.hypixel.modapi.HypixelModAPI");
            Object api = apiCls.getMethod("getInstance").invoke(null);
            Class<?> locCls = Class.forName("net.hypixel.modapi.packet.impl.clientbound.event.ClientboundLocationPacket");
            Class<?> handlerIface = Class.forName("net.hypixel.modapi.handler.ClientboundPacketHandler");
            Object proxy = java.lang.reflect.Proxy.newProxyInstance(
                    MatchLifecycleDetector.class.getClassLoader(),
                    new Class<?>[]{handlerIface},
                    (obj, method, args) -> {
                        if ("handle".equals(method.getName()) && args != null && args.length == 1 && args[0] != null) {
                            onHypixelLocationPacket(args[0]);
                        }
                        return null;
                    }
            );
            apiCls.getMethod("createHandler", Class.class, handlerIface).invoke(api, locCls, proxy);
            apiCls.getMethod("subscribeToEventPacket", Class.class).invoke(api, locCls);
        } catch (Throwable ignored) {
            // HypixelModAPI optional; scoreboard + chat detection remain active.
        }
    }

    @SuppressWarnings("unchecked")
    private static void onHypixelLocationPacket(Object packet) {
        try {
            Object lobbyOpt = packet.getClass().getMethod("getLobbyName").invoke(packet);
            Object typeOpt = packet.getClass().getMethod("getServerType").invoke(packet);
            Object modeOpt = packet.getClass().getMethod("getMode").invoke(packet);
            Object mapOpt = packet.getClass().getMethod("getMap").invoke(packet);
            boolean hasLobby = lobbyOpt instanceof java.util.Optional && ((java.util.Optional<?>) lobbyOpt).isPresent();
            modApiInLobby = hasLobby;
            modApiUpdatedAtNs = System.nanoTime();
            if (typeOpt instanceof java.util.Optional && ((java.util.Optional<?>) typeOpt).isPresent()) {
                Object st = ((java.util.Optional<?>) typeOpt).get();
                modApiServerType = String.valueOf(st);
            } else {
                modApiServerType = "";
            }
            if (modeOpt instanceof java.util.Optional && ((java.util.Optional<?>) modeOpt).isPresent()) {
                modApiMode = String.valueOf(((java.util.Optional<?>) modeOpt).get());
            } else {
                modApiMode = "";
            }
            if (mapOpt instanceof java.util.Optional && ((java.util.Optional<?>) mapOpt).isPresent()) {
                modApiMap = String.valueOf(((java.util.Optional<?>) mapOpt).get());
            } else {
                modApiMap = "";
            }
        } catch (Throwable ignored) {}
    }

    private static void pollExternalHypixelMods() {
        // Fallback reflection against HyBedWars / HyInfo cached fields when present
        try {
            Class<?> hyBw = Class.forName("tomeko.hybedwars.location.HypixelPackets");
            Object inst = hyBw.getField("INSTANCE").get(null);
            boolean inGame = (Boolean) hyBw.getMethod("getInGame").invoke(inst);
            boolean inLobby = (Boolean) hyBw.getMethod("getInLobby").invoke(inst);
            boolean inBw = (Boolean) hyBw.getMethod("getInBedwars").invoke(inst);
            Object mapObj = hyBw.getMethod("getCurrentMapName").invoke(inst);
            Object modeObj = hyBw.getMethod("getCurrentMode").invoke(inst);
            if (inLobby) modApiInLobby = Boolean.TRUE;
            else if (inGame) modApiInLobby = Boolean.FALSE;
            if (inBw) detectedGameType = "Bed Wars";
            if (mapObj != null && !mapObj.toString().isEmpty()) detectedMap = mapObj.toString();
            if (modeObj != null && !modeObj.toString().isEmpty()) detectedMode = modeObj.toString();
        } catch (Throwable ignored) {}
    }

    public static void onWorldLoad(C_34399650 newWorld) {
        if (ReplayPlayer.isPlayingReplay()) {
            return;
        }
        if (newWorld == null) {
            finalizeOrDiscardOnLeave();
            Minecraft mc = Minecraft.m_20213497();
            if (mc == null || mc.m_55181026() == null) {
                ReplayRecorder.clearCachedJoinPacket();
            }
            modApiInLobby = null;
            modApiServerType = "";
            modApiMode = "";
            modApiMap = "";
            return;
        }
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        if (!cfg.enabled) return;

        // If a previous match was in progress or ending, finalize cleanly before entering new world
        if (currentPhase == Phase.IN_GAME || currentPhase == Phase.ENDING) {
            finalizeActiveMatch();
        } else if (currentPhase == Phase.ARENA_PREGAME && ReplayRecorder.isBufferingOrRecording()) {
            ReplayRecorder.discardCurrent();
        }

        postGameLockout = false;
        detectedGameType = "";
        detectedMode = "";
        detectedMap = "";
        detectedOutcome = "";
        endingDeadlineMs = -1L;
        if ((System.nanoTime() - modApiUpdatedAtNs) > 1_500_000_000L) {
            modApiInLobby = null;
            modApiServerType = "";
            modApiMode = "";
            modApiMap = "";
        }

        if (cfg.autoRecordMatches) {
            // Start silent instance buffer right at world entry so arena chunks/teams/players are never lost
            currentPhase = Phase.ARENA_PREGAME;
            ReplayRecorder.beginArenaBuffer(resolveServerIp());
        } else {
            currentPhase = Phase.IDLE;
        }
    }

    public static void onClientTick() {
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null || ReplayPlayer.isPlayingReplay()) {
            return;
        }
        if (mc.f_26407825 == null) {
            if (currentPhase != Phase.IDLE) {
                finalizeOrDiscardOnLeave();
            }
            return;
        }

        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        if (!cfg.enabled) {
            if (ReplayRecorder.isBufferingOrRecording()) {
                ReplayRecorder.discardCurrent();
            }
            currentPhase = Phase.IDLE;
            return;
        }

        if (currentPhase == Phase.ENDING && endingDeadlineMs > 0 && System.currentTimeMillis() >= endingDeadlineMs) {
            finalizeActiveMatch();
            return;
        }

        if (!cfg.autoRecordMatches) {
            return;
        }

        tickCounter++;
        if ((tickCounter % 10) != 0) {
            return;
        }
        pollExternalHypixelMods();
        evaluateScoreboardAndModApi(mc);
    }

    private static void evaluateScoreboardAndModApi(Minecraft mc) {
        C_34399650 world = mc.f_26407825;
        if (world == null) return;
        C_73166169 sb = world.m_63054104();
        String title = ScoreboardHelper.extractTitle(sb);
        List<String> lines = ScoreboardHelper.extractSidebarLines(sb);

        if (!modApiServerType.isEmpty()) detectedGameType = modApiServerType;
        else if (!title.isEmpty() && !ScoreboardHelper.looksLikeLobby(title, lines)) detectedGameType = title;
        if (!modApiMode.isEmpty()) detectedMode = modApiMode;
        if (!modApiMap.isEmpty()) detectedMap = modApiMap;

        // Extract Map from scoreboard if ModAPI didn't populate
        for (String l : lines) {
            if (l.startsWith("Map:")) {
                detectedMap = l.substring(4).trim();
            } else if (l.startsWith("Mode:")) {
                detectedMode = l.substring(5).trim();
            }
        }

        boolean isLobby = Boolean.TRUE.equals(modApiInLobby) || ScoreboardHelper.looksLikeLobby(title, lines);
        if (title.toUpperCase(Locale.ROOT).contains("REPLAY") || title.toUpperCase(Locale.ROOT).contains("PRACTICE")) {
            isLobby = true;
        }

        if (isLobby) {
            if (currentPhase == Phase.IN_GAME || currentPhase == Phase.ENDING) {
                finalizeActiveMatch();
            } else if (currentPhase == Phase.ARENA_PREGAME) {
                ReplayRecorder.discardCurrent();
            }
            postGameLockout = false;
            currentPhase = Phase.LOBBY;
            return;
        }

        boolean hasWaiting = false;
        boolean hasActiveIndicator = false;
        for (String line : lines) {
            if (line.equals("Waiting...") || line.startsWith("Starting in") || line.startsWith("Players:")) {
                hasWaiting = true;
            }
            if (line.startsWith("R Red:") || line.startsWith("B Blue:")
                    || line.contains("Time Left:") || line.contains("Opponent:")
                    || line.startsWith("Kills:") || line.contains("Next Event:")
                    || line.contains("Players left:") || line.contains("Innocents Left:")
                    || line.contains("Goals:")) {
                hasActiveIndicator = true;
            }
        }

        if (hasWaiting) {
            // New pre-game queue in the same world clears previous match lockout
            postGameLockout = false;
        }
        if (postGameLockout) {
            return;
        }

        if (currentPhase == Phase.LOBBY || currentPhase == Phase.IDLE) {
            // Transitioned out of lobby (e.g. without full world unload)
            currentPhase = Phase.ARENA_PREGAME;
            if (!ReplayRecorder.isBufferingOrRecording()) {
                ReplayRecorder.beginArenaBuffer(resolveServerIp());
            }
        }

        if (currentPhase == Phase.ARENA_PREGAME && (hasActiveIndicator || (!hasWaiting && !lines.isEmpty() && Boolean.FALSE.equals(modApiInLobby)))) {
            if (hasActiveIndicator) {
                promoteToInGame();
            }
        } else if (currentPhase == Phase.IN_GAME && !detectedGameType.isEmpty()
                && !ReplayPlusConfig.INSTANCE.isGameTypeEnabled(detectedGameType)) {
            ReplayRecorder.discardCurrent();
            currentPhase = Phase.IDLE;
            postGameLockout = true;
        }
    }

    public static void onChatMessage(String unformattedText) {
        if (ReplayPlayer.isPlayingReplay() || unformattedText == null || unformattedText.isEmpty()) {
            return;
        }
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        if (!cfg.enabled || !cfg.autoRecordMatches) {
            return;
        }
        String trimmed = ScoreboardHelper.stripColor(unformattedText);
        if (trimmed.isEmpty()) return;

        // Ignore player chat lines with ':' unless known system header
        boolean looksLikePlayerChat = trimmed.contains(":") && !trimmed.startsWith("Opponent") && !trimmed.startsWith("Winner");

        if (!postGameLockout
                && (currentPhase == Phase.ARENA_PREGAME || currentPhase == Phase.LOBBY)
                && !looksLikePlayerChat
                && START_CHAT_PATTERN.matcher(trimmed).matches()) {
            if (!ReplayRecorder.isBufferingOrRecording()) {
                ReplayRecorder.beginArenaBuffer(resolveServerIp());
            }
            promoteToInGame();
            return;
        }

        if (currentPhase == Phase.IN_GAME && END_CHAT_PATTERN.matcher(trimmed).matches()) {
            detectedOutcome = "";
            scheduleMatchEnd(cfg);
        }
    }

    public static void onTitleMessage(String unformattedTitle) {
        if (ReplayPlayer.isPlayingReplay() || unformattedTitle == null || unformattedTitle.isEmpty()) {
            return;
        }
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        if (!cfg.enabled || !cfg.autoRecordMatches) {
            return;
        }
        String clean = ScoreboardHelper.stripColor(unformattedTitle);
        if (currentPhase == Phase.IN_GAME && END_TITLE_PATTERN.matcher(clean).matches()) {
            detectedOutcome = "";
            scheduleMatchEnd(cfg);
        }
    }

    private static void promoteToInGame() {
        if (currentPhase == Phase.IN_GAME || currentPhase == Phase.ENDING) return;
        if (!ReplayPlusConfig.INSTANCE.isGameTypeEnabled(detectedGameType)) {
            ReplayRecorder.discardCurrent();
            currentPhase = Phase.IDLE;
            postGameLockout = true;
            return;
        }
        currentPhase = Phase.IN_GAME;
        ReplayRecorder.promoteMatchStart(
                !detectedGameType.isEmpty() ? detectedGameType : "Match",
                detectedMode,
                detectedMap
        );
        ReplayPlusMod.sendFeedback("§aMatch detected! ReplayF is now recording §7(" + describeMatch() + ")");
    }

    private static void scheduleMatchEnd(ReplayPlusConfig cfg) {
        if (currentPhase == Phase.ENDING) return;
        currentPhase = Phase.ENDING;
        postGameLockout = true;
        long tailMs = Math.max(0L, Math.round(cfg.postMatchTailSec) * 1000L);
        endingDeadlineMs = System.currentTimeMillis() + tailMs;
    }

    private static void finalizeActiveMatch() {
        endingDeadlineMs = -1L;
        Phase prev = currentPhase;
        currentPhase = Phase.IDLE;
        postGameLockout = true;
        if (prev == Phase.IN_GAME || prev == Phase.ENDING) {
            if (ReplayPlusConfig.INSTANCE.isGameTypeEnabled(detectedGameType)) {
                ReplayRecorder.finalizeMatch(detectedGameType, detectedMode, detectedMap, detectedOutcome);
            } else {
                ReplayRecorder.discardCurrent();
            }
        } else {
            ReplayRecorder.discardCurrent();
        }
    }

    private static void finalizeOrDiscardOnLeave() {
        if (currentPhase == Phase.IN_GAME || currentPhase == Phase.ENDING) {
            finalizeActiveMatch();
        } else {
            currentPhase = Phase.IDLE;
            ReplayRecorder.discardCurrent();
        }
        postGameLockout = false;
    }

    private static String resolveServerIp() {
        try {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null) {
                if (mc.m_10057689()) return "Singleplayer";
                if (mc.m_73689431() != null && mc.m_73689431().f_01631523 != null) {
                    return mc.m_73689431().f_01631523;
                }
            }
        } catch (Throwable ignored) {}
        return "Unknown";
    }

    private static String describeMatch() {
        StringBuilder sb = new StringBuilder();
        if (!detectedGameType.isEmpty()) sb.append(detectedGameType);
        else sb.append("Match");
        if (!detectedMap.isEmpty()) sb.append(" · ").append(detectedMap);
        return sb.toString();
    }
}
