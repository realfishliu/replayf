package net.replayplus.record;

import java.util.Deque;
import java.util.Iterator;

public final class ReplayFormat {
    public static final int MAGIC = 0x52504C53; // "RPLS"
    public static final int VERSION = 6;

    public static final byte MARKER_MATCH_START = 1;
    public static final byte MARKER_MATCH_END = 2;
    public static final byte MARKER_SEGMENT_KEYFRAME = 3;
    public static final byte MARKER_WORLD_TRANSITION = 4;

    public static final String ZIP_MANIFEST_ENTRY = "replayf/manifest.json";
    public static final String ZIP_METADATA_ENTRY = "replayf/meta.json";
    public static final String ZIP_SEG_PREFIX = "replayf/seg_";

    // Bitmask flags for v5 compact REC_FRAME_STATE records
    public static final int F5_GUI_KIND_MASK = 0x7;
    public static final int F5_TPV_SHIFT = 3;
    public static final int F5_TPV_MASK = 0x3 << F5_TPV_SHIFT;
    public static final int F5_HELD_SLOT_SHIFT = 5;
    public static final int F5_HELD_SLOT_MASK = 0xF << F5_HELD_SLOT_SHIFT;
    public static final int F5_SWINGING = 1 << 9;
    public static final int F5_SNEAKING = 1 << 10;
    public static final int F5_SPRINTING = 1 << 11;
    public static final int F5_ON_GROUND = 1 << 12;
    public static final int F5_TAB_DOWN = 1 << 13;
    public static final int F5_LMB_DOWN = 1 << 14;
    public static final int F5_RMB_DOWN = 1 << 15;
    public static final int F5_HAS_CHAT_INPUT = 1 << 16;
    public static final int F5_HAS_GUI_MOUSE = 1 << 17;
    public static final int F5_HAS_ZOOM = 1 << 18;

    public static final byte REC_S2C_PACKET = 1;
    public static final byte REC_FRAME_STATE = 2;
    public static final byte REC_CLIENT_CHAT = 3;
    // record type 4 reserved (legacy)
    public static final byte REC_MATCH_MARKER = 5;
    public static final byte REC_CLIENT_SOUND = 6;
    public static final byte REC_GUI_ACTION = 7;
    public static final byte REC_METADATA = 8;
    public static final byte REC_KEYFRAME_PACKET = 9;

    public static final long CHAT_DEDUP_WINDOW_NS = 2_500_000_000L;

    public static final class RecentChatEntry {
        public final String plain;
        public final long timestampNs;

        public RecentChatEntry(String plain, long timestampNs) {
            this.plain = plain;
            this.timestampNs = timestampNs;
        }
    }

    public static String normalizeChatText(String formatted) {
        if (formatted == null || formatted.isEmpty()) return "";
        StringBuilder sb = new StringBuilder(formatted.length());
        for (int i = 0; i < formatted.length(); i++) {
            char c = formatted.charAt(i);
            if (c == '\u00a7' && i + 1 < formatted.length()) {
                i++;
                continue;
            }
            sb.append(c);
        }
        return sb.toString().trim();
    }

    public static void recordRecentChat(Deque<RecentChatEntry> queue, String formatted, long nowNs) {
        String plain = normalizeChatText(formatted);
        if (plain.isEmpty()) return;
        pruneRecentChats(queue, nowNs);
        while (queue.size() >= 64) {
            queue.pollFirst();
        }
        queue.addLast(new RecentChatEntry(plain, nowNs));
    }

    public static boolean consumeMatchingRecentChat(Deque<RecentChatEntry> queue, String formatted, long nowNs) {
        String plain = normalizeChatText(formatted);
        if (plain.isEmpty()) return false;
        pruneRecentChats(queue, nowNs);
        Iterator<RecentChatEntry> it = queue.iterator();
        while (it.hasNext()) {
            RecentChatEntry entry = it.next();
            boolean exact = entry.plain.equals(plain);
            boolean contained = !exact
                    && entry.plain.length() >= 8
                    && plain.length() >= 8
                    && (plain.contains(entry.plain) || entry.plain.contains(plain));
            if (exact || contained) {
                it.remove();
                return true;
            }
        }
        return false;
    }

    private static void pruneRecentChats(Deque<RecentChatEntry> queue, long nowNs) {
        while (!queue.isEmpty()) {
            RecentChatEntry head = queue.peekFirst();
            long age = nowNs - head.timestampNs;
            if (age < 0L || age > CHAT_DEDUP_WINDOW_NS) {
                queue.pollFirst();
            } else {
                break;
            }
        }
    }

    private ReplayFormat() {}
}
