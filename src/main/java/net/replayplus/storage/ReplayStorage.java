package net.replayplus.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import net.minecraft.client.Minecraft;
import net.replayplus.config.ReplayPlusConfig;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.zip.Deflater;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

public final class ReplayStorage {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    public static final long MAX_IMPORTED_STORAGE_BYTES = 100L * 1024L * 1024L;

    private ReplayStorage() {}

    public static Path getReplayDir() {
        Path base;
        try {
            Minecraft mc = Minecraft.m_20213497();
            if (mc != null && mc.f_25803373 != null) {
                base = new File(mc.f_25803373, "replayf").toPath();
                Path legacy = new File(mc.f_25803373, "replayplus").toPath();
                if (!Files.exists(base) && Files.exists(legacy)) {
                    try {
                        Files.move(legacy, base);
                    } catch (Throwable ignored) {}
                }
            } else {
                base = Paths.get("replayf");
            }
        } catch (Throwable ignored) {
            base = Paths.get("replayf");
        }
        try {
            Files.createDirectories(base);
        } catch (Throwable ignored) {}
        return base;
    }

    public static String buildBaseName(long timestampMs, String gameType, String mapName) {
        String date = new SimpleDateFormat("yyyyMMdd_HHmmss").format(new Date(timestampMs));
        String g = sanitize(gameType);
        if (g.isEmpty()) g = "Match";
        String m = sanitize(mapName);
        return m.isEmpty() ? (date + "_" + g) : (date + "_" + g + "_" + m);
    }

    public static String sanitize(String s) {
        if (s == null) return "";
        return s.replaceAll("[^a-zA-Z0-9_\\-]", "_").replaceAll("_+", "_").replaceAll("^_|_$", "");
    }

    public static void saveMetadata(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) return;
        try {
            Path metaPath = getMetadataPath(meta.fileName);
            Files.write(metaPath, GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static Path getReplayPath(String fileName) {
        return getReplayDir().resolve(fileName);
    }

    public static Path getMetadataPath(String fileName) {
        String base = fileName.endsWith(".rplus") ? fileName.substring(0, fileName.length() - 6) : fileName;
        return getReplayDir().resolve(base + ".meta.json");
    }

    public static List<ReplayMetadata> listReplays() {
        Path dir = getReplayDir();
        List<ReplayMetadata> out = new ArrayList<>();
        File[] files = dir.toFile().listFiles((d, name) -> name.endsWith(".rplus"));
        if (files == null) return out;
        for (File f : files) {
            ReplayMetadata meta = loadOrBuildMetadata(f);
            if (meta != null) {
                out.add(meta);
            }
        }
        out.sort((a, b) -> Long.compare(b.startedAtMs, a.startedAtMs));
        return out;
    }

    public static ReplayMetadata findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (ReplayMetadata m : listReplays()) {
            if (id.equals(m.id) || id.equals(m.fileName)) {
                return m;
            }
        }
        return null;
    }

    public static ReplayMetadata loadOrBuildMetadata(File rplusFile) {
        if (rplusFile == null || !rplusFile.exists()) return null;
        Path metaPath = getMetadataPath(rplusFile.getName());
        ReplayMetadata meta = null;
        if (Files.exists(metaPath)) {
            try {
                String raw = new String(Files.readAllBytes(metaPath), StandardCharsets.UTF_8);
                meta = GSON.fromJson(raw, ReplayMetadata.class);
            } catch (Throwable ignored) {}
        }
        if (meta == null) {
            meta = new ReplayMetadata();
            meta.id = rplusFile.getName();
            meta.fileName = rplusFile.getName();
            meta.title = rplusFile.getName().replace(".rplus", "");
            meta.startedAtMs = rplusFile.lastModified();
        }
        meta.fileName = rplusFile.getName();
        meta.fileSizeBytes = rplusFile.length();
        return meta;
    }

    public static boolean deleteReplay(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null) return false;
        boolean ok = true;
        try {
            Files.deleteIfExists(getReplayPath(meta.fileName));
        } catch (Throwable t) {
            ok = false;
        }
        try {
            Files.deleteIfExists(getMetadataPath(meta.fileName));
        } catch (Throwable ignored) {}
        return ok;
    }

