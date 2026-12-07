package net.replayplus.play;

import com.mojang.authlib.GameProfile;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.*;
import net.replayplus.ReplayPlusMod;
import net.replayplus.compat.ExternalModFilterBridge;
import net.replayplus.compat.OneClientHudBridge;
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.gui.ReplayControlOverlay;
import net.replayplus.mixin.accessor.IAccessorEntityLivingBase;
import net.replayplus.mixin.accessor.IAccessorEntityOtherPlayerMP;
import net.replayplus.mixin.accessor.IAccessorEntityPlayer;
import net.replayplus.mixin.accessor.IAccessorKeyBinding;
import net.replayplus.mixin.accessor.IAccessorMinecraft;
import net.replayplus.mixin.accessor.IAccessorNetHandlerPlayClient;
import net.replayplus.mixin.accessor.IAccessorNetworkManager;
import net.replayplus.mixin.accessor.IAccessorPacketEntity;
import net.replayplus.mixin.accessor.IAccessorPotionEffect;
import net.replayplus.mixin.accessor.IAccessorS38PacketPlayerListItem;
import net.replayplus.mixin.accessor.IAccessorWorldClient;
import net.replayplus.play.ReplayTimeline;
import net.replayplus.record.ReplayFormat;
import net.replayplus.storage.ReplayMetadata;
import net.replayplus.storage.ReplayStorage;
import org.lwjgl.input.Keyboard;

import java.nio.file.Path;
import java.util.*;

/**
 * Offline 1:1 ReplayF playback engine.
 * Spins up an isolated client NetHandlerPlayClient + WorldClient without touching any real server,
 * dispatches recorded S2C packets + continuously interpolated poses/inputs/GUI clicks/cursor/client sounds,
 * locks WorldClient/ItemRenderer ticks cleanly to clockNs without starving Minecraft's input loop,
 * reloads chunk renderers on backwards/far seek, and supports OneClient & external mod HUD filters.
 */
public final class ReplayPlayer {
    private static final long NS_PER_TICK = 50_000_000L; // 20 TPS
    public static final long FIXED_60FPS_STEP_NS = 16_666_667L; // 60 FPS snap step

    private static volatile boolean playing = false;
    private static volatile boolean paused = false;
    private static volatile boolean autoPausedByMenu = false;
    private static volatile boolean startingPlayback = false;
    private static volatile boolean internalWorldChange = false;
    private static volatile boolean allowReplayWorldTick = false;
    private static volatile boolean internalWindowClick = false;
    private static volatile float playbackSpeed = 1.0f;

    private static ReplayMetadata currentMeta = null;
    private static ReplayTimeline timeline = null;
    private static C_85740840 returnScreen = null;

    private static C_05587068 replayNetMgr = null;
    private static C_88014908 replayNetHandler = null;
    private static EmbeddedChannel replayChannel = null;

    private static long clockNs = 0L;
    private static long lastWallNs = 0L;
    private static long lastSyncedWorldTick = -1L;
    private static long lastPotionSyncTick = -1L;
    private static int packetCursor = 0;
    private static int frameCursor = 0;
    private static int clientChatCursor = 0;
    private static int clientSoundCursor = 0;
    private static int guiActionCursor = 0;
    private static long activeKeyframeAllowedNs = -1L;

    private static int lastAppliedRecordedTpv = -1;
    private static int viewerTpvOverride = -1;

    private static boolean serverContainerOpen = false;
    private static boolean containerSawActiveFrame = false;
    private static int prevObservedGuiKind = 0;

    private static double replayDistanceWalked = 0.0;
    private static boolean hasWalkAnchor = false;
    private static double walkAnchorX = 0.0;
    private static double walkAnchorZ = 0.0;
    private static boolean armInertiaInitialized = false;
    private static int packetErrorLogBudget = 5;
    private static final Deque<ReplayFormat.RecentChatEntry> recentDispatchedChats = new ArrayDeque<>();

    private static boolean timelineHasSpawnPlayer = false;
    private static final Set<Integer> knownNonPlayerIds = new HashSet<>();
    private static final Set<UUID> spawnedPlayerUuids = new HashSet<>();
    private static final Map<UUID, GameProfile> knownProfilesByUuid = new HashMap<>();
    private static final Set<UUID> activeTabUuids = new HashSet<>();
    private static final Map<Integer, Map<Integer, C_88708284>> pendingEquipmentByEntityId = new HashMap<>();
    private static final Map<Integer, Long> entityDiedAtNs = new HashMap<>();
    private static long lastKeepAlivePulseMs = 0L;

    private ReplayPlayer() {}

    public static boolean isPlayingReplay() {
        return playing;
    }

    public static boolean shouldSkipNormalTick() {
        return playing && !allowReplayWorldTick;
    }

    public static boolean isInternalWorldChange() {
        return internalWorldChange;
    }

    public static boolean isInternalWindowClick() {
        return internalWindowClick;
    }

    public static boolean isPaused() {
        return paused;
    }

    public static float getPlaybackSpeed() {
        return playbackSpeed;
    }

    public static C_05587068 getReplayNetworkManager() {
        return replayNetMgr;
    }

    public static ReplayMetadata getCurrentMeta() {
        return currentMeta;
    }

    public static ReplayTimeline getCurrentTimeline() {
        return timeline;
    }

    public static long getClockNs() {
        return clockNs;
    }

    private static long getTrimOriginNs() {
        return timeline != null && timeline.matchStartRelNs > 0L ? timeline.matchStartRelNs : 0L;
    }

    public static long getTrimOriginNsPublic() {
        return getTrimOriginNs();
    }

    public static long displayMsToRawRelNs(long displayMs) {
        long origin = getTrimOriginNs();
        long maxNs = timeline != null ? timeline.durationNs : Long.MAX_VALUE;
        return Math.max(origin, Math.min(maxNs, origin + Math.max(0L, displayMs) * 1_000_000L));
    }

    public static long getClockMs() {
        return Math.max(0L, (clockNs - getTrimOriginNs()) / 1_000_000L);
    }

    public static long getDurationMs() {
        if (timeline == null) return 0L;
        return Math.max(0L, (timeline.durationNs - getTrimOriginNs()) / 1_000_000L);
    }

    public static void setPaused(boolean p) {
        paused = p;
        lastWallNs = System.nanoTime();
        if (p) {
            OsCursorCapture.setHardwareCursorHidden(false);
        }
    }

    public static void togglePaused() {
        autoPausedByMenu = false;
        if (playing && timeline != null && clockNs >= timeline.durationNs && paused) {
            seekToMs(0L);
            paused = false;
            lastWallNs = System.nanoTime();
            return;
        }
        setPaused(!paused);
    }

    public static void onReplayMenuOpened() {
        if (!playing) return;
        if (!paused) {
            setPaused(true);
            autoPausedByMenu = true;
        }
    }

    public static void onReplayMenuClosedToWorld() {
        if (autoPausedByMenu) {
            autoPausedByMenu = false;
            if (playing && paused) {
                setPaused(false);
            }
        }
    }

    public static void setPlaybackSpeed(float spd) {
        playbackSpeed = Math.max(0.25f, Math.min(4.0f, spd));
    }

    public static void refreshRenderFiltersNow() {
        if (!playing) return;
        RenderFilterManager rf = RenderFilterManager.get();
        OneClientHudBridge.applyPlaybackFilters(rf.showOneConfigHuds, rf.showTablist, rf.showScoreboard, rf.oneClientHudOverrides);
        ExternalModFilterBridge.applyPlaybackFilters(rf);
    }

    public static boolean startPlayback(ReplayMetadata meta, C_85740840 parentScreen) {
        if (meta == null || meta.fileName == null || startingPlayback) return false;
        startingPlayback = true;
        try {
            stopPlayback(false);

            Path path = ReplayStorage.getReplayPath(meta.fileName);
            ReplayTimeline loaded;
            try {
                loaded = ReplayTimeline.load(path);
            } catch (Throwable t) {
                t.printStackTrace();
                ReplayPlusMod.sendFeedback("§cFailed to load replay: " + t.getMessage());
                return false;
            }
            if (loaded.packets.isEmpty()) {
                try { loaded.close(); } catch (Throwable ignored) {}
                ReplayPlusMod.sendFeedback("§cReplay file contains no valid packet data.");
                return false;
            }

            Minecraft mc = Minecraft.m_20213497();
            if (mc == null) {
                try { loaded.close(); } catch (Throwable ignored) {}
                return false;
            }

            System.out.println("[ReplayF] Starting playback: " + meta.fileName + " (v" + loaded.formatVersion
                    + ", segs=" + loaded.getSegmentCount()
                    + ", worlds=" + loaded.worldCount
                    + ", sounds=" + loaded.clientSounds.size() + ", guiActions=" + loaded.guiActions.size() + ")");
            ExternalModFilterBridge.backupUserStates();
            currentMeta = meta;
            timeline = loaded;
            returnScreen = parentScreen;
            playing = true;
            paused = false;
            autoPausedByMenu = false;
            allowReplayWorldTick = false;
            internalWindowClick = false;
            playbackSpeed = 1.0f;

            resetWorldAndNetwork(mc);
            mc.m_52715402(null);
            long originNs = loaded.matchStartRelNs > 0L ? loaded.matchStartRelNs : 0L;
            fastForwardTo(mc, originNs, true);
            settleEntitiesAfterSeek(mc, originNs, originNs > 250_000_000L);
            lastSyncedWorldTick = clockNs / NS_PER_TICK;
            lastPotionSyncTick = lastSyncedWorldTick;
            enforceGuiStateAfterSeek(mc);
            refreshRenderFiltersNow();
            if (mc.f_48619021 != null && originNs > 0L) {
                mc.f_48619021.m_12518137();
            }

            lastWallNs = System.nanoTime();
            return true;
        } finally {
            startingPlayback = false;
        }
    }

