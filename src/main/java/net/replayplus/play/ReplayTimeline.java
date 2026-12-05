package net.replayplus.play;

import net.replayplus.record.ReplayFormat;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.zip.GZIPInputStream;

public final class ReplayTimeline {
    public static final int MAX_RECORD_PAYLOAD_BYTES = 4 * 1024 * 1024;
    public static final int MAX_METADATA_JSON_BYTES = 512 * 1024;
    public static final long MAX_DECOMPRESSED_BYTES = 256L * 1024L * 1024L;
    public static final long MAX_ESTIMATED_HEAP_BYTES = 320L * 1024L * 1024L;
    public static final int MAX_RECORDS = 1_500_000;
    public static final long MAX_REPLAY_SPAN_NS = 24L * 3600L * 1_000_000_000L;
    public static final class PacketEvent {
        public final long relTimeNs;
        public final int packetId;
        public final byte[] data;

        public PacketEvent(long relTimeNs, int packetId, byte[] data) {
            this.relTimeNs = relTimeNs;
            this.packetId = packetId;
            this.data = data;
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

    public final List<PacketEvent> packets = new ArrayList<>();
    public final List<FrameEvent> frames = new ArrayList<>();
    public final List<ClientChatEvent> clientChats = new ArrayList<>();
    public final List<ClientSoundEvent> clientSounds = new ArrayList<>();
    public final List<GuiActionEvent> guiActions = new ArrayList<>();
    public String bundledMetadataJson = null;
    public int formatVersion = 1;
    public long matchStartRelNs = 0L;
    public long durationNs = 0L;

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

    public static ReplayTimeline load(Path path) throws IOException {
        ReplayTimeline tl = new ReplayTimeline();
        try (DataInputStream in = new DataInputStream(new BoundedInputStream(
                new GZIPInputStream(new BufferedInputStream(Files.newInputStream(path), 65536)),
                MAX_DECOMPRESSED_BYTES))) {
            int magic = in.readInt();
            if (magic != ReplayFormat.MAGIC) {
                throw new IOException("Invalid .rplus header");
            }
            int ver = in.readInt();
            if (ver < 1 || ver > ReplayFormat.VERSION) {
                throw new IOException("Unsupported .rplus version: " + ver);
            }
            tl.formatVersion = ver;

            // Synthetic running/walking animation state for legacy v1 files
            float synthLimbSwing = 0f;
            float synthLimbAmount = 0f;
            float prevSynthLimbAmount = 0f;
            float prevYawHead = 0f;
            float prevRenderYaw = 0f;
            float prevSwingProg = 0f;
            long prevWorldTick = -1L;
            int recordCount = 0;
            long estimatedHeapBytes = 0L;

            while (true) {
                int typeInt = in.read();
                if (typeInt < 0) break;
                recordCount++;
                if (recordCount > MAX_RECORDS) {
                    throw new IOException("Replay exceeds maximum record count");
                }
                byte type = (byte) typeInt;
                long relNs = in.readLong();
                int len = in.readInt();
                if (len < 0 || len > MAX_RECORD_PAYLOAD_BYTES) {
                    throw new IOException("Corrupt record length: " + len);
                }
                estimatedHeapBytes += estimateRecordHeapBytes(type, len);
                if (estimatedHeapBytes > MAX_ESTIMATED_HEAP_BYTES) {
                    throw new IOException("Replay exceeds memory budget (" + MAX_ESTIMATED_HEAP_BYTES + " bytes)");
                }
                byte[] payload = new byte[len];
                in.readFully(payload);
                if (type != ReplayFormat.REC_METADATA && relNs >= 0L && relNs <= MAX_REPLAY_SPAN_NS) {
                    tl.durationNs = Math.max(tl.durationNs, relNs);
                }

                DataInputStream pIn = new DataInputStream(new ByteArrayInputStream(payload));
                switch (type) {
                    case ReplayFormat.REC_S2C_PACKET: {
                        if (len < 4) {
                            throw new IOException("Truncated S2C packet record");
                        }
                        int pid = pIn.readInt();
                        byte[] pktBytes = new byte[len - 4];
                        pIn.readFully(pktBytes);
                        tl.packets.add(new PacketEvent(relNs, pid, pktBytes));
                        break;
                    }
                    case ReplayFormat.REC_FRAME_STATE: {
                        long fDelta = pIn.readLong();
                        long wTick = pIn.readLong();
                        float pTicks = pIn.readFloat();
                        double px = pIn.readDouble(), py = pIn.readDouble(), pz = pIn.readDouble();
                        double ppx = pIn.readDouble(), ppy = pIn.readDouble(), ppz = pIn.readDouble();
                        float yaw = pIn.readFloat(), pitch = pIn.readFloat();
                        float pyaw = pIn.readFloat(), ppitch = pIn.readFloat();
                        float yawH = pIn.readFloat(), rYaw = pIn.readFloat();
                        float swP = pIn.readFloat();
                        boolean sw = pIn.readBoolean();
                        int useCnt = pIn.readInt();
                        int slot = pIn.readInt();
                        int hurt = pIn.readInt();
                        boolean sneak = pIn.readBoolean(), sprint = pIn.readBoolean();
                        int tpv = pIn.readByte() & 0xFF;
                        boolean tab = pIn.readBoolean(), lmb = pIn.readBoolean(), rmb = pIn.readBoolean();
                        int guiK = pIn.readByte() & 0xFF;
                        String chatIn = pIn.readUTF();

                        boolean onGround = true;
                        float pYawH = prevYawHead, pRYaw = prevRenderYaw, pSwP = prevSwingProg;
                        float lSwing, lAmt, pLAmt;
                        float cYaw = 0f, pCYaw = 0f;
                        float gMx = -1f, gMy = -1f;
                        float zoomF = 1.0f;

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

                        tl.frames.add(new FrameEvent(relNs, fDelta, wTick, pTicks, px, py, pz, ppx, ppy, ppz,
                                yaw, pitch, pyaw, ppitch, yawH, pYawH, rYaw, pRYaw, swP, pSwP, sw, useCnt,
                                slot, hurt, sneak, sprint, onGround, lSwing, lAmt, pLAmt, cYaw, pCYaw,
                                tpv, tab, lmb, rmb, guiK, chatIn, gMx, gMy, zoomF));
                        break;
                    }
                    case ReplayFormat.REC_CLIENT_CHAT: {
                        String msg = pIn.readUTF();
                        tl.clientChats.add(new ClientChatEvent(relNs, msg));
                        break;
                    }
                    case 4: {
                        // Skip legacy record type 4 cleanly while preserving backward compatibility
                        break;
                    }
                    case ReplayFormat.REC_MATCH_MARKER: {
                        if (payload.length > 0 && payload[0] == 1 && tl.matchStartRelNs == 0L) {
                            tl.matchStartRelNs = relNs;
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
                        tl.clientSounds.add(new ClientSoundEvent(relNs, sName, sx, sy, sz, vol, pitch, att));
                        break;
                    }
                    case ReplayFormat.REC_GUI_ACTION: {
                        int act = pIn.readByte() & 0xFF;
                        if (act == 1 && pIn.available() >= 16) {
                            int winId = pIn.readInt();
                            int slotId = pIn.readInt();
                            int btn = pIn.readInt();
                            int mode = pIn.readInt();
                            tl.guiActions.add(new GuiActionEvent(relNs, winId, slotId, btn, mode));
                        }
                        break;
                    }
                    case ReplayFormat.REC_METADATA: {
                        if (len > 0 && len <= MAX_METADATA_JSON_BYTES) {
                            tl.bundledMetadataJson = new String(payload, StandardCharsets.UTF_8);
                        }
                        break;
                    }
                }
            }
        }
        tl.packets.sort(Comparator.comparingLong(e -> e.relTimeNs));
        tl.frames.sort(Comparator.comparingLong(e -> e.relTimeNs));
        tl.clientChats.sort(Comparator.comparingLong(e -> e.relTimeNs));
        tl.clientSounds.sort(Comparator.comparingLong(e -> e.relTimeNs));
        tl.guiActions.sort(Comparator.comparingLong(e -> e.relTimeNs));
        trimList(tl.packets);
        trimList(tl.frames);
        trimList(tl.clientChats);
        trimList(tl.clientSounds);
        trimList(tl.guiActions);
        return tl;
    }

    private static long estimateRecordHeapBytes(byte type, int payloadLen) {
        switch (type) {
            case ReplayFormat.REC_FRAME_STATE:
                return 224L;
            case ReplayFormat.REC_S2C_PACKET:
                return 48L + Math.max(0L, payloadLen - 4L);
            case ReplayFormat.REC_CLIENT_CHAT:
            case ReplayFormat.REC_CLIENT_SOUND:
                return 80L + Math.max(0L, payloadLen) * 2L;
            case ReplayFormat.REC_GUI_ACTION:
                return 48L;
            default:
                return 32L;
        }
    }

    private static void trimList(List<?> list) {
        if (list instanceof ArrayList) {
            ((ArrayList<?>) list).trimToSize();
        }
    }
}
