package net.replayplus.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.*;
import net.replayplus.ReplayPlusMod;
import net.replayplus.config.ReplayPlusConfig;
import net.replayplus.mixin.accessor.IAccessorChunkProviderClient;
import net.replayplus.mixin.accessor.IAccessorEntityLivingBase;
import net.replayplus.mixin.accessor.IAccessorEntityPlayer;
import net.replayplus.mixin.accessor.IAccessorGuiChat;
import net.replayplus.mixin.accessor.IAccessorMinecraft;
import net.replayplus.mixin.accessor.IAccessorS38PacketPlayerListItem;
import net.replayplus.play.ReplayPlayer;
import net.replayplus.play.ReplayTimeline;
import net.replayplus.storage.ReplayMetadata;
import net.replayplus.storage.ReplayStorage;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.*;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.Deflater;
import java.util.zip.GZIPOutputStream;

/**
 * Low-overhead async ReplayF recorder.
 * Buffers PLAY clientbound packets + per-frame client pose/inputs/delta-time + local chat.
 */
public final class ReplayRecorder {
    private static final class PendingRecord {
        final byte type;
        final long relTimeNs;
        final byte[] payload;

        PendingRecord(byte type, long relTimeNs, byte[] payload) {
            this.type = type;
            this.relTimeNs = relTimeNs;
            this.payload = payload;
        }
    }

    public static final int MAX_WRITER_QUEUE_RECORDS = 131_072;
    public static final long MAX_WRITER_QUEUE_BYTES = 32L * 1024L * 1024L;
    public static final long MAX_PREGAME_TEMP_BYTES = 100L * 1024L * 1024L;
    public static final long SEGMENT_KEYFRAME_INTERVAL_NS = 60_000_000_000L;
    public static final int SEGMENT_KEYFRAME_MAX_RECORDS = 300_000;
    public static final long CLIP_SEGMENT_INTERVAL_NS = 30_000_000_000L;
    public static final long CLIP_MAX_RETENTION_NS = 21L * 60L * 1_000_000_000L;
    private static final long CHECKPOINT_FLUSH_INTERVAL_NS = 3_000_000_000L;

    public static boolean isCriticalRecord(byte type, byte[] payload) {
        if (type == ReplayFormat.REC_MATCH_MARKER || type == ReplayFormat.REC_METADATA
                || type == ReplayFormat.REC_KEYFRAME_PACKET) {
            return true;
        }
        if (type != ReplayFormat.REC_S2C_PACKET || payload == null || payload.length < 4) {
            return false;
        }
        int pid = ((payload[0] & 0xFF) << 24)
                | ((payload[1] & 0xFF) << 16)
                | ((payload[2] & 0xFF) << 8)
                | (payload[3] & 0xFF);
        switch (pid) {
            case 1:  // JoinGame
            case 4:  // EntityEquipment
            case 5:  // SpawnPosition
            case 7:  // Respawn
            case 8:  // PlayerPosLook
            case 9:  // HeldItemChange
            case 12: // SpawnPlayer
            case 14: // SpawnObject
            case 15: // SpawnMob
            case 16: // SpawnPainting
            case 19: // DestroyEntities
            case 28: // EntityMetadata
            case 29: // EntityEffect
            case 30: // RemoveEntityEffect
            case 33: // ChunkData
            case 34: // MultiBlockChange
            case 35: // BlockChange
            case 38: // MapChunkBulk
            case 45: // OpenWindow
            case 46: // CloseWindow
            case 47: // SetSlot
            case 48: // WindowItems
            case 51: // UpdateSign
            case 52: // Maps
            case 53: // UpdateTileEntity
            case 56: // PlayerListItem
            case 59: // ScoreboardObjective
            case 60: // UpdateScore
            case 61: // DisplayScoreboard
            case 62: // Teams
            case 68: // WorldBorder
                return true;
            default:
                return false;
        }
    }

