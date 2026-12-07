package net.replayplus.storage;

import java.util.ArrayList;
import java.util.List;

public class ReplayMetadata {
    public String id = "";
    public String title = "Match Replay";
    public String fileName = "";
    public String serverIp = "";
    public String serverIconBase64 = "";
    public String gameType = "";
    public String mode = "";
    public String mapName = "";
    public String gameId = "";
    public String outcome = "";
    public long startedAtMs = 0L;
    public long matchStartedAtMs = 0L;
    public long matchStartRelNs = 0L;
    public long durationMs = 0L;
    public int packetCount = 0;
    public int frameCount = 0;
    public float avgFps = 0.0f;
    public long fileSizeBytes = 0L;
    public boolean pinned = false;
    public boolean favorite = false;
    public boolean imported = false;
    public boolean manual = false;
    public int segmentCount = 1;
    public int worldCount = 1;
    public int droppedPackets = 0;
    public int droppedFrames = 0;
    public boolean incomplete = false;
    public String note = "";

    public int getTotalDroppedRecords() {
        return Math.max(0, droppedPackets) + Math.max(0, droppedFrames);
    }

    public String getFormattedDuration() {
        long sec = Math.max(0L, durationMs / 1000L);
        long m = sec / 60L;
        long s = sec % 60L;
        return String.format("%02d:%02d", m, s);
    }

    public String getDisplayTitle() {
        String raw = title != null ? title.trim() : "";
        raw = raw.replaceAll("(?i)\\s*\\[(?:Victory|Game Over|Finished|Manual|Defeat|Saved)\\]$", "").trim();
        return raw.isEmpty() ? (fileName != null ? fileName : "Match") : raw;
    }
}
