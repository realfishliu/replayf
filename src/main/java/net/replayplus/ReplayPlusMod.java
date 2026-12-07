package net.replayplus;

import net.fabricmc.api.ClientModInitializer;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.C_50927867; // ChatStyle
import net.minecraft.unmapped.C_63482794; // ClickEvent
import net.minecraft.unmapped.C_69136080; // ChatComponentText
import net.minecraft.unmapped.C_85740840; // GuiScreen
import net.minecraft.unmapped.C_95231345; // IChatComponent
import net.replayplus.compat.ExternalModFilterBridge;
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.detect.MatchLifecycleDetector;
import net.replayplus.gui.ReplayFilterScreen;
import net.replayplus.gui.ReplayManagerScreen;
import net.replayplus.play.RenderFilterManager;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.record.ReplayRecorder;
import net.replayplus.storage.ReplayMetadata;
import net.replayplus.storage.ReplayStorage;
import org.polyfrost.oneconfig.api.notifications.v1.Notifications;

import java.util.Locale;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

public class ReplayPlusMod implements ClientModInitializer {
    public static final String MOD_ID = "replayf";
    public static final String NAME = "ReplayF";
    public static final String VERSION = "1.0.0";

    public static final Queue<C_95231345> pendingChatComponents = new ConcurrentLinkedQueue<>();
    public static final Queue<String[]> pendingNotifications = new ConcurrentLinkedQueue<>();
    private static volatile boolean startupBackupChecked = false;
    public static volatile boolean pendingOpenManager = false;
    public static volatile boolean pendingOpenFilters = false;
    private static volatile boolean pendingManualToggle = false;
    private static volatile boolean pendingClipSave = false;
    private static volatile int pendingClipMinutes = -1;

    private static volatile ReplayMetadata pendingPlayMeta = null;
    private static volatile C_85740840 pendingPlayParent = null;
    private static volatile boolean pendingPlayConfirmed = false;

    private static volatile ReplayMetadata pendingPromptMeta = null;
    private static volatile boolean pendingPromptDisconnect = false;
    private static volatile String pendingImportLinkUrl = null;

