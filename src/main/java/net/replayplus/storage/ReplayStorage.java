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
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;
import java.util.zip.ZipOutputStream;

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

    public static Path getFavoritesDir() {
        Path fav = getReplayDir().resolve("favorites");
        try {
            Files.createDirectories(fav);
        } catch (Throwable ignored) {}
        return fav;
    }

    public static void saveMetadata(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) return;
        try {
            Path metaPath = getMetadataPath(meta);
            if (metaPath.getParent() != null) {
                Files.createDirectories(metaPath.getParent());
            }
            Files.write(metaPath, GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static Path getReplayPath(String fileName) {
        Path mainPath = getReplayDir().resolve(fileName);
        if (Files.exists(mainPath)) {
            return mainPath;
        }
        Path favPath = getFavoritesDir().resolve(fileName);
        if (Files.exists(favPath)) {
            return favPath;
        }
        return mainPath;
    }

    public static Path getReplayPath(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) {
            return getReplayDir();
        }
        if (meta.favorite) {
            Path fav = getFavoritesDir().resolve(meta.fileName);
            if (Files.exists(fav) || !Files.exists(getReplayDir().resolve(meta.fileName))) {
                return fav;
            }
        }
        return getReplayPath(meta.fileName);
    }

    public static Path getMetadataPath(String fileName) {
        String base = fileName.endsWith(".rplus") ? fileName.substring(0, fileName.length() - 6) : fileName;
        Path mainMeta = getReplayDir().resolve(base + ".meta.json");
        if (Files.exists(mainMeta) || Files.exists(getReplayDir().resolve(fileName))) {
            return mainMeta;
        }
        Path favRplus = getFavoritesDir().resolve(fileName);
        Path favMeta = getFavoritesDir().resolve(base + ".meta.json");
        if (Files.exists(favRplus) || Files.exists(favMeta)) {
            return favMeta;
        }
        return mainMeta;
    }

    public static Path getMetadataPath(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) {
            return getReplayDir();
        }
        String base = meta.fileName.endsWith(".rplus") ? meta.fileName.substring(0, meta.fileName.length() - 6) : meta.fileName;
        Path dir = meta.favorite ? getFavoritesDir() : getReplayDir();
        return dir.resolve(base + ".meta.json");
    }

    private static void sortReplays(List<ReplayMetadata> out) {
        out.sort((a, b) -> {
            int pinCmp = Boolean.compare(b.pinned, a.pinned);
            if (pinCmp != 0) return pinCmp;
            return Long.compare(b.startedAtMs, a.startedAtMs);
        });
    }

    private static List<ReplayMetadata> listReplaysInDir(Path dir, boolean inFavorites) {
        List<ReplayMetadata> out = new ArrayList<>();
        File[] files = dir.toFile().listFiles((d, name) -> name.endsWith(".rplus"));
        if (files == null) return out;
        for (File f : files) {
            ReplayMetadata meta = loadOrBuildMetadata(f, inFavorites);
            if (meta != null) {
                out.add(meta);
            }
        }
        sortReplays(out);
        return out;
    }

    public static List<ReplayMetadata> listReplays() {
        return listReplaysInDir(getReplayDir(), false);
    }

    public static List<ReplayMetadata> listFavorites() {
        return listReplaysInDir(getFavoritesDir(), true);
    }

    public static ReplayMetadata findById(String id) {
        if (id == null || id.isEmpty()) return null;
        for (ReplayMetadata m : listReplays()) {
            if (id.equals(m.id) || id.equals(m.fileName)) {
                return m;
            }
        }
        for (ReplayMetadata m : listFavorites()) {
            if (id.equals(m.id) || id.equals(m.fileName)) {
                return m;
            }
        }
        return null;
    }

    public static ReplayMetadata loadOrBuildMetadata(File rplusFile) {
        boolean inFav = false;
        if (rplusFile != null && rplusFile.getParentFile() != null) {
            try {
                inFav = rplusFile.getParentFile().toPath().normalize().equals(getFavoritesDir().normalize());
            } catch (Throwable ignored) {}
        }
        return loadOrBuildMetadata(rplusFile, inFav);
    }

    private static ReplayMetadata loadOrBuildMetadata(File rplusFile, boolean inFavorites) {
        if (rplusFile == null || !rplusFile.exists()) return null;
        String name = rplusFile.getName();
        String base = name.endsWith(".rplus") ? name.substring(0, name.length() - 6) : name;
        Path metaPath = rplusFile.toPath().resolveSibling(base + ".meta.json");
        ReplayMetadata meta = null;
        if (Files.exists(metaPath)) {
            try {
                String raw = new String(Files.readAllBytes(metaPath), StandardCharsets.UTF_8);
                meta = GSON.fromJson(raw, ReplayMetadata.class);
            } catch (Throwable ignored) {}
        }
        if (meta == null && net.replayplus.play.ReplayTimeline.isZipContainer(rplusFile.toPath())) {
            try (ZipFile zf = new ZipFile(rplusFile)) {
                ZipEntry metaEntry = zf.getEntry(net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY);
                if (metaEntry != null && metaEntry.getSize() <= net.replayplus.play.ReplayTimeline.MAX_METADATA_JSON_BYTES) {
                    try (InputStream is = zf.getInputStream(metaEntry)) {
                        ByteArrayOutputStream bos = new ByteArrayOutputStream();
                        byte[] buf = new byte[4096];
                        int n;
                        while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
                        meta = GSON.fromJson(new String(bos.toByteArray(), StandardCharsets.UTF_8), ReplayMetadata.class);
                    }
                }
            } catch (Throwable ignored) {}
        }
        if (meta == null) {
            meta = new ReplayMetadata();
            meta.id = name;
            meta.fileName = name;
            meta.title = name.replace(".rplus", "");
            meta.startedAtMs = rplusFile.lastModified();
        }
        meta.fileName = name;
        meta.favorite = inFavorites;
        meta.fileSizeBytes = rplusFile.length();
        return meta;
    }

    public static boolean isDeletionProtected(ReplayMetadata meta) {
        if (meta == null) return false;
        if (meta.pinned || meta.favorite) return true;
        if (meta.fileName != null && !meta.fileName.isEmpty()) {
            Path mainFile = getReplayDir().resolve(meta.fileName);
            Path favFile = getFavoritesDir().resolve(meta.fileName);
            if (!Files.exists(mainFile) && Files.exists(favFile)) {
                return true;
            }
        }
        return false;
    }

    public static boolean deleteReplay(ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || isDeletionProtected(meta)) {
            return false;
        }
        boolean ok = true;
        try {
            Files.deleteIfExists(getReplayDir().resolve(meta.fileName));
        } catch (Throwable t) {
            ok = false;
        }
        try {
            String base = meta.fileName.endsWith(".rplus")
                    ? meta.fileName.substring(0, meta.fileName.length() - 6)
                    : meta.fileName;
            Files.deleteIfExists(getReplayDir().resolve(base + ".meta.json"));
        } catch (Throwable ignored) {}
        return ok;
    }

    public static boolean moveToFavorites(ReplayMetadata meta) {
        return moveBetweenFolders(meta, true);
    }

    public static boolean removeFromFavorites(ReplayMetadata meta) {
        return moveBetweenFolders(meta, false);
    }

    private static boolean moveBetweenFolders(ReplayMetadata meta, boolean toFavorites) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) return false;
        Path mainDir = getReplayDir();
        Path favDir = getFavoritesDir();
        Path srcDir = Files.exists((meta.favorite ? favDir : mainDir).resolve(meta.fileName))
                ? (meta.favorite ? favDir : mainDir)
                : (Files.exists(favDir.resolve(meta.fileName)) ? favDir : mainDir);
        Path dstDir = toFavorites ? favDir : mainDir;

        String oldFileName = meta.fileName;
        String oldBase = oldFileName.endsWith(".rplus")
                ? oldFileName.substring(0, oldFileName.length() - 6)
                : oldFileName;
        Path srcRplus = srcDir.resolve(oldFileName);
        if (!Files.exists(srcRplus)) return false;

        if (srcDir.normalize().equals(dstDir.normalize())) {
            meta.favorite = toFavorites;
            saveMetadata(meta);
            return true;
        }

        String targetFileName = oldFileName;
        int suffix = 1;
        while (Files.exists(dstDir.resolve(targetFileName))) {
            targetFileName = oldBase + "_" + suffix + ".rplus";
            suffix++;
        }
        Path dstRplus = dstDir.resolve(targetFileName);
        Path srcMeta = srcDir.resolve(oldBase + ".meta.json");
        try {
            Files.createDirectories(dstDir);
            Files.move(srcRplus, dstRplus, StandardCopyOption.REPLACE_EXISTING);
            meta.fileName = targetFileName;
            meta.favorite = toFavorites;
            saveMetadata(meta);
            try { Files.deleteIfExists(srcMeta); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    public static void togglePinned(ReplayMetadata meta) {
        if (meta == null) return;
        meta.pinned = !meta.pinned;
        saveMetadata(meta);
    }

    public static final class StorageStats {
        public final long totalBytes;
        public final int replayCount;
        public final int favoriteCount;

        public StorageStats(long totalBytes, int replayCount, int favoriteCount) {
            this.totalBytes = totalBytes;
            this.replayCount = replayCount;
            this.favoriteCount = favoriteCount;
        }
    }

    public static StorageStats getStorageStats() {
        long total = 0L;
        int mainCount = 0;
        int favCount = 0;
        File[] mainFiles = getReplayDir().toFile().listFiles((d, name) -> name.endsWith(".rplus"));
        if (mainFiles != null) {
            for (File f : mainFiles) {
                if (f.isFile()) {
                    mainCount++;
                    total += f.length();
                }
            }
        }
        File[] favFiles = getFavoritesDir().toFile().listFiles((d, name) -> name.endsWith(".rplus"));
        if (favFiles != null) {
            for (File f : favFiles) {
                if (f.isFile()) {
                    favCount++;
                    total += f.length();
                }
            }
        }
        return new StorageStats(total, mainCount, favCount);
    }

    public static String formatSizeBytes(long bytes) {
        if (bytes < 1024L) return Math.max(0L, bytes) + " B";
        if (bytes < 1048576L) return Math.max(1L, bytes / 1024L) + " KB";
        return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
    }

    public static byte[] serializeMetadataJsonBytes(ReplayMetadata meta) {
        if (meta == null) return null;
        ReplayMetadata clean = sanitizeMetadataCopy(meta);
        byte[] metaJson = GSON.toJson(clean).getBytes(StandardCharsets.UTF_8);
        if (metaJson.length > net.replayplus.play.ReplayTimeline.MAX_METADATA_JSON_BYTES) {
            clean.serverIconBase64 = "";
            metaJson = GSON.toJson(clean).getBytes(StandardCharsets.UTF_8);
        }
        return metaJson;
    }

    public static void writeSessionRecoveryState(Path statePath, ReplayMetadata meta) {
        if (statePath == null || meta == null) return;
        try {
            byte[] json = serializeMetadataJsonBytes(meta);
            if (json != null) {
                if (statePath.getParent() != null) {
                    Files.createDirectories(statePath.getParent());
                }
                Files.write(statePath, json);
            }
        } catch (Throwable ignored) {}
    }

    public static void cleanupOrphanTempFiles() {
        Path dir = getReplayDir();
        // First pass: salvage crashed promoted match recordings (.recording_*.rplus.tmp paired with .state.json)
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            List<Path> entries = new ArrayList<>();
            stream.filter(Files::isRegularFile).forEach(entries::add);
            for (Path p : entries) {
                String name = p.getFileName().toString();
                if (name.startsWith(".recording_") && name.endsWith(".rplus.tmp")) {
                    String stem = name.substring(0, name.length() - ".rplus.tmp".length());
                    Path stateFile = dir.resolve(stem + ".state.json");
                    if (Files.exists(stateFile)) {
                        try {
                            recoverOrphanRecording(p, stateFile);
                        } catch (Throwable ignored) {}
                    }
                }
            }
        } catch (Throwable ignored) {}

        // Second pass: remove any leftover unpromoted or corrupt temp files
        try (java.util.stream.Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(p -> {
                String name = p.getFileName().toString();
                boolean isOrphanTemp = (name.startsWith(".recording_")
                        || name.startsWith(".finalizing_")
                        || name.startsWith(".import_")
                        || name.startsWith(".bundle_")
                        || name.startsWith(".recover_"))
                        && (name.endsWith(".tmp") || name.endsWith(".state.json"));
                if (isOrphanTemp) {
                    try {
                        Files.deleteIfExists(p);
                    } catch (Throwable ignored) {}
                }
            });
        } catch (Throwable ignored) {}
    }

    /**
     * Converts a sequential GZIP temp stream ({@code .rplus.tmp}) into a Plan-A segmented v6 ZIP container
     * ({@code replayf/manifest.json}, {@code replayf/meta.json}, {@code replayf/seg_0000.bin} ...),
     * applying optional pre-match trimming ({@code trimNs > 0}) and splitting on keyframe/world-transition markers.
     */
    public static boolean writeSegmentedReplayFromTemp(Path srcTmp, Path dstOut, ReplayMetadata meta,
                                                       long trimNs, boolean allowTruncatedTail) {
        if (srcTmp == null || dstOut == null || meta == null || !Files.exists(srcTmp)) {
            return false;
        }
        Path staging = dstOut.resolveSibling(".seg_" + System.nanoTime() + "_" + dstOut.getFileName().toString() + ".tmp");
        try {
            if (dstOut.getParent() != null) {
                Files.createDirectories(dstOut.getParent());
            }
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(srcTmp), 65536)));
                 ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536))) {
                zos.setLevel(Deflater.DEFAULT_COMPRESSION);

                int magic = in.readInt();
                int srcVer = in.readInt();
                if (magic != net.replayplus.record.ReplayFormat.MAGIC
                        || srcVer < 1 || srcVer > net.replayplus.record.ReplayFormat.VERSION) {
                    return false;
                }

                net.replayplus.play.ReplayTimeline.SegmentManifest manifest =
                        new net.replayplus.play.ReplayTimeline.SegmentManifest();
                manifest.formatVersion = net.replayplus.record.ReplayFormat.VERSION;

                int segIdx = 0;
                int curWorldEpoch = 0;
                int maxWorldEpochSeen = 0;
                net.replayplus.play.ReplayTimeline.SegmentMeta curSeg = newSegmentMeta(segIdx, 0L, curWorldEpoch, true);
                zos.putNextEntry(new ZipEntry(curSeg.entryName));
                DataOutputStream segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                segOut.writeInt(magic);
                segOut.writeInt(srcVer);

                byte[] lastPreFrame = null;
                boolean flushedPreAnchor = (trimNs <= 0L);
                long maxOutRelNs = 1L;
                long totalFrames = 0L;
                long totalPackets = 0L;
                int curSegTotalRecs = 0;
                String embeddedJson = null;

                while (true) {
                    byte type;
                    long relNs;
                    int len;
                    byte[] payload;
                    try {
                        int typeInt = in.read();
                        if (typeInt < 0) break;
                        type = (byte) typeInt;
                        relNs = in.readLong();
                        len = in.readInt();
                        if (len < 0 || len > net.replayplus.play.ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) {
                            if (allowTruncatedTail) break;
                            return false;
                        }
                        payload = new byte[len];
                        in.readFully(payload);
                    } catch (EOFException | ZipException tailErr) {
                        if (allowTruncatedTail) break;
                        return false;
                    }

                    if (type == net.replayplus.record.ReplayFormat.REC_METADATA) {
                        embeddedJson = new String(payload, StandardCharsets.UTF_8);
                        continue;
                    }
                    if (type == 4) {
                        continue; // Skip legacy type 4
                    }

                    if (trimNs > 0L && relNs < trimNs) {
                        if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) {
                            lastPreFrame = payload;
                        } else if (type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET && payload.length >= 4) {
                            int pid = readPacketIdBe(payload);
                            boolean dropPreNoise = (relNs < trimNs - 500_000_000L)
                                    && (pid == 2 || pid == 11 || pid == 18 || pid == 41 || pid == 42 || pid == 44 || pid == 69);
                            boolean dropPreWindow = (pid == 45 || pid == 46);
                            if (!dropPreNoise && !dropPreWindow) {
                                writeSegmentRecord(segOut, curSeg, type, 0L, payload);
                                curSegTotalRecs++;
                                totalPackets++;
                            }
                        } else if ((type == net.replayplus.record.ReplayFormat.REC_CLIENT_CHAT
                                || type == net.replayplus.record.ReplayFormat.REC_CLIENT_SOUND)
                                && relNs >= trimNs - 200_000_000L) {
                            writeSegmentRecord(segOut, curSeg, type, 0L, payload);
                            curSegTotalRecs++;
                        }
                        continue;
                    }

                    long shiftedNs = trimNs > 0L ? Math.max(0L, relNs - trimNs) : Math.max(0L, relNs);
                    if (!flushedPreAnchor) {
                        flushedPreAnchor = true;
                        if (lastPreFrame != null && (type != net.replayplus.record.ReplayFormat.REC_FRAME_STATE || shiftedNs > 20_000_000L)) {
                            writeSegmentRecord(segOut, curSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                            curSegTotalRecs++;
                            totalFrames++;
                        }
                        lastPreFrame = null;
                    }

                    if (type == net.replayplus.record.ReplayFormat.REC_MATCH_MARKER) {
                        if (payload.length > 0 && payload[0] == net.replayplus.record.ReplayFormat.MARKER_WORLD_TRANSITION) {
                            curWorldEpoch = payload.length >= 5 ? (((payload[1] & 0xFF) << 24) | ((payload[2] & 0xFF) << 16)
                                    | ((payload[3] & 0xFF) << 8) | (payload[4] & 0xFF)) : (curWorldEpoch + 1);
                            if (curWorldEpoch > maxWorldEpochSeen) maxWorldEpochSeen = curWorldEpoch;
                        }
                        boolean isBoundaryMarker = payload.length > 0
                                && (payload[0] == net.replayplus.record.ReplayFormat.MARKER_SEGMENT_KEYFRAME
                                || payload[0] == net.replayplus.record.ReplayFormat.MARKER_WORLD_TRANSITION);
                        if (isBoundaryMarker && (curSeg.packetCount > 0 || curSeg.frameCount > 0)) {
                            curSeg.endNs = Math.max(curSeg.startNs, shiftedNs);
                            segOut.flush();
                            zos.closeEntry();
                            manifest.segments.add(curSeg);

                            segIdx++;
                            curSeg = newSegmentMeta(segIdx, shiftedNs, curWorldEpoch, true);
                            curSegTotalRecs = 0;
                            zos.putNextEntry(new ZipEntry(curSeg.entryName));
                            segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                            segOut.writeInt(magic);
                            segOut.writeInt(srcVer);
                        }
                        continue;
                    }

                    // Fallback safety split only if segment approaches per-segment cap
                    if (curSegTotalRecs >= net.replayplus.play.ReplayTimeline.MAX_RECORDS_PER_SEGMENT - 5_000
                            && curSeg.packetCount > 0 && curSeg.frameCount > 0) {
                        curSeg.endNs = Math.max(curSeg.startNs, shiftedNs);
                        segOut.flush();
                        zos.closeEntry();
                        manifest.segments.add(curSeg);

                        segIdx++;
                        curSeg = newSegmentMeta(segIdx, shiftedNs, curWorldEpoch, false);
                        curSegTotalRecs = 0;
                        zos.putNextEntry(new ZipEntry(curSeg.entryName));
                        segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                        segOut.writeInt(magic);
                        segOut.writeInt(srcVer);
                    }

                    writeSegmentRecord(segOut, curSeg, type, shiftedNs, payload);
                    curSegTotalRecs++;
                    if (shiftedNs > maxOutRelNs) maxOutRelNs = shiftedNs;
                    if (shiftedNs > curSeg.endNs) curSeg.endNs = shiftedNs;
                    if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) totalFrames++;
                    else if (type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET
                            || type == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET) totalPackets++;
                }

                if (!flushedPreAnchor && lastPreFrame != null) {
                    writeSegmentRecord(segOut, curSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                    totalFrames++;
                }

                segOut.flush();
                zos.closeEntry();
                if (curSeg.packetCount > 0 || curSeg.frameCount > 0 || manifest.segments.isEmpty()) {
                    manifest.segments.add(curSeg);
                }

                if (totalPackets < 1 && totalFrames < 1) {
                    try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
                    return false;
                }

                manifest.durationNs = maxOutRelNs;
                manifest.matchStartRelNs = 0L;
                manifest.worldCount = Math.max(1, maxWorldEpochSeen + 1);

                if (embeddedJson != null && !embeddedJson.isEmpty() && (meta.gameType == null || meta.gameType.isEmpty()) && !meta.manual) {
                    try {
                        ReplayMetadata emb = GSON.fromJson(embeddedJson, ReplayMetadata.class);
                        if (emb != null && meta.startedAtMs <= 0L) {
                            meta.startedAtMs = emb.startedAtMs;
                        }
                    } catch (Throwable ignored) {}
                }

                meta.matchStartRelNs = 0L;
                meta.durationMs = Math.max(1L, maxOutRelNs / 1_000_000L);
                meta.packetCount = (int) Math.min(Integer.MAX_VALUE, totalPackets);
                meta.frameCount = (int) Math.min(Integer.MAX_VALUE, totalFrames);
                meta.avgFps = meta.durationMs > 0L ? (float) ((totalFrames * 1000.0) / (double) meta.durationMs) : 0f;
                meta.segmentCount = manifest.segments.size();
                meta.worldCount = manifest.worldCount;

                byte[] manBytes = GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8);
                zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_MANIFEST_ENTRY));
                zos.write(manBytes);
                zos.closeEntry();

                byte[] metaBytes = serializeMetadataJsonBytes(meta);
                if (metaBytes != null) {
                    zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY));
                    zos.write(metaBytes);
                    zos.closeEntry();
                }
                zos.finish();
            }
            Files.move(staging, dstOut, StandardCopyOption.REPLACE_EXISTING);
            try { meta.fileSizeBytes = Files.size(dstOut); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
            return false;
        }
    }

    private static net.replayplus.play.ReplayTimeline.SegmentMeta newSegmentMeta(
            int segIdx, long startNs, int worldEpoch, boolean keyframeStart) {
        net.replayplus.play.ReplayTimeline.SegmentMeta sm = new net.replayplus.play.ReplayTimeline.SegmentMeta();
        sm.index = segIdx;
        sm.entryName = String.format(Locale.ROOT, "%s%04d.bin", net.replayplus.record.ReplayFormat.ZIP_SEG_PREFIX, segIdx);
        sm.startNs = startNs;
        sm.endNs = startNs;
        sm.worldEpoch = worldEpoch;
        sm.keyframeStart = keyframeStart;
        return sm;
    }

    private static int readPacketIdBe(byte[] payload) {
        return ((payload[0] & 0xFF) << 24)
                | ((payload[1] & 0xFF) << 16)
                | ((payload[2] & 0xFF) << 8)
                | (payload[3] & 0xFF);
    }

    private static void writeSegmentRecord(DataOutputStream out,
                                           net.replayplus.play.ReplayTimeline.SegmentMeta seg,
                                           byte type, long relNs, byte[] payload) throws IOException {
        out.writeByte(type);
        out.writeLong(relNs);
        out.writeInt(payload.length);
        out.write(payload);
        if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) {
            seg.frameCount++;
        } else if (type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET
                || type == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET) {
            seg.packetCount++;
            if (payload.length >= 4) {
                int pid = readPacketIdBe(payload);
                if (pid == 12) seg.hasSpawnPlayer = true;
                else if (pid == 1) seg.hasJoinGame = true;
            }
        } else if (type == net.replayplus.record.ReplayFormat.REC_CLIENT_CHAT) {
            seg.chatCount++;
        } else if (type == net.replayplus.record.ReplayFormat.REC_CLIENT_SOUND) {
            seg.soundCount++;
        } else if (type == net.replayplus.record.ReplayFormat.REC_GUI_ACTION) {
            seg.guiCount++;
        }
    }

    public static ReplayMetadata recoverOrphanRecording(Path srcTmp, Path stateJson) {
        if (srcTmp == null || !Files.exists(srcTmp)) return null;
        try {
            if (Files.size(srcTmp) < 128L) return null;
        } catch (Throwable t) {
            return null;
        }
        ReplayMetadata sidecar = null;
        if (stateJson != null && Files.exists(stateJson)) {
            try {
                String raw = new String(Files.readAllBytes(stateJson), StandardCharsets.UTF_8);
                sidecar = GSON.fromJson(raw, ReplayMetadata.class);
            } catch (Throwable ignored) {}
        }

        ReplayMetadata meta = sanitizeMetadataCopy(sidecar);
        String stemTs = Long.toString(meta.startedAtMs > 0L ? meta.startedAtMs : System.currentTimeMillis());
        Path dir = srcTmp.getParent() != null ? srcTmp.getParent() : getReplayDir();
        String baseName = "recovered_" + (meta.startedAtMs > 0L
                ? new SimpleDateFormat("yyyy-MM-dd_HH-mm-ss", Locale.ROOT).format(new Date(meta.startedAtMs))
                : stemTs);
        String finalName = baseName + ".rplus";
        int suffix = 1;
        while (Files.exists(dir.resolve(finalName))) {
            finalName = baseName + "_" + suffix + ".rplus";
            suffix++;
        }
        Path dstFinal = dir.resolve(finalName);

        meta.id = finalName;
        meta.fileName = finalName;
        meta.incomplete = true;
        if (meta.title == null || meta.title.trim().isEmpty()) {
            meta.title = (meta.manual ? "Manual Replay" : (!meta.gameType.isEmpty() ? meta.gameType : "Recovered Match"))
                    + (!meta.mapName.isEmpty() ? (" - " + meta.mapName) : "");
        }

        if (!writeSegmentedReplayFromTemp(srcTmp, dstFinal, meta, Math.max(0L, meta.matchStartRelNs), true)) {
            return null;
        }
        if (meta.packetCount < 5 || meta.frameCount < 10) {
            try { Files.deleteIfExists(dstFinal); } catch (Throwable ignored) {}
            return null;
        }
        try { Files.deleteIfExists(srcTmp); } catch (Throwable ignored) {}
        if (stateJson != null) {
            try { Files.deleteIfExists(stateJson); } catch (Throwable ignored) {}
        }
        saveMetadataForDir(dir, meta);
        return meta;
    }

    private static void saveMetadataForDir(Path dir, ReplayMetadata meta) {
        if (meta == null || meta.fileName == null || meta.fileName.isEmpty()) return;
        String base = meta.fileName.endsWith(".rplus")
                ? meta.fileName.substring(0, meta.fileName.length() - 6)
                : meta.fileName;
        Path metaFile = dir.resolve(base + ".meta.json");
        try {
            Files.createDirectories(dir);
            Files.write(metaFile, GSON.toJson(meta).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static void enforceStorageLimit() {
        int limit = Math.max(5, Math.round(ReplayPlusConfig.INSTANCE.maxStoredReplays));
        List<ReplayMetadata> all = listReplays(); // newest first
        int unpinnedCount = 0;
        long importedBytes = 0L;
        int keptImported = 0;
        for (ReplayMetadata m : all) {
            if (!m.pinned && !m.favorite && !m.imported && !m.manual) {
                unpinnedCount++;
                if (unpinnedCount > limit) {
                    deleteReplay(m);
                }
            } else if (!m.pinned && !m.favorite && !m.manual && m.imported) {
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
            if (net.replayplus.play.ReplayTimeline.isZipContainer(srcRplus)) {
                try (ZipFile zf = new ZipFile(srcRplus.toFile());
                     ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536))) {
                    zos.setLevel(Deflater.DEFAULT_COMPRESSION);
                    Enumeration<? extends ZipEntry> entries = zf.entries();
                    byte[] copyBuf = new byte[16384];
                    while (entries.hasMoreElements()) {
                        ZipEntry e = entries.nextElement();
                        if (e.isDirectory() || net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY.equals(e.getName())) {
                            continue;
                        }
                        zos.putNextEntry(new ZipEntry(e.getName()));
                        try (InputStream is = zf.getInputStream(e)) {
                            int n;
                            while ((n = is.read(copyBuf)) != -1) {
                                zos.write(copyBuf, 0, n);
                            }
                        }
                        zos.closeEntry();
                    }
                    zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY));
                    zos.write(metaJson);
                    zos.closeEntry();
                    zos.finish();
                }
                Files.move(staging, dstRplus, StandardCopyOption.REPLACE_EXISTING);
                return true;
            }
            try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(srcRplus), 65536)));
                 DataOutputStream out = new DataOutputStream(new GZIPOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536), false) {
                     { this.def.setLevel(Deflater.DEFAULT_COMPRESSION); }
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
        clean.favorite = false;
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
            clean.segmentCount = fallbackTimeline.getSegmentCount();
            clean.worldCount = Math.max(1, fallbackTimeline.worldCount);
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
        m.gameId = sanitizeText(src.gameId, 48);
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
        m.favorite = src.favorite;
        m.imported = src.imported;
        m.manual = src.manual;
        m.segmentCount = Math.max(1, src.segmentCount);
        m.worldCount = Math.max(1, src.worldCount);
        m.droppedPackets = Math.max(0, src.droppedPackets);
        m.droppedFrames = Math.max(0, src.droppedFrames);
        m.incomplete = src.incomplete || m.droppedPackets > 0 || m.droppedFrames > 0;
        m.note = sanitizeText(src.note, 120);
        return m;
    }

    /**
     * Appends a newly finished auto-match temp stream onto an existing v6 segmented replay
     * (used when continuing a match with the same Hypixel server/game ID, e.g. {@code m188W}).
     */
    public static boolean appendSegmentedReplay(Path existingZip, Path newTmp, long trimNs,
                                                ReplayMetadata existingMeta, ReplayMetadata newMeta) {
        if (existingZip == null || newTmp == null || existingMeta == null
                || !Files.exists(existingZip) || !Files.exists(newTmp)) {
            return false;
        }
        Path staging = existingZip.resolveSibling(".append_" + System.nanoTime() + "_" + existingZip.getFileName() + ".tmp");
        try {
            byte[] hdr = new byte[2];
            try (InputStream hin = Files.newInputStream(existingZip)) {
                if (hin.read(hdr) != 2 || hdr[0] != 'P' || hdr[1] != 'K') {
                    return false;
                }
            }
            net.replayplus.play.ReplayTimeline.SegmentManifest manifest;
            try (ZipFile zf = new ZipFile(existingZip.toFile());
                 DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(newTmp), 65536)))) {
                ZipEntry manEntry = zf.getEntry(net.replayplus.record.ReplayFormat.ZIP_MANIFEST_ENTRY);
                if (manEntry == null) return false;
                String manJson;
                try (InputStream mis = zf.getInputStream(manEntry)) {
                    ByteArrayOutputStream mbos = new ByteArrayOutputStream();
                    byte[] mbuf = new byte[4096];
                    int r;
                    while ((r = mis.read(mbuf)) != -1) mbos.write(mbuf, 0, r);
                    manJson = new String(mbos.toByteArray(), StandardCharsets.UTF_8);
                }
                manifest = GSON.fromJson(manJson, net.replayplus.play.ReplayTimeline.SegmentManifest.class);
                if (manifest == null || manifest.segments == null || manifest.segments.isEmpty()) {
                    return false;
                }
                int magic = in.readInt();
                int srcVer = in.readInt();
                if (magic != net.replayplus.record.ReplayFormat.MAGIC || srcVer < 1 || srcVer > net.replayplus.record.ReplayFormat.VERSION) {
                    return false;
                }

                long timeOffsetNs = Math.max(0L, manifest.durationNs) + 50_000_000L;
                int baseWorldEpoch = Math.max(1, manifest.worldCount);
                int segIdx = manifest.segments.size();

                try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536))) {
                    zos.setLevel(Deflater.DEFAULT_COMPRESSION);
                    byte[] copyBuf = new byte[65536];
                    for (net.replayplus.play.ReplayTimeline.SegmentMeta oldSeg : manifest.segments) {
                        if (oldSeg == null || oldSeg.entryName == null) continue;
                        ZipEntry ze = zf.getEntry(oldSeg.entryName);
                        if (ze == null) return false;
                        zos.putNextEntry(new ZipEntry(oldSeg.entryName));
                        try (InputStream zis = zf.getInputStream(ze)) {
                            int n;
                            while ((n = zis.read(copyBuf)) != -1) {
                                zos.write(copyBuf, 0, n);
                            }
                        }
                        zos.closeEntry();
                    }

                    net.replayplus.play.ReplayTimeline.SegmentMeta curSeg = newSegmentMeta(segIdx, timeOffsetNs, baseWorldEpoch, true);
                    zos.putNextEntry(new ZipEntry(curSeg.entryName));
                    DataOutputStream segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                    segOut.writeInt(magic);
                    segOut.writeInt(srcVer);

                    byte[] lastPreFrame = null;
                    boolean flushedPreAnchor = (trimNs <= 0L);
                    long maxOutRelNs = manifest.durationNs;
                    long addedFrames = 0L;
                    long addedPackets = 0L;
                    int curSegTotalRecs = 0;
                    int curWorldEpoch = baseWorldEpoch;

                    while (true) {
                        byte type;
                        long relNs;
                        int len;
                        byte[] payload;
                        try {
                            int typeInt = in.read();
                            if (typeInt < 0) break;
                            type = (byte) typeInt;
                            relNs = in.readLong();
                            len = in.readInt();
                            if (len < 0 || len > net.replayplus.play.ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) return false;
                            payload = new byte[len];
                            in.readFully(payload);
                        } catch (EOFException | ZipException tailErr) {
                            break;
                        }
                        if (type == net.replayplus.record.ReplayFormat.REC_METADATA || type == 4) continue;
                        if (trimNs > 0L && relNs < trimNs) {
                            if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) {
                                lastPreFrame = payload;
                            } else if (type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET && payload.length >= 4) {
                                int pid = readPacketIdBe(payload);
                                boolean dropPreNoise = (relNs < trimNs - 500_000_000L)
                                        && (pid == 2 || pid == 11 || pid == 18 || pid == 41 || pid == 42 || pid == 44 || pid == 69);
                                boolean dropPreWindow = (pid == 45 || pid == 46);
                                if (!dropPreNoise && !dropPreWindow) {
                                    writeSegmentRecord(segOut, curSeg, type, timeOffsetNs, payload);
                                    curSegTotalRecs++;
                                    addedPackets++;
                                }
                            } else if ((type == net.replayplus.record.ReplayFormat.REC_CLIENT_CHAT
                                    || type == net.replayplus.record.ReplayFormat.REC_CLIENT_SOUND)
                                    && relNs >= trimNs - 200_000_000L) {
                                writeSegmentRecord(segOut, curSeg, type, timeOffsetNs, payload);
                                curSegTotalRecs++;
                            }
                            continue;
                        }
                        long shiftedNs = timeOffsetNs + (trimNs > 0L ? Math.max(0L, relNs - trimNs) : Math.max(0L, relNs));
                        if (!flushedPreAnchor) {
                            flushedPreAnchor = true;
                            if (lastPreFrame != null && (type != net.replayplus.record.ReplayFormat.REC_FRAME_STATE || shiftedNs > timeOffsetNs + 20_000_000L)) {
                                writeSegmentRecord(segOut, curSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, timeOffsetNs, lastPreFrame);
                                curSegTotalRecs++;
                                addedFrames++;
                            }
                            lastPreFrame = null;
                        }
                        if (type == net.replayplus.record.ReplayFormat.REC_MATCH_MARKER) {
                            if (payload.length > 0 && (payload[0] == net.replayplus.record.ReplayFormat.MARKER_SEGMENT_KEYFRAME
                                    || payload[0] == net.replayplus.record.ReplayFormat.MARKER_WORLD_TRANSITION)) {
                                if (payload[0] == net.replayplus.record.ReplayFormat.MARKER_WORLD_TRANSITION) {
                                    curWorldEpoch++;
                                }
                                if (curSeg.packetCount > 0 || curSeg.frameCount > 0) {
                                    curSeg.endNs = Math.max(curSeg.startNs, shiftedNs);
                                    segOut.flush();
                                    zos.closeEntry();
                                    manifest.segments.add(curSeg);
                                    segIdx++;
                                    curSeg = newSegmentMeta(segIdx, shiftedNs, curWorldEpoch, true);
                                    curSegTotalRecs = 0;
                                    zos.putNextEntry(new ZipEntry(curSeg.entryName));
                                    segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                                    segOut.writeInt(magic);
                                    segOut.writeInt(srcVer);
                                }
                            }
                            continue;
                        }
                        if (curSegTotalRecs >= net.replayplus.play.ReplayTimeline.MAX_RECORDS_PER_SEGMENT - 5_000
                                && curSeg.packetCount > 0 && curSeg.frameCount > 0) {
                            curSeg.endNs = Math.max(curSeg.startNs, shiftedNs);
                            segOut.flush();
                            zos.closeEntry();
                            manifest.segments.add(curSeg);
                            segIdx++;
                            curSeg = newSegmentMeta(segIdx, shiftedNs, curWorldEpoch, false);
                            curSegTotalRecs = 0;
                            zos.putNextEntry(new ZipEntry(curSeg.entryName));
                            segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                            segOut.writeInt(magic);
                            segOut.writeInt(srcVer);
                        }
                        writeSegmentRecord(segOut, curSeg, type, shiftedNs, payload);
                        curSegTotalRecs++;
                        if (shiftedNs > maxOutRelNs) maxOutRelNs = shiftedNs;
                        if (shiftedNs > curSeg.endNs) curSeg.endNs = shiftedNs;
                        if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) addedFrames++;
                        else if (type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET
                                || type == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET) addedPackets++;
                    }
                    if (!flushedPreAnchor && lastPreFrame != null) {
                        writeSegmentRecord(segOut, curSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, timeOffsetNs, lastPreFrame);
                        addedFrames++;
                    }
                    segOut.flush();
                    zos.closeEntry();
                    if (curSeg.packetCount > 0 || curSeg.frameCount > 0) {
                        manifest.segments.add(curSeg);
                    }
                    if (addedPackets < 1 && addedFrames < 1) {
                        try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
                        return false;
                    }
                    manifest.durationNs = Math.max(manifest.durationNs, maxOutRelNs);
                    manifest.worldCount = Math.max(baseWorldEpoch + 1, manifest.worldCount + 1);

                    existingMeta.durationMs = Math.max(1L, manifest.durationNs / 1_000_000L);
                    existingMeta.packetCount += (int) Math.min(Integer.MAX_VALUE, addedPackets);
                    existingMeta.frameCount += (int) Math.min(Integer.MAX_VALUE, addedFrames);
                    existingMeta.segmentCount = manifest.segments.size();
                    existingMeta.worldCount = manifest.worldCount;
                    if (newMeta != null) {
                        existingMeta.droppedPackets += Math.max(0, newMeta.droppedPackets);
                        existingMeta.droppedFrames += Math.max(0, newMeta.droppedFrames);
                        existingMeta.incomplete = existingMeta.incomplete || newMeta.incomplete;
                    }
                    existingMeta.avgFps = existingMeta.durationMs > 0L
                            ? (float) ((existingMeta.frameCount * 1000.0) / (double) existingMeta.durationMs)
                            : 0f;

                    zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_MANIFEST_ENTRY));
                    zos.write(GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
                    zos.closeEntry();

                    byte[] metaBytes = serializeMetadataJsonBytes(existingMeta);
                    if (metaBytes != null) {
                        zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY));
                        zos.write(metaBytes);
                        zos.closeEntry();
                    }
                    zos.finish();
                }
            }
            Files.move(staging, existingZip, StandardCopyOption.REPLACE_EXISTING);
            try { existingMeta.fileSizeBytes = Files.size(existingZip); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
            return false;
        }
    }

    /**
     * Converts selected rolling clip-buffer segments into a single clean v6 segmented .rplus archive.
     */
    public static boolean writeSegmentedReplayFromClipSegments(
            List<net.replayplus.record.ReplayRecorder.ClipSegmentHandle> segments,
            Path dstOut, ReplayMetadata meta) {
        return writeSegmentedReplayFromClipSegments(segments, dstOut, meta, 0L);
    }

    /**
     * Converts selected rolling clip-buffer segments into a single clean v6 segmented .rplus archive,
     * trimming records prior to {@code trimCutoffNs} so duration stays strictly within the requested window.
     */
    public static boolean writeSegmentedReplayFromClipSegments(
            List<net.replayplus.record.ReplayRecorder.ClipSegmentHandle> segments,
            Path dstOut, ReplayMetadata meta, long trimCutoffNs) {
        if (segments == null || segments.isEmpty() || dstOut == null || meta == null) {
            return false;
        }
        Path staging = dstOut.resolveSibling(".clip_" + System.nanoTime() + "_" + dstOut.getFileName() + ".tmp");
        try {
            if (dstOut.getParent() != null) {
                Files.createDirectories(dstOut.getParent());
            }
            long firstSegStart = segments.get(0).startActiveNs;
            long lastSegEnd = segments.get(segments.size() - 1).endActiveNs;
            long originActiveNs = (trimCutoffNs > firstSegStart)
                    ? Math.min(trimCutoffNs, Math.max(firstSegStart, lastSegEnd))
                    : firstSegStart;
            boolean needSubSegTrim = originActiveNs > firstSegStart;
            net.replayplus.play.ReplayTimeline.SegmentManifest manifest =
                    new net.replayplus.play.ReplayTimeline.SegmentManifest();
            manifest.formatVersion = net.replayplus.record.ReplayFormat.VERSION;

            int segOutIdx = 0;
            int maxWorldEpoch = 0;
            int currentWorldEpoch = 0;
            long totalFrames = 0L;
            long totalPackets = 0L;
            long maxOutRelNs = 1L;

            try (ZipOutputStream zos = new ZipOutputStream(new BufferedOutputStream(Files.newOutputStream(staging), 65536))) {
                zos.setLevel(Deflater.DEFAULT_COMPRESSION);

                for (int i = 0; i < segments.size(); i++) {
                    net.replayplus.record.ReplayRecorder.ClipSegmentHandle srcSeg = segments.get(i);
                    if (srcSeg == null || !Files.exists(srcSeg.path)) continue;
                    boolean sameWorldRollover = (i > 0 && !srcSeg.worldTransition);
                    if (i > 0 && srcSeg.worldTransition) {
                        currentWorldEpoch++;
                    }
                    if (currentWorldEpoch > maxWorldEpoch) maxWorldEpoch = currentWorldEpoch;

                    long segStartOutNs = Math.max(0L, srcSeg.startActiveNs - originActiveNs);
                    net.replayplus.play.ReplayTimeline.SegmentMeta outSeg =
                            newSegmentMeta(segOutIdx, segStartOutNs, currentWorldEpoch, true);
                    zos.putNextEntry(new ZipEntry(outSeg.entryName));
                    DataOutputStream segOut = new DataOutputStream(new BufferedOutputStream(zos, 32768));
                    segOut.writeInt(net.replayplus.record.ReplayFormat.MAGIC);
                    segOut.writeInt(net.replayplus.record.ReplayFormat.VERSION);

                    byte[] lastPreFrame = null;
                    byte[] pendingOpenWindow = null;
                    boolean flushedPreAnchor = !(i == 0 && needSubSegTrim);

                    try (DataInputStream in = new DataInputStream(new GZIPInputStream(new BufferedInputStream(Files.newInputStream(srcSeg.path), 65536)))) {
                        int magic = in.readInt();
                        int ver = in.readInt();
                        if (magic != net.replayplus.record.ReplayFormat.MAGIC || ver < 1 || ver > net.replayplus.record.ReplayFormat.VERSION) {
                            continue;
                        }
                        while (true) {
                            byte type;
                            long rawActiveNs;
                            int len;
                            byte[] payload;
                            try {
                                int typeInt = in.read();
                                if (typeInt < 0) break;
                                type = (byte) typeInt;
                                rawActiveNs = in.readLong();
                                len = in.readInt();
                                if (len < 0 || len > net.replayplus.play.ReplayTimeline.MAX_RECORD_PAYLOAD_BYTES) break;
                                payload = new byte[len];
                                in.readFully(payload);
                            } catch (EOFException | ZipException tailErr) {
                                break;
                            }
                            if (type == net.replayplus.record.ReplayFormat.REC_METADATA
                                    || type == net.replayplus.record.ReplayFormat.REC_MATCH_MARKER
                                    || type == 4) {
                                continue;
                            }
                            if (i == 0 && needSubSegTrim && rawActiveNs < originActiveNs) {
                                if (type == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) {
                                    lastPreFrame = payload;
                                } else if ((type == net.replayplus.record.ReplayFormat.REC_S2C_PACKET
                                        || type == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET)
                                        && payload.length >= 4) {
                                    int pid = readPacketIdBe(payload);
                                    if (pid == 45) {
                                        pendingOpenWindow = payload;
                                    } else if (pid == 46 || pid == 1 || pid == 7) {
                                        pendingOpenWindow = null;
                                        if (pid == 1 || pid == 7) {
                                            writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_S2C_PACKET, 0L, payload);
                                            totalPackets++;
                                        }
                                    } else {
                                        boolean dropPreNoise = (rawActiveNs < originActiveNs - 500_000_000L)
                                                && (pid == 2 || pid == 11 || pid == 18 || pid == 41 || pid == 42 || pid == 44 || pid == 69);
                                        if (!dropPreNoise) {
                                            writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_S2C_PACKET, 0L, payload);
                                            totalPackets++;
                                        }
                                    }
                                }
                                continue;
                            }
                            long outRelNs = Math.max(0L, rawActiveNs - originActiveNs);
                            if (!flushedPreAnchor) {
                                flushedPreAnchor = true;
                                if (pendingOpenWindow != null) {
                                    writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_S2C_PACKET, 0L, pendingOpenWindow);
                                    totalPackets++;
                                    pendingOpenWindow = null;
                                }
                                if (lastPreFrame != null && (type != net.replayplus.record.ReplayFormat.REC_FRAME_STATE || outRelNs > 20_000_000L)) {
                                    writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                                    totalFrames++;
                                }
                            }
                            byte writeType = type;
                            if ((i == 0 || srcSeg.worldTransition) && type == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET) {
                                writeType = net.replayplus.record.ReplayFormat.REC_S2C_PACKET;
                            }
                            writeSegmentRecord(segOut, outSeg, writeType, outRelNs, payload);
                            if (outRelNs > maxOutRelNs) maxOutRelNs = outRelNs;
                            if (outRelNs > outSeg.endNs) outSeg.endNs = outRelNs;
                            if (writeType == net.replayplus.record.ReplayFormat.REC_FRAME_STATE) totalFrames++;
                            else if (writeType == net.replayplus.record.ReplayFormat.REC_S2C_PACKET
                                    || writeType == net.replayplus.record.ReplayFormat.REC_KEYFRAME_PACKET) totalPackets++;
                        }
                        if (!flushedPreAnchor) {
                            if (pendingOpenWindow != null) {
                                writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_S2C_PACKET, 0L, pendingOpenWindow);
                                totalPackets++;
                            }
                            if (lastPreFrame != null) {
                                writeSegmentRecord(segOut, outSeg, net.replayplus.record.ReplayFormat.REC_FRAME_STATE, 0L, lastPreFrame);
                                totalFrames++;
                            }
                        }
                    } catch (Throwable ignored) {}

                    segOut.flush();
                    zos.closeEntry();
                    if (outSeg.packetCount > 0 || outSeg.frameCount > 0) {
                        outSeg.keyframeStart = outSeg.hasJoinGame || segOutIdx == 0;
                        manifest.segments.add(outSeg);
                        segOutIdx++;
                    }
                }

                if (manifest.segments.isEmpty() || (totalPackets < 1 && totalFrames < 1)) {
                    try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
                    return false;
                }

                manifest.durationNs = maxOutRelNs;
                manifest.matchStartRelNs = 0L;
                manifest.worldCount = Math.max(1, maxWorldEpoch + 1);

                meta.durationMs = Math.max(1L, maxOutRelNs / 1_000_000L);
                meta.packetCount = (int) Math.min(Integer.MAX_VALUE, totalPackets);
                meta.frameCount = (int) Math.min(Integer.MAX_VALUE, totalFrames);
                meta.avgFps = meta.durationMs > 0L ? (float) ((totalFrames * 1000.0) / (double) meta.durationMs) : 0f;
                meta.segmentCount = manifest.segments.size();
                meta.worldCount = manifest.worldCount;

                zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_MANIFEST_ENTRY));
                zos.write(GSON.toJson(manifest).getBytes(StandardCharsets.UTF_8));
                zos.closeEntry();

                byte[] metaBytes = serializeMetadataJsonBytes(meta);
                if (metaBytes != null) {
                    zos.putNextEntry(new ZipEntry(net.replayplus.record.ReplayFormat.ZIP_METADATA_ENTRY));
                    zos.write(metaBytes);
                    zos.closeEntry();
                }
                zos.finish();
            }
            Files.move(staging, dstOut, StandardCopyOption.REPLACE_EXISTING);
            try { meta.fileSizeBytes = Files.size(dstOut); } catch (Throwable ignored) {}
            return true;
        } catch (Throwable t) {
            t.printStackTrace();
            try { Files.deleteIfExists(staging); } catch (Throwable ignored) {}
            return false;
        }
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
