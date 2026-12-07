package net.replayplus.play;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.replayplus.record.ReplayFormat;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.Inflater;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

public final class ReplayTimeline implements Closeable {
    public static final int MAX_RECORD_PAYLOAD_BYTES = 4 * 1024 * 1024;
    public static final int MAX_METADATA_JSON_BYTES = 512 * 1024;
    public static final long MAX_DECOMPRESSED_BYTES = 256L * 1024L * 1024L;
    public static final long MAX_DECOMPRESSED_PER_SEGMENT_BYTES = 128L * 1024L * 1024L;
    public static final long MAX_ESTIMATED_HEAP_BYTES = 320L * 1024L * 1024L;
    public static final int MAX_RECORDS = 1_500_000;
    public static final int MAX_RECORDS_PER_SEGMENT = 750_000;
    public static final int MAX_SEGMENTS = 512;
    public static final long MAX_REPLAY_SPAN_NS = 24L * 3600L * 1_000_000_000L;

    private static final Gson GSON = new GsonBuilder().create();
    private static final int MAX_CACHED_SEGMENTS = 3;
    private static final ExecutorService PRELOAD_EXECUTOR = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "ReplayPlus-SegPreload");
        t.setDaemon(true);
        return t;
    });

    public static final class SegmentMeta {
        public int index;
        public String entryName;
        public long startNs;
        public long endNs;
        public int worldEpoch;
        public boolean keyframeStart;
        public boolean hasSpawnPlayer;
        public boolean hasJoinGame;
        public int packetStart;
        public int packetCount;
        public int frameStart;
        public int frameCount;
        public int chatStart;
        public int chatCount;
        public int soundStart;
        public int soundCount;
        public int guiStart;
        public int guiCount;
    }

    public static final class SegmentManifest {
        public int formatVersion = ReplayFormat.VERSION;
        public long durationNs = 0L;
        public long matchStartRelNs = 0L;
        public int worldCount = 1;
        public List<SegmentMeta> segments = new ArrayList<>();
    }
    public static final class PacketEvent {
        public final long relTimeNs;
        public final int packetId;
        public final byte[] data;
        public final boolean keyframeOnly;

        public PacketEvent(long relTimeNs, int packetId, byte[] data) {
            this(relTimeNs, packetId, data, false);
        }

        public PacketEvent(long relTimeNs, int packetId, byte[] data, boolean keyframeOnly) {
            this.relTimeNs = relTimeNs;
            this.packetId = packetId;
            this.data = data;
            this.keyframeOnly = keyframeOnly;
        }
    }

    public static final class FrameEvent {
        public final long relTimeNs;
        public final long frameDeltaNs;
        public final long worldTick;
        public final float partialTicks;
        public final double posX, posY, posZ;
        public final double prevPosX, prevPosY, prevPosZ;
        public final float yaw, pitch, prevYaw, prevPitch, yawHead, prevYawHead, renderYawOffset, prevRenderYawOffset;
        public final float swingProgress, prevSwingProgress;
        public final boolean swinging;
        public final int itemInUseCount;
        public final int heldSlot;
        public final int hurtTime;
        public final boolean sneaking, sprinting, onGround;
        public final float limbSwing, limbSwingAmount, prevLimbSwingAmount;
        public final float cameraYaw, prevCameraYaw;
        public final int thirdPersonView;
        public final boolean tabDown, lmbDown, rmbDown;
        public final int guiKind;
        public final String chatInputText;
        public final float guiMouseX, guiMouseY;
        public final float zoomFactor;

        public FrameEvent(long relTimeNs, long frameDeltaNs, long worldTick, float partialTicks,
                          double posX, double posY, double posZ, double prevPosX, double prevPosY, double prevPosZ,
                          float yaw, float pitch, float prevYaw, float prevPitch,
                          float yawHead, float prevYawHead, float renderYawOffset, float prevRenderYawOffset,
                          float swingProgress, float prevSwingProgress, boolean swinging, int itemInUseCount,
                          int heldSlot, int hurtTime,
                          boolean sneaking, boolean sprinting, boolean onGround,
                          float limbSwing, float limbSwingAmount, float prevLimbSwingAmount,
                          float cameraYaw, float prevCameraYaw,
                          int thirdPersonView, boolean tabDown, boolean lmbDown, boolean rmbDown,
                          int guiKind, String chatInputText, float guiMouseX, float guiMouseY) {
            this(relTimeNs, frameDeltaNs, worldTick, partialTicks, posX, posY, posZ, prevPosX, prevPosY, prevPosZ,
                    yaw, pitch, prevYaw, prevPitch, yawHead, prevYawHead, renderYawOffset, prevRenderYawOffset,
                    swingProgress, prevSwingProgress, swinging, itemInUseCount, heldSlot, hurtTime,
                    sneaking, sprinting, onGround, limbSwing, limbSwingAmount, prevLimbSwingAmount,
                    cameraYaw, prevCameraYaw, thirdPersonView, tabDown, lmbDown, rmbDown,
                    guiKind, chatInputText, guiMouseX, guiMouseY, 1.0f);
        }

        public FrameEvent(long relTimeNs, long frameDeltaNs, long worldTick, float partialTicks,
                          double posX, double posY, double posZ, double prevPosX, double prevPosY, double prevPosZ,
                          float yaw, float pitch, float prevYaw, float prevPitch,
                          float yawHead, float prevYawHead, float renderYawOffset, float prevRenderYawOffset,
                          float swingProgress, float prevSwingProgress, boolean swinging, int itemInUseCount,
                          int heldSlot, int hurtTime,
                          boolean sneaking, boolean sprinting, boolean onGround,
                          float limbSwing, float limbSwingAmount, float prevLimbSwingAmount,
                          float cameraYaw, float prevCameraYaw,
                          int thirdPersonView, boolean tabDown, boolean lmbDown, boolean rmbDown,
                          int guiKind, String chatInputText, float guiMouseX, float guiMouseY,
                          float zoomFactor) {
            this.relTimeNs = relTimeNs;
            this.frameDeltaNs = frameDeltaNs;
            this.worldTick = worldTick;
            this.partialTicks = partialTicks;
            this.posX = posX; this.posY = posY; this.posZ = posZ;
            this.prevPosX = prevPosX; this.prevPosY = prevPosY; this.prevPosZ = prevPosZ;
            this.yaw = yaw; this.pitch = pitch; this.prevYaw = prevYaw; this.prevPitch = prevPitch;
            this.yawHead = yawHead; this.prevYawHead = prevYawHead;
            this.renderYawOffset = renderYawOffset; this.prevRenderYawOffset = prevRenderYawOffset;
            this.swingProgress = swingProgress; this.prevSwingProgress = prevSwingProgress;
            this.swinging = swinging;
            this.itemInUseCount = itemInUseCount; this.heldSlot = heldSlot; this.hurtTime = hurtTime;
            this.sneaking = sneaking; this.sprinting = sprinting; this.onGround = onGround;
            this.limbSwing = limbSwing; this.limbSwingAmount = limbSwingAmount; this.prevLimbSwingAmount = prevLimbSwingAmount;
            this.cameraYaw = cameraYaw; this.prevCameraYaw = prevCameraYaw;
            this.thirdPersonView = thirdPersonView;
            this.tabDown = tabDown; this.lmbDown = lmbDown; this.rmbDown = rmbDown;
            this.guiKind = guiKind;
            this.chatInputText = chatInputText != null ? chatInputText : "";
            this.guiMouseX = guiMouseX;
            this.guiMouseY = guiMouseY;
            this.zoomFactor = zoomFactor > 0.01f ? zoomFactor : 1.0f;
        }
    }

    public static final class GuiActionEvent {
        public final long relTimeNs;
        public final int windowId;
        public final int slotId;
        public final int mouseButton;
        public final int mode;

        public GuiActionEvent(long relTimeNs, int windowId, int slotId, int mouseButton, int mode) {
            this.relTimeNs = relTimeNs;
            this.windowId = windowId;
            this.slotId = slotId;
            this.mouseButton = mouseButton;
            this.mode = mode;
        }
    }

    public static final class ClientChatEvent {
        public final long relTimeNs;
        public final String message;

        public ClientChatEvent(long relTimeNs, String message) {
            this.relTimeNs = relTimeNs;
            this.message = message;
        }
    }

    public static final class ClientSoundEvent {
        public final long relTimeNs;
        public final String soundName;
        public final float x, y, z;
        public final float volume;
        public final float pitch;
        public final int attenuationType;

        public ClientSoundEvent(long relTimeNs, String soundName, float x, float y, float z,
                                float volume, float pitch, int attenuationType) {
            this.relTimeNs = relTimeNs;
            this.soundName = soundName;
            this.x = x;
            this.y = y;
            this.z = z;
            this.volume = volume;
            this.pitch = pitch;
            this.attenuationType = attenuationType;
        }
    }

    private static final class SegmentData {
        final SegmentMeta meta;
        final CompactPacketList packets = new CompactPacketList();
        final CompactFrameList frames = new CompactFrameList();
        final List<ClientChatEvent> clientChats = new ArrayList<>();
        final List<ClientSoundEvent> clientSounds = new ArrayList<>();
        final List<GuiActionEvent> guiActions = new ArrayList<>();

        SegmentData(SegmentMeta meta) {
            this.meta = meta;
        }
    }

    private enum SegKind {
        PACKET, FRAME, CHAT, SOUND, GUI
    }

    private final class SegmentedList<T> extends AbstractList<T> implements RandomAccess {
        private final SegKind kind;
        private final int totalSize;
        private int lastSegHint = 0;

        SegmentedList(SegKind kind, int totalSize) {
            this.kind = kind;
            this.totalSize = totalSize;
        }

        @Override
        public int size() {
            return totalSize;
        }

        private SegmentMeta resolveSegmentForIndex(int globalIdx) {
            int n = segmentMetas.size();
            if (n == 0) throw new IndexOutOfBoundsException("Empty segmented replay");
            int hint = Math.max(0, Math.min(n - 1, lastSegHint));
            SegmentMeta hm = segmentMetas.get(hint);
            if (inRange(hm, globalIdx)) {
                return hm;
            }
            if (hint + 1 < n && inRange(segmentMetas.get(hint + 1), globalIdx)) {
                lastSegHint = hint + 1;
                return segmentMetas.get(hint + 1);
            }
            int lo = 0, hi = n - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                SegmentMeta sm = segmentMetas.get(mid);
                int start = startOf(sm);
                int cnt = countOf(sm);
                if (globalIdx < start) {
                    hi = mid - 1;
                } else if (globalIdx >= start + cnt) {
                    lo = mid + 1;
                } else {
                    lastSegHint = mid;
                    return sm;
                }
            }
            throw new IndexOutOfBoundsException("Index: " + globalIdx + ", Size: " + totalSize);
        }

        private boolean inRange(SegmentMeta sm, int globalIdx) {
            int s = startOf(sm);
            return globalIdx >= s && globalIdx < s + countOf(sm);
        }

        private int startOf(SegmentMeta sm) {
            switch (kind) {
                case PACKET: return sm.packetStart;
                case FRAME: return sm.frameStart;
                case CHAT: return sm.chatStart;
                case SOUND: return sm.soundStart;
                case GUI: return sm.guiStart;
            }
            return 0;
        }

        private int countOf(SegmentMeta sm) {
            switch (kind) {
                case PACKET: return sm.packetCount;
                case FRAME: return sm.frameCount;
                case CHAT: return sm.chatCount;
                case SOUND: return sm.soundCount;
                case GUI: return sm.guiCount;
            }
            return 0;
        }

        @Override
        @SuppressWarnings("unchecked")
        public T get(int index) {
            if (index < 0 || index >= totalSize) {
                throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + totalSize);
            }
            SegmentMeta sm = resolveSegmentForIndex(index);
            SegmentData seg = ensureSegmentLoaded(sm.index);
            int localIdx = index - startOf(sm);
            switch (kind) {
                case PACKET: return (T) seg.packets.get(localIdx);
                case FRAME: return (T) seg.frames.get(localIdx);
                case CHAT: return (T) seg.clientChats.get(localIdx);
                case SOUND: return (T) seg.clientSounds.get(localIdx);
                case GUI: return (T) seg.guiActions.get(localIdx);
            }
            throw new IllegalStateException();
        }
    }

    private final CompactPacketList directPackets = new CompactPacketList();
    private final CompactFrameList directFrames = new CompactFrameList();
    private final List<ClientChatEvent> directChats = new ArrayList<>();
    private final List<ClientSoundEvent> directSounds = new ArrayList<>();
    private final List<GuiActionEvent> directGuis = new ArrayList<>();

    public List<PacketEvent> packets = directPackets;
    public List<FrameEvent> frames = directFrames;
    public List<ClientChatEvent> clientChats = directChats;
    public List<ClientSoundEvent> clientSounds = directSounds;
    public List<GuiActionEvent> guiActions = directGuis;

    private boolean segmented = false;
    private ZipFile backingZip = null;
    private final List<SegmentMeta> segmentMetas = new ArrayList<>();
    private final Map<Integer, SegmentData> segmentCache = new LinkedHashMap<Integer, SegmentData>(8, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Integer, SegmentData> eldest) {
            return size() > MAX_CACHED_SEGMENTS;
        }
    };
    private int lastSegPktHint = 0;
    private int lastSegFrmHint = 0;
    private int lastPreloadRequestedSeg = -1;

    public String bundledMetadataJson = null;
    public int formatVersion = 1;
    public long matchStartRelNs = 0L;
    public long durationNs = 0L;
    public int worldCount = 1;

    public boolean isSegmented() {
        return segmented;
    }

    public int getSegmentCount() {
        return segmented ? segmentMetas.size() : 1;
    }

    public List<SegmentMeta> getSegmentMetas() {
        return Collections.unmodifiableList(segmentMetas);
    }

    public SegmentMeta getSegmentMeta(int segIdx) {
        if (!segmented || segIdx < 0 || segIdx >= segmentMetas.size()) return null;
        return segmentMetas.get(segIdx);
    }

    public int findSegmentIndexForNs(long ns) {
        if (!segmented || segmentMetas.isEmpty()) return 0;
        int lo = 0, hi = segmentMetas.size() - 1;
        int best = 0;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            SegmentMeta sm = segmentMetas.get(mid);
            if (sm.startNs <= ns) {
                best = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return best;
    }

    public void preloadNextSegmentIfNeeded(long clockNs) {
        if (!segmented || backingZip == null || segmentMetas.size() <= 1) return;
        int cur = findSegmentIndexForNs(clockNs);
        int next = cur + 1;
        if (next >= segmentMetas.size() || next == lastPreloadRequestedSeg) return;
        SegmentMeta curMeta = segmentMetas.get(cur);
        long midNs = curMeta.startNs + Math.max(0L, curMeta.endNs - curMeta.startNs) / 2L;
        if (clockNs >= midNs) {
            synchronized (segmentCache) {
                if (segmentCache.containsKey(next)) {
                    lastPreloadRequestedSeg = next;
                    return;
                }
            }
            lastPreloadRequestedSeg = next;
            PRELOAD_EXECUTOR.submit(() -> {
                try { ensureSegmentLoaded(next); } catch (Throwable ignored) {}
            });
        }
    }

    private SegmentData ensureSegmentLoaded(int segIdx) {
        synchronized (segmentCache) {
            SegmentData hit = segmentCache.get(segIdx);
            if (hit != null) return hit;
        }
        if (backingZip == null || segIdx < 0 || segIdx >= segmentMetas.size()) {
            throw new IllegalStateException("Backing archive unavailable for segment " + segIdx);
        }
        SegmentMeta sm = segmentMetas.get(segIdx);
        try {
            SegmentData loaded = loadSegmentFromZip(backingZip, sm);
            synchronized (segmentCache) {
                SegmentData existing = segmentCache.get(segIdx);
                if (existing != null) return existing;
                segmentCache.put(segIdx, loaded);
                return loaded;
            }
        } catch (IOException ioe) {
            throw new UncheckedIOException(ioe);
        }
    }

    @Override
    public void close() {
        synchronized (segmentCache) {
            segmentCache.clear();
        }
        ZipFile zf = this.backingZip;
        this.backingZip = null;
        if (zf != null) {
            try { zf.close(); } catch (Throwable ignored) {}
        }
    }

    private SegmentMeta findSegByGlobalPacket(int index) {
        int n = segmentMetas.size();
        int hint = Math.max(0, Math.min(n - 1, lastSegPktHint));
        SegmentMeta hm = segmentMetas.get(hint);
        if (index >= hm.packetStart && index < hm.packetStart + hm.packetCount) return hm;
        if (hint + 1 < n) {
            SegmentMeta nm = segmentMetas.get(hint + 1);
            if (index >= nm.packetStart && index < nm.packetStart + nm.packetCount) {
                lastSegPktHint = hint + 1;
                return nm;
            }
        }
        int lo = 0, hi = n - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            SegmentMeta sm = segmentMetas.get(mid);
            if (index < sm.packetStart) hi = mid - 1;
            else if (index >= sm.packetStart + sm.packetCount) lo = mid + 1;
            else {
                lastSegPktHint = mid;
                return sm;
            }
        }
        throw new IndexOutOfBoundsException("Packet index " + index);
    }

    private SegmentMeta findSegByGlobalFrame(int index) {
        int n = segmentMetas.size();
        int hint = Math.max(0, Math.min(n - 1, lastSegFrmHint));
        SegmentMeta hm = segmentMetas.get(hint);
        if (index >= hm.frameStart && index < hm.frameStart + hm.frameCount) return hm;
        if (hint + 1 < n) {
            SegmentMeta nm = segmentMetas.get(hint + 1);
            if (index >= nm.frameStart && index < nm.frameStart + nm.frameCount) {
                lastSegFrmHint = hint + 1;
                return nm;
            }
        }
        int lo = 0, hi = n - 1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            SegmentMeta sm = segmentMetas.get(mid);
            if (index < sm.frameStart) hi = mid - 1;
            else if (index >= sm.frameStart + sm.frameCount) lo = mid + 1;
            else {
                lastSegFrmHint = mid;
                return sm;
            }
        }
        throw new IndexOutOfBoundsException("Frame index " + index);
    }

    public int getPacketId(int index) {
        if (!segmented) return directPackets.getPacketId(index);
        SegmentMeta sm = findSegByGlobalPacket(index);
        SegmentData seg = ensureSegmentLoaded(sm.index);
        return seg.packets.getPacketId(index - sm.packetStart);
    }

    public long getPacketRelTimeNs(int index) {
        if (!segmented) return directPackets.getRelTimeNs(index);
        SegmentMeta sm = findSegByGlobalPacket(index);
        SegmentData seg = ensureSegmentLoaded(sm.index);
        return seg.packets.getRelTimeNs(index - sm.packetStart);
    }

    public long getFrameRelTimeNs(int index) {
        if (!segmented) return directFrames.getRelTimeNs(index);
        SegmentMeta sm = findSegByGlobalFrame(index);
        SegmentData seg = ensureSegmentLoaded(sm.index);
        return seg.frames.getRelTimeNs(index - sm.frameStart);
    }

    public boolean hasPacketId(int packetId) {
        if (!segmented) return directPackets.hasPacketId(packetId);
        if (packetId == 12) {
            for (SegmentMeta sm : segmentMetas) {
                if (sm.hasSpawnPlayer) return true;
            }
            return false;
        }
        for (SegmentMeta sm : segmentMetas) {
            if (sm.packetCount > 0 && ensureSegmentLoaded(sm.index).packets.hasPacketId(packetId)) {
                return true;
            }
        }
        return false;
    }

    public boolean hasPacketIdBefore(int packetId, long maxRelNs) {
        if (!segmented) return directPackets.hasPacketIdBefore(packetId, maxRelNs);
        for (SegmentMeta sm : segmentMetas) {
            if (sm.startNs > maxRelNs) break;
            if (packetId == 1 && !sm.hasJoinGame) continue;
            if (sm.packetCount > 0 && ensureSegmentLoaded(sm.index).packets.hasPacketIdBefore(packetId, maxRelNs)) {
                return true;
            }
        }
        return false;
    }

    public long estimateInMemoryBytes() {
        if (!segmented) {
            return directFrames.estimateMemoryBytes() + directPackets.estimateMemoryBytes()
                    + (long) directChats.size() * 64L
                    + (long) directSounds.size() * 80L
                    + (long) directGuis.size() * 40L;
        }
        long bytes = (long) segmentMetas.size() * 96L;
        synchronized (segmentCache) {
            for (SegmentData seg : segmentCache.values()) {
                bytes += seg.frames.estimateMemoryBytes() + seg.packets.estimateMemoryBytes()
                        + (long) seg.clientChats.size() * 64L
                        + (long) seg.clientSounds.size() * 80L
                        + (long) seg.guiActions.size() * 40L;
            }
        }
        return bytes;
    }

    /**
     * Paged primitive SoA list for FrameEvent records.
     * Avoids allocating ~224B heap objects per frame (~128B contiguous primitives per frame).
     */
    public static final class CompactFrameList extends AbstractList<FrameEvent> implements RandomAccess {
        private static final int PAGE_SHIFT = 12; // 4096 frames per page
        private static final int PAGE_SIZE = 1 << PAGE_SHIFT;
        private static final int PAGE_MASK = PAGE_SIZE - 1;

        private static final class Page {
            final long[] relTimeNs = new long[PAGE_SIZE];
            final long[] frameDeltaNs = new long[PAGE_SIZE];
            final long[] worldTick = new long[PAGE_SIZE];
            final float[] partialTicks = new float[PAGE_SIZE];
            final double[] posX = new double[PAGE_SIZE];
            final double[] posY = new double[PAGE_SIZE];
            final double[] posZ = new double[PAGE_SIZE];
            final float[] dxPrev = new float[PAGE_SIZE];
            final float[] dyPrev = new float[PAGE_SIZE];
            final float[] dzPrev = new float[PAGE_SIZE];
            final float[] yaw = new float[PAGE_SIZE];
            final float[] pitch = new float[PAGE_SIZE];
            final float[] prevYaw = new float[PAGE_SIZE];
            final float[] prevPitch = new float[PAGE_SIZE];
            final float[] yawHead = new float[PAGE_SIZE];
            final float[] prevYawHead = new float[PAGE_SIZE];
            final float[] renderYawOffset = new float[PAGE_SIZE];
            final float[] prevRenderYawOffset = new float[PAGE_SIZE];
            final float[] swingProgress = new float[PAGE_SIZE];
            final float[] prevSwingProgress = new float[PAGE_SIZE];
            final float[] limbSwing = new float[PAGE_SIZE];
            final float[] limbSwingAmount = new float[PAGE_SIZE];
            final float[] prevLimbSwingAmount = new float[PAGE_SIZE];
            final float[] cameraYaw = new float[PAGE_SIZE];
            final float[] prevCameraYaw = new float[PAGE_SIZE];
            final int[] flags = new int[PAGE_SIZE];
            final int[] itemInUseCount = new int[PAGE_SIZE];
            final short[] hurtTime = new short[PAGE_SIZE];
            String[] chatInput = null;
            float[] guiMouseX = null;
            float[] guiMouseY = null;
            float[] zoomFactor = null;
            int count = 0;

            void set(int s, long relNs, long fDelta, long wTick, float pTicks,
                     double px, double py, double pz, double ppx, double ppy, double ppz,
                     float yw, float pt, float pyw, float ppt,
                     float yh, float pyh, float ryo, float pryo,
                     float swp, float pswp, boolean swinging, int useCnt,
                     int heldSlot, int hurt, boolean sneak, boolean sprint, boolean onGround,
                     float ls, float lsa, float plsa, float cy, float pcy,
                     int tpv, boolean tab, boolean lmb, boolean rmb,
                     int guiK, String chatIn, float gMx, float gMy, float zoomF) {
                relTimeNs[s] = relNs;
                frameDeltaNs[s] = fDelta;
                worldTick[s] = wTick;
                partialTicks[s] = pTicks;
                posX[s] = px;
                posY[s] = py;
                posZ[s] = pz;
                dxPrev[s] = (float) (ppx - px);
                dyPrev[s] = (float) (ppy - py);
                dzPrev[s] = (float) (ppz - pz);
                yaw[s] = yw;
                pitch[s] = pt;
                prevYaw[s] = pyw;
                prevPitch[s] = ppt;
                yawHead[s] = yh;
                prevYawHead[s] = pyh;
                renderYawOffset[s] = ryo;
                prevRenderYawOffset[s] = pryo;
                swingProgress[s] = swp;
                prevSwingProgress[s] = pswp;
                limbSwing[s] = ls;
                limbSwingAmount[s] = lsa;
                prevLimbSwingAmount[s] = plsa;
                cameraYaw[s] = cy;
                prevCameraYaw[s] = pcy;
                flags[s] = (guiK & ReplayFormat.F5_GUI_KIND_MASK)
                        | ((tpv & 0x3) << ReplayFormat.F5_TPV_SHIFT)
                        | ((heldSlot & 0xF) << ReplayFormat.F5_HELD_SLOT_SHIFT)
                        | (swinging ? ReplayFormat.F5_SWINGING : 0)
                        | (sneak ? ReplayFormat.F5_SNEAKING : 0)
                        | (sprint ? ReplayFormat.F5_SPRINTING : 0)
                        | (onGround ? ReplayFormat.F5_ON_GROUND : 0)
                        | (tab ? ReplayFormat.F5_TAB_DOWN : 0)
                        | (lmb ? ReplayFormat.F5_LMB_DOWN : 0)
                        | (rmb ? ReplayFormat.F5_RMB_DOWN : 0);
                itemInUseCount[s] = useCnt;
                hurtTime[s] = (short) Math.max(-32768, Math.min(32767, hurt));
                if (chatIn != null && !chatIn.isEmpty()) {
                    if (chatInput == null) chatInput = new String[PAGE_SIZE];
                    chatInput[s] = chatIn;
                }
                if (gMx >= 0f || gMy >= 0f) {
                    if (guiMouseX == null) {
                        guiMouseX = new float[PAGE_SIZE];
                        guiMouseY = new float[PAGE_SIZE];
                        Arrays.fill(guiMouseX, -1.0f);
                        Arrays.fill(guiMouseY, -1.0f);
                    }
                    guiMouseX[s] = gMx;
                    guiMouseY[s] = gMy;
                }
                if (Math.abs(zoomF - 1.0f) > 0.0005f) {
                    if (zoomFactor == null) {
                        zoomFactor = new float[PAGE_SIZE];
                        Arrays.fill(zoomFactor, 1.0f);
                    }
                    zoomFactor[s] = zoomF;
                }
            }

            FrameEvent toEvent(int s) {
                int fl = flags[s];
                double px = posX[s], py = posY[s], pz = posZ[s];
                String chat = (chatInput != null && chatInput[s] != null) ? chatInput[s] : "";
                float gMx = guiMouseX != null ? guiMouseX[s] : -1.0f;
                float gMy = guiMouseY != null ? guiMouseY[s] : -1.0f;
                float zoom = zoomFactor != null ? zoomFactor[s] : 1.0f;
                return new FrameEvent(
                        relTimeNs[s], frameDeltaNs[s], worldTick[s], partialTicks[s],
                        px, py, pz,
                        px + dxPrev[s], py + dyPrev[s], pz + dzPrev[s],
                        yaw[s], pitch[s], prevYaw[s], prevPitch[s],
                        yawHead[s], prevYawHead[s], renderYawOffset[s], prevRenderYawOffset[s],
                        swingProgress[s], prevSwingProgress[s],
                        (fl & ReplayFormat.F5_SWINGING) != 0,
                        itemInUseCount[s],
                        (fl & ReplayFormat.F5_HELD_SLOT_MASK) >>> ReplayFormat.F5_HELD_SLOT_SHIFT,
                        hurtTime[s],
                        (fl & ReplayFormat.F5_SNEAKING) != 0,
                        (fl & ReplayFormat.F5_SPRINTING) != 0,
                        (fl & ReplayFormat.F5_ON_GROUND) != 0,
                        limbSwing[s], limbSwingAmount[s], prevLimbSwingAmount[s],
                        cameraYaw[s], prevCameraYaw[s],
                        (fl & ReplayFormat.F5_TPV_MASK) >>> ReplayFormat.F5_TPV_SHIFT,
                        (fl & ReplayFormat.F5_TAB_DOWN) != 0,
                        (fl & ReplayFormat.F5_LMB_DOWN) != 0,
                        (fl & ReplayFormat.F5_RMB_DOWN) != 0,
                        fl & ReplayFormat.F5_GUI_KIND_MASK,
                        chat, gMx, gMy, zoom
                );
            }
        }

        private final List<Page> pages = new ArrayList<>();
        private int count = 0;
        private boolean monotonic = true;
        private long lastAddedRelNs = Long.MIN_VALUE;
        private int[] order = null;

        public void addRaw(long relNs, long fDelta, long wTick, float pTicks,
                           double px, double py, double pz, double ppx, double ppy, double ppz,
                           float yw, float pt, float pyw, float ppt,
                           float yh, float pyh, float ryo, float pryo,
                           float swp, float pswp, boolean swinging, int useCnt,
                           int heldSlot, int hurt, boolean sneak, boolean sprint, boolean onGround,
                           float ls, float lsa, float plsa, float cy, float pcy,
                           int tpv, boolean tab, boolean lmb, boolean rmb,
                           int guiK, String chatIn, float gMx, float gMy, float zoomF) {
            int pIdx = count >>> PAGE_SHIFT;
            int slot = count & PAGE_MASK;
            Page page;
            if (pIdx >= pages.size()) {
                page = new Page();
                pages.add(page);
            } else {
                page = pages.get(pIdx);
            }
            page.set(slot, relNs, fDelta, wTick, pTicks, px, py, pz, ppx, ppy, ppz,
                    yw, pt, pyw, ppt, yh, pyh, ryo, pryo, swp, pswp, swinging, useCnt,
                    heldSlot, hurt, sneak, sprint, onGround, ls, lsa, plsa, cy, pcy,
                    tpv, tab, lmb, rmb, guiK, chatIn, gMx, gMy, zoomF);
            page.count = Math.max(page.count, slot + 1);
            if (relNs < lastAddedRelNs) {
                monotonic = false;
            }
            lastAddedRelNs = relNs;
            order = null;
            count++;
        }

        @Override
        public boolean add(FrameEvent f) {
            if (f == null) return false;
            addRaw(f.relTimeNs, f.frameDeltaNs, f.worldTick, f.partialTicks,
                    f.posX, f.posY, f.posZ, f.prevPosX, f.prevPosY, f.prevPosZ,
                    f.yaw, f.pitch, f.prevYaw, f.prevPitch,
                    f.yawHead, f.prevYawHead, f.renderYawOffset, f.prevRenderYawOffset,
                    f.swingProgress, f.prevSwingProgress, f.swinging, f.itemInUseCount,
                    f.heldSlot, f.hurtTime, f.sneaking, f.sprinting, f.onGround,
                    f.limbSwing, f.limbSwingAmount, f.prevLimbSwingAmount,
                    f.cameraYaw, f.prevCameraYaw, f.thirdPersonView,
                    f.tabDown, f.lmbDown, f.rmbDown, f.guiKind, f.chatInputText,
                    f.guiMouseX, f.guiMouseY, f.zoomFactor);
            return true;
        }

        private int rawIndex(int logicalIndex) {
            return order != null ? order[logicalIndex] : logicalIndex;
        }

        public long getRelTimeNs(int index) {
            int raw = rawIndex(index);
            return pages.get(raw >>> PAGE_SHIFT).relTimeNs[raw & PAGE_MASK];
        }

        @Override
        public FrameEvent get(int index) {
            if (index < 0 || index >= count) {
                throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + count);
            }
            int raw = rawIndex(index);
            return pages.get(raw >>> PAGE_SHIFT).toEvent(raw & PAGE_MASK);
        }

        @Override
        public int size() {
            return count;
        }

        public void finishAndSortIfNeeded() {
            if (monotonic || count <= 1) return;
            Integer[] idxBox = new Integer[count];
            for (int i = 0; i < count; i++) idxBox[i] = i;
            Arrays.sort(idxBox, (a, b) -> {
                long ta = pages.get(a >>> PAGE_SHIFT).relTimeNs[a & PAGE_MASK];
                long tb = pages.get(b >>> PAGE_SHIFT).relTimeNs[b & PAGE_MASK];
                return Long.compare(ta, tb);
            });
            order = new int[count];
            for (int i = 0; i < count; i++) order[i] = idxBox[i];
            monotonic = true;
        }

        public long estimateMemoryBytes() {
            long bytes = 0L;
            for (Page p : pages) {
                bytes += (long) PAGE_SIZE * 130L;
                if (p.chatInput != null) bytes += (long) PAGE_SIZE * 4L;
                if (p.guiMouseX != null) bytes += (long) PAGE_SIZE * 8L;
                if (p.zoomFactor != null) bytes += (long) PAGE_SIZE * 4L;
            }
            if (order != null) bytes += (long) order.length * 4L;
            return bytes;
        }
    }

    /**
     * Compressed-slab backed list for PacketEvent records.
     * Stores metadata in paged primitive arrays and packs payload bytes into 1 MB Deflater slabs
     * (activated automatically when raw packet bytes exceed 2 MB), with a 2-slab LRU read cache.
     */
    public static final class CompactPacketList extends AbstractList<PacketEvent> implements RandomAccess {
        private static final int PAGE_SHIFT = 12; // 4096 entries per index page
        private static final int PAGE_SIZE = 1 << PAGE_SHIFT;
        private static final int PAGE_MASK = PAGE_SIZE - 1;
        private static final int SLAB_TARGET_BYTES = 1024 * 1024;
        private static final long COMPRESS_ACTIVATION_BYTES = 2L * 1024L * 1024L;
        private static final int KEYFRAME_FLAG = 0x40000000;

        private static final class IndexPage {
            final long[] relTimeNs = new long[PAGE_SIZE];
            final int[] packetId = new int[PAGE_SIZE];
            final int[] slabIdx = new int[PAGE_SIZE];
            final int[] slabOffset = new int[PAGE_SIZE];
            final int[] payloadLen = new int[PAGE_SIZE];
        }

        private static final class Slab {
            byte[] data;
            final int uncompressedLen;
            final boolean compressed;

            Slab(byte[] data, int uncompressedLen, boolean compressed) {
                this.data = data;
                this.uncompressedLen = uncompressedLen;
                this.compressed = compressed;
            }
        }

        private final List<IndexPage> indexPages = new ArrayList<>();
        private final List<Slab> slabs = new ArrayList<>();
        private final byte[] scratchDeflateOut = new byte[65536];
        private byte[] activeSlabBuf = new byte[65536];
        private int activeSlabPos = 0;
        private long totalRawBytes = 0L;
        private boolean compressionActive = false;
        private int count = 0;
        private boolean monotonic = true;
        private long lastAddedRelNs = Long.MIN_VALUE;
        private int[] order = null;

        // 2-entry LRU cache for decompressed slabs
        private int cacheIdx0 = -1;
        private byte[] cacheData0 = null;
        private int cacheIdx1 = -1;
        private byte[] cacheData1 = null;

        public void addRaw(long relNs, int pid, byte[] pktBytes) {
            addRaw(relNs, pid, pktBytes, false);
        }

        public void addRaw(long relNs, int pid, byte[] pktBytes, boolean keyframeOnly) {
            int encodedPid = (pid & ~KEYFRAME_FLAG) | (keyframeOnly ? KEYFRAME_FLAG : 0);
            if (pktBytes == null) pktBytes = new byte[0];
            int len = pktBytes.length;
            if (len > SLAB_TARGET_BYTES) {
                // Oversized single packet gets its own slab so normal slabs stay <= 1 MB
                sealActiveSlabIfNonEmpty(true);
                int sIdx = slabs.size();
                if (totalRawBytes + len > COMPRESS_ACTIVATION_BYTES) {
                    compressionActive = true;
                    compressPendingRawSlabs();
                }
                slabs.add(makeSlab(pktBytes, len, compressionActive));
                recordEntry(relNs, encodedPid, sIdx, 0, len);
                totalRawBytes += len;
                return;
            }
            if (activeSlabPos + len > SLAB_TARGET_BYTES && activeSlabPos > 0) {
                sealActiveSlabIfNonEmpty(true);
            }
            if (activeSlabPos + len > activeSlabBuf.length) {
                int newCap = Math.max(activeSlabPos + len, Math.min(SLAB_TARGET_BYTES, activeSlabBuf.length * 2));
                activeSlabBuf = Arrays.copyOf(activeSlabBuf, newCap);
            }
            int sIdx = slabs.size();
            int off = activeSlabPos;
            System.arraycopy(pktBytes, 0, activeSlabBuf, off, len);
            activeSlabPos += len;
            totalRawBytes += len;
            if (!compressionActive && totalRawBytes > COMPRESS_ACTIVATION_BYTES) {
                compressionActive = true;
                compressPendingRawSlabs();
            }
            recordEntry(relNs, encodedPid, sIdx, off, len);
        }

        private void recordEntry(long relNs, int pid, int sIdx, int off, int len) {
            int pIdx = count >>> PAGE_SHIFT;
            int slot = count & PAGE_MASK;
            IndexPage page;
            if (pIdx >= indexPages.size()) {
                page = new IndexPage();
                indexPages.add(page);
            } else {
                page = indexPages.get(pIdx);
            }
            page.relTimeNs[slot] = relNs;
            page.packetId[slot] = pid;
            page.slabIdx[slot] = sIdx;
            page.slabOffset[slot] = off;
            page.payloadLen[slot] = len;
            if (relNs < lastAddedRelNs) {
                monotonic = false;
            }
            lastAddedRelNs = relNs;
            order = null;
            count++;
        }

        private void sealActiveSlabIfNonEmpty(boolean forCapacity) {
            if (activeSlabPos <= 0) return;
            slabs.add(makeSlab(activeSlabBuf, activeSlabPos, compressionActive));
            activeSlabPos = 0;
            if (!forCapacity) {
                activeSlabBuf = null;
            }
        }

        private void compressPendingRawSlabs() {
            for (int i = 0; i < slabs.size(); i++) {
                Slab s = slabs.get(i);
                if (!s.compressed && s.uncompressedLen > 0) {
                    slabs.set(i, makeSlab(s.data, s.uncompressedLen, true));
                }
            }
        }

        private Slab makeSlab(byte[] raw, int len, boolean compress) {
            if (!compress || len <= 0) {
                return new Slab(Arrays.copyOf(raw, len), len, false);
            }
            Deflater def = new Deflater(Deflater.BEST_SPEED);
            try {
                def.setInput(raw, 0, len);
                def.finish();
                ByteArrayOutputStream baos = new ByteArrayOutputStream(Math.max(256, len / 3));
                while (!def.finished()) {
                    int n = def.deflate(scratchDeflateOut);
                    if (n > 0) {
                        baos.write(scratchDeflateOut, 0, n);
                    } else if (def.needsInput()) {
                        break;
                    }
                }
                byte[] comp = baos.toByteArray();
                if (comp.length < len) {
                    return new Slab(comp, len, true);
                }
            } finally {
                def.end();
            }
            return new Slab(Arrays.copyOf(raw, len), len, false);
        }

        private byte[] getSlabBytes(int slabIndex) {
            if (slabIndex == cacheIdx0 && cacheData0 != null) return cacheData0;
            if (slabIndex == cacheIdx1 && cacheData1 != null) {
                byte[] hit = cacheData1;
                cacheIdx1 = cacheIdx0;
                cacheData1 = cacheData0;
                cacheIdx0 = slabIndex;
                cacheData0 = hit;
                return hit;
            }
            if (slabIndex == slabs.size() && activeSlabBuf != null) {
                return activeSlabBuf;
            }
            Slab s = slabs.get(slabIndex);
            byte[] raw;
            if (!s.compressed) {
                raw = s.data;
            } else {
                raw = new byte[s.uncompressedLen];
                Inflater inf = new Inflater();
                try {
                    inf.setInput(s.data);
                    int off = 0;
                    while (!inf.finished() && off < raw.length) {
                        int n = inf.inflate(raw, off, raw.length - off);
                        if (n == 0 && inf.needsInput()) break;
                        off += n;
                    }
                } catch (Throwable ignored) {
                } finally {
                    inf.end();
                }
            }
            cacheIdx1 = cacheIdx0;
            cacheData1 = cacheData0;
            cacheIdx0 = slabIndex;
            cacheData0 = raw;
            return raw;
        }

        public void sealAndSortIfNeeded() {
            if (totalRawBytes > COMPRESS_ACTIVATION_BYTES && !compressionActive) {
                compressionActive = true;
                compressPendingRawSlabs();
            }
            sealActiveSlabIfNonEmpty(false);
            if (monotonic || count <= 1) return;
            Integer[] idxBox = new Integer[count];
            for (int i = 0; i < count; i++) idxBox[i] = i;
            Arrays.sort(idxBox, (a, b) -> {
                long ta = indexPages.get(a >>> PAGE_SHIFT).relTimeNs[a & PAGE_MASK];
                long tb = indexPages.get(b >>> PAGE_SHIFT).relTimeNs[b & PAGE_MASK];
                return Long.compare(ta, tb);
            });
            order = new int[count];
            for (int i = 0; i < count; i++) order[i] = idxBox[i];
            monotonic = true;
        }

        @Override
        public boolean add(PacketEvent e) {
            if (e == null) return false;
            addRaw(e.relTimeNs, e.packetId, e.data, e.keyframeOnly);
            return true;
        }

        private int rawIndex(int logicalIndex) {
            return order != null ? order[logicalIndex] : logicalIndex;
        }

        public int getPacketId(int index) {
            int raw = rawIndex(index);
            return indexPages.get(raw >>> PAGE_SHIFT).packetId[raw & PAGE_MASK] & ~KEYFRAME_FLAG;
        }

        public long getRelTimeNs(int index) {
            int raw = rawIndex(index);
            return indexPages.get(raw >>> PAGE_SHIFT).relTimeNs[raw & PAGE_MASK];
        }

        public boolean hasPacketId(int targetPid) {
            for (int i = 0; i < count; i++) {
                if (getPacketId(i) == targetPid) return true;
            }
            return false;
        }

        public boolean hasPacketIdBefore(int targetPid, long maxRelNs) {
            for (int i = 0; i < count; i++) {
                if (getRelTimeNs(i) > maxRelNs) break;
                if (getPacketId(i) == targetPid) return true;
            }
            return false;
        }

        @Override
        public PacketEvent get(int index) {
            if (index < 0 || index >= count) {
                throw new IndexOutOfBoundsException("Index: " + index + ", Size: " + count);
            }
            int raw = rawIndex(index);
            IndexPage page = indexPages.get(raw >>> PAGE_SHIFT);
            int slot = raw & PAGE_MASK;
            int len = page.payloadLen[slot];
            byte[] payload = new byte[len];
            if (len > 0) {
                byte[] slabBytes = getSlabBytes(page.slabIdx[slot]);
                System.arraycopy(slabBytes, page.slabOffset[slot], payload, 0, len);
            }
            int rawPid = page.packetId[slot];
            return new PacketEvent(page.relTimeNs[slot], rawPid & ~KEYFRAME_FLAG, payload, (rawPid & KEYFRAME_FLAG) != 0);
        }

        @Override
        public int size() {
            return count;
        }

        public long estimateMemoryBytes() {
            long bytes = (long) indexPages.size() * (long) PAGE_SIZE * 24L;
            for (Slab s : slabs) {
                bytes += (s.data != null ? s.data.length : 0L) + 32L;
            }
            if (activeSlabBuf != null) bytes += activeSlabBuf.length;
            if (cacheData0 != null) bytes += cacheData0.length;
            if (cacheData1 != null) bytes += cacheData1.length;
            if (order != null) bytes += (long) order.length * 4L;
            return bytes;
        }
    }

    private static final class BoundedInputStream extends FilterInputStream {
        private final long maxBytes;
        private long readBytes = 0L;

        BoundedInputStream(InputStream in, long maxBytes) {
            super(in);
            this.maxBytes = maxBytes;
        }

        @Override
        public int read() throws IOException {
            int b = super.read();
            if (b >= 0) {
                readBytes++;
                if (readBytes > maxBytes) {
                    throw new IOException("Decompressed replay exceeds size limit (" + maxBytes + " bytes)");
                }
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int n = super.read(b, off, len);
            if (n > 0) {
                readBytes += n;
                if (readBytes > maxBytes) {
                    throw new IOException("Decompressed replay exceeds size limit (" + maxBytes + " bytes)");
                }
            }
            return n;
        }
    }

    public static boolean isZipContainer(Path path) {
        if (path == null || !Files.isRegularFile(path)) return false;
        try (InputStream is = Files.newInputStream(path)) {
            int b0 = is.read();
            int b1 = is.read();
            return b0 == 'P' && b1 == 'K';
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static ReplayTimeline load(Path path) throws IOException {
        if (isZipContainer(path)) {
            return loadSegmentedZip(path);
        }
        return loadInternal(path, false);
    }

    private static ReplayTimeline loadSegmentedZip(Path path) throws IOException {
        ReplayTimeline tl = new ReplayTimeline();
        ZipFile zf = new ZipFile(path.toFile());
        boolean success = false;
        try {
            ZipEntry manEntry = zf.getEntry(ReplayFormat.ZIP_MANIFEST_ENTRY);
            if (manEntry == null) {
                throw new IOException("Missing replay manifest inside segmented .rplus archive");
            }
            if (manEntry.getSize() > 4L * 1024L * 1024L) {
                throw new IOException("Manifest exceeds size limit");
            }
            String manJson = readZipEntryUtf8(zf, manEntry, 4 * 1024 * 1024);
            SegmentManifest manifest = GSON.fromJson(manJson, SegmentManifest.class);
            if (manifest == null || manifest.segments == null || manifest.segments.isEmpty()) {
                throw new IOException("Segmented replay contains no segments");
            }
            if (manifest.segments.size() > MAX_SEGMENTS) {
                throw new IOException("Segmented replay exceeds maximum segment count (" + MAX_SEGMENTS + ")");
            }
            if (manifest.formatVersion < 6 || manifest.formatVersion > ReplayFormat.VERSION) {
                throw new IOException("Unsupported segmented .rplus version: " + manifest.formatVersion);
            }

            ZipEntry metaEntry = zf.getEntry(ReplayFormat.ZIP_METADATA_ENTRY);
            if (metaEntry != null && metaEntry.getSize() <= MAX_METADATA_JSON_BYTES) {
                tl.bundledMetadataJson = readZipEntryUtf8(zf, metaEntry, MAX_METADATA_JSON_BYTES);
            }

            tl.segmented = true;
            tl.backingZip = zf;
            tl.formatVersion = manifest.formatVersion;
            tl.durationNs = Math.max(0L, Math.min(MAX_REPLAY_SPAN_NS, manifest.durationNs));
            tl.matchStartRelNs = Math.max(0L, Math.min(tl.durationNs, manifest.matchStartRelNs));
            tl.worldCount = Math.max(1, manifest.worldCount);

            int totalP = 0, totalF = 0, totalC = 0, totalS = 0, totalG = 0;
            for (int i = 0; i < manifest.segments.size(); i++) {
                SegmentMeta sm = manifest.segments.get(i);
                if (sm == null || sm.entryName == null || zf.getEntry(sm.entryName) == null) {
                    throw new IOException("Missing segment entry in .rplus archive: " + i);
                }
                sm.index = i;
                sm.packetStart = totalP;
                sm.frameStart = totalF;
                sm.chatStart = totalC;
                sm.soundStart = totalS;
                sm.guiStart = totalG;
                totalP += Math.max(0, sm.packetCount);
                totalF += Math.max(0, sm.frameCount);
                totalC += Math.max(0, sm.chatCount);
                totalS += Math.max(0, sm.soundCount);
                totalG += Math.max(0, sm.guiCount);
                tl.segmentMetas.add(sm);
            }
            if (totalP == 0 && totalF == 0) {
                throw new IOException("Segmented replay contains no playable packets or frames.");
            }
            tl.packets = tl.new SegmentedList<>(SegKind.PACKET, totalP);
            tl.frames = tl.new SegmentedList<>(SegKind.FRAME, totalF);
            tl.clientChats = tl.new SegmentedList<>(SegKind.CHAT, totalC);
            tl.clientSounds = tl.new SegmentedList<>(SegKind.SOUND, totalS);
            tl.guiActions = tl.new SegmentedList<>(SegKind.GUI, totalG);

            // Eagerly validate & cache initial segment (segment at matchStartRelNs or segment 0)
            int initialSeg = tl.matchStartRelNs > 0L ? tl.findSegmentIndexForNs(tl.matchStartRelNs) : 0;
            SegmentData seg0 = loadSegmentFromZip(zf, tl.segmentMetas.get(initialSeg));
            synchronized (tl.segmentCache) {
                tl.segmentCache.put(initialSeg, seg0);
            }
            if (initialSeg != 0) {
                SegmentData sZero = loadSegmentFromZip(zf, tl.segmentMetas.get(0));
                synchronized (tl.segmentCache) {
                    tl.segmentCache.put(0, sZero);
                }
            }
            success = true;
            return tl;
        } finally {
            if (!success) {
                tl.backingZip = null;
                try { zf.close(); } catch (Throwable ignored) {}
            }
        }
    }

    private static String readZipEntryUtf8(ZipFile zf, ZipEntry entry, int maxBytes) throws IOException {
        try (InputStream is = new BoundedInputStream(new BufferedInputStream(zf.getInputStream(entry), 16384), maxBytes)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            return new String(bos.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private static SegmentData loadSegmentFromZip(ZipFile zf, SegmentMeta sm) throws IOException {
        ZipEntry entry = zf.getEntry(sm.entryName);
        if (entry == null) {
            throw new IOException("Missing segment entry: " + sm.entryName);
        }
        SegmentData seg = new SegmentData(sm);
        try (InputStream raw = zf.getInputStream(entry)) {
            parseRecordStreamInto(
                    raw,
                    false,
                    MAX_DECOMPRESSED_PER_SEGMENT_BYTES,
                    MAX_RECORDS_PER_SEGMENT,
                    seg.packets,
                    seg.frames,
                    seg.clientChats,
                    seg.clientSounds,
                    seg.guiActions,
                    null
            );
        }
        return seg;
    }

    public static ReplayTimeline loadAllowingTruncatedTail(Path path) throws IOException {
        if (isZipContainer(path)) {
            return loadSegmentedZip(path);
        }
        return loadInternal(path, true);
    }

    private static ReplayTimeline loadInternal(Path path, boolean allowTruncatedTail) throws IOException {
        ReplayTimeline tl = new ReplayTimeline();
        try (InputStream gz = new GZIPInputStream(new BufferedInputStream(Files.newInputStream(path), 65536))) {
            parseRecordStreamInto(
                    gz,
                    allowTruncatedTail,
                    MAX_DECOMPRESSED_BYTES,
                    MAX_RECORDS,
                    tl.directPackets,
                    tl.directFrames,
                    tl.directChats,
                    tl.directSounds,
                    tl.directGuis,
                    tl
            );
        }
        return tl;
    }

    private static void parseRecordStreamInto(
            InputStream stream,
            boolean allowTruncatedTail,
            long maxDecompressedBytes,
            int maxRecords,
            CompactPacketList dstPackets,
            CompactFrameList dstFrames,
            List<ClientChatEvent> dstChats,
            List<ClientSoundEvent> dstSounds,
            List<GuiActionEvent> dstGuis,
            ReplayTimeline metaTarget) throws IOException {
        try (DataInputStream in = new DataInputStream(new BoundedInputStream(stream, maxDecompressedBytes))) {
            int magic = in.readInt();
            if (magic != ReplayFormat.MAGIC) {
                throw new IOException("Invalid .rplus header");
            }
            int ver = in.readInt();
            if (ver < 1 || ver > ReplayFormat.VERSION) {
                throw new IOException("Unsupported .rplus version: " + ver);
            }
            if (metaTarget != null) {
                metaTarget.formatVersion = ver;
            }

            // Synthetic running/walking animation state for legacy v1 files
            float synthLimbSwing = 0f;
            float synthLimbAmount = 0f;
            float prevSynthLimbAmount = 0f;
            float prevYawHead = 0f;
            float prevRenderYaw = 0f;
            float prevSwingProg = 0f;
            long prevWorldTick = -1L;
            int recordCount = 0;

            while (true) {
                int typeInt;
                long relNs;
                int len;
                byte[] payload;
                try {
                    typeInt = in.read();
                if (typeInt < 0) break;
                recordCount++;
                if (recordCount > maxRecords) {
                    throw new IOException("Replay exceeds maximum record count");
                }
                relNs = in.readLong();
                len = in.readInt();
                if (len < 0 || len > MAX_RECORD_PAYLOAD_BYTES) {
                    if (allowTruncatedTail) break;
                    throw new IOException("Corrupt record length: " + len);
                }
                payload = new byte[len];
                in.readFully(payload);
            } catch (EOFException | ZipException tailErr) {
                if (allowTruncatedTail) {
                    break;
                }
                throw tailErr;
            }
            long curHeap = dstFrames.estimateMemoryBytes() + dstPackets.estimateMemoryBytes();
            if (curHeap > MAX_ESTIMATED_HEAP_BYTES) {
                throw new IOException("Replay exceeds memory budget (" + MAX_ESTIMATED_HEAP_BYTES + " bytes)");
            }
            byte type = (byte) typeInt;
            if (metaTarget != null && type != ReplayFormat.REC_METADATA && relNs >= 0L && relNs <= MAX_REPLAY_SPAN_NS) {
                metaTarget.durationNs = Math.max(metaTarget.durationNs, relNs);
            }

            DataInputStream pIn = new DataInputStream(new ByteArrayInputStream(payload));
            switch (type) {
                case ReplayFormat.REC_S2C_PACKET:
                case ReplayFormat.REC_KEYFRAME_PACKET: {
                    if (len < 4) {
                        throw new IOException("Truncated S2C packet record");
                    }
                    int pid = pIn.readInt();
                    byte[] pktBytes = new byte[len - 4];
                    pIn.readFully(pktBytes);
                    dstPackets.addRaw(relNs, pid, pktBytes, type == ReplayFormat.REC_KEYFRAME_PACKET);
                    break;
                }
                    case ReplayFormat.REC_FRAME_STATE: {
                        long fDelta = pIn.readLong();
                        long wTick = pIn.readLong();
                        float pTicks = pIn.readFloat();
                        double px = pIn.readDouble(), py = pIn.readDouble(), pz = pIn.readDouble();
                        double ppx, ppy, ppz;
                        float yaw, pitch, pyaw, ppitch, yawH, pYawH, rYaw, pRYaw;
                        float swP, pSwP, lSwing, lAmt, pLAmt, cYaw = 0f, pCYaw = 0f;
                        boolean sw, sneak, sprint, onGround, tab, lmb, rmb;
                        int useCnt, slot, hurt, tpv, guiK;
                        String chatIn = "";
                        float gMx = -1f, gMy = -1f, zoomF = 1.0f;

                        if (ver >= 5) {
                            ppx = px + pIn.readFloat();
                            ppy = py + pIn.readFloat();
                            ppz = pz + pIn.readFloat();
                            yaw = pIn.readFloat();
                            pitch = pIn.readFloat();
                            pyaw = pIn.readFloat();
                            ppitch = pIn.readFloat();
                            yawH = pIn.readFloat();
                            pYawH = pIn.readFloat();
                            rYaw = pIn.readFloat();
                            pRYaw = pIn.readFloat();
                            swP = pIn.readFloat();
                            pSwP = pIn.readFloat();
                            lSwing = pIn.readFloat();
                            lAmt = pIn.readFloat();
                            pLAmt = pIn.readFloat();
                            cYaw = pIn.readFloat();
                            pCYaw = pIn.readFloat();
                            int flags = pIn.readInt();
                            useCnt = pIn.readInt();
                            hurt = pIn.readShort();
                            guiK = flags & ReplayFormat.F5_GUI_KIND_MASK;
                            tpv = (flags & ReplayFormat.F5_TPV_MASK) >>> ReplayFormat.F5_TPV_SHIFT;
                            slot = (flags & ReplayFormat.F5_HELD_SLOT_MASK) >>> ReplayFormat.F5_HELD_SLOT_SHIFT;
                            sw = (flags & ReplayFormat.F5_SWINGING) != 0;
                            sneak = (flags & ReplayFormat.F5_SNEAKING) != 0;
                            sprint = (flags & ReplayFormat.F5_SPRINTING) != 0;
                            onGround = (flags & ReplayFormat.F5_ON_GROUND) != 0;
                            tab = (flags & ReplayFormat.F5_TAB_DOWN) != 0;
                            lmb = (flags & ReplayFormat.F5_LMB_DOWN) != 0;
                            rmb = (flags & ReplayFormat.F5_RMB_DOWN) != 0;
                            if ((flags & ReplayFormat.F5_HAS_CHAT_INPUT) != 0 && pIn.available() >= 2) {
                                chatIn = pIn.readUTF();
                            }
                            if ((flags & ReplayFormat.F5_HAS_GUI_MOUSE) != 0 && pIn.available() >= 8) {
                                gMx = pIn.readFloat();
                                gMy = pIn.readFloat();
                            }
                            if ((flags & ReplayFormat.F5_HAS_ZOOM) != 0 && pIn.available() >= 4) {
                                float z = pIn.readFloat();
                                if (!Float.isNaN(z) && !Float.isInfinite(z) && z >= 0.05f && z <= 2.0f) {
                                    zoomF = z;
                                }
                            }
                        } else {
                            ppx = pIn.readDouble();
                            ppy = pIn.readDouble();
                            ppz = pIn.readDouble();
                            yaw = pIn.readFloat();
                            pitch = pIn.readFloat();
                            pyaw = pIn.readFloat();
                            ppitch = pIn.readFloat();
                            yawH = pIn.readFloat();
                            rYaw = pIn.readFloat();
                            swP = pIn.readFloat();
                            sw = pIn.readBoolean();
                            useCnt = pIn.readInt();
                            slot = pIn.readInt();
                            hurt = pIn.readInt();
                            sneak = pIn.readBoolean();
                            sprint = pIn.readBoolean();
                            tpv = pIn.readByte() & 0xFF;
                            tab = pIn.readBoolean();
                            lmb = pIn.readBoolean();
                            rmb = pIn.readBoolean();
                            guiK = pIn.readByte() & 0xFF;
                            chatIn = pIn.readUTF();

                            pYawH = prevYawHead;
                            pRYaw = prevRenderYaw;
                            pSwP = prevSwingProg;
                            if (ver >= 2 && pIn.available() >= 33) {
                                onGround = pIn.readBoolean();
                                pYawH = pIn.readFloat();
                                pRYaw = pIn.readFloat();
                                pSwP = pIn.readFloat();
                                lSwing = pIn.readFloat();
                                lAmt = pIn.readFloat();
                                pLAmt = pIn.readFloat();
                                cYaw = pIn.readFloat();
                                pCYaw = pIn.readFloat();
                                if (ver >= 3 && pIn.available() >= 8) {
                                    gMx = pIn.readFloat();
                                    gMy = pIn.readFloat();
                                    if (ver >= 4 && pIn.available() >= 4) {
                                        float z = pIn.readFloat();
                                        if (!Float.isNaN(z) && !Float.isInfinite(z) && z >= 0.05f && z <= 2.0f) {
                                            zoomF = z;
                                        }
                                    }
                                }
                            } else {
                                // Synthesize smooth vanilla limbSwing once per worldTick for v1 files
                                if (wTick != prevWorldTick) {
                                    prevWorldTick = wTick;
                                    prevSynthLimbAmount = synthLimbAmount;
                                    double dx = px - ppx;
                                    double dz = pz - ppz;
                                    float spd = Math.min(1.0f, (float) Math.sqrt(dx * dx + dz * dz) * 4.0f);
                                    synthLimbAmount += (spd - synthLimbAmount) * 0.4f;
                                    synthLimbSwing += synthLimbAmount;
                                }
                                lSwing = synthLimbSwing;
                                lAmt = synthLimbAmount;
                                pLAmt = prevSynthLimbAmount;
                                onGround = Math.abs(py - ppy) < 0.01;
                            }
                            prevYawHead = yawH;
                            prevRenderYaw = rYaw;
                            prevSwingProg = swP;
                        }

                        dstFrames.addRaw(relNs, fDelta, wTick, pTicks, px, py, pz, ppx, ppy, ppz,
                                yaw, pitch, pyaw, ppitch, yawH, pYawH, rYaw, pRYaw, swP, pSwP, sw, useCnt,
                                slot, hurt, sneak, sprint, onGround, lSwing, lAmt, pLAmt, cYaw, pCYaw,
                                tpv, tab, lmb, rmb, guiK, chatIn, gMx, gMy, zoomF);
                        break;
                    }
                    case ReplayFormat.REC_CLIENT_CHAT: {
                        String msg = pIn.readUTF();
                        dstChats.add(new ClientChatEvent(relNs, msg));
                        break;
                    }
                    case 4: {
                        // Skip legacy record type 4 cleanly while preserving backward compatibility
                        break;
                    }
                    case ReplayFormat.REC_MATCH_MARKER: {
                        if (metaTarget != null && payload.length > 0) {
                            if (payload[0] == ReplayFormat.MARKER_MATCH_START && metaTarget.matchStartRelNs == 0L) {
                                metaTarget.matchStartRelNs = relNs;
                            } else if (payload[0] == ReplayFormat.MARKER_WORLD_TRANSITION) {
                                metaTarget.worldCount++;
                            }
                        }
                        break;
                    }
                    case ReplayFormat.REC_CLIENT_SOUND: {
                        String sName = pIn.readUTF();
                        float sx = pIn.readFloat();
                        float sy = pIn.readFloat();
                        float sz = pIn.readFloat();
                        float vol = pIn.readFloat();
                        float pitch = pIn.readFloat();
                        int att = pIn.readByte() & 0xFF;
                        dstSounds.add(new ClientSoundEvent(relNs, sName, sx, sy, sz, vol, pitch, att));
                        break;
                    }
                    case ReplayFormat.REC_GUI_ACTION: {
                        int act = pIn.readByte() & 0xFF;
                        if (act == 1 && pIn.available() >= 16) {
                            int winId = pIn.readInt();
                            int slotId = pIn.readInt();
                            int btn = pIn.readInt();
                            int mode = pIn.readInt();
                            dstGuis.add(new GuiActionEvent(relNs, winId, slotId, btn, mode));
                        }
                        break;
                    }
                    case ReplayFormat.REC_METADATA: {
                        if (metaTarget != null && len > 0 && len <= MAX_METADATA_JSON_BYTES) {
                            metaTarget.bundledMetadataJson = new String(payload, StandardCharsets.UTF_8);
                        }
                        break;
                    }
                }
            }
        }
        dstPackets.sealAndSortIfNeeded();
        dstFrames.finishAndSortIfNeeded();
        dstChats.sort(Comparator.comparingLong(e -> e.relTimeNs));
        dstSounds.sort(Comparator.comparingLong(e -> e.relTimeNs));
        dstGuis.sort(Comparator.comparingLong(e -> e.relTimeNs));
        trimList(dstChats);
        trimList(dstSounds);
        trimList(dstGuis);
    }

    private static void trimList(List<?> list) {
        if (list instanceof ArrayList) {
            ((ArrayList<?>) list).trimToSize();
        }
    }
}
