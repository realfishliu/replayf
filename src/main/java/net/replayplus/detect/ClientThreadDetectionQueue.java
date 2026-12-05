package net.replayplus.detect;

import java.util.concurrent.ConcurrentLinkedQueue;

/**
 * Marshals Netty-thread chat/title notifications onto the Minecraft Client thread
 * so match lifecycle transitions, world snapshots, and recorder sessions never mutate or race off-thread.
 */
public final class ClientThreadDetectionQueue {
    private static final int MAX_PENDING = 256;
    private static final ConcurrentLinkedQueue<String> pendingChats = new ConcurrentLinkedQueue<>();
    private static final ConcurrentLinkedQueue<String> pendingTitles = new ConcurrentLinkedQueue<>();

    private ClientThreadDetectionQueue() {}

    public static void enqueueChat(String unformattedText) {
        if (unformattedText == null || unformattedText.isEmpty()) return;
        if (pendingChats.size() < MAX_PENDING) {
            pendingChats.add(unformattedText);
        }
    }

    public static void enqueueTitle(String unformattedText) {
        if (unformattedText == null || unformattedText.isEmpty()) return;
        if (pendingTitles.size() < MAX_PENDING) {
            pendingTitles.add(unformattedText);
        }
    }

    public static void drainOnClientThread() {
        String msg;
        while ((msg = pendingChats.poll()) != null) {
            MatchLifecycleDetector.onChatMessage(msg);
        }
        while ((msg = pendingTitles.poll()) != null) {
            MatchLifecycleDetector.onTitleMessage(msg);
        }
    }
}
