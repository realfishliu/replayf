package net.replayplus.record;

import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.unmapped.*;
import net.replayplus.ReplayPlusMod;
import net.replayplus.config.ReplayPlusConfig;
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

    private static volatile ActiveSession currentSession = null;
    private static volatile ReplayMetadata lastFinishedReplay = null;
    private static volatile long lastFrameWallNs = 0L;
    private static volatile byte[] lastJoinGamePacketPayload = null;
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
        final String serverIp;
        final long startedWallMs;
        final long startNs;
        final ConcurrentLinkedQueue<PendingRecord> queue = new ConcurrentLinkedQueue<>();
        final AtomicInteger queueSize = new AtomicInteger(0);
        final AtomicLong queueBytes = new AtomicLong(0L);
        final AtomicInteger packetCount = new AtomicInteger(0);
        final AtomicInteger frameCount = new AtomicInteger(0);
        final Map<Integer, Integer> lastPlayerEquipHash = new HashMap<>();
        int lastSelfInvHash = 0;
        long lastInvSampleNs = 0L;
        long lastEquipSampleNs = 0L;
        volatile boolean matchPromoted = false;
        volatile boolean pregameLimitReached = false;
        volatile long matchStartRelNs = 0L;
        volatile long matchStartedWallMs = 0L;
        volatile long lastRecordRelNs = 0L;
        volatile String gameType = "";
        volatile String mode = "";
        volatile String mapName = "";
        volatile boolean stopWriter = false;
        volatile boolean discardOnStop = false;
        final Thread writerThread;

        ActiveSession(String serverIp) throws IOException {
            this.startedWallMs = System.currentTimeMillis();
            this.startNs = System.nanoTime();
            this.serverIp = serverIp != null ? serverIp : "";
            int seq = SESSION_SEQ.incrementAndGet();
            this.id = "tmp_" + startedWallMs + "_" + seq;
            this.tempPath = ReplayStorage.getReplayDir().resolve(".recording_" + startedWallMs + "_" + seq + ".rplus.tmp");
            this.writerThread = new Thread(this::runWriterLoop, "ReplayPlus-Writer");
            this.writerThread.setDaemon(true);
            this.writerThread.start();
        }

        boolean enqueue(byte type, long relTimeNs, byte[] payload) {
            if (stopWriter || discardOnStop || payload == null) return false;
            if (payload.length > ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) {
                return false;
            }
            if (type != ReplayFormat.REC_MATCH_MARKER) {
                if (!matchPromoted && pregameLimitReached) {
                    return false;
                }
                if (queueSize.get() >= MAX_WRITER_QUEUE_RECORDS
                        || queueBytes.get() + payload.length > MAX_WRITER_QUEUE_BYTES) {
                    return false;
                }
            }
            queueSize.incrementAndGet();
            queueBytes.addAndGet(payload.length);
            lastRecordRelNs = Math.max(lastRecordRelNs, relTimeNs);
            queue.add(new PendingRecord(type, relTimeNs, payload));
            return true;
        }

        private void runWriterLoop() {
            int writtenSinceFlush = 0;
            long writtenRecords = 0L;
            try (DataOutputStream out = new DataOutputStream(fastGzipOut(tempPath))) {
                out.writeInt(ReplayFormat.MAGIC);
                out.writeInt(ReplayFormat.VERSION);

                while (!stopWriter || !queue.isEmpty()) {
                    PendingRecord rec = queue.poll();
                    if (rec == null) {
                        if (stopWriter) break;
                        if (writtenSinceFlush > 0) {
                            out.flush();
                            writtenSinceFlush = 0;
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
                    if (!matchPromoted && !pregameLimitReached && (writtenRecords & 0xFFL) == 0L) {
                        try {
                            if (Files.exists(tempPath) && Files.size(tempPath) >= MAX_PREGAME_TEMP_BYTES) {
                                pregameLimitReached = true;
                                pendingPregameRotate = true;
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (++writtenSinceFlush >= 512) {
                        out.flush();
                        writtenSinceFlush = 0;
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

    public static boolean isInActiveMatch() {
        ActiveSession s = currentSession;
        return s != null && s.matchPromoted;
    }

    public static long getCurrentRecordingDurationMs() {
        ActiveSession s = currentSession;
        if (s == null) return 0L;
        long baseNs = s.matchPromoted ? s.matchStartRelNs : 0L;
        return Math.max(0L, (System.nanoTime() - s.startNs - baseNs) / 1_000_000L);
    }

    public static ReplayMetadata getLastFinishedReplay() {
        return lastFinishedReplay;
    }

    public static synchronized void clearCachedJoinPacket() {
        lastJoinGamePacketPayload = null;
    }

    public static synchronized void beginArenaBuffer(String serverIp) {
        if (ReplayPlayer.isPlayingReplay()) return;
        pendingPregameRotate = false;
        discardCurrent();
        try {
            lastFrameWallNs = System.nanoTime();
            ActiveSession session = new ActiveSession(serverIp);
            currentSession = session;
            seedInitialWorldState(session);
        } catch (Throwable t) {
            t.printStackTrace();
            currentSession = null;
        }
    }

    public static synchronized void rotatePregameIfNeeded() {
        if (!pendingPregameRotate) return;
        pendingPregameRotate = false;
        ActiveSession s = currentSession;
        if (s != null && !s.matchPromoted && s.pregameLimitReached && !ReplayPlayer.isPlayingReplay()) {
            beginArenaBuffer(s.serverIp);
        }
    }

    private static final Set<String> encodeErrorLogged = Collections.synchronizedSet(new HashSet<>());

    private static void seedInitialWorldState(ActiveSession s) {
        byte[] joinPayload = lastJoinGamePacketPayload;
        boolean needWorldSynthetic = (joinPayload == null || joinPayload.length < 4);
        if (!needWorldSynthetic) {
            s.packetCount.incrementAndGet();
            s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, joinPayload);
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
                byte[] encodedJoin = encodePacket(joinPkt);
                if (encodedJoin != null) {
                    s.packetCount.incrementAndGet();
                    s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedJoin);
                }
                C_24866764 posPkt = new C_24866764(
                        mc.f_28396371.f_78826675,
                        mc.f_28396371.f_31030949,
                        mc.f_28396371.f_97691941,
                        mc.f_28396371.f_80130373,
                        mc.f_28396371.f_03549461,
                        Collections.emptySet()
                );
                byte[] encodedPos = encodePacket(posPkt);
                if (encodedPos != null) {
                    s.packetCount.incrementAndGet();
                    s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedPos);
                }
            }

            // Snapshot tab list profiles and already-present remote players so nobody is missing on world join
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
                    if (encodedTab != null) {
                        s.packetCount.incrementAndGet();
                        s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedTab);
                    }
                }
            }

            // Snapshot local player's inventoryContainer (windowId=0: hotbar, backpack, armor)
            if (mc.f_28396371.f_67740326 != null) {
                try {
                    byte[] encodedInv = encodePacket(new C_78726810(0, mc.f_28396371.f_67740326.m_11496191()));
                    if (encodedInv != null) {
                        s.packetCount.incrementAndGet();
                        s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedInv);
                    }
                } catch (Throwable ignored) {}
            }

            if (mc.f_26407825.f_51003174 != null) {
                List<C_40996800> playersSnapshot = new ArrayList<>(mc.f_26407825.f_51003174);
                for (C_40996800 p : playersSnapshot) {
                    if (p == null || p == mc.f_28396371) continue;
                    try {
                        byte[] encodedSpawn = encodePacket(new C_18608044(p));
                        if (encodedSpawn != null) {
                            s.packetCount.incrementAndGet();
                            s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedSpawn);
                        }
                        for (int slot = 0; slot <= 4; slot++) {
                            C_88708284 eq = p.m_92665564(slot);
                            if (eq != null) {
                                byte[] encodedEq = encodePacket(new C_21829382(p.m_27036738(), slot, eq));
                                if (encodedEq != null) {
                                    s.packetCount.incrementAndGet();
                                    s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedEq);
                                }
                            }
                        }
                    } catch (Throwable ignored) {}
                }
            }

            // Snapshot Scoreboard teams, objectives, display slots, and scores
            C_73166169 sb = mc.f_26407825.m_63054104();
            if (sb != null) {
                try {
                    for (C_97595263 team : new ArrayList<>(sb.m_72794923())) {
                        if (team == null) continue;
                        byte[] encodedTeam = encodePacket(new C_05062620(team, 0));
                        if (encodedTeam != null) {
                            s.packetCount.incrementAndGet();
                            s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedTeam);
                        }
                    }
                    for (C_30593188 obj : new ArrayList<>(sb.m_93565632())) {
                        if (obj == null) continue;
                        byte[] encodedObj = encodePacket(new C_34303511(obj, 0));
                        if (encodedObj != null) {
                            s.packetCount.incrementAndGet();
                            s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedObj);
                        }
                        for (C_25287165 sc : new ArrayList<>(sb.m_58722273(obj))) {
                            if (sc == null) continue;
                            byte[] encodedSc = encodePacket(new C_61522066(sc));
                            if (encodedSc != null) {
                                s.packetCount.incrementAndGet();
                                s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedSc);
                            }
                        }
                    }
                    for (int slot = 0; slot < 3; slot++) {
                        C_30593188 disp = sb.m_63794212(slot);
                        if (disp != null) {
                            byte[] encodedDisp = encodePacket(new C_37218927(slot, disp));
                            if (encodedDisp != null) {
                                s.packetCount.incrementAndGet();
                                s.enqueue(ReplayFormat.REC_S2C_PACKET, 0L, encodedDisp);
                            }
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
            s.enqueue(ReplayFormat.REC_MATCH_MARKER, s.matchStartRelNs, new byte[]{1});
            s.lastSelfInvHash = 0;
            s.lastInvSampleNs = 0L;
            s.lastEquipSampleNs = 0L;
            s.lastPlayerEquipHash.clear();
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && mc.f_26407825 != null && mc.f_28396371 != null) {
                captureInventoryAndEquipmentIfChanged(s, mc, s.matchStartRelNs, true);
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
        });
    }

    public static synchronized ReplayMetadata finalizeMatch(String gameType, String mode, String mapName, String outcome) {
        ActiveSession s = currentSession;
        currentSession = null;
        if (s == null) return null;

        if (gameType != null && !gameType.isEmpty()) s.gameType = gameType;
        if (mode != null && !mode.isEmpty()) s.mode = mode;
        if (mapName != null && !mapName.isEmpty()) s.mapName = mapName;

        int frames = s.frameCount.get();
        int pkts = s.packetCount.get();
        if (!ReplayPlusConfig.INSTANCE.autoSaveFinished || pkts < 5 || frames < 10) {
            s.discardOnStop = true;
            s.stopWriter = true;
            FINALIZE_EXECUTOR.submit(() -> {
                try { s.writerThread.join(1500L); } catch (Throwable ignored) {}
                try { Files.deleteIfExists(s.tempPath); } catch (Throwable ignored) {}
            });
            return null;
        }

        s.enqueue(ReplayFormat.REC_MATCH_MARKER, Math.max(0L, System.nanoTime() - s.startNs), new byte[]{2});
        s.stopWriter = true;

        long totalNs = Math.max(1L, s.lastRecordRelNs);
        long outMatchStartNs = s.matchStartRelNs;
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
        meta.outcome = "";
        meta.startedAtMs = outMatchStartNs == 0L && s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
        meta.matchStartedAtMs = s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
        meta.matchStartRelNs = outMatchStartNs;
        meta.durationMs = totalNs / 1_000_000L;
        meta.packetCount = pkts;
        meta.frameCount = frames;
        meta.avgFps = (float) ((frames * 1_000_000_000.0) / (double) totalNs);
        meta.fileSizeBytes = fileSizeBytes;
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
            if (pkts < 5 || frames < 10 || !Files.exists(s.tempPath)) {
                return;
            }

            long totalNs = Math.max(1L, s.lastRecordRelNs);
            long outMatchStartNs = s.matchStartRelNs;
            if (s.matchPromoted && s.matchStartRelNs > 1_000_000_000L) {
                long[] trimmedStats = writeTrimmedReplay(s.tempPath, dstStaging, s.matchStartRelNs);
                if (trimmedStats != null) {
                    frames = (int) trimmedStats[0];
                    pkts = (int) trimmedStats[1];
                    totalNs = Math.max(1L, trimmedStats[2]);
                    outMatchStartNs = 0L;
                    Files.move(dstStaging, dst, StandardCopyOption.REPLACE_EXISTING);
                } else {
                    Files.deleteIfExists(dstStaging);
                    Files.move(s.tempPath, dst, StandardCopyOption.REPLACE_EXISTING);
                }
            } else {
                Files.move(s.tempPath, dst, StandardCopyOption.REPLACE_EXISTING);
            }

            meta.startedAtMs = outMatchStartNs == 0L && s.matchStartedWallMs > 0 ? s.matchStartedWallMs : s.startedWallMs;
            meta.matchStartRelNs = outMatchStartNs;
            meta.durationMs = totalNs / 1_000_000L;
            meta.packetCount = pkts;
            meta.frameCount = frames;
            meta.avgFps = (float) ((frames * 1_000_000_000.0) / (double) totalNs);
            ReplayStorage.embedMetadataInPlace(dst, meta);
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
        }
    }

    private static GZIPOutputStream fastGzipOut(Path path) throws IOException {
        return new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(path), 65536), false) {
            {
                this.def.setLevel(Deflater.BEST_SPEED);
            }
        };
    }

    private static long[] writeTrimmedReplay(Path srcTmp, Path dstOut, long trimNs) {
        if (srcTmp == null || dstOut == null || trimNs <= 0L) return null;
        try (java.io.DataInputStream in = new java.io.DataInputStream(
                new java.util.zip.GZIPInputStream(new java.io.BufferedInputStream(Files.newInputStream(srcTmp), 65536)));
             DataOutputStream out = new DataOutputStream(fastGzipOut(dstOut))) {
            int magic = in.readInt();
            int ver = in.readInt();
            if (magic != ReplayFormat.MAGIC) {
                return null;
            }
            out.writeInt(magic);
            out.writeInt(ver);

            byte[] lastPreFrame = null;
            boolean flushedPreAnchor = false;
            long outFrames = 0L;
            long outPackets = 0L;
            long maxOutRelNs = 1L;

            while (true) {
                byte type;
                long relNs;
                int len;
                byte[] payload;
                try {
                    type = in.readByte();
                    relNs = in.readLong();
                    len = in.readInt();
                    if (len < 0 || len > ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) break;
                    payload = new byte[len];
                    in.readFully(payload);
                } catch (java.io.EOFException eof) {
                    break;
                }

                if (relNs < trimNs) {
                    if (type == ReplayFormat.REC_FRAME_STATE) {
                        lastPreFrame = payload;
                    } else if (type == 4) {
                        // Skip legacy record type 4 cleanly
                    } else if (type == ReplayFormat.REC_S2C_PACKET && payload.length >= 4) {
                        int pid = ((payload[0] & 0xFF) << 24)
                                | ((payload[1] & 0xFF) << 16)
                                | ((payload[2] & 0xFF) << 8)
                                | (payload[3] & 0xFF);
                        boolean dropPreNoise = (relNs < trimNs - 500_000_000L)
                                && (pid == 2 || pid == 11 || pid == 18 || pid == 41 || pid == 42 || pid == 44 || pid == 69);
                        boolean dropPreWindow = (pid == 45 || pid == 46);
                        if (!dropPreNoise && !dropPreWindow) {
                            writeRecord(out, type, 0L, payload);
                            outPackets++;
                        }
                    } else if ((type == ReplayFormat.REC_CLIENT_CHAT
                            || type == ReplayFormat.REC_CLIENT_SOUND)
                            && relNs >= trimNs - 200_000_000L) {
                        writeRecord(out, type, 0L, payload);
                    }
                } else {
                    if (type == 4) {
                        continue; // Skip legacy record type 4 cleanly
                    }
                    long shiftedNs = Math.max(0L, relNs - trimNs);
                    if (!flushedPreAnchor) {
                        flushedPreAnchor = true;
                        if (lastPreFrame != null && (type != ReplayFormat.REC_FRAME_STATE || shiftedNs > 20_000_000L)) {
                            writeRecord(out, ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                            outFrames++;
                        }
                        lastPreFrame = null;
                    }
                    writeRecord(out, type, shiftedNs, payload);
                    if (shiftedNs > maxOutRelNs) maxOutRelNs = shiftedNs;
                    if (type == ReplayFormat.REC_FRAME_STATE) outFrames++;
                    else if (type == ReplayFormat.REC_S2C_PACKET) outPackets++;
                }
            }

            if (!flushedPreAnchor) {
                if (lastPreFrame != null) {
                    writeRecord(out, ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                    outFrames++;
                }
            }
            out.flush();
            return new long[]{ outFrames, outPackets, maxOutRelNs };
        } catch (Throwable t) {
            t.printStackTrace();
            return null;
        }
    }

    private static void writeRecord(DataOutputStream out, byte type, long relNs, byte[] payload) throws IOException {
        out.writeByte(type);
        out.writeLong(relNs);
        out.writeInt(payload.length);
        out.write(payload);
    }

    public static void onPacketReceived(C_03562565<?> packet) {
        if (packet == null || ReplayPlayer.isPlayingReplay()) return;
        byte[] encoded = encodePacket(packet);
        if (encoded == null) return;
        if (packet instanceof C_47909326) {
            pendingSelfInvReset = true;
            lastJoinGamePacketPayload = encoded;
        } else if (encoded.length >= 4 && ((encoded[0] & 0xFF) == 0 && (encoded[1] & 0xFF) == 0 && (encoded[2] & 0xFF) == 0 && (encoded[3] & 0xFF) == 7)) {
            pendingSelfInvReset = true; // S07PacketRespawn
        }
        ActiveSession s = currentSession;
        if (s == null) return;
        long relNs = Math.max(0L, System.nanoTime() - s.startNs);
        if (s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encoded)) {
            s.packetCount.incrementAndGet();
        }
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
        long nowNs = System.nanoTime();
        long frameDeltaNs = lastFrameWallNs > 0L ? Math.max(100_000L, Math.min(500_000_000L, nowNs - lastFrameWallNs)) : 16_666_667L;
        lastFrameWallNs = nowNs;

        if (s == null || mc == null || mc.f_26407825 == null || mc.f_28396371 == null || ReplayPlayer.isPlayingReplay()) {
            observedZoomFactor = 1.0f;
            lastWrittenFrameWallNs = 0L;
            lastObservedGuiContainerOpen = false;
            return;
        }
        long relNs = Math.max(0L, nowNs - s.startNs);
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
            captureInventoryAndEquipmentIfChanged(s, mc, relNs, containerJustClosed);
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
            dos.writeLong(outFrameDelta);
            dos.writeLong(mc.f_26407825.m_13949261()); // totalWorldTime / tickCount
            dos.writeFloat(timer != null ? timer.f_09102819 : 0.0f); // renderPartialTicks

            dos.writeDouble(player.f_78826675); // posX
            dos.writeDouble(player.f_31030949); // posY
            dos.writeDouble(player.f_97691941); // posZ
            dos.writeDouble(player.f_59999765); // prevPosX
            dos.writeDouble(player.f_90348373); // prevPosY
            dos.writeDouble(player.f_88346412); // prevPosZ
            dos.writeFloat(player.f_80130373);  // rotationYaw
            dos.writeFloat(player.f_03549461);  // rotationPitch
            dos.writeFloat(player.f_74900774);  // prevRotationYaw
            dos.writeFloat(player.f_45219594);  // prevRotationPitch
            dos.writeFloat(player.f_50412996);  // rotationYawHead
            dos.writeFloat(player.f_21972499);  // renderYawOffset
            dos.writeFloat(player.f_19026405);  // swingProgress
            dos.writeBoolean(player.f_02492148); // isSwingInProgress
            dos.writeInt(player.m_91163182());    // getItemInUseCount
            dos.writeInt(heldSlot); // heldSlot
            dos.writeInt(player.f_51635995);    // hurtTime
            dos.writeBoolean(player.m_40164672()); // isSneaking
            dos.writeBoolean(player.m_27780286()); // isSprinting

            dos.writeByte(thirdPerson); // thirdPersonView
            dos.writeBoolean(tabDown);
            dos.writeBoolean(lmbDown);
            dos.writeBoolean(rmbDown);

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
            dos.writeByte(guiKind);
            dos.writeUTF(chatInput);

            // VERSION 2 extended animation & ground state fields
            IAccessorEntityLivingBase lb = (IAccessorEntityLivingBase) (Object) player;
            IAccessorEntityPlayer ep = (IAccessorEntityPlayer) (Object) player;
            dos.writeBoolean(player.f_47825615); // onGround
            dos.writeFloat(lb.getPrevRotationYawHead());
            dos.writeFloat(lb.getPrevRenderYawOffset());
            dos.writeFloat(lb.getPrevSwingProgress());
            dos.writeFloat(lb.getLimbSwing());
            dos.writeFloat(lb.getLimbSwingAmount());
            dos.writeFloat(lb.getPrevLimbSwingAmount());
            dos.writeFloat(ep.getCameraYaw());
            dos.writeFloat(ep.getPrevCameraYaw());

            // VERSION 3 GUI normalized cursor coordinates
            dos.writeFloat(guiMouseX);
            dos.writeFloat(guiMouseY);

            // VERSION 4 optical zoom multiplier (1.0f = normal)
            dos.writeFloat(zoomNow);

            dos.flush();
            if (s.enqueue(ReplayFormat.REC_FRAME_STATE, relNs, FRAME_SCRATCH.directCopy())) {
                s.frameCount.incrementAndGet();
            }
            captureInventoryAndEquipmentIfChanged(s, mc, relNs, containerJustClosed);
        } catch (Throwable ignored) {}
    }

    private static void captureInventoryAndEquipmentIfChanged(ActiveSession s, Minecraft mc, long relNs, boolean force) {
        try {
            if (pendingSelfInvReset) {
                pendingSelfInvReset = false;
                s.lastSelfInvHash = 0;
                force = true;
            }
            C_57778754 player = mc.f_28396371;
            boolean safeSelfInvContext = player != null && player.f_67740326 != null
                    && player.f_25936683 == player.f_67740326
                    && (mc.f_70816363 == null)
                    && (player.f_29439708 == null || player.f_29439708.m_54140007() == null);
            if (safeSelfInvContext && (force || (relNs - s.lastInvSampleNs) >= 200_000_000L)) {
                s.lastInvSampleNs = relNs;
                int h = hashContainerSlots(player.f_67740326);
                if (force || h != s.lastSelfInvHash) {
                    s.lastSelfInvHash = h;
                    List<C_88708284> inv = player.f_67740326.m_11496191();
                    if (inv != null) {
                        byte[] encodedInv = encodePacket(new C_78726810(0, inv));
                        if (encodedInv != null) {
                            s.packetCount.incrementAndGet();
                            s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encodedInv);
                        }
                    }
                }
            }
            if (mc.f_26407825 != null && mc.f_26407825.f_51003174 != null
                    && (force || (relNs - s.lastEquipSampleNs) >= 200_000_000L)) {
                s.lastEquipSampleNs = relNs;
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
                    Integer prev = s.lastPlayerEquipHash.get(eid);
                    if (force || prev == null || prev.intValue() != eh) {
                        s.lastPlayerEquipHash.put(eid, eh);
                        for (int slot = 0; slot <= 4; slot++) {
                            C_88708284 eq = p.m_92665564(slot);
                            byte[] encodedEq = encodePacket(new C_21829382(eid, slot, eq));
                            if (encodedEq != null) {
                                s.packetCount.incrementAndGet();
                                s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encodedEq);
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
        if (s == null || formattedMessage == null || ReplayPlayer.isPlayingReplay()) return;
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
            long relNs = Math.max(0L, System.nanoTime() - s.startNs);
            s.enqueue(ReplayFormat.REC_CLIENT_CHAT, relNs, baos.toByteArray());
        } catch (Throwable ignored) {}
    }

    public static void onClientSoundPlayed(String soundName, float x, float y, float z,
                                            float volume, float pitch, int attenuationType) {
        onClientSoundPlayed(soundName, x, y, z, volume, pitch, attenuationType, 0L);
    }

    public static void onClientSoundPlayed(String soundName, float x, float y, float z,
                                            float volume, float pitch, int attenuationType, long delayNs) {
        ActiveSession s = currentSession;
        if (s == null || soundName == null || soundName.isEmpty() || ReplayPlayer.isPlayingReplay()) return;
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
            long relNs = Math.max(0L, (System.nanoTime() - s.startNs) + Math.max(0L, delayNs));
            s.enqueue(ReplayFormat.REC_CLIENT_SOUND, relNs, baos.toByteArray());
        } catch (Throwable ignored) {}
    }

    public static void onClientBlockChange(C_64041439 world, C_32594356 pos) {
        ActiveSession s = currentSession;
        if (s == null || world == null || pos == null || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_92666871(world, pos));
    }

    public static void onLocalBlockBreakProgress(int breakerId, C_32594356 pos, int progress) {
        ActiveSession s = currentSession;
        if (s == null || pos == null || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_01281220(breakerId, pos, progress));
    }

    public static void onLocalBlockBreakEffect(C_32594356 pos, int blockStateId) {
        ActiveSession s = currentSession;
        if (s == null || pos == null || blockStateId <= 0 || ReplayPlayer.isPlayingReplay()) return;
        recordSynthesizedPacket(s, new C_20396934(2001, pos, blockStateId, false));
    }

    private static void recordSynthesizedPacket(ActiveSession s, C_03562565<?> pkt) {
        try {
            byte[] encoded = encodePacket(pkt);
            if (encoded != null) {
                long relNs = Math.max(0L, System.nanoTime() - s.startNs);
                s.packetCount.incrementAndGet();
                s.enqueue(ReplayFormat.REC_S2C_PACKET, relNs, encoded);
            }
        } catch (Throwable ignored) {}
    }

    public static void onClientWindowClick(int windowId, int slotId, int mouseButton, int mode) {
        ActiveSession s = currentSession;
        if (s == null || ReplayPlayer.isPlayingReplay()) return;
        try {
            ByteArrayOutputStream baos = new ByteArrayOutputStream(20);
            DataOutputStream dos = new DataOutputStream(baos);
            dos.writeByte(1); // action type 1 = windowClick
            dos.writeInt(windowId);
            dos.writeInt(slotId);
            dos.writeInt(mouseButton);
            dos.writeInt(mode);
            dos.flush();
            long relNs = Math.max(0L, System.nanoTime() - s.startNs);
            s.enqueue(ReplayFormat.REC_GUI_ACTION, relNs, baos.toByteArray());
        } catch (Throwable ignored) {}
    }
}