    private static volatile ActiveSession currentSession = null;
    private static volatile ReplayMetadata lastFinishedReplay = null;
    private static volatile long lastFrameWallNs = 0L;
    private static volatile byte[] lastJoinGamePacketPayload = null;
    private static volatile byte[] lastOpenWindowPacketPayload = null;
    private static volatile boolean pendingPregameRotate = false;
    private static final AtomicInteger SESSION_SEQ = new AtomicInteger(0);
    private static final ExecutorService FINALIZE_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ReplayPlus-Finalize");
        t.setDaemon(true);
        return t;
    });
    private static final AtomicReference<Future<?>> lastFinalizeFuture = new AtomicReference<>();
    private static final Deque<ReplayFormat.RecentChatEntry> recentNetworkChats = new ArrayDeque<>();
    private static final ThreadLocal<Integer> networkChatHandleDepth = ThreadLocal.withInitial(() -> 0);

    private static final class ActiveSession {
        final String id;
        final Path tempPath;
        final Path stateSidecarPath;
        final String serverIp;
        final boolean manualMode;
        final long startedWallMs;
        final long startNs;
        final ConcurrentLinkedQueue<PendingRecord> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger queueSize = new AtomicInteger(0);
        final AtomicLong queueBytes = new AtomicLong(0L);
        final AtomicInteger packetCount = new AtomicInteger(0);
        final AtomicInteger frameCount = new AtomicInteger(0);
        final AtomicInteger droppedPackets = new AtomicInteger(0);
        final AtomicInteger droppedFrames = new AtomicInteger(0);
        final AtomicInteger recordsInCurrentSegment = new AtomicInteger(0);
        final Map<Integer, Integer> lastPlayerEquipHash = new HashMap<>();
        int lastSelfInvHash = 0;
        long lastInvSampleNs = 0L;
        long lastEquipSampleNs = 0L;
        volatile boolean matchPromoted = false;
        volatile boolean pregameLimitReached = false;
        volatile long matchStartRelNs = 0L;
        volatile long matchStartedWallMs = 0L;
        volatile long lastRecordRelNs = 0L;
        volatile long lastKeyframeRelNs = 0L;
        volatile long lastWorldTransitionMarkerRelNs = -1L;
        volatile long lastSyntheticJoinRelNs = -1L;
        volatile int worldTransitionCount = 1;
        volatile boolean pendingWorldRefresh = false;
        volatile boolean pausedOnDisconnect = false;
        volatile long pauseStartedWallNs = 0L;
        volatile long totalPausedNs = 0L;
        volatile String gameType = "";
        volatile String mode = "";
        volatile String mapName = "";
        volatile String gameId = "";
        volatile boolean stopWriter = false;
        volatile boolean discardOnStop = false;
        final Thread writerThread;

        ActiveSession(String serverIp) throws IOException {
            this(serverIp, false);
        }

        ActiveSession(String serverIp, boolean manualMode) throws IOException {
            this.startedWallMs = System.currentTimeMillis();
            this.startNs = System.nanoTime();
            this.serverIp = serverIp != null ? serverIp : "";
            this.manualMode = manualMode;
            int seq = SESSION_SEQ.incrementAndGet();
            this.id = "tmp_" + startedWallMs + "_" + seq;
            this.tempPath = ReplayStorage.getReplayDir().resolve(".recording_" + startedWallMs + "_" + seq + ".rplus.tmp");
            this.stateSidecarPath = ReplayStorage.getReplayDir().resolve(".recording_" + startedWallMs + "_" + seq + ".state.json");
            this.writerThread = new Thread(this::runWriterLoop, "ReplayPlus-Writer");
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        boolean enqueue(byte type, long relTimeNs, byte[] payload) {
            if (stopWriter || discardOnStop || payload == null) return false;
            if (pausedOnDisconnect && type != ReplayFormat.REC_MATCH_MARKER && type != ReplayFormat.REC_METADATA) {
                return false;
            }
            if (payload.length > ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) {
                if (type == ReplayFormat.REC_FRAME_STATE) droppedFrames.incrementAndGet();
                else droppedPackets.incrementAndGet();
                return false;
            }
            if (type != ReplayFormat.REC_MATCH_MARKER && type != ReplayFormat.REC_METADATA) {
                if (!matchPromoted && pregameLimitReached) {
                    return false;
                }
                int curSize = queueSize.get();
                long curBytes = queueBytes.get();
                boolean critical = isCriticalRecord(type, payload);
                // Reserve the top 25% of queue headroom exclusively for critical world/chunk/entity/inventory packets
                int softRecords = (MAX_WRITER_QUEUE_RECORDS * 3) / 4;
                long softBytes = (MAX_WRITER_QUEUE_BYTES * 3L) / 4L;
                if ((!critical && (curSize >= softRecords || curBytes + payload.length > softBytes))
                        || curSize >= MAX_WRITER_QUEUE_RECORDS
                        || curBytes + payload.length > MAX_WRITER_QUEUE_BYTES) {
                    if (type == ReplayFormat.REC_FRAME_STATE) {
                        droppedFrames.incrementAndGet();
                    } else {
                        droppedPackets.incrementAndGet();
                    }
                    return false;
                }
            }
            queueSize.incrementAndGet();
            queueBytes.addAndGet(payload.length);
            recordsInCurrentSegment.incrementAndGet();
            lastRecordRelNs = Math.max(lastRecordRelNs, relTimeNs);
            queue.add(new PendingRecord(type, relTimeNs, payload));
            return true;
        }

        private void runWriterLoop() {
            int writtenSinceFlush = 0;
            long writtenRecords = 0L;
            long lastCheckpointFlushNs = System.nanoTime();
            try (DataOutputStream out = new DataOutputStream(fastGzipOut(tempPath, true, Deflater.BEST_SPEED))) {
                out.writeInt(ReplayFormat.MAGIC);
                out.writeInt(ReplayFormat.VERSION);

                while (!stopWriter || !queue.isEmpty()) {
                    PendingRecord rec = queue.poll();
                    if (rec == null) {
                        if (stopWriter) break;
                        long nowNs = System.nanoTime();
                        if (writtenSinceFlush > 0 && (nowNs - lastCheckpointFlushNs) >= CHECKPOINT_FLUSH_INTERVAL_NS) {
                            out.flush();
                            writtenSinceFlush = 0;
                            lastCheckpointFlushNs = nowNs;
                        }
                        try { Thread.sleep(4L); } catch (InterruptedException ignored) {}
                        continue;
                    }
                    queueSize.decrementAndGet();
                    queueBytes.addAndGet(-rec.payload.length);
                    if (discardOnStop) break;
                    if (!matchPromoted && pregameLimitReached && rec.type != ReplayFormat.REC_MATCH_MARKER) {
                        continue;
                    }
                    out.writeByte(rec.type);
                    out.writeLong(rec.relTimeNs);
                    out.writeInt(rec.payload.length);
                    out.write(rec.payload);
                    writtenRecords++;
                    writtenSinceFlush++;
                    if (!matchPromoted && !pregameLimitReached && (writtenRecords & 0xFFL) == 0L) {
                        try {
                            if (Files.exists(tempPath) && Files.size(tempPath) >= MAX_PREGAME_TEMP_BYTES) {
                                pregameLimitReached = true;
                                pendingPregameRotate = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    long nowNs = System.nanoTime();
                    if (rec.type == ReplayFormat.REC_MATCH_MARKER
                            || (writtenSinceFlush >= 1024 && (nowNs - lastCheckpointFlushNs) >= CHECKPOINT_FLUSH_INTERVAL_NS)) {
                        out.flush();
                        writtenSinceFlush = 0;
                        lastCheckpointFlushNs = nowNs;
                    }
                }
                out.flush();
            } catch (Throwable t) {
                t.printStackTrace();
            }
        }
    }

    private ReplayRecorder() {}

    public static boolean isBufferingOrRecording() {
        return currentSession != null;
    }

    public static boolean isActivelyRecording() {
        ActiveSession s = currentSession;
        return (s != null && !s.pausedOnDisconnect) || isClipRecordingActive();
    }

    private static boolean isClipRecordingActive() {
        return ReplayPlusConfig.INSTANCE.enableClipBuffer
                && !clipPausedByDisconnect
                && !ReplayPlayer.isPlayingReplay();
    }

    public static boolean isInActiveMatch() {
        ActiveSession s = currentSession;
        return s != null && s.matchPromoted;
    }

    public static boolean isManualRecording() {
        ActiveSession s = currentSession;
        return s != null && s.manualMode;
    }

    public static boolean isManualPausedOnDisconnect() {
        ActiveSession s = currentSession;
        return s != null && s.manualMode && s.pausedOnDisconnect;
    }

    private static long sessionRelNs(ActiveSession s) {
        if (s == null) return 0L;
        long wallNow = (s.pausedOnDisconnect && s.pauseStartedWallNs > 0L)
                ? s.pauseStartedWallNs
                : System.nanoTime();
        return Math.max(0L, wallNow - s.startNs - s.totalPausedNs);
    }

    public static int getCurrentWorldCount() {
        ActiveSession s = currentSession;
        return s != null ? Math.max(1, s.worldTransitionCount) : 0;
    }

    public static long getCurrentRecordingDurationMs() {
        ActiveSession s = currentSession;
        if (s == null) return 0L;
        long baseNs = (s.matchPromoted && !s.manualMode) ? s.matchStartRelNs : 0L;
        return Math.max(0L, (sessionRelNs(s) - baseNs) / 1_000_000L);
    }

    public static void updateActiveGameId(String gameId) {
        ActiveSession s = currentSession;
        if (s != null && !s.manualMode && gameId != null && !gameId.trim().isEmpty()) {
            s.gameId = gameId.trim();
        }
    }

    public static ReplayMetadata getLastFinishedReplay() {
        return lastFinishedReplay;
    }

    public static synchronized void clearCachedJoinPacket() {
        lastJoinGamePacketPayload = null;
        lastOpenWindowPacketPayload = null;
    }

    public static synchronized void beginArenaBuffer(String serverIp) {
        if (ReplayPlayer.isPlayingReplay()) return;
        ActiveSession existing = currentSession;
        if (existing != null && existing.manualMode) return;
        pendingPregameRotate = false;
        discardCurrent();
        try {
            lastFrameWallNs = System.nanoTime();
            ActiveSession session = new ActiveSession(serverIp, false);
            currentSession = session;
            seedInitialWorldState(session, 0L, false, false);
        } catch (Throwable t) {
            t.printStackTrace();
            currentSession = null;
        }
    }

    public static synchronized boolean beginManualRecording(String serverIp) {
        if (ReplayPlayer.isPlayingReplay()) return false;
        ActiveSession existing = currentSession;
        if (existing != null && existing.manualMode) return false;
        pendingPregameRotate = false;
        if (existing != null) {
            discardCurrent();
        }
        try {
            lastFrameWallNs = System.nanoTime();
            ActiveSession session = new ActiveSession(serverIp, true);
            session.matchPromoted = true;
            session.matchStartedWallMs = session.startedWallMs;
            session.matchStartRelNs = 0L;
            session.gameType = "Manual";
            session.mode = "Manual";
            session.mapName = formatManualMapLabel(serverIp);
            currentSession = session;
            session.enqueue(ReplayFormat.REC_MATCH_MARKER, 0L, new byte[]{ReplayFormat.MARKER_MATCH_START});
            seedInitialWorldState(session, 0L, true, false);
            ReplayMetadata recoverMeta = buildMetadata(session, "", "", 0, 0, 1L, 0L, 0L);
            byte[] metaPayload = ReplayStorage.serializeMetadataJsonBytes(recoverMeta);
            if (metaPayload != null && metaPayload.length <= ReplayTimeline.MAX_METADATA_JSON_BYTES) {
                session.enqueue(ReplayFormat.REC_METADATA, 0L, metaPayload);
            }
            final Path sidecarPath = session.stateSidecarPath;
            FINALIZE_EXECUTOR.submit(() -> ReplayStorage.writeSessionRecoveryState(sidecarPath, recoverMeta));
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            currentSession = null;
            return false;
        }
    }

    private static String formatManualMapLabel(String serverIp) {
        if (serverIp == null || serverIp.trim().isEmpty()) {
            return "Local";
        }
        String clean = serverIp.trim();
        int portIdx = clean.indexOf(':');
        if (portIdx > 0) {
            clean = clean.substring(0, portIdx);
        }
        return clean;
    }

    public static synchronized ReplayMetadata stopManualRecording() {
        ActiveSession s = currentSession;
        if (s == null || !s.manualMode) return null;
        return finalizeMatch(s.gameType, s.mode, s.mapName, "Manual", true);
    }

    public static synchronized void pauseManualOnDisconnect() {
        ActiveSession s = currentSession;
        if (s == null || !s.manualMode || s.pausedOnDisconnect) return;
        s.pausedOnDisconnect = true;
        s.pauseStartedWallNs = System.nanoTime();
        s.lastWorldTransitionMarkerRelNs = -1L;
    }

    public static synchronized void resumeManualAfterReconnect() {
        ActiveSession s = currentSession;
        if (s == null || !s.manualMode || !s.pausedOnDisconnect) return;
        long pauseDur = Math.max(0L, System.nanoTime() - s.pauseStartedWallNs);
        s.totalPausedNs += pauseDur;
        s.pausedOnDisconnect = false;
        s.pauseStartedWallNs = 0L;
        onManualWorldTransition();
    }

    public static synchronized void onManualWorldTransition() {
        ActiveSession s = currentSession;
        if (s == null || !s.manualMode) return;
        if (s.pausedOnDisconnect) {
            long pauseDur = Math.max(0L, System.nanoTime() - s.pauseStartedWallNs);
            s.totalPausedNs += pauseDur;
            s.pausedOnDisconnect = false;
            s.pauseStartedWallNs = 0L;
        }
        long relNs = sessionRelNs(s);
        boolean packetAlreadyStartedSegment = s.lastWorldTransitionMarkerRelNs >= 0L
                && (relNs - s.lastWorldTransitionMarkerRelNs) < 1_500_000_000L;
        if (!packetAlreadyStartedSegment) {
            s.worldTransitionCount++;
            s.lastWorldTransitionMarkerRelNs = relNs;
            s.lastKeyframeRelNs = relNs;
            s.recordsInCurrentSegment.set(0);
            s.enqueue(ReplayFormat.REC_MATCH_MARKER, relNs, new byte[]{ReplayFormat.MARKER_WORLD_TRANSITION});
            seedInitialWorldState(s, relNs, true, false);
        } else {
            s.pendingWorldRefresh = true;
        }
    }

    public static synchronized void tickSegmentedSnapshots(Minecraft mc) {
        tickClipBuffer(mc);
        ActiveSession s = currentSession;
        if (s == null || s.pausedOnDisconnect || (!s.manualMode && !s.matchPromoted) || ReplayPlayer.isPlayingReplay()) return;
        if (mc == null || mc.f_26407825 == null || mc.f_28396371 == null) return;
        long relNs = sessionRelNs(s);
        if (s.pendingWorldRefresh && s.lastWorldTransitionMarkerRelNs >= 0L
                && (relNs - s.lastWorldTransitionMarkerRelNs) >= 500_000_000L) {
            s.pendingWorldRefresh = false;
            seedWorldSupplementIfNeeded(s, mc, relNs);
        }
        long sinceKeyframe = relNs - s.lastKeyframeRelNs;
        int segRecords = s.recordsInCurrentSegment.get();
        if ((sinceKeyframe >= SEGMENT_KEYFRAME_INTERVAL_NS && segRecords >= 200)
                || segRecords >= SEGMENT_KEYFRAME_MAX_RECORDS) {
            s.lastKeyframeRelNs = relNs;
            s.recordsInCurrentSegment.set(0);
            s.enqueue(ReplayFormat.REC_MATCH_MARKER, relNs, new byte[]{ReplayFormat.MARKER_SEGMENT_KEYFRAME});
            seedInitialWorldState(s, relNs, true, true);
        }
    }

    public static synchronized void rotatePregameIfNeeded() {
        if (!pendingPregameRotate) return;
        pendingPregameRotate = false;
        ActiveSession s = currentSession;
        if (s != null && !s.manualMode && !s.matchPromoted && s.pregameLimitReached && !ReplayPlayer.isPlayingReplay()) {
            beginArenaBuffer(s.serverIp);
        }
    }

    private static final Set<String> encodeErrorLogged = Collections.synchronizedSet(new HashSet<>());

    private static void seedWorldSupplementIfNeeded(ActiveSession s, Minecraft mc, long atRelNs) {
        if (s == null || mc == null || mc.f_26407825 == null || mc.f_28396371 == null) return;
        try {
            C_88014908 nh = mc.m_55181026();
            if (nh != null && nh.m_14477822() != null && !nh.m_14477822().isEmpty()) {
                C_70759607 tabPkt = new C_70759607();
                ((IAccessorS38PacketPlayerListItem) tabPkt).setAction(C_70759607.C_20916865.f_17390376);
                for (C_97147141 info : nh.m_14477822()) {
                    if (info == null || info.m_15269411() == null) continue;
                    C_06007608.C_36868821 gt = info.m_10134581() != null
                            ? info.m_10134581()
                            : C_06007608.C_36868821.f_41548459;
                    tabPkt.m_38996671().add(tabPkt.new C_05019996(
                            info.m_15269411(),
                            info.m_77971615(),
                            gt,
                            info.m_93267006()
                    ));
                }
                if (!tabPkt.m_38996671().isEmpty()) {
                    byte[] encodedTab = encodePacket(tabPkt);
                    if (encodedTab != null && s.enqueue(ReplayFormat.REC_S2C_PACKET, atRelNs, encodedTab)) {
                        s.packetCount.incrementAndGet();
                    }
                }
            }
            if (mc.f_28396371.f_67740326 != null) {
                byte[] encodedInv = encodePacket(new C_78726810(0, mc.f_28396371.f_67740326.m_11496191()));
                if (encodedInv != null && s.enqueue(ReplayFormat.REC_S2C_PACKET, atRelNs, encodedInv)) {
                    s.packetCount.incrementAndGet();
                }
            }
            int heldIdx = mc.f_28396371.f_29439708 != null ? mc.f_28396371.f_29439708.f_13682807 : 0;
            byte[] encodedHeld = new byte[]{0, 0, 0, 9, (byte) Math.max(0, Math.min(8, heldIdx))};
            if (s.enqueue(ReplayFormat.REC_S2C_PACKET, atRelNs, encodedHeld)) {
                s.packetCount.incrementAndGet();
            }
        } catch (Throwable ignored) {}
    }

    @FunctionalInterface
    private interface SnapshotSink {
        void emit(byte type, long relNs, byte[] payload, boolean countPacket);
    }

    private static void seedInitialWorldState(ActiveSession s, long atRelNs, boolean forcePosLook, boolean keyframeOnly) {
        if (s == null) return;
        byte pktRecType = keyframeOnly ? ReplayFormat.REC_KEYFRAME_PACKET : ReplayFormat.REC_S2C_PACKET;
        SnapshotSink sink = (type, relNs, payload, countPacket) -> {
            if (payload == null) return;
            // Let background writer drain if chunk snapshots push queue near capacity
            int waitTries = 0;
            while (!s.stopWriter && !s.discardOnStop
                    && s.queueBytes.get() + payload.length > MAX_WRITER_QUEUE_BYTES - (4L * 1024L * 1024L)
                    && waitTries++ < 40) {
                try { Thread.sleep(3L); } catch (InterruptedException ignored) { break; }
            }
            if (s.enqueue(type, relNs, payload) && countPacket) {
                s.packetCount.incrementAndGet();
            }
        };
        writeWorldSnapshotToSink(sink, atRelNs, forcePosLook, pktRecType);
    }

    private static void writeWorldSnapshotToSink(SnapshotSink sink, long atRelNs, boolean forcePosLook, byte pktRecType) {
        byte[] joinPayload = lastJoinGamePacketPayload;
        boolean needWorldSynthetic = (joinPayload == null || joinPayload.length < 4);
        if (!needWorldSynthetic) {
            sink.emit(pktRecType, atRelNs, joinPayload, true);
        }
        Minecraft mc = Minecraft.m_20213497();
        if (mc == null || mc.f_26407825 == null || mc.f_28396371 == null) {
            return;
        }
        try {
            if (needWorldSynthetic) {
                C_06007608.C_36868821 gameType = mc.f_17639899 != null
                        ? mc.f_17639899.m_01999747()
                        : C_06007608.C_36868821.f_41548459;
                if (gameType == null) gameType = C_06007608.C_36868821.f_41548459;
                C_57526564 diff = mc.f_26407825.m_94969461();
                if (diff == null) diff = C_57526564.f_88174508;
                C_61837504 wtype = mc.f_26407825.m_59003592();
                if (wtype == null) wtype = C_61837504.f_99408143;
                boolean hardcore = mc.f_26407825.m_67440400() != null && mc.f_26407825.m_67440400().m_59728072();
                C_47909326 joinPkt = new C_47909326(
                        mc.f_28396371.m_27036738(),
                        gameType,
                        hardcore,
                        0,
                        diff,
                        16,
                        wtype,
                        false
                );
                sink.emit(pktRecType, atRelNs, encodePacket(joinPkt), true);
            }
            if (needWorldSynthetic || forcePosLook) {
                C_24866764 posPkt = new C_24866764(
                        mc.f_28396371.f_78826675,
                        mc.f_28396371.f_31030949,
                        mc.f_28396371.f_97691941,
                        mc.f_28396371.f_80130373,
                        mc.f_28396371.f_03549461,
                        Collections.emptySet()
                );
                sink.emit(pktRecType, atRelNs, encodePacket(posPkt), true);
                int heldIdx = mc.f_28396371.f_29439708 != null ? mc.f_28396371.f_29439708.f_13682807 : 0;
                sink.emit(pktRecType, atRelNs, new byte[]{0, 0, 0, 9, (byte) Math.max(0, Math.min(8, heldIdx))}, true);
            }

            // Snapshot tab list profiles and already-present remote players
            C_88014908 nh = mc.m_55181026();
            if (nh != null && nh.m_14477822() != null && !nh.m_14477822().isEmpty()) {
                C_70759607 tabPkt = new C_70759607();
                ((IAccessorS38PacketPlayerListItem) tabPkt).setAction(C_70759607.C_20916865.f_17390376);
                for (C_97147141 info : nh.m_14477822()) {
                    if (info == null || info.m_15269411() == null) continue;
                    C_06007608.C_36868821 gt = info.m_10134581() != null
                            ? info.m_10134581()
                            : C_06007608.C_36868821.f_41548459;
                    tabPkt.m_38996671().add(tabPkt.new C_05019996(
                            info.m_15269411(),
                            info.m_77971615(),
                            gt,
                            info.m_93267006()
                    ));
                }
                if (!tabPkt.m_38996671().isEmpty()) {
                    sink.emit(pktRecType, atRelNs, encodePacket(tabPkt), true);
                }
            }

            // Snapshot local player's inventoryContainer (windowId=0: hotbar, backpack, armor)
            if (mc.f_28396371.f_67740326 != null) {
                try {
                    sink.emit(pktRecType, atRelNs, encodePacket(new C_78726810(0, mc.f_28396371.f_67740326.m_11496191())), true);
                } catch (Throwable ignored) {}
            }
            // Also preserve any currently open chest/shop container window across keyframe/clip segment boundaries
            if (mc.f_28396371.f_25936683 != null
                    && mc.f_28396371.f_25936683 != mc.f_28396371.f_67740326
                    && lastOpenWindowPacketPayload != null) {
                try {
                    sink.emit(pktRecType, atRelNs, lastOpenWindowPacketPayload, true);
                    sink.emit(pktRecType, atRelNs, encodePacket(new C_78726810(
                            mc.f_28396371.f_25936683.f_66294390,
                            mc.f_28396371.f_25936683.m_11496191())), true);
                } catch (Throwable ignored) {}
            }

            // Snapshot loaded world chunks & tile entities BEFORE entities so entity spawns bind immediately
            snapshotLoadedChunksAndTileEntities(sink, mc, atRelNs, pktRecType);

            if (mc.f_26407825.f_51003174 != null) {
                List<C_40996800> playersSnapshot = new ArrayList<>(mc.f_26407825.f_51003174);
                for (C_40996800 p : playersSnapshot) {
                    if (p == null || p == mc.f_28396371 || p.f_42219270
                            || p.f_74213954 > 0 || p.m_09697920() <= 0.0f) continue;
                    try {
                        sink.emit(pktRecType, atRelNs, encodePacket(new C_18608044(p)), true);
                        for (int slot = 0; slot <= 4; slot++) {
                            C_88708284 eq = p.m_92665564(slot);
                            if (eq != null) {
                                sink.emit(pktRecType, atRelNs, encodePacket(new C_21829382(p.m_27036738(), slot, eq)), true);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            // Snapshot non-player living entities (ArmorStands, Villager shopkeepers, mobs)
            snapshotNonPlayerEntities(sink, mc, atRelNs, pktRecType);

            // Snapshot Scoreboard teams, objectives, display slots, and scores
            C_73166169 sb = mc.f_26407825.m_63054104();
            if (sb != null) {
                try {
                    for (C_97595263 team : new ArrayList<>(sb.m_72794923())) {
                        if (team == null) continue;
                        sink.emit(pktRecType, atRelNs, encodePacket(new C_05062620(team, 0)), true);
                    }
                    for (C_30593188 obj : new ArrayList<>(sb.m_93565632())) {
                        if (obj == null) continue;
                        sink.emit(pktRecType, atRelNs, encodePacket(new C_34303511(obj, 0)), true);
                        for (C_25287165 sc : new ArrayList<>(sb.m_58722273(obj))) {
                            if (sc == null) continue;
                            sink.emit(pktRecType, atRelNs, encodePacket(new C_61522066(sc)), true);
                        }
                    }
                    for (int slot = 0; slot < 3; slot++) {
                        C_30593188 disp = sb.m_63794212(slot);
                        if (disp != null) {
                            sink.emit(pktRecType, atRelNs, encodePacket(new C_37218927(slot, disp)), true);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static void snapshotLoadedChunksAndTileEntities(SnapshotSink sink, Minecraft mc, long atRelNs, byte pktRecType) {
        try {
            if (mc == null || mc.f_26407825 == null || mc.f_28396371 == null) return;
            C_44627882 cp = mc.f_26407825.m_42764957();
            if (!(cp instanceof C_30731159)) return;
            IAccessorChunkProviderClient acc = (IAccessorChunkProviderClient) cp;
            List<C_14917579> rawChunks = acc.getLoadedChunks();
            if (rawChunks == null || rawChunks.isEmpty()) return;
            C_14917579 blank = acc.getBlankChunk();
            final int playerCx = ((int) Math.floor(mc.f_28396371.f_78826675)) >> 4;
            final int playerCz = ((int) Math.floor(mc.f_28396371.f_97691941)) >> 4;
            List<C_14917579> chunks = new ArrayList<>(rawChunks.size());
            for (C_14917579 c : new ArrayList<>(rawChunks)) {
                // c.m_78175674() is Chunk.isLoaded() (true on loaded chunks, false on blank/unloaded)
                if (c != null && c != blank && !(c instanceof C_93318205) && c.m_78175674()) {
                    chunks.add(c);
                }
            }
            chunks.sort((a, b) -> {
                long dax = (long) a.f_61945954 - playerCx;
                long daz = (long) a.f_46577147 - playerCz;
                long dbx = (long) b.f_61945954 - playerCx;
                long dbz = (long) b.f_46577147 - playerCz;
                return Long.compare(dax * dax + daz * daz, dbx * dbx + dbz * dbz);
            });
            for (C_14917579 chunk : chunks) {
                try {
                    byte[] encodedChunk = encodePacket(new C_62858513(chunk, true, 65535));
                    sink.emit(pktRecType, atRelNs, encodedChunk, true);
                    Map<C_32594356, C_40735137> tiles = chunk.m_00617234();
                    if (tiles != null && !tiles.isEmpty()) {
                        for (C_40735137 te : new ArrayList<>(tiles.values())) {
                            if (te == null) continue;
                            C_03562565<?> desc = te.m_62241873();
                            if (desc != null) {
                                sink.emit(pktRecType, atRelNs, encodePacket(desc), true);
                            }
                        }
                    }
                } catch (Throwable t) {
                    if (encodeErrorLogged.add("chunk_snapshot")) {
                        System.err.println("[ReplayF] Chunk snapshot warning at (" + chunk.f_61945954 + "," + chunk.f_46577147 + "): " + t);
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void snapshotNonPlayerEntities(SnapshotSink sink, Minecraft mc, long atRelNs, byte pktRecType) {
        try {
            if (mc == null || mc.f_26407825 == null || mc.f_26407825.f_97717459 == null) return;
            for (C_42232651 ent : new ArrayList<>(mc.f_26407825.f_97717459)) {
                if (ent == null || ent == mc.f_28396371 || ent instanceof C_40996800 || ent.f_42219270) continue;
                try {
                    if (ent instanceof C_74425583) {
                        C_74425583 living = (C_74425583) ent;
                        if (living.f_74213954 > 0 || living.m_09697920() <= 0.0f) continue;
                        sink.emit(pktRecType, atRelNs, encodePacket(new C_78776045(living)), true);
                        for (int slot = 0; slot <= 4; slot++) {
                            C_88708284 eq = living.m_92665564(slot);
                            if (eq != null) {
                                sink.emit(pktRecType, atRelNs, encodePacket(new C_21829382(living.m_27036738(), slot, eq)), true);
                            }
                        }
                        C_61027059 dw = ent.m_82885919();
                        if (dw != null) {
                            sink.emit(pktRecType, atRelNs, encodePacket(new C_42699272(ent.m_27036738(), dw, true)), true);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
    }

    private static final ThreadLocal<ByteBuf> ENCODE_SCRATCH_BUF =
            ThreadLocal.withInitial(() -> Unpooled.buffer(256));

    private static byte[] encodePacket(C_03562565<?> packet) {
        if (packet == null) return null;
        Integer pid = C_98834311.f_21760349.m_26121671(C_35369014.f_38007858, packet);
        if (pid == null) return null;
        try {
            ByteBuf rawBuf = ENCODE_SCRATCH_BUF.get();
            if (rawBuf == null || rawBuf.refCnt() <= 0) {
                rawBuf = Unpooled.buffer(256);
                ENCODE_SCRATCH_BUF.set(rawBuf);
            }
            rawBuf.clear();
            C_04635774 pktBuf = new C_04635774(rawBuf);
            if (packet instanceof C_18608044) {
                // S0CPacketSpawnPlayer.writePacketData & getWatchedList NPE when watcher == null and metadata is empty
                C_18608044 sp = (C_18608044) packet;
                pktBuf.m_33842999(sp.m_29878225());
                pktBuf.m_68229041(sp.m_88852035());
                pktBuf.writeInt(sp.m_60217142());
                pktBuf.writeInt(sp.m_33798966());
                pktBuf.writeInt(sp.m_36487727());
                pktBuf.writeByte(sp.m_57659304());
                pktBuf.writeByte(sp.m_96438666());
                pktBuf.writeShort(sp.m_28103418());
                List<C_61027059.C_95179189> watched = null;
                try { watched = sp.m_25333006(); } catch (NullPointerException ignored) {}
                C_61027059.m_94914813(watched, pktBuf);
            } else if (packet instanceof C_78776045) {
                // S0FPacketSpawnMob.writePacketData & getWatchedList NPE when watcher == null and metadata is empty
                C_78776045 sm = (C_78776045) packet;
                pktBuf.m_33842999(sm.m_70417740());
                pktBuf.writeByte(sm.m_80327558() & 255);
                pktBuf.writeInt(sm.m_98966439());
                pktBuf.writeInt(sm.m_45112618());
                pktBuf.writeInt(sm.m_04445377());
                pktBuf.writeByte(sm.m_97448733());
                pktBuf.writeByte(sm.m_70806479());
                pktBuf.writeByte(sm.m_07532857());
                pktBuf.writeShort(sm.m_19297025());
                pktBuf.writeShort(sm.m_40181116());
                pktBuf.writeShort(sm.m_64629231());
                List<C_61027059.C_95179189> watched = null;
                try { watched = sm.m_80703980(); } catch (NullPointerException ignored) {}
                C_61027059.m_94914813(watched, pktBuf);
            } else {
                packet.m_17566769(pktBuf);
            }
            int dataLen = pktBuf.readableBytes();
            byte[] out = new byte[4 + dataLen];
            int pidVal = pid.intValue();
            out[0] = (byte) (pidVal >>> 24);
            out[1] = (byte) (pidVal >>> 16);
            out[2] = (byte) (pidVal >>> 8);
            out[3] = (byte) pidVal;
            if (dataLen > 0) {
                pktBuf.readBytes(out, 4, dataLen);
            }
            return out;
        } catch (Throwable t) {
            String cname = packet.getClass().getName();
            if (encodeErrorLogged.add(cname)) {
                System.err.println("[ReplayF] Failed to encode packet " + cname + " (pid=" + pid + "): " + t);
            }
            return null;
        }
    }

    public static synchronized void promoteMatchStart(String gameType, String mode, String mapName) {
        ActiveSession s = currentSession;
        if (s != null && s.manualMode) {
            return;
        }
        if (s == null) {
            beginArenaBuffer("");
            s = currentSession;
            if (s == null) return;
        }
        s.gameType = gameType != null ? gameType : "Match";
        s.mode = mode != null ? mode : "";
        s.mapName = mapName != null ? mapName : "";
        if (!s.matchPromoted) {
            s.matchPromoted = true;
            s.matchStartedWallMs = System.currentTimeMillis();
            s.matchStartRelNs = Math.max(0L, System.nanoTime() - s.startNs);
            s.lastKeyframeRelNs = s.matchStartRelNs;
            s.recordsInCurrentSegment.set(0);
            s.enqueue(ReplayFormat.REC_MATCH_MARKER, s.matchStartRelNs, new byte[]{ReplayFormat.MARKER_MATCH_START});
            ReplayMetadata recoverMeta = buildMetadata(s, "", "", 0, 0, Math.max(1L, s.matchStartRelNs), s.matchStartRelNs, 0L);
            byte[] metaPayload = ReplayStorage.serializeMetadataJsonBytes(recoverMeta);
            if (metaPayload != null && metaPayload.length <= ReplayTimeline.MAX_METADATA_JSON_BYTES) {
                s.enqueue(ReplayFormat.REC_METADATA, s.matchStartRelNs, metaPayload);
            }
            final Path sidecarPath = s.stateSidecarPath;
            FINALIZE_EXECUTOR.submit(() -> ReplayStorage.writeSessionRecoveryState(sidecarPath, recoverMeta));
            s.lastSelfInvHash = 0;
            s.lastInvSampleNs = 0L;
            s.lastEquipSampleNs = 0L;
            s.lastPlayerEquipHash.clear();
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && mc.f_26407825 != null && mc.f_28396371 != null) {
                captureInventoryAndEquipmentIfChanged(s, mc, s.matchStartRelNs, true, false);
            }
        }
    }

    public static synchronized void discardCurrent() {
        ActiveSession s = currentSession;
        currentSession = null;
        if (s == null) return;
        s.discardOnStop = true;
        s.stopWriter = true;
        s.writerThread.interrupt();
        FINALIZE_EXECUTOR.submit(() -> {
            try {
                s.writerThread.join(1500L);
            } catch (Throwable ignored) {}
            try {
                Files.deleteIfExists(s.tempPath);
            } catch (Throwable ignored) {}
            try {
                Files.deleteIfExists(s.stateSidecarPath);
            } catch (Throwable ignored) {}
        });
    }

    public static synchronized ReplayMetadata finalizeMatch(String gameType, String mode, String mapName, String outcome) {
        return finalizeMatch(gameType, mode, mapName, outcome, false);
    }

    public static synchronized ReplayMetadata finalizeMatch(String gameType, String mode, String mapName,
                                                          String outcome, boolean forceSave) {
        ActiveSession s = currentSession;
        currentSession = null;
        if (s == null) return null;

        if (gameType != null && !gameType.isEmpty()) s.gameType = gameType;
        if (mode != null && !mode.isEmpty()) s.mode = mode;
        if (mapName != null && !mapName.isEmpty()) s.mapName = mapName;
        if (s.pausedOnDisconnect && s.pauseStartedWallNs > 0L) {
            s.totalPausedNs += Math.max(0L, System.nanoTime() - s.pauseStartedWallNs);
            s.pausedOnDisconnect = false;
            s.pauseStartedWallNs = 0L;
        }

        int frames = s.frameCount.get();
        int pkts = s.packetCount.get();
        int minPkts = (s.manualMode || forceSave) ? 2 : 5;
        int minFrames = (s.manualMode || forceSave) ? 2 : 10;
        if ((!s.manualMode && !forceSave && !ReplayPlusConfig.INSTANCE.autoSaveFinished) || pkts < minPkts || frames < minFrames) {
            s.discardOnStop = true;
            s.stopWriter = true;
            FINALIZE_EXECUTOR.submit(() -> {
                try { s.writerThread.join(1500L); } catch (Throwable ignored) {}
                try { Files.deleteIfExists(s.tempPath); } catch (Throwable ignored) {}
                try { Files.deleteIfExists(s.stateSidecarPath); } catch (Throwable ignored) {}
            });
            return null;
        }

        s.enqueue(ReplayFormat.REC_MATCH_MARKER, sessionRelNs(s), new byte[]{ReplayFormat.MARKER_MATCH_END});
        s.stopWriter = true;

        long totalNs = Math.max(1L, s.lastRecordRelNs);
        long outMatchStartNs = s.manualMode ? 0L : s.matchStartRelNs;
        String baseName = ReplayStorage.buildBaseName(s.startedWallMs, s.gameType, s.mapName);
        String finalFile = baseName + ".rplus";
        Path dst = ReplayStorage.getReplayPath(finalFile);

        ReplayMetadata meta = buildMetadata(s, finalFile, outcome, frames, pkts, totalNs, outMatchStartNs, 0L);
        Future<?> fut = FINALIZE_EXECUTOR.submit(() -> completeFinalizeAsync(s, meta, dst, outcome));
        lastFinalizeFuture.set(fut);
        return meta;
    }

    /**
     * Blocks up to {@code timeoutMs} for any in-flight background replay finalization to finish.
     */
    public static void awaitPendingFinalize(long timeoutMs) {
        Future<?> fut = lastFinalizeFuture.get();
        if (fut == null || fut.isDone()) return;
        try {
            if (timeoutMs > 0L) {
                fut.get(timeoutMs, TimeUnit.MILLISECONDS);
            } else {
                fut.get();
            }
        } catch (Throwable ignored) {}
    }

    private static ReplayMetadata buildMetadata(ActiveSession s, String finalFile, String outcome,
                                                int frames, int pkts, long totalNs,
                                                long outMatchStartNs, long fileSizeBytes) {
        ReplayMetadata meta = new ReplayMetadata();
        meta.id = finalFile;
        meta.fileName = finalFile;
        String title = (!s.gameType.isEmpty() ? s.gameType : "Match")
                + (!s.mapName.isEmpty() ? (" - " + s.mapName) : "");
        meta.title = title;
        meta.serverIp = s.serverIp;
        meta.serverIconBase64 = resolveServerIconBase64(s.serverIp);
        meta.gameType = s.gameType;
        meta.mode = s.mode;
        meta.mapName = s.mapName;
        meta.gameId = s.gameId != null ? s.gameId : "";
        meta.outcome = "";
        meta.startedAtMs = outMatchStartNs == 0L && s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
        meta.matchStartedAtMs = s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
        meta.matchStartRelNs = outMatchStartNs;
        meta.durationMs = totalNs / 1_000_000L;
        meta.packetCount = pkts;
        meta.frameCount = frames;
        meta.avgFps = (float) ((frames * 1_000_000_000.0) / (double) totalNs);
        meta.fileSizeBytes = fileSizeBytes;
        meta.droppedPackets = s.droppedPackets.get();
        meta.droppedFrames = s.droppedFrames.get();
        meta.incomplete = (meta.droppedPackets > 0 || meta.droppedFrames > 0);
        meta.manual = s.manualMode;
        meta.worldCount = Math.max(1, s.worldTransitionCount);
        meta.segmentCount = 1;
        return meta;
    }

    private static void completeFinalizeAsync(ActiveSession s, ReplayMetadata meta, Path dst, String outcome) {
        Path dstStaging = dst.resolveSibling(".finalizing_" + s.id + "_" + meta.fileName + ".tmp");
        try {
            try {
                s.writerThread.join(15000L);
            } catch (Throwable ignored) {}

            int frames = s.frameCount.get();
            int pkts = s.packetCount.get();
            int minPkts = s.manualMode ? 2 : 5;
            int minFrames = s.manualMode ? 2 : 10;
            if (pkts < minPkts || frames < minFrames || !Files.exists(s.tempPath)) {
                return;
            }

            long totalNs = Math.max(1L, s.lastRecordRelNs);
            long trimNs = (!s.manualMode && s.matchPromoted && s.matchStartRelNs > 1_000_000_000L) ? s.matchStartRelNs : 0L;
            long outMatchStartNs = trimNs > 0L ? 0L : (s.manualMode ? 0L : s.matchStartRelNs);

            meta.startedAtMs = outMatchStartNs == 0L && s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
            meta.matchStartRelNs = outMatchStartNs;
            meta.manual = s.manualMode;
            meta.gameId = s.gameId != null ? s.gameId : "";
            meta.worldCount = Math.max(1, s.worldTransitionCount);
            meta.droppedPackets = s.droppedPackets.get();
            meta.droppedFrames = s.droppedFrames.get();
            meta.incomplete = (meta.droppedPackets > 0 || meta.droppedFrames > 0);

            if (ReplayPlusConfig.INSTANCE.continueSameGameId
                    && !s.manualMode
                    && meta.gameId != null && !meta.gameId.isEmpty()) {
                ReplayMetadata targetPrev = findMatchingAutoReplayForGameId(meta.gameId);
                if (targetPrev != null) {
                    Path prevPath = ReplayStorage.getReplayPath(targetPrev.fileName);
                    if (Files.exists(prevPath) && ReplayStorage.appendSegmentedReplay(prevPath, s.tempPath, trimNs, targetPrev, meta)) {
                        ReplayStorage.saveMetadata(targetPrev);
                        ReplayStorage.enforceStorageLimit();
                        lastFinishedReplay = targetPrev;
                        ReplayPlusMod.notifyMatchSaved(targetPrev);
                        return;
                    }
                }
            }

            boolean segmentedOk = ReplayStorage.writeSegmentedReplayFromTemp(s.tempPath, dst, meta, trimNs, false);
            if (!segmentedOk) {
                Files.move(s.tempPath, dst, StandardCopyOption.REPLACE_EXISTING);
                meta.durationMs = totalNs / 1_000_000L;
                meta.packetCount = pkts;
                meta.frameCount = frames;
                meta.avgFps = (float) ((frames * 1_000_000_000.0) / (double) totalNs);
                ReplayStorage.embedMetadataInPlace(dst, meta);
            }
            try {
                meta.fileSizeBytes = Files.size(dst);
            } catch (Throwable ignored) {}

            ReplayStorage.saveMetadata(meta);
            ReplayStorage.enforceStorageLimit();
            lastFinishedReplay = meta;

            ReplayPlusMod.notifyMatchSaved(meta);
        } catch (Throwable t) {
            t.printStackTrace();
        } finally {
            try { Files.deleteIfExists(dstStaging); } catch (Throwable ignored) {}
            try { Files.deleteIfExists(s.tempPath); } catch (Throwable ignored) {}
            try { Files.deleteIfExists(s.stateSidecarPath); } catch (Throwable ignored) {}
        }
    }

    private static GZIPOutputStream fastGzipOut(Path path) throws IOException {
        return fastGzipOut(path, false, Deflater.BEST_SPEED);
    }

    private static GZIPOutputStream fastGzipOut(Path path, boolean syncFlush, int compressionLevel) throws IOException {
        return new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(path), 65536), syncFlush) {
            {
                this.def.setLevel(compressionLevel);
            }
        };
    }

    private static long[] writeTrimmedReplay(Path srcTmp, Path dstOut, long trimNs) {
        if (srcTmp == null || dstOut == null || trimNs <= 0L) return null;
        ReplayMetadata tmpMeta = new ReplayMetadata();
        if (!ReplayStorage.writeSegmentedReplayFromTemp(srcTmp, dstOut, tmpMeta, trimNs, false)) {
            return null;
        }
        return new long[]{
                tmpMeta.frameCount,
                tmpMeta.packetCount,
                Math.max(1L, tmpMeta.durationMs * 1_000_000L)
        };
    }

    public static void onPacketReceived(C_03562565<?> packet) {
        if (packet == null || ReplayPlayer.isPlayingReplay()) return;
        byte[] encoded = encodePacket(packet);
        if (encoded == null) return;
        int pid = encoded.length >= 4
                ? (((encoded[0] & 0xFF) << 24)
                        | ((encoded[1] & 0xFF) << 16)
                        | ((encoded[2] & 0xFF) << 8)
                        | (encoded[3] & 0xFF))
                : -1;
        if (packet instanceof C_47909326) {
            pendingSelfInvReset = true;
            lastJoinGamePacketPayload = encoded;
            lastOpenWindowPacketPayload = null;
        } else if (pid == 7) {
            pendingSelfInvReset = true; // S07PacketRespawn
            lastOpenWindowPacketPayload = null;
        } else if (pid == 45) {
            lastOpenWindowPacketPayload = encoded; // S2DPacketOpenWindow
        } else if (pid == 46) {
            lastOpenWindowPacketPayload = null; // S2EPacketCloseWindow
        }
        ActiveSession s = currentSession;
        long relNs = s != null ? sessionRelNs(s) : 0L;
        if (s != null && !s.pausedOnDisconnect) {
            if (s.manualMode && (pid == 1 || pid == 7) && (s.packetCount.get() > 0 || relNs > 500_000_000L)) {
                synchronized (s) {
                    if (s.lastWorldTransitionMarkerRelNs < 0L
                            || (relNs - s.lastWorldTransitionMarkerRelNs) >= 1_000_000_000L) {
                        s.worldTransitionCount++;
                        s.lastWorldTransitionMarkerRelNs = relNs;
                        s.lastKeyframeRelNs = relNs;
                        s.recordsInCurrentSegment.set(0);
                        s.enqueue(ReplayFormat.REC_MATCH_MARKER, relNs, new byte[]{ReplayFormat.MARKER_WORLD_TRANSITION});
                        if (pid == 7 && lastJoinGamePacketPayload != null && lastJoinGamePacketPayload.length >= 4
                                && (s.lastSyntheticJoinRelNs < 0L || (relNs - s.lastSyntheticJoinRelNs) >= 1_000_000_000L)) {
                            if (s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, lastJoinGamePacketPayload)) {
                                s.packetCount.incrementAndGet();
                            }
                            s.lastSyntheticJoinRelNs = relNs;
                        }
                        s.pendingWorldRefresh = true;
                    }
                    if (pid == 1) {
                        s.lastSyntheticJoinRelNs = relNs;
                    }
                }
            }
            if (s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encoded)) {
                s.packetCount.incrementAndGet();
            }
        }
        enqueueClipRecord(ReplayFormat.REC_S2C_PACKET, encoded, pid == 1 || pid == 7);
    }

    private static final long MIN_FRAME_RECORD_INTERVAL_NS = 4_166_667L; // ~240 Hz cap to prevent FPS drop
    private static volatile float observedZoomFactor = 1.0f;
    private static volatile boolean pendingSelfInvReset = false;
    private static long lastWrittenFrameWallNs = 0L;
    private static long lastWrittenFrameSig = Long.MIN_VALUE;
    private static float lastWrittenZoomFactor = 1.0f;
    private static boolean lastObservedGuiContainerOpen = false;
    private static final ExposedByteArrayOutputStream FRAME_SCRATCH = new ExposedByteArrayOutputStream(192);
    private static final DataOutputStream FRAME_DOS = new DataOutputStream(FRAME_SCRATCH);

    private static final class ExposedByteArrayOutputStream extends ByteArrayOutputStream {
        ExposedByteArrayOutputStream(int size) { super(size); }
        byte[] directCopy() { return Arrays.copyOf(this.buf, this.count); }
    }

    public static void updateObservedZoomFactor(float zoomRatio) {
        if (Float.isNaN(zoomRatio) || Float.isInfinite(zoomRatio)) {
            observedZoomFactor = 1.0f;
            return;
        }
        observedZoomFactor = Math.max(0.05f, Math.min(2.0f, zoomRatio));
    }

    private static String resolveServerIconBase64(String serverIp) {
        try {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && mc.m_73689431() != null) {
                C_91543234 sd = mc.m_73689431();
                if (sd.m_93007113() != null && !sd.m_93007113().isEmpty()
                        && (serverIp == null || serverIp.isEmpty() || serverIp.equalsIgnoreCase(sd.f_01631523))) {
                    return sd.m_93007113();
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    public static void onRenderFrame(Minecraft mc) {
        ActiveSession s = currentSession;
        boolean sessionRecording = (s != null && !s.pausedOnDisconnect);
        boolean clipActive = isClipRecordingActive();
        long nowNs = System.nanoTime();
        long frameDeltaNs = lastFrameWallNs > 0L ? Math.max(100_000L, Math.min(500_000_000L, nowNs - lastFrameWallNs)) : 16_666_667L;
        lastFrameWallNs = nowNs;

        if ((!sessionRecording && !clipActive) || mc == null || mc.f_26407825 == null || mc.f_28396371 == null || ReplayPlayer.isPlayingReplay()) {
            observedZoomFactor = 1.0f;
            lastWrittenFrameWallNs = 0L;
            lastObservedGuiContainerOpen = false;
            return;
        }
        long relNs = s != null ? sessionRelNs(s) : 0L;
        C_57778754 player = mc.f_28396371;
        C_82837181 timer = ((IAccessorMinecraft) mc).getTimer();
        C_76792751 gs = mc.f_58088711;

        boolean tabDown = gs != null && gs.f_34423269 != null && gs.f_34423269.m_70603120();
        boolean lmbDown = gs != null && gs.f_16700522 != null && gs.f_16700522.m_70603120();
        boolean rmbDown = gs != null && gs.f_49149367 != null && gs.f_49149367.m_70603120();
        int thirdPerson = gs != null ? gs.f_33865429 : 0;
        int heldSlot = player.f_29439708 != null ? player.f_29439708.f_13682807 : 0;
        boolean nowContainerOpen = mc.f_70816363 instanceof C_87711245;
        boolean containerJustClosed = lastObservedGuiContainerOpen && !nowContainerOpen;
        lastObservedGuiContainerOpen = nowContainerOpen;

        int guiKind = 0;
        if (mc.f_70816363 instanceof C_63704535) {
            guiKind = 1;
        } else if (mc.f_70816363 instanceof C_85589673) {
            guiKind = 3;
        } else if (mc.f_70816363 != null) {
            guiKind = 2;
        }

        float zoomNow = observedZoomFactor;
        long discreteSig = ((long) guiKind & 0x7L)
                | (((long) heldSlot & 0xFL) << 3)
                | ((long) (thirdPerson & 0x3) << 7)
                | (player.f_02492148 ? (1L << 9) : 0L)
                | (player.m_40164672() ? (1L << 10) : 0L)
                | (player.m_27780286() ? (1L << 11) : 0L)
                | (tabDown ? (1L << 12) : 0L)
                | (lmbDown ? (1L << 13) : 0L)
                | (rmbDown ? (1L << 14) : 0L)
                | (player.f_51635995 > 0 ? (1L << 15) : 0L)
                | (player.m_91163182() > 0 ? (1L << 16) : 0L);

        boolean stateChanged = discreteSig != lastWrittenFrameSig
                || Math.abs(zoomNow - lastWrittenZoomFactor) > 0.004f
                || guiKind != 0;
        if (!stateChanged && lastWrittenFrameWallNs > 0L
                && (nowNs - lastWrittenFrameWallNs) < MIN_FRAME_RECORD_INTERVAL_NS) {
            captureInventoryAndEquipmentIfChanged(sessionRecording ? s : null, mc, relNs, containerJustClosed, clipActive);
            return;
        }
        long outFrameDelta = lastWrittenFrameWallNs > 0L
                ? Math.max(100_000L, Math.min(500_000_000L, nowNs - lastWrittenFrameWallNs))
                : frameDeltaNs;
        lastWrittenFrameWallNs = nowNs;
        lastWrittenFrameSig = discreteSig;
        lastWrittenZoomFactor = zoomNow;

        try {
            FRAME_SCRATCH.reset();
            DataOutputStream dos = FRAME_DOS;
            IAccessorEntityLivingBase lb = (IAccessorEntityLivingBase) (Object) player;
            IAccessorEntityPlayer ep = (IAccessorEntityPlayer) (Object) player;

            String chatInput = "";
            float guiMouseX = -1.0f;
            float guiMouseY = -1.0f;
            if (guiKind == 1 && mc.f_70816363 instanceof C_63704535) {
                C_16178213 tf = ((IAccessorGuiChat) mc.f_70816363).getInputField();
                if (tf != null && tf.m_79292215() != null) {
                    chatInput = tf.m_79292215();
                }
            }
            if (mc.f_70816363 != null) {
                try {
                    int dw = Math.max(1, org.lwjgl.opengl.Display.getWidth());
                    int dh = Math.max(1, org.lwjgl.opengl.Display.getHeight());
                    guiMouseX = Math.max(0f, Math.min(1f, (float) org.lwjgl.input.Mouse.getX() / (float) dw));
                    guiMouseY = Math.max(0f, Math.min(1f, 1.0f - ((float) org.lwjgl.input.Mouse.getY() / (float) dh)));
                } catch (Throwable ignored) {}
            }

            boolean hasChatInput = !chatInput.isEmpty();
            boolean hasGuiMouse = guiMouseX >= 0f || guiMouseY >= 0f;
            boolean hasZoom = Math.abs(zoomNow - 1.0f) > 0.0005f;
            int flags = (guiKind & ReplayFormat.F5_GUI_KIND_MASK)
                    | ((thirdPerson & 0x3) << ReplayFormat.F5_TPV_SHIFT)
                    | ((heldSlot & 0xF) << ReplayFormat.F5_HELD_SLOT_SHIFT)
                    | (player.f_02492148 ? ReplayFormat.F5_SWINGING : 0)
                    | (player.m_40164672() ? ReplayFormat.F5_SNEAKING : 0)
                    | (player.m_27780286() ? ReplayFormat.F5_SPRINTING : 0)
                    | (player.f_47825615 ? ReplayFormat.F5_ON_GROUND : 0)
                    | (tabDown ? ReplayFormat.F5_TAB_DOWN : 0)
                    | (lmbDown ? ReplayFormat.F5_LMB_DOWN : 0)
                    | (rmbDown ? ReplayFormat.F5_RMB_DOWN : 0)
                    | (hasChatInput ? ReplayFormat.F5_HAS_CHAT_INPUT : 0)
                    | (hasGuiMouse ? ReplayFormat.F5_HAS_GUI_MOUSE : 0)
                    | (hasZoom ? ReplayFormat.F5_HAS_ZOOM : 0);

            // VERSION 5 compact frame layout
            dos.writeLong(outFrameDelta);
            dos.writeLong(mc.f_26407825.m_13949261()); // totalWorldTime / tickCount
            dos.writeFloat(timer != null ? timer.f_09102819 : 0.0f); // renderPartialTicks

            dos.writeDouble(player.f_78826675); // posX
            dos.writeDouble(player.f_31030949); // posY
            dos.writeDouble(player.f_97691941); // posZ
            dos.writeFloat((float) (player.f_59999765 - player.f_78826675)); // dxPrev
            dos.writeFloat((float) (player.f_90348373 - player.f_31030949)); // dyPrev
            dos.writeFloat((float) (player.f_88346412 - player.f_97691941)); // dzPrev

            dos.writeFloat(player.f_80130373);  // rotationYaw
            dos.writeFloat(player.f_03549461);  // rotationPitch
            dos.writeFloat(player.f_74900774);  // prevRotationYaw
            dos.writeFloat(player.f_45219594);  // prevRotationPitch
            dos.writeFloat(player.f_50412996);  // rotationYawHead
            dos.writeFloat(lb.getPrevRotationYawHead());
            dos.writeFloat(player.f_21972499);  // renderYawOffset
            dos.writeFloat(lb.getPrevRenderYawOffset());

            dos.writeFloat(player.f_19026405);  // swingProgress
            dos.writeFloat(lb.getPrevSwingProgress());
            dos.writeFloat(lb.getLimbSwing());
            dos.writeFloat(lb.getLimbSwingAmount());
            dos.writeFloat(lb.getPrevLimbSwingAmount());
            dos.writeFloat(ep.getCameraYaw());
            dos.writeFloat(ep.getPrevCameraYaw());

            dos.writeInt(flags);
            dos.writeInt(player.m_91163182()); // itemInUseCount
            dos.writeShort((short) Math.max(-32768, Math.min(32767, player.f_51635995))); // hurtTime

            if (hasChatInput) {
                dos.writeUTF(chatInput);
            }
            if (hasGuiMouse) {
                dos.writeFloat(guiMouseX);
                dos.writeFloat(guiMouseY);
            }
            if (hasZoom) {
                dos.writeFloat(zoomNow);
            }

            dos.flush();
            byte[] frameBytes = FRAME_SCRATCH.directCopy();
            if (sessionRecording && s.enqueue(ReplayFormat.REC_FRAME_STATE, relNs, frameBytes)) {
                s.frameCount.incrementAndGet();
            }
            if (clipActive) {
                enqueueClipRecord(ReplayFormat.REC_FRAME_STATE, frameBytes, false);
            }
            if (sessionRecording || clipActive) {
                captureInventoryAndEquipmentIfChanged(sessionRecording ? s : null, mc, relNs, containerJustClosed, clipActive);
            }
        } catch (Throwable ignored) {}
    }

    private static int clipLastSelfInvHash = 0;
    private static long clipLastInvSampleNs = 0L;
    private static long clipLastEquipSampleNs = 0L;
    private static final Map<Integer, Integer> clipLastPlayerEquipHash = new HashMap<>();

    private static void captureInventoryAndEquipmentIfChanged(ActiveSession s, Minecraft mc, long relNs, boolean force, boolean clipActive) {
        if (s == null && !clipActive) return;
        try {
            long clockNs = (s != null) ? relNs : getClipClockNsForSampling();
            if (pendingSelfInvReset) {
                pendingSelfInvReset = false;
                if (s != null) s.lastSelfInvHash = 0;
                clipLastSelfInvHash = 0;
                force = true;
            }
            C_57778754 player = mc.f_28396371;
            boolean safeSelfInvContext = player != null && player.f_67740326 != null
                    && player.f_25936683 == player.f_67740326
                    && (mc.f_70816363 == null)
                    && (player.f_29439708 == null || player.f_29439708.m_54140007() == null);
            long prevInvSample = (s != null) ? s.lastInvSampleNs : clipLastInvSampleNs;
            if (safeSelfInvContext && (force || (clockNs - prevInvSample) >= 200_000_000L)) {
                if (s != null) s.lastInvSampleNs = clockNs;
                else clipLastInvSampleNs = clockNs;
                int h = hashContainerSlots(player.f_67740326);
                int prevHash = (s != null) ? s.lastSelfInvHash : clipLastSelfInvHash;
                if (force || h != prevHash) {
                    if (s != null) s.lastSelfInvHash = h;
                    else clipLastSelfInvHash = h;
                    List<C_88708284> inv = player.f_67740326.m_11496191();
                    if (inv != null) {
                        byte[] encodedInv = encodePacket(new C_78726810(0, inv));
                        if (encodedInv != null) {
                            if (s != null && s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encodedInv)) {
                                s.packetCount.incrementAndGet();
                            }
                            if (clipActive) {
                                enqueueClipRecord(ReplayFormat.REC_S2C_PACKET, encodedInv, false);
                            }
                        }
                    }
                }
            }
            long prevEquipSample = (s != null) ? s.lastEquipSampleNs : clipLastEquipSampleNs;
            if (mc.f_26407825 != null && mc.f_26407825.f_51003174 != null
                    && (force || (clockNs - prevEquipSample) >= 200_000_000L)) {
                if (s != null) s.lastEquipSampleNs = clockNs;
                else clipLastEquipSampleNs = clockNs;
                Map<Integer, Integer> equipMap = (s != null) ? s.lastPlayerEquipHash : clipLastPlayerEquipHash;
                List<C_40996800> players = mc.f_26407825.f_51003174;
                int pCount = players.size();
                for (int pi = 0; pi < pCount; pi++) {
                    C_40996800 p = players.get(pi);
                    if (p == null || p == player) continue;
                    int eid = p.m_27036738();
                    int eh = 1;
                    for (int slot = 0; slot <= 4; slot++) {
                        eh = 31 * eh + hashItemStack(p.m_92665564(slot));
                    }
                    Integer prev = equipMap.get(eid);
                    if (force || prev == null || prev.intValue() != eh) {
                        equipMap.put(eid, eh);
                        for (int slot = 0; slot <= 4; slot++) {
                            C_88708284 eq = p.m_92665564(slot);
                            byte[] encodedEq = encodePacket(new C_21829382(eid, slot, eq));
                            if (encodedEq != null) {
                                if (s != null && s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encodedEq)) {
                                    s.packetCount.incrementAndGet();
                                }
                                if (clipActive) {
                                    enqueueClipRecord(ReplayFormat.REC_S2C_PACKET, encodedEq, false);
                                }
                            }
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static int hashContainerSlots(C_46053237 container) {
        if (container == null || container.f_84566804 == null) return 0;
        int h = 1;
        List<C_12356698> slots = container.f_84566804;
        int n = slots.size();
        for (int i = 0; i < n; i++) {
            C_12356698 sl = slots.get(i);
            h = 31 * h + hashItemStack(sl != null ? sl.m_96527510() : null);
        }
        return h;
    }

    private static int hashItemList(List<C_88708284> list) {
        int h = 1;
        for (C_88708284 st : list) {
            h = 31 * h + hashItemStack(st);
        }
        return h;
    }

    private static int hashItemStack(C_88708284 st) {
        if (st == null) return 0;
        int itemId = st.m_23235460() != null ? C_98888256.m_18004261(st.m_23235460()) : 0;
        int h = 17;
        h = 31 * h + itemId;
        h = 31 * h + st.f_60602012;
        h = 31 * h + st.m_91565324();
        return h;
    }

    public static void beginNetworkChatHandle() {
        networkChatHandleDepth.set(networkChatHandleDepth.get() + 1);
    }

    public static void endNetworkChatHandle() {
        int d = networkChatHandleDepth.get();
        if (d > 1) {
            networkChatHandleDepth.set(d - 1);
        } else {
            networkChatHandleDepth.remove();
        }
    }

    public static void markNetworkChatText(String formattedMessage) {
        if (formattedMessage == null || formattedMessage.isEmpty()) return;
        synchronized (recentNetworkChats) {
            ReplayFormat.recordRecentChat(recentNetworkChats, formattedMessage, System.nanoTime());
        }
    }

    public static void onClientOnlyChat(String formattedMessage) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || formattedMessage == null || ReplayPlayer.isPlayingReplay()) return;
        if (networkChatHandleDepth.get() > 0) {
            return; // Emitted synchronously while NetHandlerPlayClient.handleChat processes S02PacketChat
        }
        synchronized (recentNetworkChats) {
            if (ReplayFormat.consumeMatchingRecentChat(recentNetworkChats, formattedMessage, System.nanoTime())) {
                return; // Already recorded inside S02PacketChat (even if chat mods reformatted § codes)
            }
        }
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeUTF(formattedMessage);
            dos.flush();
            byte[] data = baos.toByteArray();
            if (s != null && !s.pausedOnDisconnect) {
                s.enqueue(ReplayFormat.REC_CLIENT_CHAT, sessionRelNs(s), data);
            }
            if (clipActive) {
                enqueueClipRecord(ReplayFormat.REC_CLIENT_CHAT, data, false);
            }
        } catch (Throwable ignored) {}
    }

    public static void onClientSoundPlayed(String soundName, float x, float y, float z,
                                            float volume, float pitch, int attenuationType) {
        onClientSoundPlayed(soundName, x, y, z, volume, pitch, attenuationType, 0L);
    }

    public static void onClientSoundPlayed(String soundName, float x, float y, float z,
                                            float volume, float pitch, int attenuationType, long delayNs) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || soundName == null || soundName.isEmpty() || ReplayPlayer.isPlayingReplay()) return;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(64);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeUTF(soundName);
            dos.writeFloat(x);
            dos.writeFloat(y);
            dos.writeFloat(z);
            dos.writeFloat(volume);
            dos.writeFloat(pitch);
            dos.writeByte(attenuationType & 0xFF);
            dos.flush();
            byte[] data = baos.toByteArray();
            if (s != null && !s.pausedOnDisconnect) {
                long relNs = Math.max(0L, sessionRelNs(s) + Math.max(0L, delayNs));
                s.enqueue(ReplayFormat.REC_CLIENT_SOUND, relNs, data);
            }
            if (clipActive) {
                enqueueClipRecord(ReplayFormat.REC_CLIENT_SOUND, data, false);
            }
        } catch (Throwable ignored) {}
    }

    public static void onClientBlockChange(C_64041439 world, C_32594356 pos) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || world == null || pos == null || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_92666871(world, pos));
    }

    public static void onLocalBlockBreakProgress(int breakerId, C_32594356 pos, int progress) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || pos == null || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_01281220(breakerId, pos, progress));
    }

    public static void onLocalBlockBreakEffect(C_32594356 pos, int blockStateId) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || pos == null || blockStateId <= 0 || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_20396934(2001, pos, blockStateId, false));
    }

    private static void recordSynthesizedPacket(ActiveSession s, C_03562565<?> pkt) {
        try {
            byte[] encoded = encodePacket(pkt);
            if (encoded != null) {
                if (s != null && !s.pausedOnDisconnect) {
                    if (s.enqueue(ReplayFormat.REC_S2C_PACKET, sessionRelNs(s), encoded)) {
                        s.packetCount.incrementAndGet();
                    }
                }
                if (isClipRecordingActive()) {
                    enqueueClipRecord(ReplayFormat.REC_S2C_PACKET, encoded, false);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void onClientWindowClick(int windowId, int slotId, int mouseButton, int mode) {
        ActiveSession s = currentSession;
        boolean clipActive = isClipRecordingActive();
        if ((s == null && !clipActive) || ReplayPlayer.isPlayingReplay()) return;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(20);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeByte(1); // action type 1 = windowClick
            dos.writeInt(windowId);
            dos.writeInt(slotId);
            dos.writeInt(mouseButton);
            dos.writeInt(mode);
            dos.flush();
            byte[] data = baos.toByteArray();
            if (s != null && !s.pausedOnDisconnect) {
                s.enqueue(ReplayFormat.REC_GUI_ACTION, sessionRelNs(s), data);
            }
            if (clipActive) {
                enqueueClipRecord(ReplayFormat.REC_GUI_ACTION, data, false);
            }
        } catch (Throwable ignored) {}
    }

    private static ReplayMetadata findMatchingAutoReplayForGameId(String gameId) {
        if (gameId == null || gameId.trim().isEmpty()) return null;
        String cleanId = gameId.trim();
        long nowMs = System.currentTimeMillis();
        ReplayMetadata prev = lastFinishedReplay;
        if (prev != null && !prev.manual && cleanId.equalsIgnoreCase(prev.gameId)
                && (nowMs - prev.startedAtMs) < 2L * 3600_000L) {
            Path p = ReplayStorage.getReplayPath(prev.fileName);
            if (Files.exists(p)) {
                return prev;
            }
        }
        try {
            List<ReplayMetadata> all = ReplayStorage.listReplays();
            for (ReplayMetadata m : all) {
                if (m != null && !m.manual && cleanId.equalsIgnoreCase(m.gameId)
                        && (nowMs - m.startedAtMs) < 2L * 3600_000L) {
                    Path p = ReplayStorage.getReplayPath(m.fileName);
                    if (Files.exists(p)) {
                        return m;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // ==================== Rolling Time-Window Clip Buffer (up to 20 minutes) ====================

    public static final class ClipSegmentHandle {
        public final int seq;
        public final Path path;
        public final long startActiveNs;
        public volatile long endActiveNs;
        public final boolean worldTransition;
        public final int worldEpoch;
        public final String serverIp;
        final ConcurrentLinkedQueue<PendingRecord> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger packets = new AtomicInteger(0);
        final AtomicInteger frames = new AtomicInteger(0);
        final AtomicInteger activeSaveReaders = new AtomicInteger(0);
        volatile boolean stopWriter = false;
        volatile boolean closed = false;
        Thread writerThread;

        ClipSegmentHandle(int seq, Path path, long startActiveNs, boolean worldTransition, int worldEpoch, String serverIp) {
            this.seq = seq;
            this.path = path;
            this.startActiveNs = startActiveNs;
            this.endActiveNs = startActiveNs;
            this.worldTransition = worldTransition;
            this.worldEpoch = worldEpoch;
            this.serverIp = serverIp != null ? serverIp : "";
        }

        void startWriter() {
            this.writerThread = new Thread(this::runLoop, "ReplayPlus-ClipSeg-" + seq);
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        boolean offer(byte type, long activeNs, byte[] payload) {
            if (stopWriter || closed || payload == null || payload.length > ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) {
                return false;
            }
            if (activeNs > endActiveNs) endActiveNs = activeNs;
            if (type == ReplayFormat.REC_FRAME_STATE) frames.incrementAndGet();
            else if (type == ReplayFormat.REC_S2C_PACKET || type == ReplayFormat.REC_KEYFRAME_PACKET) packets.incrementAndGet();
            queue.add(new PendingRecord(type, activeNs, payload));
            return true;
        }

        private void runLoop() {
            int written = 0;
            try (DataOutputStream out = new DataOutputStream(fastGzipOut(path, true, Deflater.BEST_SPEED))) {
                out.writeInt(ReplayFormat.MAGIC);
                out.writeInt(ReplayFormat.VERSION);
                while (!stopWriter || !queue.isEmpty()) {
                    PendingRecord rec = queue.poll();
                    if (rec == null) {
                        if (stopWriter) break;
                        if (written > 0) {
                            out.flush();
                            written = 0;
                        }
                        try { Thread.sleep(6L); } catch (InterruptedException ignored) {}
                        continue;
                    }
                    out.writeByte(rec.type);
                    out.writeLong(rec.relTimeNs);
                    out.writeInt(rec.payload.length);
                    out.write(rec.payload);
                    written++;
                    if (written >= 512) {
                        out.flush();
                        written = 0;
                    }
                }
                out.flush();
            } catch (Throwable t) {
                t.printStackTrace();
            } finally {
                closed = true;
            }
        }
    }

    private static final Object CLIP_LOCK = new Object();
    private static final List<ClipSegmentHandle> clipSegments = new ArrayList<>();
    private static volatile ClipSegmentHandle activeClipSegment = null;
    private static final AtomicInteger CLIP_SEQ = new AtomicInteger(0);
    private static volatile long clipBaseNs = 0L;
    private static volatile long clipResumeWallNs = 0L;
    private static volatile boolean clipPausedByDisconnect = false;
    private static volatile int clipWorldEpoch = 0;
    private static volatile long clipLastWorldMarkerNs = -1L;
    private static volatile boolean pendingClipWorldRefresh = false;

    private static long currentClipActiveNsLocked() {
        if (clipPausedByDisconnect || clipResumeWallNs <= 0L || ReplayPlayer.isPlayingReplay()) {
            return clipBaseNs;
        }
        return clipBaseNs + Math.max(0L, System.nanoTime() - clipResumeWallNs);
    }

    private static long getClipClockNsForSampling() {
        synchronized (CLIP_LOCK) {
            return currentClipActiveNsLocked();
        }
    }

    private static Path getClipBufferDir() throws IOException {
        Path dir = ReplayStorage.getReplayDir().resolve(".clip_buffer");
        Files.createDirectories(dir);
        return dir;
    }

    public static boolean isClipBufferActive() {
        return ReplayPlusConfig.INSTANCE.enableClipBuffer && !clipSegments.isEmpty();
    }

    public static boolean isClipPausedByDisconnect() {
        return clipPausedByDisconnect;
    }

    public static long getClipActiveDurationMs() {
        synchronized (CLIP_LOCK) {
            return Math.min(20L * 60_000L, Math.max(0L, currentClipActiveNsLocked() / 1_000_000L));
        }
    }

    public static void onClipWorldLoad(boolean hasWorld, String serverIp, boolean disconnected) {
        synchronized (CLIP_LOCK) {
            if (!ReplayPlusConfig.INSTANCE.enableClipBuffer || ReplayPlayer.isPlayingReplay()) {
                return;
            }
            if (!hasWorld) {
                if (disconnected) {
                    pauseClipOnDisconnectLocked();
                }
                return;
            }
            if (clipPausedByDisconnect || clipResumeWallNs <= 0L) {
                clipPausedByDisconnect = false;
                clipResumeWallNs = System.nanoTime();
            }
            long curNs = currentClipActiveNsLocked();
            boolean hadPrior = !clipSegments.isEmpty() || curNs > 0L;
            if (hadPrior) {
                if (clipLastWorldMarkerNs < 0L || (curNs - clipLastWorldMarkerNs) >= 3_000_000_000L) {
                    clipWorldEpoch++;
                    clipLastWorldMarkerNs = curNs;
                    pendingClipWorldRefresh = true;
                    rotateClipSegmentLocked(serverIp, true, true);
                }
            } else {
                rotateClipSegmentLocked(serverIp, false, true);
            }
        }
    }

    public static void pauseClipOnDisconnect() {
        synchronized (CLIP_LOCK) {
            pauseClipOnDisconnectLocked();
        }
    }

    private static void pauseClipOnDisconnectLocked() {
        if (clipPausedByDisconnect) return;
        long curNs = currentClipActiveNsLocked();
        clipBaseNs = curNs;
        clipResumeWallNs = 0L;
        clipPausedByDisconnect = true;
        if (activeClipSegment != null) {
            activeClipSegment.endActiveNs = Math.max(activeClipSegment.endActiveNs, curNs);
            activeClipSegment.stopWriter = true;
            activeClipSegment = null;
        }
    }

    public static void tickClipBuffer(Minecraft mc) {
        synchronized (CLIP_LOCK) {
            if (!ReplayPlusConfig.INSTANCE.enableClipBuffer) {
                if (!clipSegments.isEmpty() || activeClipSegment != null) {
                    clearClipBufferLocked();
                }
                return;
            }
            if (ReplayPlayer.isPlayingReplay()) {
                pauseClipOnDisconnectLocked();
                return;
            }
            if (mc == null || mc.f_26407825 == null) {
                if (mc == null || mc.m_55181026() == null
                        || mc.m_55181026().m_35397109() == null
                        || !mc.m_55181026().m_35397109().m_89401393()) {
                    pauseClipOnDisconnectLocked();
                }
                return;
            }

            long nowNs = System.nanoTime();
            if (clipPausedByDisconnect) {
                clipPausedByDisconnect = false;
                clipResumeWallNs = nowNs;
                long curNs = currentClipActiveNsLocked();
                clipWorldEpoch++;
                clipLastWorldMarkerNs = curNs;
                rotateClipSegmentLocked(resolveCurrentServerIp(mc), true, true);
                return;
            }
            if (clipResumeWallNs <= 0L) {
                clipResumeWallNs = nowNs;
            }
            long curNs = currentClipActiveNsLocked();

            if (activeClipSegment == null) {
                rotateClipSegmentLocked(resolveCurrentServerIp(mc), !clipSegments.isEmpty(), true);
                return;
            }
            activeClipSegment.endActiveNs = Math.max(activeClipSegment.endActiveNs, curNs);
            if (pendingClipWorldRefresh && clipLastWorldMarkerNs >= 0L
                    && (curNs - clipLastWorldMarkerNs) >= 500_000_000L && mc.f_28396371 != null) {
                pendingClipWorldRefresh = false;
                seedClipWorldSupplementLocked(activeClipSegment, mc, curNs);
            }

            long segElapsed = curNs - activeClipSegment.startActiveNs;
            int recs = activeClipSegment.packets.get() + activeClipSegment.frames.get();
            if ((segElapsed >= CLIP_SEGMENT_INTERVAL_NS && recs >= 50) || recs >= 200_000) {
                rotateClipSegmentLocked(resolveCurrentServerIp(mc), false, true);
            }
        }
    }

    private static void seedClipWorldSupplementLocked(ClipSegmentHandle seg, Minecraft mc, long atNs) {
        if (seg == null || mc == null || mc.f_26407825 == null || mc.f_28396371 == null) return;
        try {
            C_88014908 nh = mc.m_55181026();
            if (nh != null && nh.m_14477822() != null && !nh.m_14477822().isEmpty()) {
                C_70759607 tabPkt = new C_70759607();
                ((IAccessorS38PacketPlayerListItem) tabPkt).setAction(C_70759607.C_20916865.f_17390376);
                for (C_97147141 info : nh.m_14477822()) {
                    if (info == null || info.m_15269411() == null) continue;
                    C_06007608.C_36868821 gt = info.m_10134581() != null
                            ? info.m_10134581()
                            : C_06007608.C_36868821.f_41548459;
                    tabPkt.m_38996671().add(tabPkt.new C_05019996(
                            info.m_15269411(), info.m_77971615(), gt, info.m_93267006()));
                }
                if (!tabPkt.m_38996671().isEmpty()) {
                    byte[] encTab = encodePacket(tabPkt);
                    if (encTab != null) seg.offer(ReplayFormat.REC_S2C_PACKET, atNs, encTab);
                }
            }
            if (mc.f_28396371.f_67740326 != null) {
                byte[] encInv = encodePacket(new C_78726810(0, mc.f_28396371.f_67740326.m_11496191()));
                if (encInv != null) seg.offer(ReplayFormat.REC_S2C_PACKET, atNs, encInv);
            }
            int heldIdx = mc.f_28396371.f_29439708 != null ? mc.f_28396371.f_29439708.f_13682807 : 0;
            seg.offer(ReplayFormat.REC_S2C_PACKET, atNs, new byte[]{0, 0, 0, 9, (byte) Math.max(0, Math.min(8, heldIdx))});
        } catch (Throwable ignored) {}
    }

    private static String resolveCurrentServerIp(Minecraft mc) {
        try {
            if (mc != null) {
                if (mc.m_10057689()) return "Singleplayer";
                if (mc.m_73689431() != null && mc.m_73689431().f_01631523 != null) {
                    return mc.m_73689431().f_01631523;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private static void rotateClipSegmentLocked(String serverIp, boolean worldTransition) {
        rotateClipSegmentLocked(serverIp, worldTransition, true);
    }

    private static void rotateClipSegmentLocked(String serverIp, boolean worldTransition, boolean writeWorldSnapshot) {
        try {
            long curNs = currentClipActiveNsLocked();
            if (activeClipSegment != null) {
                activeClipSegment.endActiveNs = Math.max(activeClipSegment.endActiveNs, curNs);
                activeClipSegment.stopWriter = true;
                activeClipSegment = null;
            }
            Path dir = getClipBufferDir();
            int seq = CLIP_SEQ.incrementAndGet();
            Path p = dir.resolve("clip_seg_" + System.currentTimeMillis() + "_" + seq + ".tmp");
            ClipSegmentHandle seg = new ClipSegmentHandle(seq, p, curNs, worldTransition, clipWorldEpoch, serverIp);
            seg.startWriter();
            activeClipSegment = seg;
            clipSegments.add(seg);

            if (writeWorldSnapshot) {
                // Emit snapshot packets as REC_KEYFRAME_PACKET so same-world rollovers are keyframe-indexed and i==0/worldTransition promotes cleanly
                writeWorldSnapshotToSink((type, relNs, payload, countPacket) -> {
                    if (payload != null) seg.offer(type, relNs, payload);
                }, curNs, true, ReplayFormat.REC_KEYFRAME_PACKET);
            }

            pruneOldClipSegmentsLocked();
        } catch (Throwable t) {
            t.printStackTrace();
        }
    }

    private static void pruneOldClipSegmentsLocked() {
        long cutoff = currentClipActiveNsLocked() - CLIP_MAX_RETENTION_NS;
        if (cutoff <= 0L) return;
        while (clipSegments.size() > 2) {
            ClipSegmentHandle oldest = clipSegments.get(0);
            ClipSegmentHandle second = clipSegments.get(1);
            if (oldest.activeSaveReaders.get() > 0) {
                break;
            }
            if (oldest != activeClipSegment && second.startActiveNs <= cutoff) {
                clipSegments.remove(0);
                oldest.stopWriter = true;
                try { Files.deleteIfExists(oldest.path); } catch (Throwable ignored) {}
            } else {
                break;
            }
        }
    }

    private static void enqueueClipRecord(byte type, byte[] payload, boolean worldSwitchPacket) {
        if (!ReplayPlusConfig.INSTANCE.enableClipBuffer || payload == null || ReplayPlayer.isPlayingReplay()) {
            return;
        }
        synchronized (CLIP_LOCK) {
            if (clipPausedByDisconnect) return;
            if (clipResumeWallNs <= 0L) {
                clipResumeWallNs = System.nanoTime();
            }
            ClipSegmentHandle seg = activeClipSegment;
            if (seg == null) {
                Minecraft mc = Minecraft.m_20213497();
                if (mc != null && mc.f_26407825 != null) {
                    rotateClipSegmentLocked(resolveCurrentServerIp(mc), !clipSegments.isEmpty(), !worldSwitchPacket);
                    seg = activeClipSegment;
                }
            }
            if (seg == null) return;
            long curNs = currentClipActiveNsLocked();
            if (worldSwitchPacket && (clipLastWorldMarkerNs < 0L || (curNs - clipLastWorldMarkerNs) >= 500_000_000L)) {
                clipWorldEpoch++;
                clipLastWorldMarkerNs = curNs;
                pendingClipWorldRefresh = true;
                // Do NOT snapshot the still-unloading old world on the Netty thread; let the new S01/S07 initialize cleanly
                rotateClipSegmentLocked(seg.serverIp, true, false);
                seg = activeClipSegment;
                if (seg == null) return;
                curNs = currentClipActiveNsLocked();
                int pid = payload.length >= 4
                        ? (((payload[0] & 0xFF) << 24) | ((payload[1] & 0xFF) << 16)
                           | ((payload[2] & 0xFF) << 8) | (payload[3] & 0xFF))
                        : -1;
                if (pid == 7 && lastJoinGamePacketPayload != null && lastJoinGamePacketPayload.length >= 4) {
                    seg.offer(ReplayFormat.REC_S2C_PACKET, curNs, lastJoinGamePacketPayload);
                }
            }
            seg.offer(type, curNs, payload);
        }
    }

    public static void clearClipBuffer() {
        synchronized (CLIP_LOCK) {
            clearClipBufferLocked();
        }
    }

    private static void clearClipBufferLocked() {
        if (activeClipSegment != null) {
            activeClipSegment.stopWriter = true;
            activeClipSegment = null;
        }
        for (ClipSegmentHandle seg : clipSegments) {
            seg.stopWriter = true;
            if (seg.writerThread != null) {
                try { seg.writerThread.join(300L); } catch (Throwable ignored) {}
            }
            try { Files.deleteIfExists(seg.path); } catch (Throwable ignored) {}
        }
        clipSegments.clear();
        clipBaseNs = 0L;
        clipResumeWallNs = 0L;
        clipPausedByDisconnect = false;
        clipWorldEpoch = 0;
        clipLastWorldMarkerNs = -1L;
        pendingClipWorldRefresh = false;
        clipLastSelfInvHash = 0;
        clipLastInvSampleNs = 0L;
        clipLastEquipSampleNs = 0L;
        clipLastPlayerEquipHash.clear();
    }

    public static ReplayMetadata saveTimeWindowReplay(int requestedMinutes) {
        int mins = requestedMinutes > 0
                ? Math.min(20, Math.max(1, requestedMinutes))
                : Math.min(20, Math.max(1, Math.round(ReplayPlusConfig.INSTANCE.clipWindowMinutes)));
        long windowNs = mins * 60L * 1_000_000_000L;

        final List<ClipSegmentHandle> selected = new ArrayList<>();
        final List<ClipSegmentHandle> discarded = new ArrayList<>();
        final long endActiveNs;
        final long cutoffNs;
        String serverIp = "";
        synchronized (CLIP_LOCK) {
            if (clipSegments.isEmpty()) {
                return null;
            }
            Minecraft mc = Minecraft.m_20213497();
            endActiveNs = currentClipActiveNsLocked();
            if (activeClipSegment != null) {
                activeClipSegment.endActiveNs = Math.max(activeClipSegment.endActiveNs, endActiveNs);
            }
            cutoffNs = Math.max(0L, endActiveNs - windowNs);
            for (ClipSegmentHandle seg : clipSegments) {
                if (seg.endActiveNs >= cutoffNs && Files.exists(seg.path)) {
                    selected.add(seg);
                    if (!seg.serverIp.isEmpty()) {
                        serverIp = seg.serverIp;
                    }
                } else {
                    discarded.add(seg);
                }
            }
            if (selected.isEmpty()) {
                return null;
            }
            for (ClipSegmentHandle seg : selected) {
                seg.stopWriter = true;
                seg.activeSaveReaders.incrementAndGet();
            }
            for (ClipSegmentHandle seg : discarded) {
                seg.stopWriter = true;
            }
            activeClipSegment = null;
            // Reset rolling clip buffer timer & segments to 00:00 immediately upon saving a clip
            clipSegments.clear();
            activeClipSegment = null;
            clipBaseNs = 0L;
            clipWorldEpoch = 0;
            clipLastWorldMarkerNs = -1L;
            pendingClipWorldRefresh = false;
            clipLastSelfInvHash = 0;
            clipLastInvSampleNs = 0L;
            clipLastEquipSampleNs = 0L;
            clipLastPlayerEquipHash.clear();
            if (!clipPausedByDisconnect && mc != null && mc.f_26407825 != null
                    && ReplayPlusConfig.INSTANCE.enableClipBuffer && !ReplayPlayer.isPlayingReplay()) {
                clipResumeWallNs = System.nanoTime();
                rotateClipSegmentLocked(resolveCurrentServerIp(mc), false, true);
            } else {
                clipResumeWallNs = 0L;
            }
        }

        long nowMs = System.currentTimeMillis();
        String baseName = ReplayStorage.buildBaseName(nowMs, "Clip", mins + "m_" + formatManualMapLabel(serverIp));
        String finalFile = baseName + ".rplus";
        Path dst = ReplayStorage.getReplayPath(finalFile);

        ReplayMetadata meta = new ReplayMetadata();
        meta.id = finalFile;
        meta.fileName = finalFile;
        meta.gameType = "Clip";
        meta.mode = mins + "m Clip";
        meta.mapName = formatManualMapLabel(serverIp);
        meta.title = "Clip (" + mins + "m)" + (!meta.mapName.isEmpty() ? (" - " + meta.mapName) : "");
        meta.serverIp = serverIp;
        meta.serverIconBase64 = resolveServerIconBase64(serverIp);
        meta.startedAtMs = nowMs;
        meta.matchStartedAtMs = nowMs;
        meta.manual = true;

        try {
            Future<?> fut = FINALIZE_EXECUTOR.submit(() -> {
                try {
                    for (ClipSegmentHandle seg : selected) {
                        if (seg.writerThread != null && !seg.closed) {
                            try { seg.writerThread.join(4000L); } catch (Throwable ignored) {}
                        }
                    }
                    if (ReplayStorage.writeSegmentedReplayFromClipSegments(selected, dst, meta, cutoffNs)) {
                        try { meta.fileSizeBytes = Files.size(dst); } catch (Throwable ignored) {}
                        ReplayStorage.saveMetadata(meta);
                        ReplayStorage.enforceStorageLimit();
                        lastFinishedReplay = meta;
                        ReplayPlusMod.notifyMatchSaved(meta);
                    }
                } catch (Throwable t) {
                    t.printStackTrace();
                } finally {
                    for (ClipSegmentHandle seg : discarded) {
                        if (seg.writerThread != null && !seg.closed) {
                            try { seg.writerThread.join(300L); } catch (Throwable ignored) {}
                        }
                        try { Files.deleteIfExists(seg.path); } catch (Throwable ignored) {}
                    }
                    for (ClipSegmentHandle seg : selected) {
                        if (seg.activeSaveReaders.decrementAndGet() <= 0) {
                            try { Files.deleteIfExists(seg.path); } catch (Throwable ignored) {}
                        }
                    }
                }
            });
            lastFinalizeFuture.set(fut);
        } catch (Throwable submitErr) {
            for (ClipSegmentHandle seg : discarded) {
                try { Files.deleteIfExists(seg.path); } catch (Throwable ignored) {}
            }
            for (ClipSegmentHandle seg : selected) {
                if (seg.activeSaveReaders.decrementAndGet() <= 0) {
                    try { Files.deleteIfExists(seg.path); } catch (Throwable ignored) {}
                }
            }
            submitErr.printStackTrace();
            return null;
        }
        return meta;
    }
}