    private static void resetWorldAndNetwork(Minecraft mc) {
        internalWorldChange = true;
        try {
            try {
                mc.m_08508000().m_51791170();
            } catch (Throwable ignored) {}
            try {
                mc.m_07664876(null);
            } catch (Throwable ignored) {}
            try {
                mc.m_85741928(null);
            } catch (Throwable ignored) {}
        } finally {
            internalWorldChange = false;
        }

        packetCursor = 0;
        frameCursor = 0;
        clientChatCursor = 0;
        clientSoundCursor = 0;
        guiActionCursor = 0;
        activeKeyframeAllowedNs = -1L;
        clockNs = 0L;
        lastSyncedWorldTick = -1L;
        lastPotionSyncTick = -1L;
        lastAppliedRecordedTpv = -1;
        viewerTpvOverride = -1;
        serverContainerOpen = false;
        containerSawActiveFrame = false;
        prevObservedGuiKind = 0;
        replayDistanceWalked = 0.0;
        hasWalkAnchor = false;
        armInertiaInitialized = false;
        packetErrorLogBudget = 5;
        recentDispatchedChats.clear();
        knownNonPlayerIds.clear();
        spawnedPlayerUuids.clear();
        knownProfilesByUuid.clear();
        activeTabUuids.clear();
        pendingEquipmentByEntityId.clear();
        entityDiedAtNs.clear();
        lastKeepAlivePulseMs = 0L;
        timelineHasSpawnPlayer = timeline != null && timeline.hasPacketId(12);

        replayNetMgr = new C_05587068(C_35369014.f_38007858); // CLIENTBOUND
        if (replayChannel != null) {
            try { replayChannel.close(); } catch (Throwable ignored) {}
            replayChannel = null;
        }
        try {
            EmbeddedChannel em = new EmbeddedChannel();
            em.pipeline().addLast("packet_handler", new ChannelInboundHandlerAdapter() {
                @Override
                public void channelRead(ChannelHandlerContext ctx, Object msg) {
                    // Consumed after EnchantDetector & any external Netty sniffers inspect replay packets
                }
            });
            replayChannel = em;
            ((IAccessorNetworkManager) replayNetMgr).setChannel(em);
        } catch (Throwable ignored) {}
        ((IAccessorNetworkManager) replayNetMgr).setSocketAddress(
                new java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), 25565));
        GameProfile prof = mc.m_69521290() != null ? mc.m_69521290().m_57854410() : new GameProfile(UUID.randomUUID(), "ReplayViewer");
        replayNetHandler = new C_88014908(mc, returnScreen, replayNetMgr, prof);
        replayNetMgr.m_28862542(replayNetHandler);

        resetExternalEnchantDetector(false);
        ensureWorldBootstrappedIfMissingJoin(mc);
        OsCursorCapture.markNeedsRefresh();
        OsCursorCapture.setHardwareCursorHidden(false);
        refreshRenderFiltersNow();
    }

    private static void ensureWorldBootstrappedIfMissingJoin(Minecraft mc) {
        if (timeline == null || replayNetHandler == null) return;
        long checkLimitNs = Math.max(timeline.matchStartRelNs, 2_000_000_000L);
        if (timeline.hasPacketIdBefore(1, checkLimitNs)) {
            return;
        }
        internalWorldChange = true;
        try {
            C_47909326 joinPkt = new C_47909326(
                    1,
                    C_06007608.C_36868821.f_41548459,
                    false,
                    0,
                    C_57526564.f_88174508,
                    16,
                    C_61837504.f_99408143,
                    false
            );
            joinPkt.m_02836893(replayNetHandler);
            if (!timeline.frames.isEmpty()) {
                ReplayTimeline.FrameEvent f0 = timeline.frames.get(0);
                C_24866764 posPkt = new C_24866764(f0.posX, f0.posY, f0.posZ, f0.yaw, f0.pitch, Collections.emptySet());
                posPkt.m_46318292(replayNetHandler);
            }
        } catch (Throwable ignored) {
        } finally {
            internalWorldChange = false;
        }
    }

    public static void seekToMs(long targetMs) {
        if (!playing || timeline == null) return;
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null) return;
        long prevClockNs = clockNs;
        long originNs = getTrimOriginNs();
        long clampedNs = Math.max(originNs, Math.min(timeline.durationNs, originNs + Math.max(0L, targetMs) * 1_000_000L));
        boolean backwards = clampedNs < prevClockNs;
        hasWalkAnchor = false;
        armInertiaInitialized = false;

        if (clampedNs < timeline.durationNs) {
            autoOpenedEndMenuForTimeline = null;
        }
        boolean jumpedToSegment = false;
        if (timeline.isSegmented()) {
            int curSegIdx = timeline.findSegmentIndexForNs(prevClockNs);
            int targetSegIdx = timeline.findSegmentIndexForNs(clampedNs);
            ReplayTimeline.SegmentMeta targetSeg = timeline.getSegmentMeta(targetSegIdx);
            boolean forwardFarJump = !backwards && targetSegIdx > curSegIdx
                    && ((targetSegIdx - curSegIdx) >= 2 || (clampedNs - prevClockNs) > 30_000_000_000L);
            if (targetSeg != null && (backwards || forwardFarJump)) {
                ReplayTimeline.SegmentMeta anchorSeg = null;
                for (int si = targetSegIdx; si >= 0; si--) {
                    ReplayTimeline.SegmentMeta cand = timeline.getSegmentMeta(si);
                    if (cand != null && cand.keyframeStart && (cand.hasJoinGame || si == 0)) {
                        anchorSeg = cand;
                        break;
                    }
                }
                if (anchorSeg != null && (backwards || anchorSeg.index > curSegIdx || anchorSeg.startNs > prevClockNs)) {
                    jumpedToSegment = true;
                    resetWorldAndNetwork(mc);
                    jumpCursorsToSegment(anchorSeg);
                    fastForwardTo(mc, clampedNs, true);
                }
            }
        }
        if (!jumpedToSegment) {
            if (backwards) {
                resetWorldAndNetwork(mc);
                fastForwardTo(mc, clampedNs, true);
            } else {
                if (mc.f_70816363 instanceof C_67960412 || mc.f_70816363 instanceof C_87711245 || mc.f_70816363 instanceof C_63704535) {
                    closeReplayScreenSafely(mc);
                }
                serverContainerOpen = false;
                containerSawActiveFrame = false;
                fastForwardTo(mc, clampedNs, true);
            }
        }
        timeline.preloadNextSegmentIfNeeded(clockNs);

        // Clean any transient screens that opened mid-seek if target timestamp has no screen open
        enforceGuiStateAfterSeek(mc);
        refreshRenderFiltersNow();

        // Refresh camera entity & rebuild RenderGlobal / Argentum chunk graph at target position (prevents void when paused)
        if (mc.f_26407825 != null) {
            if (mc.f_28396371 != null) {
                mc.m_07664876(mc.f_28396371);
            }
            if (backwards || jumpedToSegment || Math.abs(clampedNs - prevClockNs) > 250_000_000L) {
                settleEntitiesAfterSeek(mc, clampedNs, true);
                if (mc.f_48619021 != null && (backwards || jumpedToSegment || Math.abs(clampedNs - prevClockNs) > 1_000_000_000L)) {
                    try {
                        mc.f_48619021.m_12518137(); // RenderGlobal.loadRenderers() -> ArgentumWorldRenderer.reload()
                    } catch (Throwable ignored) {}
                }
            } else {
                drainWorldEntitySpawnQueue(mc.f_26407825);
                purgeDeadEntitiesAtSeekTarget(mc, clampedNs, false);
            }
        }
        lastSyncedWorldTick = clockNs / NS_PER_TICK;
        lastPotionSyncTick = lastSyncedWorldTick;
        lastWallNs = System.nanoTime();
    }

    private static void drainWorldEntitySpawnQueue(C_34399650 wc) {
        if (wc == null) return;
        try {
            if (wc instanceof IAccessorWorldClient) {
                IAccessorWorldClient acc = (IAccessorWorldClient) wc;
                Set<C_42232651> sq = acc.getEntitySpawnQueue();
                if (sq != null && !sq.isEmpty()) {
                    for (C_42232651 ent : new ArrayList<>(sq)) {
                        if (ent == null || ent.f_42219270) {
                            sq.remove(ent);
                            continue;
                        }
                        if (!wc.m_09670988(ent)) {
                            // Force-spawn entities sitting near unloaded/border chunks so seek does not leave them invisible
                            ent.f_01494961 = true;
                            if (wc.m_09670988(ent)) {
                                sq.remove(ent);
                            }
                        } else {
                            sq.remove(ent);
                        }
                    }
                }
                Set<C_42232651> allList = acc.getEntityList();
                C_44627882 cp = wc.m_42764957();
                if (allList != null && wc.f_97717459 != null && cp != null) {
                    for (C_42232651 ent : new ArrayList<>(allList)) {
                        if (ent != null && !(ent instanceof C_57778754)
                                && !ent.f_42219270 && wc.m_99124674(ent.m_27036738()) == ent
                                && !wc.f_97717459.contains(ent)) {
                            int ecx = (int) Math.floor(ent.f_78826675 / 16.0);
                            int ecz = (int) Math.floor(ent.f_97691941 / 16.0);
                            C_14917579 c = cp.m_63148559(ecx, ecz);
                            if (c != null && !(c instanceof C_93318205) && c.m_78175674()) {
                                ent.f_01494961 = true;
                                wc.m_09670988(ent);
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void snapEntityToLatestTarget(C_34399650 wc, C_42232651 ent) {
        if (wc == null || ent == null || ent.f_42219270) return;
        if (ent instanceof IAccessorEntityOtherPlayerMP) {
            IAccessorEntityOtherPlayerMP mp = (IAccessorEntityOtherPlayerMP) ent;
            if (mp.getOtherPlayerMPPosRotationIncrements() > 0) {
                double tx = mp.getOtherPlayerMPX();
                double ty = mp.getOtherPlayerMPY();
                double tz = mp.getOtherPlayerMPZ();
                ent.m_70517412(tx, ty, tz);
                ent.f_80130373 = ent.f_74900774 = (float) mp.getOtherPlayerMPYaw();
                ent.f_03549461 = ent.f_45219594 = (float) mp.getOtherPlayerMPPitch();
                ent.f_59999765 = ent.f_09368719 = tx;
                ent.f_90348373 = ent.f_93723721 = ty;
                ent.f_88346412 = ent.f_84066837 = tz;
                mp.setOtherPlayerMPPosRotationIncrements(0);
            }
        } else if (ent instanceof IAccessorEntityLivingBase) {
            IAccessorEntityLivingBase lb = (IAccessorEntityLivingBase) ent;
            if (lb.getNewPosRotationIncrements() > 0) {
                double tx = lb.getNewPosX();
                double ty = lb.getNewPosY();
                double tz = lb.getNewPosZ();
                ent.m_70517412(tx, ty, tz);
                ent.f_80130373 = ent.f_74900774 = (float) lb.getNewRotationYaw();
                ent.f_03549461 = ent.f_45219594 = (float) lb.getNewRotationPitch();
                ent.f_59999765 = ent.f_09368719 = tx;
                ent.f_90348373 = ent.f_93723721 = ty;
                ent.f_88346412 = ent.f_84066837 = tz;
                lb.setNewPosRotationIncrements(0);
            }
        }
        if (!(ent instanceof IAccessorEntityOtherPlayerMP) && ent instanceof C_74425583
                && (ent.f_16319839 != 0 || ent.f_59722398 != 0 || ent.f_79826809 != 0)) {
            double sx = ent.f_16319839 / 32.0;
            double sy = ent.f_59722398 / 32.0;
            double sz = ent.f_79826809 / 32.0;
            double dx = sx - ent.f_78826675;
            double dy = sy - ent.f_31030949;
            double dz = sz - ent.f_97691941;
            if (dx * dx + dy * dy + dz * dz > 0.04) {
                ent.m_70517412(sx, sy, sz);
                ent.f_59999765 = ent.f_09368719 = sx;
                ent.f_90348373 = ent.f_93723721 = sy;
                ent.f_88346412 = ent.f_84066837 = sz;
            }
        }
        try {
            wc.m_15238577(ent, false);
        } catch (Throwable ignored) {}
    }

    private static void removeIdentityFromCollection(Collection<?> col, Object target) {
        if (col == null || target == null) return;
        Iterator<?> it = col.iterator();
        while (it.hasNext()) {
            if (it.next() == target) {
                it.remove();
            }
        }
    }

    /**
     * Removes an entity from world/chunk lists without colliding with a newer entity that reused the same entityId
     * (Entity.equals compares entityId in MC 1.8.9).
     */
    private static void detachEntitySafely(C_34399650 wc, Minecraft mc, C_42232651 ent, boolean clearDiedAt) {
        if (wc == null || ent == null) return;
        if (mc != null && ent == mc.f_28396371) return;
        int eid = ent.m_27036738();
        C_42232651 liveById = wc.m_99124674(eid);
        try {
            if (liveById == ent || liveById == null) {
                if (liveById == ent) {
                    wc.m_89704395(eid);
                }
                wc.m_31627685(ent);
                if (wc instanceof IAccessorWorldClient) {
                    Set<C_42232651> sq = ((IAccessorWorldClient) wc).getEntitySpawnQueue();
                    removeIdentityFromCollection(sq, ent);
                }
                if (clearDiedAt) {
                    entityDiedAtNs.remove(eid);
                }
            } else {
                // Superseded stale instance: never call removeEntityFromWorld(eid) or equals()-based List.remove(ent),
                // otherwise Entity.equals(entityId) would remove the newer live entity!
                ent.m_96197347();
                removeIdentityFromCollection(wc.f_97717459, ent);
                removeIdentityFromCollection(wc.f_51003174, ent);
                if (wc instanceof IAccessorWorldClient) {
                    IAccessorWorldClient acc = (IAccessorWorldClient) wc;
                    removeIdentityFromCollection(acc.getEntitySpawnQueue(), ent);
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void purgeDeadEntitiesAtSeekTarget(Minecraft mc, long targetNs, boolean bigSeek) {
        if (mc == null || mc.f_26407825 == null || mc.f_26407825.f_97717459 == null) return;
        C_34399650 wc = mc.f_26407825;
        for (C_42232651 ent : new ArrayList<>(wc.f_97717459)) {
            if (ent == null || ent == mc.f_28396371) continue;
            int eid = ent.m_27036738();
            C_42232651 liveById = wc.m_99124674(eid);
            boolean shouldRemove = ent.f_42219270 || (liveById != ent);
            if (!shouldRemove && ent instanceof C_74425583) {
                C_74425583 lb = (C_74425583) ent;
                Long diedAt = entityDiedAtNs.get(eid);
                // f_74213954 is EntityLivingBase.deathTime (0..20), NOT f_64952793 (maxHurtResistantTime = 20)
                if (lb.f_74213954 >= 19
                        || (diedAt != null && (targetNs - diedAt) >= 1_000_000_000L)
                        || (bigSeek && (lb.f_74213954 > 0 || lb.m_09697920() <= 0.0f))) {
                    shouldRemove = true;
                }
            }
            if (shouldRemove) {
                detachEntitySafely(wc, mc, ent, liveById == ent || liveById == null);
            }
        }
    }

    private static void settleEntitiesAfterSeek(Minecraft mc, long targetNs, boolean bigSeek) {
        if (mc == null || mc.f_26407825 == null) return;
        C_34399650 wc = mc.f_26407825;
        drainWorldEntitySpawnQueue(wc);
        purgeDeadEntitiesAtSeekTarget(mc, targetNs, bigSeek);

        if (wc.f_97717459 != null) {
            for (C_42232651 ent : new ArrayList<>(wc.f_97717459)) {
                if (ent == null || ent == mc.f_28396371 || ent.f_42219270) continue;
                snapEntityToLatestTarget(wc, ent);
            }
        }
    }

    private static void jumpCursorsToSegment(ReplayTimeline.SegmentMeta seg) {
        if (seg == null || timeline == null) return;
        packetCursor = Math.max(0, Math.min(timeline.packets.size(), seg.packetStart));
        frameCursor = Math.max(0, Math.min(timeline.frames.size(), seg.frameStart));
        clientChatCursor = Math.max(0, Math.min(timeline.clientChats.size(), seg.chatStart));
        clientSoundCursor = Math.max(0, Math.min(timeline.clientSounds.size(), seg.soundStart));
        guiActionCursor = Math.max(0, Math.min(timeline.guiActions.size(), seg.guiStart));
        activeKeyframeAllowedNs = Math.max(0L, seg.startNs);
        clockNs = Math.max(0L, seg.startNs);
        lastSyncedWorldTick = clockNs / NS_PER_TICK;
        lastPotionSyncTick = lastSyncedWorldTick;
    }

    private static boolean isInventoryFrame(ReplayTimeline.FrameEvent f) {
        if (f == null) return false;
        return f.guiKind == 3 || (timeline != null && timeline.formatVersion < 3 && f.guiKind == 2 && !serverContainerOpen);
    }

    private static void enforceGuiStateAfterSeek(Minecraft mc) {
        if (timeline == null || timeline.frames.isEmpty()) return;
        int idx = Math.max(0, Math.min(timeline.frames.size() - 1, frameCursor));
        ReplayTimeline.FrameEvent f = timeline.frames.get(idx);
        prevObservedGuiKind = f.guiKind;
        if (f.guiKind == 0) {
            if (mc.f_70816363 instanceof C_87711245 || mc.f_70816363 instanceof C_67960412 || mc.f_70816363 instanceof C_63704535) {
                closeReplayScreenSafely(mc);
            }
            serverContainerOpen = false;
            containerSawActiveFrame = false;
        } else if (isInventoryFrame(f) && mc.f_70816363 == null && mc.f_28396371 != null) {
            try {
                mc.m_52715402(new C_85589673(mc.f_28396371));
                containerSawActiveFrame = true;
            } catch (Throwable ignored) {}
        } else if ((f.guiKind == 2 || f.guiKind == 3) && mc.f_70816363 instanceof C_87711245) {
            containerSawActiveFrame = true;
        }
    }

    private static void fastForwardTo(Minecraft mc, long targetNs, boolean suppressSounds) {
        long startNs = clockNs;
        boolean bigJump = (targetNs - startNs) > 250_000_000L;
        clockNs = targetNs;

        // During a big seek jump, interleave world ticks over the trailing 3 seconds before targetNs
        // so projectiles, drops, mobs, and remote players stay synchronized with their movement packets.
        long seekTickWindowStartNs = suppressSounds && bigJump
                ? Math.max(startNs, targetNs - 3_000_000_000L)
                : Long.MAX_VALUE;
        long nextSeekTick = seekTickWindowStartNs < Long.MAX_VALUE
                ? (seekTickWindowStartNs / NS_PER_TICK)
                : -1L;
        boolean seekWindowEntered = false;

        // Interleave packets and client windowClicks up to targetNs
        while (true) {
            boolean hasPkt = packetCursor < timeline.packets.size() && timeline.getPacketRelTimeNs(packetCursor) <= targetNs;
            boolean hasGui = guiActionCursor < timeline.guiActions.size() && timeline.guiActions.get(guiActionCursor).relTimeNs <= targetNs;
            if (!hasPkt && !hasGui) break;

            long nextEvNs = hasPkt
                    ? (hasGui ? Math.min(timeline.getPacketRelTimeNs(packetCursor), timeline.guiActions.get(guiActionCursor).relTimeNs)
                              : timeline.getPacketRelTimeNs(packetCursor))
                    : timeline.guiActions.get(guiActionCursor).relTimeNs;

            if (activeKeyframeAllowedNs >= 0L && nextEvNs > activeKeyframeAllowedNs + 50_000_000L) {
                activeKeyframeAllowedNs = -1L;
            }

            if (nextEvNs >= seekTickWindowStartNs && mc.f_26407825 != null) {
                if (!seekWindowEntered) {
                    seekWindowEntered = true;
                    purgeDeadEntitiesAtSeekTarget(mc, nextEvNs, true);
                    drainWorldEntitySpawnQueue(mc.f_26407825);
                    // Flush prior coarse movement interpolation right before entering the exact lockstep tail window
                    allowReplayWorldTick = true;
                    try {
                        for (int settle = 0; settle < 3; settle++) {
                            mc.f_26407825.m_57128635();
                        }
                        mc.f_26407825.m_77531466();
                    } catch (Throwable ignored) {
                    } finally {
                        allowReplayWorldTick = false;
                    }
                    nextSeekTick = nextEvNs / NS_PER_TICK;
                }
                long evTick = nextEvNs / NS_PER_TICK;
                if (evTick > nextSeekTick) {
                    int ticksToRun = (int) Math.min(evTick - nextSeekTick, 65L);
                    lastSyncedWorldTick = nextSeekTick + ticksToRun;
                    if (ticksToRun > 0) {
                        allowReplayWorldTick = true;
                        try {
                            for (int t = 0; t < ticksToRun; t++) {
                                mc.f_26407825.m_57128635();
                                mc.f_26407825.m_77531466();
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            allowReplayWorldTick = false;
                        }
                    }
                    nextSeekTick = evTick;
                }
            }

            if (hasPkt && (!hasGui || timeline.getPacketRelTimeNs(packetCursor) <= timeline.guiActions.get(guiActionCursor).relTimeNs)) {
                ReplayTimeline.PacketEvent pe = timeline.packets.get(packetCursor++);
                if (pe.keyframeOnly && (activeKeyframeAllowedNs < 0L
                        || pe.relTimeNs < activeKeyframeAllowedNs
                        || pe.relTimeNs > activeKeyframeAllowedNs + 50_000_000L)) {
                    continue;
                }
                if (bigJump && (pe.packetId == 29 || pe.packetId == 30) && lastPotionSyncTick >= 0L) {
                    long pktTick = pe.relTimeNs / NS_PER_TICK;
                    if (pktTick > lastPotionSyncTick) {
                        int gap = (int) Math.min(pktTick - lastPotionSyncTick, 120_000L);
                        advanceLivingPotionEffects(mc.f_28396371, gap);
                        lastPotionSyncTick = pktTick;
                    }
                }
                dispatchPacket(pe, suppressSounds, suppressSounds && bigJump && nextEvNs < seekTickWindowStartNs);
            } else {
                ReplayTimeline.GuiActionEvent ga = timeline.guiActions.get(guiActionCursor++);
                replayWindowClick(mc, ga);
            }
        }
        activeKeyframeAllowedNs = -1L;

        while (clientChatCursor < timeline.clientChats.size() && timeline.clientChats.get(clientChatCursor).relTimeNs <= targetNs) {
            ReplayTimeline.ClientChatEvent ce = timeline.clientChats.get(clientChatCursor++);
            printLocalChat(mc, ce.message);
        }
        while (clientSoundCursor < timeline.clientSounds.size() && timeline.clientSounds.get(clientSoundCursor).relTimeNs <= targetNs) {
            ReplayTimeline.ClientSoundEvent se = timeline.clientSounds.get(clientSoundCursor++);
            if (!suppressSounds) {
                playRecordedClientSound(mc, se);
            }
        }
        while (frameCursor + 1 < timeline.frames.size() && timeline.getFrameRelTimeNs(frameCursor + 1) <= targetNs) {
            frameCursor++;
        }

        if (bigJump) {
            enforceGuiStateAfterSeek(mc);
        }

        // Advance WorldClient, entity interpolation, InventoryPlayer animations & ItemRenderer in lockstep with clockNs
        stepReplayWorldTicks(mc);
        if (mc.f_26407825 instanceof IAccessorWorldClient) {
            Set<C_42232651> sq = ((IAccessorWorldClient) mc.f_26407825).getEntitySpawnQueue();
            if (sq != null && !sq.isEmpty()) {
                drainWorldEntitySpawnQueue(mc.f_26407825);
            }
        }

        if (frameCursor < timeline.frames.size()) {
            applyInterpolatedFrameState(mc);
        }
    }

    private static void replayWindowClick(Minecraft mc, ReplayTimeline.GuiActionEvent ga) {
        if (mc == null || mc.f_17639899 == null || mc.f_28396371 == null) return;
        C_57778754 p = mc.f_28396371;
        if (p.f_25936683 == null || p.f_25936683.f_66294390 != ga.windowId || p.f_25936683.f_84566804 == null) {
            return;
        }
        int sz = p.f_25936683.f_84566804.size();
        if (ga.slotId != -999 && (ga.slotId < 0 || ga.slotId >= sz)) {
            return;
        }
        internalWindowClick = true;
        try {
            mc.f_17639899.m_01117962(ga.windowId, ga.slotId, ga.mouseButton, ga.mode, p);
        } catch (Throwable ignored) {
        } finally {
            internalWindowClick = false;
        }
    }

    private static void stepReplayWorldTicks(Minecraft mc) {
        if (mc == null || mc.f_26407825 == null) return;
        long targetTick = clockNs / NS_PER_TICK;
        if (lastSyncedWorldTick < 0L) {
            lastSyncedWorldTick = targetTick;
            lastPotionSyncTick = targetTick;
            return;
        }
        long diff = targetTick - lastSyncedWorldTick;
        if (diff <= 0L) return;

        if (mc.f_28396371 != null && frameCursor < timeline.frames.size()) {
            ReplayTimeline.FrameEvent curF = timeline.frames.get(frameCursor);
            if (mc.f_28396371.f_29439708 != null && curF.heldSlot >= 0 && curF.heldSlot < 9) {
                mc.f_28396371.f_29439708.f_13682807 = curF.heldSlot;
            }
        }

        int steps = (int) Math.min(diff, 20L);
        long skippedTicks = diff - steps;
        lastSyncedWorldTick = targetTick;

        if (skippedTicks > 0L) {
            fastAdvanceOtherPotionEffects(mc, (int) Math.min(skippedTicks, 120_000L));
        }
        long selfPotionTicks = lastPotionSyncTick >= 0L ? Math.max(0L, targetTick - lastPotionSyncTick) : diff;
        lastPotionSyncTick = targetTick;
        if (selfPotionTicks > 0L && mc.f_28396371 != null) {
            advanceLivingPotionEffects(mc.f_28396371, (int) Math.min(selfPotionTicks, 120_000L));
        }

        allowReplayWorldTick = true;
        try {
            for (int i = 0; i < steps; i++) {
                try {
                    if (mc.f_28396371 != null) {
                        C_57778754 p = mc.f_28396371;
                        if (p.f_29439708 != null) {
                            p.f_29439708.m_69291851(); // InventoryPlayer.decrementAnimations()
                        }
                        p.f_11999391 = p.f_67908378;
                        p.f_67640190 = p.f_96860657;
                        p.f_67908378 += (p.f_80130373 - p.f_67908378) * 0.5f;
                        p.f_96860657 += (p.f_03549461 - p.f_96860657) * 0.5f;
                    }
                    if (mc.f_19113424 != null && mc.f_19113424.f_75697535 != null && mc.f_28396371 != null) {
                        mc.f_19113424.f_75697535.m_99321066(); // ItemRenderer.updateEquippedItem()
                    }
                    if (mc.f_28235293 != null) {
                        mc.f_28235293.m_74507790(); // GuiIngame.updateTick() (chat fade/animation sync)
                    }
                    if (mc.f_49464910 != null) {
                        mc.f_49464910.m_13941108(); // EffectRenderer.updateEffects() (particle simulation sync)
                    }
                    if (mc.m_65924382() != null) {
                        mc.m_65924382().m_45373406(); // TextureManager.tick() (animated textures sync)
                    }
                    mc.f_26407825.m_57128635(); // World.updateEntities()
                    mc.f_26407825.m_77531466(); // WorldClient.tick()
                } catch (Throwable ignored) {}
            }
        } finally {
            allowReplayWorldTick = false;
        }
    }

    private static ReplayTimeline autoOpenedEndMenuForTimeline = null;

    private static void closeReplayScreenSafely(Minecraft mc) {
        if (mc == null) return;
        if (mc.f_28396371 != null) {
            if (mc.f_28396371.f_29439708 != null) {
                mc.f_28396371.f_29439708.m_74385138(null);
            }
            if (mc.f_28396371.f_25936683 != null && mc.f_28396371.f_25936683 != mc.f_28396371.f_67740326) {
                try {
                    mc.f_28396371.f_25936683.m_26930445(mc.f_28396371);
                } catch (Throwable ignored) {}
                mc.f_28396371.f_25936683 = mc.f_28396371.f_67740326;
            }
        }
        if (mc.f_70816363 != null) {
            mc.m_52715402(null);
        }
    }

    public static float getInterpolatedZoomFactor() {
        if (!playing || timeline == null || timeline.frames.isEmpty()) return 1.0f;
        int idx0 = Math.max(0, Math.min(timeline.frames.size() - 1, frameCursor));
        ReplayTimeline.FrameEvent f0 = timeline.frames.get(idx0);
        ReplayTimeline.FrameEvent f1 = (idx0 + 1 < timeline.frames.size()) ? timeline.frames.get(idx0 + 1) : f0;
        float alpha = 0f;
        if (f1 != f0 && !paused) {
            long span = f1.relTimeNs - f0.relTimeNs;
            if (span > 0L && span <= 250_000_000L) {
                alpha = (float) Math.max(0.0, Math.min(1.0, (double) (getEffectiveClockNs() - f0.relTimeNs) / (double) span));
            }
        }
        return lerp(f0.zoomFactor, f1.zoomFactor, alpha);
    }

    public static long getEffectiveClockNs() {
        if (paused || ReplayPlusConfig.INSTANCE.originalFramePacing) {
            return clockNs;
        }
        return quantizeFixed60FpsClockNs(clockNs, timeline != null ? timeline.durationNs : Long.MAX_VALUE);
    }

    public static long quantizeFixed60FpsClockNs(long rawClockNs, long durationNs) {
        if (rawClockNs <= 0L) return 0L;
        long snapped = (rawClockNs / FIXED_60FPS_STEP_NS) * FIXED_60FPS_STEP_NS;
        return durationNs > 0L && rawClockNs >= durationNs ? durationNs : snapped;
    }

    public static void onRenderFrameStart(Minecraft mc) {
        if (!playing || timeline == null || mc == null) return;
        pulseKeepAliveToNetworkListeners();
        if (mc.m_55181026() != null && mc.m_55181026() != replayNetHandler) {
            stopPlayback(false);
            return;
        }

        long nowNs = System.nanoTime();
        long liveDt = lastWallNs > 0L ? Math.max(0L, Math.min(100_000_000L, nowNs - lastWallNs)) : 16_666_667L;
        lastWallNs = nowNs;

        boolean reachedEndNow = false;
        if (!paused) {
            long nextClock = clockNs + Math.round((double) liveDt * playbackSpeed);
            if (nextClock >= timeline.durationNs) {
                nextClock = timeline.durationNs;
                paused = true;
                if (autoOpenedEndMenuForTimeline != timeline) {
                    autoOpenedEndMenuForTimeline = timeline;
                    reachedEndNow = true;
                }
            }
            long renderTargetNs = ReplayPlusConfig.INSTANCE.originalFramePacing
                    ? nextClock
                    : quantizeFixed60FpsClockNs(nextClock, timeline.durationNs);
            fastForwardTo(mc, renderTargetNs, false);
            clockNs = nextClock;
            timeline.preloadNextSegmentIfNeeded(clockNs);
        } else {
            if (frameCursor < timeline.frames.size()) {
                applyInterpolatedFrameState(mc);
            }
        }
        closeTransientReplayScreens(mc);
        if (reachedEndNow) {
            OsCursorCapture.setHardwareCursorHidden(false);
            if (!(mc.f_70816363 instanceof net.replayplus.gui.ReplayManagerScreen)
                    && !(mc.f_70816363 instanceof net.replayplus.gui.ReplayFilterScreen)) {
                net.replayplus.ReplayPlusMod.openManagerScreen();
            }
            return;
        }
        OsCursorCapture.setHardwareCursorHidden(!paused && (mc.f_70816363 instanceof C_87711245));
    }

    public static void onAfterTimerUpdate(Minecraft mc) {
        if (!playing || timeline == null || mc == null) return;
        C_82837181 timer = ((IAccessorMinecraft) mc).getTimer();
        if (timer != null) {
            timer.f_09102819 = resolveReplayPartialTicks();
        }
        if (frameCursor < timeline.frames.size()) {
            applyInterpolatedFrameState(mc);
        }
    }

    public static void onBeforeRenderWorld(Minecraft mc) {
        if (!playing || timeline == null || mc == null) return;
        C_82837181 timer = ((IAccessorMinecraft) mc).getTimer();
        if (timer != null) {
            timer.f_09102819 = resolveReplayPartialTicks();
        }
        if (frameCursor < timeline.frames.size()) {
            applyInterpolatedFrameState(mc);
        }
        if (mc.f_28396371 != null) {
            mc.m_07664876(mc.f_28396371);
        }
        closeTransientReplayScreens(mc);
        OsCursorCapture.setHardwareCursorHidden(!paused && (mc.f_70816363 instanceof C_87711245));
    }

    private static float resolveReplayPartialTicks() {
        return (float) ((double) (getEffectiveClockNs() % NS_PER_TICK) / (double) NS_PER_TICK);
    }

    private static void closeTransientReplayScreens(Minecraft mc) {
        if (mc.f_70816363 instanceof C_67960412 && mc.f_26407825 != null && mc.f_28396371 != null) {
            mc.m_52715402(null);
            return;
        }
        if (timeline == null || frameCursor >= timeline.frames.size()) return;
        ReplayTimeline.FrameEvent f = timeline.frames.get(frameCursor);

        // Open client-only GuiInventory when recorded player opened Inventory (E), if no other GUI is open
        boolean wantInventory = isInventoryFrame(f);
        if (!paused && wantInventory && prevObservedGuiKind != f.guiKind
                && mc.f_70816363 == null && mc.f_28396371 != null) {
            try {
                mc.m_52715402(new C_85589673(mc.f_28396371));
                containerSawActiveFrame = true;
            } catch (Throwable ignored) {}
        }
        prevObservedGuiKind = f.guiKind;

        if (mc.f_70816363 instanceof C_87711245) {
            if (f.guiKind == 2 || f.guiKind == 3) {
                containerSawActiveFrame = true;
            } else if (f.guiKind == 0 && (containerSawActiveFrame || !serverContainerOpen)) {
                closeReplayScreenSafely(mc);
                serverContainerOpen = false;
                containerSawActiveFrame = false;
            }
        } else if (!serverContainerOpen) {
            containerSawActiveFrame = false;
            if (mc.f_70816363 == null && mc.f_28396371 != null && mc.f_28396371.f_25936683 != mc.f_28396371.f_67740326) {
                mc.f_28396371.f_25936683 = mc.f_28396371.f_67740326;
                if (mc.f_28396371.f_29439708 != null) {
                    mc.f_28396371.f_29439708.m_74385138(null);
                }
            }
        }
    }

    /**
     * Resolves interpolated recorded GUI cursor coordinates in Minecraft scaled-GUI space,
     * or returns {@code null} when paused/inactive/unrecorded.
     */
    public static int[] getRecordedGuiCursorPos(C_85740840 screen) {
        if (!playing || timeline == null || timeline.frames.isEmpty() || screen == null) return null;
        if (paused) return null;
        int idx0 = Math.max(0, Math.min(timeline.frames.size() - 1, frameCursor));
        ReplayTimeline.FrameEvent f0 = timeline.frames.get(idx0);
        if (f0.guiMouseX < 0f || f0.guiMouseY < 0f) return null;

        ReplayTimeline.FrameEvent f1 = (idx0 + 1 < timeline.frames.size()) ? timeline.frames.get(idx0 + 1) : f0;
        float alpha = 0f;
        if (f1 != f0 && !paused && f1.guiMouseX >= 0f && f1.guiMouseY >= 0f) {
            long span = f1.relTimeNs - f0.relTimeNs;
            if (span > 0L && span <= 250_000_000L) {
                alpha = (float) Math.max(0.0, Math.min(1.0, (double) (clockNs - f0.relTimeNs) / (double) span));
            }
        }
        float nx = lerp(f0.guiMouseX, f1.guiMouseX >= 0f ? f1.guiMouseX : f0.guiMouseX, alpha);
        float ny = lerp(f0.guiMouseY, f1.guiMouseY >= 0f ? f1.guiMouseY : f0.guiMouseY, alpha);

        int cx = Math.round(nx * screen.f_05230747);
        int cy = Math.round(ny * screen.f_07021018);
        return new int[]{cx, cy};
    }

    public static int overrideGuiMouseX(C_85740840 screen, int fallback) {
        int[] pos = getRecordedGuiCursorPos(screen);
        return pos != null ? pos[0] : fallback;
    }

    public static int overrideGuiMouseY(C_85740840 screen, int fallback) {
        int[] pos = getRecordedGuiCursorPos(screen);
        return pos != null ? pos[1] : fallback;
    }

    public static void renderRecordedGuiCursor(C_85740840 screen) {
        int[] pos = getRecordedGuiCursorPos(screen);
        if (pos == null) return;
        int idx0 = Math.max(0, Math.min(timeline.frames.size() - 1, frameCursor));
        ReplayTimeline.FrameEvent f0 = timeline.frames.get(idx0);
        int cx = pos[0];
        int cy = pos[1];

        C_37925375.m_55305366(); // GlStateManager.pushMatrix
        C_37925375.m_04437956(); // GlStateManager.disableLighting
        C_37925375.m_21251773(); // GlStateManager.disableDepth
        C_37925375.m_64365553(1.0f, 1.0f, 1.0f, 1.0f);
        C_37925375.m_36201038(0f, 0f, 400f); // draw above container items/tooltips
        boolean clicked = f0.lmbDown || f0.rmbDown;
        if (!OsCursorCapture.renderSystemCursor(Minecraft.m_20213497(), cx, cy, clicked)) {
            int fill = clicked ? 0xFF38BDF8 : 0xFFFFFFFF;
            drawPointerCursor(cx, cy, fill, 0xFF000000);
        }
        C_37925375.m_62426402(); // GlStateManager.enableDepth
        C_37925375.m_58735801(); // GlStateManager.enableLighting
        C_37925375.m_23590488(); // GlStateManager.popMatrix
    }

    // Classic diagonal arrow pointer spans relative to (0,0) hotspot: {dx0, dx1Exclusive}
    private static final int[][] CURSOR_OUTLINE_SPANS = {
        {0, 1}, {0, 2}, {0, 3}, {0, 4}, {0, 5}, {0, 6}, {0, 7}, {0, 8}, {0, 9}, {0, 10}, {0, 11},
        {0, 7}, {0, 3}, {4, 8}, {0, 2}, {4, 8}, {5, 9}, {5, 9}, {6, 9}
    };
    private static final int[] CURSOR_OUTLINE_Y = {
        0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10,
        11, 12, 12, 13, 13, 14, 15, 16
    };
    private static final int[][] CURSOR_FILL_SPANS = {
        {1, 2}, {1, 3}, {1, 4}, {1, 5}, {1, 6}, {1, 7}, {1, 8}, {1, 9}, {1, 6},
        {1, 3}, {4, 6}, {1, 2}, {5, 7}, {5, 7}, {6, 8}, {6, 8}
    };
    private static final int[] CURSOR_FILL_Y = {
        2, 3, 4, 5, 6, 7, 8, 9, 10,
        11, 11, 12, 12, 13, 14, 15
    };

    private static void drawPointerCursor(int cx, int cy, int fillColor, int outlineColor) {
        for (int i = 0; i < CURSOR_OUTLINE_SPANS.length; i++) {
            int y = cy + CURSOR_OUTLINE_Y[i];
            C_29058632.m_57734177(cx + CURSOR_OUTLINE_SPANS[i][0], y, cx + CURSOR_OUTLINE_SPANS[i][1], y + 1, outlineColor);
        }
        for (int i = 0; i < CURSOR_FILL_SPANS.length; i++) {
            int y = cy + CURSOR_FILL_Y[i];
            C_29058632.m_57734177(cx + CURSOR_FILL_SPANS[i][0], y, cx + CURSOR_FILL_SPANS[i][1], y + 1, fillColor);
        }
    }

    public static void onRenderFrameEnd(Minecraft mc) {
        if (!playing || mc == null) return;
        if (mc.f_70816363 == null) {
            ReplayControlOverlay.render(mc);
        }
    }

    public static void onClientTick(Minecraft mc) {
        if (!playing || timeline == null || mc == null) return;
    }

    private static final int MAX_CLIENTBOUND_PLAY_PACKET_ID = 73;
    private static final boolean[] ALLOWED_PLAY_PACKETS = buildAllowedPlayPacketTable();

    private static boolean[] buildAllowedPlayPacketTable() {
        boolean[] table = new boolean[MAX_CLIENTBOUND_PLAY_PACKET_ID + 1];
        for (int i = 0; i <= MAX_CLIENTBOUND_PLAY_PACKET_ID; i++) {
            table[i] = true;
        }
        // Block non-visual, connection-mutating, local-file/resource-pack, or interactive GUI hijack packets
        table[50] = false; // S32 ConfirmTransaction
        table[54] = false; // S36 SignEditorOpen (opens sign editor GUI on viewer)
        table[58] = false; // S3A TabComplete
        table[63] = false; // S3F CustomPayload (MC|BOpen, MC|Brand, MC|TrList, arbitrary channels)
        table[64] = false; // S40 Disconnect (closes connection / switches to Disconnected screen)
        table[70] = false; // S46 SetCompression (mutates Netty compression pipeline)
        table[72] = false; // S48 ResourcePackSend (level:// local saves probe or remote zip download)
        return table;
    }

    public static boolean isPacketAllowedForReplay(int packetId) {
        return packetId >= 0 && packetId <= MAX_CLIENTBOUND_PLAY_PACKET_ID && ALLOWED_PLAY_PACKETS[packetId];
    }

    public static void sanitizeChatComponent(C_95231345 component) {
        sanitizeChatComponent(component, 0);
    }

    private static void sanitizeChatComponent(C_95231345 component, int depth) {
        if (component == null || depth > 64) return;
        C_50927867 style = component.m_07293437();
        if (style != null && style.m_71913557() != null) {
            style.m_77998104(null);
        }
        List<C_95231345> siblings = component.m_45452323();
        if (siblings != null) {
            for (int i = 0; i < siblings.size(); i++) {
                sanitizeChatComponent(siblings.get(i), depth + 1);
            }
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void dispatchPacket(ReplayTimeline.PacketEvent pe, boolean suppressSounds, boolean coarseSnap) {
        if (replayNetHandler == null || pe == null || !isPacketAllowedForReplay(pe.packetId)) return;
        ByteBuf raw = null;
        try {
            C_03562565 pkt = C_98834311.f_21760349.m_04439178(C_35369014.f_38007858, pe.packetId);
            if (pkt == null) return;
            if (pkt instanceof C_81132206) {
                if (suppressSounds || !timeline.clientSounds.isEmpty()) {
                    return;
                }
            }
            if (pe.packetId == 1 || pe.packetId == 7) {
                // Cross-world / server transition during playback: reset transient per-world tracking cleanly
                Minecraft mcWorldSwitch = Minecraft.m_20213497();
                if (mcWorldSwitch != null && mcWorldSwitch.f_26407825 != null) {
                    closeReplayScreenSafely(mcWorldSwitch);
                    serverContainerOpen = false;
                    containerSawActiveFrame = false;
                    hasWalkAnchor = false;
                    armInertiaInitialized = false;
                    knownNonPlayerIds.clear();
                    spawnedPlayerUuids.clear();
                    pendingEquipmentByEntityId.clear();
                    entityDiedAtNs.clear();
                }
            }
            if (pe.packetId == 45) { // S2DPacketOpenWindow
                serverContainerOpen = true;
                containerSawActiveFrame = false;
            } else if (pe.packetId == 46) { // S2EPacketCloseWindow
                serverContainerOpen = false;
                containerSawActiveFrame = false;
            }

            raw = Unpooled.wrappedBuffer(pe.data);
            C_04635774 buf = new C_04635774(raw);
            pkt.m_13296744(buf);

            if (replayChannel != null && replayChannel.isOpen()) {
                try {
                    Minecraft mcInst = Minecraft.m_20213497();
                    if (mcInst != null && mcInst.m_55181026() != null
                            && replayChannel.pipeline().get("enchant_sniffer") == null) {
                        ensureExternalEnchantSnifferInjected(mcInst);
                    }
                    replayChannel.pipeline().fireChannelRead(pkt);
                } catch (Throwable ignored) {}
                if ((clockNs - getTrimOriginNs()) >= 10_000_000_000L) {
                    resetExternalEnchantDetector(true);
                }
            }

            if (pkt instanceof C_70759607) {
                trackPlayerListPacket((C_70759607) pkt);
            } else if (pkt instanceof C_21829382) {
                C_21829382 eqPkt = (C_21829382) pkt;
                Minecraft mcEq = Minecraft.m_20213497();
                if (mcEq != null && mcEq.f_26407825 != null && mcEq.f_26407825.m_99124674(eqPkt.m_17125344()) == null) {
                    pendingEquipmentByEntityId
                            .computeIfAbsent(eqPkt.m_17125344(), k -> new LinkedHashMap<>())
                            .put(eqPkt.m_70397643(), eqPkt.m_10776202());
                }
            } else if (pkt instanceof C_47185453) {
                C_95231345 comp = ((C_47185453) pkt).m_02570234();
                if (comp != null) {
                    sanitizeChatComponent(comp);
                    ReplayFormat.recordRecentChat(recentDispatchedChats, comp.m_42269114(), clockNs);
                }
            }

            UUID tempAddedUuid = null;
            boolean tempSynthetic = false;
            int spawnedPlayerEntityId = -1;
            int spawnReplaceEntityId = -1;
            List<C_42232651> pendingDestroyedEntities = null;

            if (pkt instanceof C_18608044) {
                C_18608044 spawnPkt = (C_18608044) pkt;
                UUID pidUuid = spawnPkt.m_88852035();
                spawnedPlayerEntityId = spawnPkt.m_29878225();
                spawnReplaceEntityId = spawnedPlayerEntityId;
                entityDiedAtNs.remove(spawnedPlayerEntityId);
                if (pidUuid != null) {
                    if (replayNetHandler.m_00890679(pidUuid) == null) {
                        tempSynthetic = injectTempPlayerInfo(pidUuid);
                        tempAddedUuid = pidUuid;
                    }
                    spawnedPlayerUuids.add(pidUuid);
                }
            } else if (pkt instanceof C_03408293) {
                int oid = ((C_03408293) pkt).m_65361835();
                spawnReplaceEntityId = oid;
                knownNonPlayerIds.add(oid);
                entityDiedAtNs.remove(oid);
            } else if (pkt instanceof C_78776045) {
                int mid = ((C_78776045) pkt).m_70417740();
                spawnReplaceEntityId = mid;
                knownNonPlayerIds.add(mid);
                entityDiedAtNs.remove(mid);
            } else if (pe.packetId == 26 && pe.data != null && pe.data.length >= 5) {
                // S1APacketEntityStatus: status 3 = entity death
                int deadId = ((pe.data[0] & 0xFF) << 24)
                        | ((pe.data[1] & 0xFF) << 16)
                        | ((pe.data[2] & 0xFF) << 8)
                        | (pe.data[3] & 0xFF);
                if (pe.data[4] == 3) {
                    entityDiedAtNs.putIfAbsent(deadId, pe.relTimeNs);
                }
            } else if (!timelineHasSpawnPlayer) {
                handleLegacyMissingPlayerSpawn(pkt);
            }

            Minecraft mcPre = Minecraft.m_20213497();
            if (mcPre != null && mcPre.f_26407825 != null) {
                if (spawnReplaceEntityId > 0
                        && (mcPre.f_28396371 == null || spawnReplaceEntityId != mcPre.f_28396371.m_27036738())) {
                    C_42232651 prevEnt = mcPre.f_26407825.m_99124674(spawnReplaceEntityId);
                    if (prevEnt != null) {
                        detachEntitySafely(mcPre.f_26407825, mcPre, prevEnt, true);
                    }
                } else if (pkt instanceof C_97598839) {
                    int[] ids = ((C_97598839) pkt).m_86074015();
                    if (ids != null && ids.length > 0) {
                        pendingDestroyedEntities = new ArrayList<>(ids.length);
                        for (int did : ids) {
                            C_42232651 dent = mcPre.f_26407825.m_99124674(did);
                            if (dent != null) {
                                pendingDestroyedEntities.add(dent);
                            } else {
                                entityDiedAtNs.remove(did);
                            }
                        }
                    }
                } else if (pkt instanceof C_70193960) {
                    int cid = ((C_70193960) pkt).m_31339429();
                    C_42232651 cent = mcPre.f_26407825.m_99124674(cid);
                    if (cent != null) {
                        pendingDestroyedEntities = Collections.singletonList(cent);
                    } else {
                        entityDiedAtNs.remove(cid);
                    }
                }
            }

            internalWorldChange = true;
            try {
                if (pkt instanceof C_78726810) { // S30PacketWindowItems: clear cursor item to prevent double-pickup desync
                    Minecraft mcInv = Minecraft.m_20213497();
                    if (mcInv != null && mcInv.f_28396371 != null) {
                        if (mcInv.f_28396371.f_67740326 != null && mcInv.f_28396371.f_67740326.f_66294390 != 0) {
                            mcInv.f_28396371.f_67740326.f_66294390 = 0;
                        }
                        if (((C_78726810) pkt).m_27084298() != 0
                                && mcInv.f_28396371.f_25936683 == mcInv.f_28396371.f_67740326) {
                            // Never apply a chest S30 directly into ContainerPlayer if the chest window wasn't opened
                            return;
                        }
                        if (mcInv.f_28396371.f_29439708 != null) {
                            mcInv.f_28396371.f_29439708.m_74385138(null);
                        }
                    }
                }
                pkt.m_04853589(replayNetHandler);
                if (pe.packetId == 1 || pe.packetId == 7) {
                // Cross-world / server transition during playback: reset transient per-world tracking cleanly
                Minecraft mcWorldSwitch = Minecraft.m_20213497();
                if (mcWorldSwitch != null && mcWorldSwitch.f_26407825 != null) {
                    closeReplayScreenSafely(mcWorldSwitch);
                    serverContainerOpen = false;
                    containerSawActiveFrame = false;
                    hasWalkAnchor = false;
                    armInertiaInitialized = false;
                    knownNonPlayerIds.clear();
                    spawnedPlayerUuids.clear();
                    pendingEquipmentByEntityId.clear();
                    entityDiedAtNs.clear();
                }
            }
            if (pe.packetId == 45) { // S2DPacketOpenWindow
                    Minecraft mcOpen = Minecraft.m_20213497();
                    if (mcOpen != null && mcOpen.f_28396371 != null && mcOpen.f_28396371.f_67740326 != null
                            && mcOpen.f_28396371.f_67740326.f_66294390 != 0) {
                        // Prevent canceled displayGuiScreen from leaving ContainerPlayer.windowId corrupted
                        mcOpen.f_28396371.f_67740326.f_66294390 = 0;
                    }
                } else if (pe.packetId == 46) { // S2EPacketCloseWindow: always reset openContainer and cursor
                    Minecraft mcClose = Minecraft.m_20213497();
                    if (mcClose != null && mcClose.f_28396371 != null) {
                        if (mcClose.f_28396371.f_67740326 != null) {
                            mcClose.f_28396371.f_67740326.f_66294390 = 0;
                            mcClose.f_28396371.f_25936683 = mcClose.f_28396371.f_67740326;
                        }
                        if (mcClose.f_28396371.f_29439708 != null) {
                            mcClose.f_28396371.f_29439708.m_74385138(null);
                        }
                    }
                } else if (pkt instanceof C_75191757) {
                    C_75191757 setSlot = (C_75191757) pkt;
                    if (setSlot.m_39751523() == 0 && setSlot.m_40505239() >= 5 && setSlot.m_40505239() < 36) {
                        Minecraft mcSlot = Minecraft.m_20213497();
                        if (mcSlot != null && mcSlot.f_28396371 != null && mcSlot.f_28396371.f_67740326 != null
                                && mcSlot.f_28396371.f_25936683 != mcSlot.f_28396371.f_67740326) {
                            // Server sent armor/backpack slot update for windowId=0 while a chest was still closing/open
                            mcSlot.f_28396371.f_67740326.m_39704747(setSlot.m_40505239(), setSlot.m_64707080());
                        }
                    }
                }
            } finally {
                internalWorldChange = false;
            }

            if (tempAddedUuid != null && !activeTabUuids.contains(tempAddedUuid)) {
                removePlayerInfoFromTabList(tempAddedUuid);
            }
            if (tempSynthetic && spawnedPlayerEntityId > 0) {
                Minecraft mc = Minecraft.m_20213497();
                if (mc != null && mc.f_26407825 != null) {
                    C_42232651 ent = mc.f_26407825.m_99124674(spawnedPlayerEntityId);
                    if (ent != null) {
                        ent.m_52786997(false);
                    }
                }
            }
            if (spawnedPlayerEntityId > 0) {
                flushPendingEquipmentForEntity(spawnedPlayerEntityId);
            }
            Minecraft mcPost = Minecraft.m_20213497();
            if (mcPost != null && mcPost.f_26407825 != null) {
                C_34399650 wcPost = mcPost.f_26407825;
                if (pendingDestroyedEntities != null) {
                    for (int di = 0; di < pendingDestroyedEntities.size(); di++) {
                        detachEntitySafely(wcPost, mcPost, pendingDestroyedEntities.get(di), true);
                    }
                }
                if (coarseSnap) {
                    int movedEid = -1;
                    if (pkt instanceof C_14614014) {
                        movedEid = ((C_14614014) pkt).m_55292927();
                    } else if (pkt instanceof C_48216712) {
                        movedEid = ((IAccessorPacketEntity) pkt).getEntityId();
                    }
                    if (movedEid > 0 && (mcPost.f_28396371 == null || movedEid != mcPost.f_28396371.m_27036738())) {
                        C_42232651 movedEnt = wcPost.m_99124674(movedEid);
                        if (movedEnt != null) {
                            snapEntityToLatestTarget(wcPost, movedEnt);
                        }
                    }
                }
                if (pkt instanceof C_62858513 && ((C_62858513) pkt).m_60153920() != 0 && wcPost.f_97717459 != null) {
                    int loadedCx = ((C_62858513) pkt).m_57439980();
                    int loadedCz = ((C_62858513) pkt).m_99922600();
                    for (C_42232651 ent : new ArrayList<>(wcPost.f_97717459)) {
                        if (ent == null || ent == mcPost.f_28396371 || ent.f_42219270) continue;
                        int ecx = (int) Math.floor(ent.f_78826675 / 16.0);
                        int ecz = (int) Math.floor(ent.f_97691941 / 16.0);
                        if (ecx == loadedCx && ecz == loadedCz) {
                            try { wcPost.m_15238577(ent, false); } catch (Throwable ignored) {}
                        }
                    }
                    if (wcPost instanceof IAccessorWorldClient) {
                        Set<C_42232651> allPost = ((IAccessorWorldClient) wcPost).getEntityList();
                        if (allPost != null) {
                            for (C_42232651 ent : new ArrayList<>(allPost)) {
                                if (ent != null && !(ent instanceof C_57778754)
                                        && !ent.f_42219270 && wcPost.m_99124674(ent.m_27036738()) == ent
                                        && !wcPost.f_97717459.contains(ent)) {
                                    int ecx = (int) Math.floor(ent.f_78826675 / 16.0);
                                    int ecz = (int) Math.floor(ent.f_97691941 / 16.0);
                                    if (ecx == loadedCx && ecz == loadedCz) {
                                        ent.f_01494961 = true;
                                        try { wcPost.m_09670988(ent); } catch (Throwable ignored) {}
                                    }
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable t) {
            if (packetErrorLogBudget > 0) {
                packetErrorLogBudget--;
                System.err.println("[ReplayF] Packet dispatch error (pid=0x" + Integer.toHexString(pe.packetId) + "): " + t);
            }
        } finally {
            if (raw != null) {
                try { raw.release(); } catch (Throwable ignored) {}
            }
        }
    }

    private static void trackPlayerListPacket(C_70759607 s38) {
        C_70759607.C_20916865 action = s38.m_57710028();
        if (action == null || s38.m_38996671() == null) return;
        for (C_70759607.C_05019996 item : s38.m_38996671()) {
            if (item == null || item.m_76633095() == null || item.m_76633095().getId() == null) continue;
            UUID id = item.m_76633095().getId();
            if (action == C_70759607.C_20916865.f_17390376) {
                knownProfilesByUuid.put(id, item.m_76633095());
                activeTabUuids.add(id);
            } else if (action == C_70759607.C_20916865.f_38385708) {
                activeTabUuids.remove(id);
            }
        }
    }

    private static boolean injectTempPlayerInfo(UUID uuid) {
        if (uuid == null || replayNetHandler == null) return false;
        if (replayNetHandler.m_00890679(uuid) != null) return false;
        GameProfile known = knownProfilesByUuid.get(uuid);
        boolean synthetic = (known == null);
        GameProfile gp = known != null ? known : new GameProfile(uuid, "");
        try {
            C_70759607 tabPkt = new C_70759607();
            ((IAccessorS38PacketPlayerListItem) tabPkt).setAction(C_70759607.C_20916865.f_17390376);
            tabPkt.m_38996671().add(tabPkt.new C_05019996(
                    gp,
                    0,
                    C_06007608.C_36868821.f_41548459,
                    null
            ));
            tabPkt.m_99991903(replayNetHandler);
        } catch (Throwable ignored) {}
        return synthetic;
    }

    private static void removePlayerInfoFromTabList(UUID uuid) {
        if (uuid == null || replayNetHandler == null) return;
        try {
            Map<UUID, C_97147141> map = ((IAccessorNetHandlerPlayClient) replayNetHandler).getPlayerInfoMap();
            if (map != null) {
                map.remove(uuid);
            }
        } catch (Throwable ignored) {}
    }

    private static void handleLegacyMissingPlayerSpawn(C_03562565<?> pkt) {
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null || mc.f_26407825 == null || replayNetHandler == null) return;
        int entityId = -1;
        int fixedX = 0, fixedY = 2048, fixedZ = 0;
        byte yawByte = 0, pitchByte = 0;
        if (pkt instanceof C_14614014) {
            C_14614014 tp = (C_14614014) pkt;
            entityId = tp.m_55292927();
            fixedX = tp.m_71604511();
            fixedY = tp.m_93455211();
            fixedZ = tp.m_03604812();
            yawByte = tp.m_97453725();
            pitchByte = tp.m_07498799();
        } else if (pkt instanceof C_48216712) {
            entityId = ((IAccessorPacketEntity) pkt).getEntityId();
        } else if (pkt instanceof C_21829382) {
            entityId = ((C_21829382) pkt).m_17125344();
        } else if (pkt instanceof C_44929569) {
            entityId = ((C_44929569) pkt).m_18157545();
        }
        if (entityId <= 0 || knownNonPlayerIds.contains(entityId)) return;
        if (mc.f_28396371 != null && entityId == mc.f_28396371.m_27036738()) return;
        if (mc.f_26407825.m_99124674(entityId) != null) return;

        GameProfile picked = pickUnspawnedProfile(mc);
        boolean synthetic = false;
        if (picked == null) {
            picked = new GameProfile(UUID.randomUUID(), "");
            synthetic = true;
        }
        boolean wasInTab = replayNetHandler.m_00890679(picked.getId()) != null;
        if (!wasInTab) {
            injectTempPlayerInfo(picked.getId());
        }
        spawnedPlayerUuids.add(picked.getId());

        ByteBuf raw = null;
        try {
            raw = Unpooled.buffer(64);
            C_04635774 buf = new C_04635774(raw);
            buf.m_33842999(entityId);
            buf.m_68229041(picked.getId());
            buf.writeInt(fixedX);
            buf.writeInt(fixedY);
            buf.writeInt(fixedZ);
            buf.writeByte(yawByte);
            buf.writeByte(pitchByte);
            buf.writeShort(0);
            buf.writeByte(127);

            C_18608044 spawnPkt = new C_18608044();
            spawnPkt.m_13296744(buf);
            spawnPkt.m_80653269(replayNetHandler);
        } catch (Throwable ignored) {
        } finally {
            if (raw != null) {
                try { raw.release(); } catch (Throwable ignored) {}
            }
        }
        if (!wasInTab || synthetic) {
            removePlayerInfoFromTabList(picked.getId());
        }
        if (synthetic) {
            C_42232651 ent = mc.f_26407825.m_99124674(entityId);
            if (ent != null) {
                ent.m_52786997(false);
            }
        }
        flushPendingEquipmentForEntity(entityId);
    }

    private static void flushPendingEquipmentForEntity(int entityId) {
        Map<Integer, C_88708284> slots = pendingEquipmentByEntityId.remove(entityId);
        if (slots == null || slots.isEmpty()) return;
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null || mc.f_26407825 == null) return;
        C_42232651 ent = mc.f_26407825.m_99124674(entityId);
        if (ent == null) return;
        for (Map.Entry<Integer, C_88708284> en : slots.entrySet()) {
            try {
                ent.m_37260269(en.getKey(), en.getValue());
            } catch (Throwable ignored) {}
        }
    }

    private static void fastAdvanceOtherPotionEffects(Minecraft mc, int ticks) {
        if (mc == null || ticks <= 0) return;
        if (mc.f_26407825 != null && mc.f_26407825.f_51003174 != null) {
            for (C_40996800 p : new ArrayList<>(mc.f_26407825.f_51003174)) {
                if (p != null && p != mc.f_28396371) {
                    advanceLivingPotionEffects(p, ticks);
                }
            }
        }
    }

    private static void advanceLivingPotionEffects(C_74425583 living, int ticks) {
        if (living == null || ticks <= 0) return;
        Collection<C_30281404> effects = living.m_90679760();
        if (effects == null || effects.isEmpty()) return;
        List<Integer> expired = new ArrayList<>();
        for (C_30281404 eff : new ArrayList<>(effects)) {
            if (eff == null) continue;
            IAccessorPotionEffect acc = (IAccessorPotionEffect) (Object) eff;
            int rem = acc.getDuration() - ticks;
            if (rem <= 0) {
                expired.add(eff.m_18765928());
            } else {
                acc.setDuration(rem);
            }
        }
        for (Integer id : expired) {
            try {
                living.m_30631706(id);
            } catch (Throwable ignored) {}
        }
    }

    private static void pulseKeepAliveToNetworkListeners() {
        if (replayNetMgr == null || replayNetHandler == null) return;
        long now = System.currentTimeMillis();
        if ((now - lastKeepAlivePulseMs) < 150L) return;
        lastKeepAlivePulseMs = now;
        try {
            C_03562565<?> keepAlive = C_98834311.f_21760349.m_04439178(C_35369014.f_38007858, 0);
            if (keepAlive != null) {
                ((IAccessorNetworkManager) replayNetMgr).invokeChannelRead0(null, keepAlive);
            }
        } catch (Throwable ignored) {}
    }

    private static GameProfile pickUnspawnedProfile(Minecraft mc) {
        UUID selfId = (mc.f_28396371 != null && mc.f_28396371.m_37763343() != null)
                ? mc.f_28396371.m_37763343().getId()
                : null;
        String selfName = (mc.m_69521290() != null && mc.m_69521290().m_57854410() != null)
                ? mc.m_69521290().m_57854410().getName() : null;
        if (replayNetHandler != null && replayNetHandler.m_14477822() != null) {
            for (C_97147141 info : replayNetHandler.m_14477822()) {
                if (info == null || info.m_15269411() == null) continue;
                GameProfile gp = info.m_15269411();
                if (gp.getId() == null) continue;
                if (selfId != null && selfId.equals(gp.getId())) continue;
                if (selfName != null && selfName.equalsIgnoreCase(gp.getName())) continue;
                if (!spawnedPlayerUuids.contains(gp.getId()) && gp.getId().version() == 4) {
                    return gp;
                }
            }
            for (C_97147141 info : replayNetHandler.m_14477822()) {
                if (info == null || info.m_15269411() == null) continue;
                GameProfile gp = info.m_15269411();
                if (gp.getId() == null) continue;
                if (selfId != null && selfId.equals(gp.getId())) continue;
                if (selfName != null && selfName.equalsIgnoreCase(gp.getName())) continue;
                if (!spawnedPlayerUuids.contains(gp.getId())) {
                    return gp;
                }
            }
        }
        return null;
    }

    private static void applyInterpolatedFrameState(Minecraft mc) {
        if (timeline == null || timeline.frames.isEmpty() || mc.f_28396371 == null) return;
        int idx0 = Math.max(0, Math.min(timeline.frames.size() - 1, frameCursor));
        ReplayTimeline.FrameEvent f0 = timeline.frames.get(idx0);
        ReplayTimeline.FrameEvent f1 = (idx0 + 1 < timeline.frames.size()) ? timeline.frames.get(idx0 + 1) : f0;

        float alpha = 0f;
        if (f1 != f0 && !paused) {
            long span = f1.relTimeNs - f0.relTimeNs;
            if (span > 0L && span <= 250_000_000L) {
                alpha = (float) Math.max(0.0, Math.min(1.0, (double) (getEffectiveClockNs() - f0.relTimeNs) / (double) span));
            }
        }

        double x0 = lerp(f0.prevPosX, f0.posX, f0.partialTicks);
        double y0 = lerp(f0.prevPosY, f0.posY, f0.partialTicks);
        double z0 = lerp(f0.prevPosZ, f0.posZ, f0.partialTicks);
        double x1 = lerp(f1.prevPosX, f1.posX, f1.partialTicks);
        double y1 = lerp(f1.prevPosY, f1.posY, f1.partialTicks);
        double z1 = lerp(f1.prevPosZ, f1.posZ, f1.partialTicks);
        double jumpSq = (x1 - x0) * (x1 - x0) + (y1 - y0) * (y1 - y0) + (z1 - z0) * (z1 - z0);
        if (jumpSq > 64.0) {
            alpha = 0f;
            hasWalkAnchor = false;
            armInertiaInitialized = false;
        }

        double exactX = lerp(x0, x1, alpha);
        double exactY = lerp(y0, y1, alpha);
        double exactZ = lerp(z0, z1, alpha);

        float yaw0 = lerpDeg(f0.prevYaw, f0.yaw, f0.partialTicks);
        float yaw1 = lerpDeg(f1.prevYaw, f1.yaw, f1.partialTicks);
        float exactYaw = lerpDeg(yaw0, yaw1, alpha);

        float pitch0 = lerp(f0.prevPitch, f0.pitch, f0.partialTicks);
        float pitch1 = lerp(f1.prevPitch, f1.pitch, f1.partialTicks);
        float exactPitch = lerp(pitch0, pitch1, alpha);

        float head0 = lerpDeg(f0.prevYawHead, f0.yawHead, f0.partialTicks);
        float head1 = lerpDeg(f1.prevYawHead, f1.yawHead, f1.partialTicks);
        float exactHead = lerpDeg(head0, head1, alpha);

        float body0 = lerpDeg(f0.prevRenderYawOffset, f0.renderYawOffset, f0.partialTicks);
        float body1 = lerpDeg(f1.prevRenderYawOffset, f1.renderYawOffset, f1.partialTicks);
        float exactBody = lerpDeg(body0, body1, alpha);

        float camY0 = lerp(f0.prevCameraYaw, f0.cameraYaw, f0.partialTicks);
        float camY1 = lerp(f1.prevCameraYaw, f1.cameraYaw, f1.partialTicks);
        float exactCamYaw = lerp(camY0, camY1, alpha);

        float limbAmt0 = lerp(f0.prevLimbSwingAmount, f0.limbSwingAmount, f0.partialTicks);
        float limbAmt1 = lerp(f1.prevLimbSwingAmount, f1.limbSwingAmount, f1.partialTicks);
        float exactLimbAmt = lerp(limbAmt0, limbAmt1, alpha);

        float limbSw0 = f0.limbSwing - f0.limbSwingAmount * (1.0f - f0.partialTicks);
        float limbSw1 = f1.limbSwing - f1.limbSwingAmount * (1.0f - f1.partialTicks);
        float exactLimbSwing = lerp(limbSw0, limbSw1, alpha);

        float sw0 = resolveRenderSwing(f0);
        float sw1 = resolveRenderSwing(f1);
        float exactSwing;
        if (!f0.swinging && !f1.swinging && f0.swingProgress == 0f && f1.swingProgress == 0f) {
            exactSwing = 0f;
        } else {
            float sDiff = sw1 - sw0;
            if (sDiff < -0.5f && (f1.swinging || f0.swinging)) sDiff += 1.0f;
            exactSwing = (sw0 + sDiff * alpha) % 1.0f;
            if (exactSwing < 0f) exactSwing += 1.0f;
        }

        ReplayTimeline.FrameEvent ref = alpha >= 0.5f ? f1 : f0;
        C_57778754 p = mc.f_28396371;

        int oldCx = (int) Math.floor(p.f_78826675) >> 4;
        int oldCz = (int) Math.floor(p.f_97691941) >> 4;
        int newCx = (int) Math.floor(exactX) >> 4;
        int newCz = (int) Math.floor(exactZ) >> 4;

        p.f_80637786 = true;
        p.m_70517412(exactX, exactY, exactZ);
        if (mc.f_26407825 != null && (oldCx != newCx || oldCz != newCz)) {
            mc.f_26407825.m_15238577(p, false);
        }

        p.f_59999765 = p.f_09368719 = exactX;
        p.f_90348373 = p.f_93723721 = exactY;
        p.f_88346412 = p.f_84066837 = exactZ;

        p.f_74900774 = p.f_80130373 = exactYaw;
        p.f_45219594 = p.f_03549461 = exactPitch;
        p.f_50412996 = exactHead;
        p.f_21972499 = exactBody;
        p.f_13958226 = p.f_66910494 = 0f; // prevent residual cameraPitch tilt jitter

        if (!armInertiaInitialized) {
            armInertiaInitialized = true;
            p.f_11999391 = p.f_67908378 = exactYaw;
            p.f_67640190 = p.f_96860657 = exactPitch;
        }

        if (!hasWalkAnchor) {
            hasWalkAnchor = true;
            walkAnchorX = exactX;
            walkAnchorZ = exactZ;
        } else if (!paused) {
            double stepDist = Math.hypot(exactX - walkAnchorX, exactZ - walkAnchorZ);
            if (stepDist < 4.0) {
                replayDistanceWalked += stepDist * 0.6;
            }
            walkAnchorX = exactX;
            walkAnchorZ = exactZ;
        }
        p.f_47980428 = p.f_37851489 = (float) replayDistanceWalked;

        float mcPt = resolveReplayPartialTicks();
        IAccessorEntityLivingBase lb = (IAccessorEntityLivingBase) (Object) p;
        lb.setPrevRotationYawHead(exactHead);
        lb.setPrevRenderYawOffset(exactBody);
        lb.setPrevSwingProgress(exactSwing);
        lb.setPrevLimbSwingAmount(exactLimbAmt);
        lb.setLimbSwingAmount(exactLimbAmt);
        lb.setLimbSwing(exactLimbSwing + exactLimbAmt * (1.0f - mcPt));

        IAccessorEntityPlayer ep = (IAccessorEntityPlayer) (Object) p;
        ep.setCameraYaw(exactCamYaw);
        ep.setPrevCameraYaw(exactCamYaw);
        ep.setItemInUseCount(ref.itemInUseCount);
        C_88708284 heldStack = (ref.itemInUseCount > 0 && p.f_29439708 != null) ? p.f_29439708.m_27760697() : null;
        ep.setItemInUse(heldStack);

        p.f_47825615 = ref.onGround;
        p.f_19026405 = exactSwing;
        p.f_06061990 = Math.round(exactSwing * 6.0f);
        p.f_02492148 = ref.swinging;
        p.f_51635995 = ref.hurtTime;
        p.m_22136189(ref.sneaking);
        p.m_48388745(ref.sprinting);
        if (p.f_29439708 != null && ref.heldSlot >= 0 && ref.heldSlot < 9) {
            p.f_29439708.f_13682807 = ref.heldSlot;
        }

        if (mc.f_58088711 != null) {
            int curTpv = mc.f_58088711.f_33865429;
            if (lastAppliedRecordedTpv >= 0 && curTpv != lastAppliedRecordedTpv) {
                viewerTpvOverride = curTpv;
            }
            if (viewerTpvOverride < 0) {
                mc.f_58088711.f_33865429 = ref.thirdPersonView;
                lastAppliedRecordedTpv = ref.thirdPersonView;
            } else {
                lastAppliedRecordedTpv = viewerTpvOverride;
            }
            if (mc.f_58088711.f_34423269 != null) {
                int tabKey = mc.f_58088711.f_34423269.m_31350030();
                boolean viewerTab = mc.f_70816363 == null && tabKey > 0 && Keyboard.isKeyDown(tabKey);
                ((IAccessorKeyBinding) mc.f_58088711.f_34423269).setPressed(ref.tabDown || viewerTab);
            }
        }
        closeTransientReplayScreens(mc);
    }

    private static float resolveRenderSwing(ReplayTimeline.FrameEvent f) {
        float d = f.swingProgress - f.prevSwingProgress;
        if (d < 0f) d += 1.0f;
        return f.prevSwingProgress + d * f.partialTicks;
    }

    private static double lerp(double a, double b, double t) {
        return a + (b - a) * t;
    }

    private static float lerp(float a, float b, float t) {
        return a + (b - a) * t;
    }

    private static float lerpDeg(float a, float b, float t) {
        float d = (b - a) % 360.0f;
        if (d >= 180.0f) d -= 360.0f;
        if (d < -180.0f) d += 360.0f;
        return a + d * t;
    }

    private static void playRecordedClientSound(Minecraft mc, ReplayTimeline.ClientSoundEvent se) {
        if (mc == null || se == null || se.soundName == null || se.soundName.isEmpty()) return;
        try {
            final C_22168528 loc = new C_22168528(se.soundName);
            final C_53396390.C_94767121 att = (se.attenuationType == 0)
                    ? C_53396390.C_94767121.f_76649173
                    : C_53396390.C_94767121.f_83401684;
            mc.m_08508000().m_76360080(new C_53396390() {
                @Override public C_22168528 m_45862396() { return loc; }
                @Override public boolean m_45462145() { return false; }
                @Override public int m_98315263() { return 0; }
                @Override public float m_92241271() { return se.volume; }
                @Override public float m_58504185() { return se.pitch; }
                @Override public float m_25912748() { return se.x; }
                @Override public float m_37489221() { return se.y; }
                @Override public float m_34342839() { return se.z; }
                @Override public C_53396390.C_94767121 m_85273192() { return att; }
            });
        } catch (Throwable ignored) {}
    }

    private static void printLocalChat(Minecraft mc, String formattedMessage) {
        if (mc.f_28396371 != null && formattedMessage != null && mc.f_28235293 != null) {
            if (ReplayFormat.consumeMatchingRecentChat(recentDispatchedChats, formattedMessage, clockNs)) {
                return; // Suppress legacy duplicate REC_CLIENT_CHAT that already arrived via S02PacketChat
            }
            try {
                mc.f_28235293.m_20387035().m_01836522(new C_69136080(formattedMessage));
            } catch (Throwable ignored) {}
        }
    }

    public static void stopPlayback(boolean openReturnScreen) {
        if (!playing) return;
        System.out.println("[ReplayF] Stopping playback (openReturnScreen=" + openReturnScreen + ")");
        playing = false;
        paused = false;
        autoPausedByMenu = false;
        allowReplayWorldTick = false;
        internalWindowClick = false;
        serverContainerOpen = false;
        containerSawActiveFrame = false;
        OneClientHudBridge.restoreAll();
        ExternalModFilterBridge.restoreAll();
        OsCursorCapture.setHardwareCursorHidden(false);
        resetExternalEnchantDetector(false);
        if (replayChannel != null) {
            try { replayChannel.close(); } catch (Throwable ignored) {}
            replayChannel = null;
        }

        Minecraft mc = Minecraft.m_20213497();
        if (mc != null) {
            internalWorldChange = true;
            try {
                try { C_23708450.m_72397208(); } catch (Throwable ignored) {}
                try { ((IAccessorMinecraft) mc).setGamePaused(false); } catch (Throwable ignored) {}
                try { mc.m_08508000().m_51791170(); } catch (Throwable ignored) {}
                try { mc.m_07664876(null); } catch (Throwable ignored) {}
                try { mc.m_85741928(null); } catch (Throwable ignored) {}
                if (openReturnScreen) {
                    mc.m_52715402(returnScreen);
                }
            } finally {
                internalWorldChange = false;
            }
        }
        ReplayTimeline prevTimeline = timeline;
        replayNetHandler = null;
        replayNetMgr = null;
        timeline = null;
        currentMeta = null;
        if (prevTimeline != null) {
            try { prevTimeline.close(); } catch (Throwable ignored) {}
        }
    }

    private static boolean enchantBridgeChecked = false;
    private static Object enchantDetectorInstance = null;
    private static java.lang.reflect.Method enchantInjectMethod = null;
    private static java.lang.reflect.Field enchantNetworkInjectedField = null;
    private static java.lang.reflect.Field enchantInGameField = null;
    private static final List<java.lang.reflect.Field> enchantClearableFields = new ArrayList<>();

    private static synchronized void initExternalEnchantBridge() {
        if (enchantBridgeChecked) return;
        enchantBridgeChecked = true;
        try {
            Class<?> detCls = Class.forName("com.example.loadingmod.features.EnchantDetector");
            String[] colFields = {
                "teamProtection", "teamSharpness", "teamObsidian", "activeTeams",
                "chestplateTracker", "playerProtTracker", "teamProtMemory",
                "chestplateEquipTime", "entityIdToName", "lastTeamProtUpgradeTime",
                "lastEntityHurtTime", "entitySpawnTime", "recentUpgradeHistory"
            };
            for (String fn : colFields) {
                try {
                    java.lang.reflect.Field f = detCls.getDeclaredField(fn);
                    f.setAccessible(true);
                    enchantClearableFields.add(f);
                } catch (Throwable ignored) {}
            }
            enchantNetworkInjectedField = detCls.getDeclaredField("networkInjected");
            enchantNetworkInjectedField.setAccessible(true);
            enchantInGameField = detCls.getDeclaredField("inGame");
            enchantInGameField.setAccessible(true);
            enchantInjectMethod = detCls.getDeclaredMethod("injectPacketSniffer", Minecraft.class);
            enchantInjectMethod.setAccessible(true);

            // Locate live registered EnchantDetector listener instance on MinecraftForge.EVENT_BUS
            try {
                Class<?> mfCls = Class.forName("net.minecraftforge.common.MinecraftForge");
                Object eventBus = mfCls.getField("EVENT_BUS").get(null);
                java.lang.reflect.Field listenersField = eventBus.getClass().getDeclaredField("listeners");
                listenersField.setAccessible(true);
                Object mapObj = listenersField.get(eventBus);
                if (mapObj instanceof Map<?, ?>) {
                    for (Object k : ((Map<?, ?>) mapObj).keySet()) {
                        if (k != null && detCls.isInstance(k)) {
                            enchantDetectorInstance = k;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        } catch (Throwable ignored) {}
    }

    private static void ensureExternalEnchantSnifferInjected(Minecraft mc) {
        initExternalEnchantBridge();
        if (enchantDetectorInstance == null || enchantInjectMethod == null || mc == null) return;
        try {
            enchantInjectMethod.invoke(enchantDetectorInstance, mc);
            if (enchantNetworkInjectedField != null) {
                enchantNetworkInjectedField.setBoolean(enchantDetectorInstance, true);
            }
        } catch (Throwable ignored) {}
    }

    private static void resetExternalEnchantDetector(boolean ensureInGameOnly) {
        initExternalEnchantBridge();
        if (enchantDetectorInstance == null && enchantClearableFields.isEmpty()) return;
        try {
            if (ensureInGameOnly) {
                if (enchantDetectorInstance != null && enchantInGameField != null
                        && !enchantInGameField.getBoolean(enchantDetectorInstance)) {
                    enchantInGameField.setBoolean(enchantDetectorInstance, true);
                }
                return;
            }
            for (java.lang.reflect.Field f : enchantClearableFields) {
                Object obj = f.get(null);
                if (obj instanceof Map<?, ?>) ((Map<?, ?>) obj).clear();
                else if (obj instanceof Collection<?>) ((Collection<?>) obj).clear();
            }
            if (enchantDetectorInstance != null) {
                if (enchantNetworkInjectedField != null) {
                    enchantNetworkInjectedField.setBoolean(enchantDetectorInstance, false);
                }
                if (enchantInGameField != null) {
                    enchantInGameField.setBoolean(enchantDetectorInstance, false);
                }
            }
        } catch (Throwable ignored) {}
    }
}