    @Override
    public void onInitializeClient() {
        System.out.println("[ReplayF] Initializing ReplayF for 1.8.9 Fabric (Ornithe + OneConfig)...");
        ReplayPlusConfig cfg = ReplayPlusConfig.INSTANCE;
        RenderFilterManager.load();
        ReplayStorage.cleanupOrphanTempFiles();
        ExternalModFilterBridge.restorePendingBackupOnStartup();
        net.replayplus.gui.RecordingBadgeHud.tryRegister();
        MatchLifecycleDetector.ensureHypixelModApiHook();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                if (ReplayPlayer.isPlayingReplay()) {
                    ReplayPlayer.stopPlayback(false);
                }
                if (ReplayRecorder.isManualRecording()) {
                    MatchLifecycleDetector.stopManualRecording(false);
                } else if (ReplayRecorder.isBufferingOrRecording()) {
                    ReplayRecorder.discardCurrent();
                }
                ReplayRecorder.awaitPendingFinalize(8000L);
                ReplayRecorder.clearClipBuffer();
                RenderFilterManager.save();
                ReplayPlusConfig.INSTANCE.save();
            } catch (Throwable ignored) {}
        }, "ReplayF-Shutdown"));
    }

    public static void openManagerScreen() {
        pendingOpenManager = true;
    }

    public static boolean needsDisconnectConfirm(Minecraft mc) {
        if (ReplayPlayer.isPlayingReplay() || mc == null || mc.f_26407825 == null || mc.m_55181026() == null) {
            return false;
        }
        net.minecraft.unmapped.C_05587068 nm = mc.m_55181026().m_35397109();
        return nm != null && nm.m_89401393() && !nm.m_66517083();
    }

    public static void requestPlay(ReplayMetadata meta, C_85740840 parent) {
        requestPlayInternal(meta, parent, false);
    }

    public static void requestPlayConfirmed(ReplayMetadata meta, C_85740840 parent) {
        requestPlayInternal(meta, parent, true);
    }

    private static void requestPlayInternal(ReplayMetadata meta, C_85740840 parent, boolean confirmed) {
        if (meta == null) return;
        ReplayMetadata existing = pendingPlayMeta;
        if (existing != null && existing.fileName != null && existing.fileName.equals(meta.fileName) && !confirmed) {
            return;
        }
        pendingPlayMeta = meta;
        pendingPlayParent = parent;
        pendingPlayConfirmed = confirmed;
    }

    public static void toggleReplayPause() {
        if (ReplayPlayer.isPlayingReplay()) {
            ReplayPlayer.togglePaused();
        }
    }

    public static void requestManualToggle() {
        pendingManualToggle = true;
    }

    public static void requestClipSave() {
        pendingClipMinutes = -1;
        pendingClipSave = true;
    }

    public static void requestClipSave(int minutes) {
        pendingClipMinutes = minutes;
        pendingClipSave = true;
    }

    public static void sendFeedback(String msg) {
        if (msg == null) return;
        pendingChatComponents.add(new C_69136080("§b[ReplayF] §f" + msg));
    }

    public static void notifyMatchSaved(ReplayMetadata meta) {
        if (meta == null || !ReplayPlusConfig.INSTANCE.notifyMatchSaved) return;
        String displayTitle = meta.getDisplayTitle();
        String manualTag = meta.manual ? "§c[Manual] §f" : "";
        String worldTag = meta.worldCount > 1 ? (" §8· §b" + meta.worldCount + " Worlds") : "";
        pendingNotifications.add(new String[]{
                meta.manual ? "ReplayF Manual Saved" : "ReplayF Match Saved",
                displayTitle + " (" + meta.getFormattedDuration() + ")"
        });

        C_69136080 root = new C_69136080("§b[ReplayF] §aRecorded: " + manualTag + "§f" + displayTitle
                + " §7(" + meta.getFormattedDuration() + worldTag + "§7) ");
        root.m_17670681(clickableTag("§a§l[▶ Play]", "/rpf play " + meta.fileName));
        root.m_17670681(new C_69136080(" "));
        root.m_17670681(clickableTag("§e[Manage / Filters]", "/rpf gui"));
        pendingChatComponents.add(root);
    }

    private static C_95231345 clickableTag(String text, String command) {
        C_69136080 comp = new C_69136080(text);
        C_63482794.C_03200280 runCmd = C_63482794.C_03200280.m_53405271("run_command");
        if (runCmd != null) {
            C_50927867 style = new C_50927867().m_77998104(new C_63482794(runCmd, command));
            comp.m_37197707(style);
        }
        return comp;
    }

    public static void processPendingTasks(Minecraft mc) {
        if (mc == null) return;

        if (!startupBackupChecked) {
            startupBackupChecked = true;
            ExternalModFilterBridge.restorePendingBackupOnStartup();
        }

        ReplayRecorder.rotatePregameIfNeeded();
        ReplayRecorder.tickSegmentedSnapshots(mc);
        if (pendingManualToggle) {
            pendingManualToggle = false;
            MatchLifecycleDetector.toggleManualRecording();
        }
        if (pendingClipSave) {
            pendingClipSave = false;
            int mins = pendingClipMinutes;
            pendingClipMinutes = -1;
            if (!ReplayPlusConfig.INSTANCE.enableClipBuffer && !ReplayRecorder.isClipBufferActive()) {
                sendFeedback("§eEnable Time-Window Buffer in OneConfig (or /rpf clipbuffer on) first.");
            } else {
                ReplayMetadata clipMeta = ReplayRecorder.saveTimeWindowReplay(mins);
                if (clipMeta != null) {
                    sendFeedback("§aSaving §f" + clipMeta.mode + " §atime-window clip...");
                } else {
                    sendFeedback("§eTime-window clip buffer is empty right now.");
                }
            }
        }

        while (!pendingNotifications.isEmpty()) {
            String[] notif = pendingNotifications.poll();
            if (notif != null && notif.length >= 2) {
                try {
                    Notifications.send(notif[0], notif[1]);
                } catch (Throwable ignored) {}
            }
        }

        if (pendingOpenManager) {
            pendingOpenManager = false;
            ReplayManagerScreen screen = new ReplayManagerScreen(mc.f_70816363);
            if (pendingPromptMeta != null) {
                if (pendingPromptDisconnect) {
                    screen.openWithDisconnectConfirm(pendingPromptMeta);
                }
                pendingPromptMeta = null;
                pendingPromptDisconnect = false;
            } else if (pendingImportLinkUrl != null) {
                screen.openWithImportLink(pendingImportLinkUrl);
                pendingImportLinkUrl = null;
            }
            mc.m_52715402(screen);
        } else if (pendingOpenFilters) {
            pendingOpenFilters = false;
            mc.m_52715402(new ReplayFilterScreen(mc.f_70816363));
        }

        if (pendingPlayMeta != null) {
            ReplayMetadata meta = pendingPlayMeta;
            C_85740840 parent = pendingPlayParent;
            boolean confirmed = pendingPlayConfirmed;
            pendingPlayMeta = null;
            pendingPlayParent = null;
            pendingPlayConfirmed = false;

            if (!confirmed && needsDisconnectConfirm(mc)) {
                pendingPromptMeta = meta;
                pendingPromptDisconnect = true;
                pendingOpenManager = true;
                return;
            }

            net.replayplus.detect.MatchLifecycleDetector.onPlaybackStarting();

            // Disconnect safely if currently connected to a live server before starting offline replay
            if (!ReplayPlayer.isPlayingReplay() && mc.m_55181026() != null) {
                try {
                    mc.m_55181026().m_35397109().m_13595665(new C_69136080("Opening ReplayF"));
                } catch (Throwable ignored) {}
            }
            ReplayPlayer.startPlayback(meta, parent);
        }

        while (!pendingChatComponents.isEmpty()) {
            C_95231345 comp = pendingChatComponents.poll();
            if (comp != null && mc.f_28235293 != null) {
                mc.f_28235293.m_20387035().m_01836522(comp);
            }
        }
    }

    public static void handleCommand(String rawMsg) {
        String[] parts = rawMsg.trim().split("\\s+");
        if (parts.length <= 1) {
            openManagerScreen();
            return;
        }
        String sub = parts[1].toLowerCase(Locale.ROOT);
        if ("gui".equals(sub) || "menu".equals(sub)) {
            openManagerScreen();
        } else if ("filter".equals(sub) || "filters".equals(sub)) {
            pendingOpenFilters = true;
        } else if ("play".equals(sub) || "playlast".equals(sub)) {
            ReplayMetadata target = parts.length > 2
                    ? ReplayStorage.findById(parts[2])
                    : ReplayRecorder.getLastFinishedReplay();
            if (target == null) {
                java.util.List<ReplayMetadata> all = ReplayStorage.listReplays();
                if (!all.isEmpty()) {
                    target = all.get(0);
                } else {
                    java.util.List<ReplayMetadata> favs = ReplayStorage.listFavorites();
                    if (!favs.isEmpty()) target = favs.get(0);
                }
            }
            if (target != null) {
                requestPlay(target, null);
            } else {
                sendFeedback("§cNo replay found to play.");
            }
        } else if ("record".equals(sub) || "manual".equals(sub)) {
            MatchLifecycleDetector.toggleManualRecording();
        } else if ("start".equals(sub)) {
            MatchLifecycleDetector.startManualRecording();
        } else if ("stop".equals(sub)) {
            if (ReplayPlayer.isPlayingReplay()) {
                ReplayPlayer.stopPlayback(true);
            } else {
                MatchLifecycleDetector.stopManualRecording(true);
            }
        } else if ("save".equals(sub) || "forcesave".equals(sub) || "saveclose".equals(sub)) {
            MatchLifecycleDetector.forceSaveAndCloseCurrent();
        } else if ("clear".equals(sub) || "forceclear".equals(sub) || "discard".equals(sub)) {
            MatchLifecycleDetector.forceClearCurrent();
        } else if ("clip".equals(sub) || "saveclip".equals(sub)) {
            int mins = -1;
            if (parts.length > 2) {
                try {
                    mins = Integer.parseInt(parts[2]);
                } catch (NumberFormatException ignored) {}
            }
            requestClipSave(mins);
        } else if ("clipbuffer".equals(sub)) {
            boolean next = parts.length > 2
                    ? ("on".equalsIgnoreCase(parts[2]) || "true".equalsIgnoreCase(parts[2]))
                    : !ReplayPlusConfig.INSTANCE.enableClipBuffer;
            ReplayPlusConfig.INSTANCE.enableClipBuffer = next;
            ReplayPlusConfig.INSTANCE.scheduleSave();
            if (!next) ReplayRecorder.clearClipBuffer();
            sendFeedback("§bTime-Window Buffer: " + (next ? "§aENABLED §7(" + Math.round(ReplayPlusConfig.INSTANCE.clipWindowMinutes) + "m)" : "§cDISABLED"));
        } else if ("link".equals(sub) || "import".equals(sub)) {
            pendingImportLinkUrl = parts.length > 2 ? parts[2] : "";
            openManagerScreen();
        } else if ("pause".equals(sub)) {
            if (ReplayPlayer.isPlayingReplay()) ReplayPlayer.togglePaused();
        } else if ("exit".equals(sub)) {
            if (ReplayPlayer.isPlayingReplay()) ReplayPlayer.stopPlayback(true);
        } else {
            openManagerScreen();
        }
    }
}