    public static void togglePinned(ReplayMetadata meta) {
        if (meta == null) return;
        meta.pinned = !meta.pinned;
        saveMetadata(meta);
    }

    public static void cleanupOrphanTempFiles() {
        Path dir = getReplayDir();
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String name = p.getFileName().toString();
                if ((name.startsWith(".recording_")
                        || name.startsWith(".finalizing_")
                        || name.startsWith(".import_")
                        || name.startsWith(".bundle_"))
                        && name.endsWith(".tmp")) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    public static void enforceStorageLimit() {
        int limit = Math.max(5, Math.round(ReplayPlusConfig.INSTANCE.maxStoredReplays));
        List<ReplayMetadata> all = listReplays(); // newest first
        int unpinnedCount = 0;
        long importedBytes = 0L;
        int keptImported = 0;
        for (ReplayMetadata m : all) {
            if (!m.pinned && !m.imported) {
                unpinnedCount++;
                if (unpinnedCount > limit) {
                    deleteReplay(m);
                }
            } else if (!m.pinned && m.imported) {
                long sz = m.fileSizeBytes;
                if (sz <= 0L) {
                    try {
                        Path p = getReplayPath(m.fileName);
                        if (Files.exists(p)) {
                            sz = Files.size(p);
                        }
                    } catch (Throwable ignored) {}
                }
                sz = Math.max(0L, sz);
                if (keptImported > 0 && importedBytes + sz > MAX_IMPORTED_STORAGE_BYTES) {
                    deleteReplay(m);
                } else {
                    importedBytes += sz;
                    keptImported++;
                }
            }
        }
    }

    /**
     * Rewrites {@code srcRplus} into {@code dstRplus} with {@link net.replayplus.record.ReplayFormat#REC_METADATA}
     * written right after the header so shared .rplus files carry full ReplayMetadata inside a single file.
     */
    public static boolean writeBundledReplay(Path srcRplus, Path dstRplus, ReplayMetadata meta) {
        if (srcRplus == null || dstRplus == null || meta == null || !Files.exists(srcRplus)) {
            return false;
        }
        ReplayMetadata clean = sanitizeMetadataCopy(meta);
        byte[] metaJson = GSON.toJson(clean).getBytes(StandardCharsets.UTF_8);
        if (metaJson.length > net.replayplus.play.ReplayTimeline.MAX_METADATA_JSON_BYTES) {
            clean.serverIconBase64 = "";
            metaJson = GSON.toJson(clean).getBytes(StandardCharsets.UTF_8);
        }

        Path staging = dstRplus.resolveSibling(".bundle_" + System.nanoTime() + "_" + dstRplus.getFileName().toString() + ".tmp");
        try {
            if (dstRplus.getParent() != null) {
                Files.createDirectories(dstRplus.getParent());
            }
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(srcRplus), 65536)));
                 DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536), false) {
                     { this.def.setLevel(Deflater.BEST_SPEED); }
                 })) {
                int magic = in.readInt();
                int ver = in.readInt();
                if (magic != net.replayplus.record.ReplayFormat.MAGIC) {
                    return false;
                }
                out.writeInt(magic);
                out.writeInt(ver);

                out.writeByte(net.replayplus.record.ReplayFormat.REC_METADATA);
                out.writeLong(0L);
                out.writeInt(metaJson.length);
                out.write(metaJson);

                while (true) {
                    int typeInt = in.read();
                    if (typeInt < 0) break;
                    byte type = (byte) typeInt;
                    long relNs = in.readLong();
                    int len = in.readInt();
                    if (len < 0 || len > net.replayplus.play.ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) {
                        return false;
                    }
                    byte[] payload = new byte[len];
                    in.readFully(payload);
                    if (type == net.replayplus.record.ReplayFormat.REC_METADATA) {
                        continue; // Replace any stale embedded metadata
                    }
                    out.writeByte(type);
                    out.writeLong(relNs);
                    out.writeInt(len);
                    out.write(payload);
                }
                out.flush();
            }
            Files.move(staging, dstRplus, StandardCopyOption.REPLACE_EXISTING);
            return true;
        } catch (Throwable t) {
            try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
            return false;
        }
    }

    public static void embedMetadataInPlace(Path rplusPath, ReplayMetadata meta) {
        if (rplusPath == null || meta == null || !Files.exists(rplusPath)) return;
        writeBundledReplay(rplusPath, rplusPath, meta);
    }

    public static ReplayMetadata parseBundledMetadata(String json, String localFileName, long fileSizeBytes,
                                                      net.replayplus.play.ReplayTimeline fallbackTimeline) {
        ReplayMetadata meta = null;
        if (json != null && !json.trim().isEmpty()) {
            try {
                meta = GSON.fromJson(json, ReplayMetadata.class);
            } catch (Throwable ignored) {}
        }
        if (meta == null) {
            meta = new ReplayMetadata();
        }
        ReplayMetadata clean = sanitizeMetadataCopy(meta);
        clean.id = localFileName;
        clean.fileName = localFileName;
        clean.pinned = false;
        clean.imported = true;
        clean.fileSizeBytes = Math.max(0L, fileSizeBytes);

        if (fallbackTimeline != null) {
            long origin = fallbackTimeline.matchStartRelNs > 0L ? fallbackTimeline.matchStartRelNs : 0L;
            long tlDurMs = Math.max(0L, (fallbackTimeline.durationNs - origin) / 1_000_000L);
            if (clean.durationMs <= 0L) clean.durationMs = tlDurMs;
            if (clean.packetCount <= 0) clean.packetCount = fallbackTimeline.packets.size();
            if (clean.frameCount <= 0) clean.frameCount = fallbackTimeline.frames.size();
            if (clean.avgFps <= 0f && tlDurMs > 0L) {
                clean.avgFps = (float) ((clean.frameCount * 1000.0) / (double) tlDurMs);
            }
            clean.matchStartRelNs = origin;
        }
        if (clean.startedAtMs <= 0L) {
            clean.startedAtMs = System.currentTimeMillis();
        }
        if (clean.title == null || clean.title.trim().isEmpty()) {
            clean.title = "Shared Replay";
        }
        return clean;
    }

    public static ReplayMetadata sanitizeMetadataCopy(ReplayMetadata src) {
        ReplayMetadata m = new ReplayMetadata();
        if (src == null) return m;
        m.id = sanitizeText(src.id, 96);
        m.title = sanitizeText(src.title, 120);
        if (m.title.isEmpty()) m.title = "Match Replay";
        m.fileName = sanitizeText(src.fileName, 96);
        m.serverIp = sanitizeText(src.serverIp, 64);
        m.serverIconBase64 = sanitizeBase64(src.serverIconBase64, 131072);
        m.gameType = sanitizeText(src.gameType, 48);
        m.mode = sanitizeText(src.mode, 48);
        m.mapName = sanitizeText(src.mapName, 64);
        m.outcome = sanitizeText(src.outcome, 32);
        m.startedAtMs = Math.max(0L, src.startedAtMs);
        m.matchStartedAtMs = Math.max(0L, src.matchStartedAtMs);
        m.matchStartRelNs = Math.max(0L, src.matchStartRelNs);
        m.durationMs = Math.max(0L, src.durationMs);
        m.packetCount = Math.max(0, src.packetCount);
        m.frameCount = Math.max(0, src.frameCount);
        m.avgFps = (Float.isNaN(src.avgFps) || Float.isInfinite(src.avgFps) || src.avgFps < 0f || src.avgFps > 10000f) ? 0f : src.avgFps;
        m.fileSizeBytes = Math.max(0L, src.fileSizeBytes);
        m.pinned = src.pinned;
        m.imported = src.imported;
        m.note = sanitizeText(src.note, 120);
        return m;
    }

    private static String sanitizeText(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if (c >= 32 && c != 127) {
                sb.append(c);
            }
        }
        return sb.toString().trim();
    }

    private static String sanitizeBase64(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) return "";
        String trimmed = raw.trim();
        if (trimmed.length() > maxLen) return "";
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/' || c == '=';
            if (!ok) return "";
        }
        return trimmed;
    }
}
