package me.thanhtnt2.disconnectum.optimization.network;

public final class KeepAliveChallengeRing {

    public static final int CAPACITY = 16;

    // high 32-bit tag keeps off-tick cfg heartbeat ids distinct from vanilla Util.getMillis() ids
    private static final long HEARTBEAT_ID_TAG = 0x4449_5343_0000_0000L;
    private static final long HEARTBEAT_TAG_MASK = 0xFFFF_FFFF_0000_0000L;

    public record MatchResult(boolean matched, long rttMillis, int updatedLatencyMillis, boolean vanillaStillPending) {
        static final MatchResult MISS = new MatchResult(false, 0L, 0, false);
    }

    private final long[] ids = new long[CAPACITY];
    private final long[] sentAt = new long[CAPACITY];
    private final boolean[] occupied = new boolean[CAPACITY];
    private final boolean[] heartbeat = new boolean[CAPACITY];

    private int activeCount;
    private int heartbeatSeq;
    private int highestEvictedHeartbeatSeq;
    private int highestAcceptedEvictedSeq;
    private boolean trackedVanilla;

    private long lastChallengeSentMillis;
    private long lastInboundMillis;
    private long graceStartedMillis = -1L;
    private long closedGraceStartedMillis = -1L;
    private long lastHeartbeatSentMillis = Long.MIN_VALUE;
    private int latencyMillis;

    public KeepAliveChallengeRing(long nowMillis, int initialLatencyMillis) {
        this.lastChallengeSentMillis = nowMillis;
        this.lastInboundMillis = nowMillis;
        this.latencyMillis = Math.max(0, initialLatencyMillis);
    }

    public synchronized void recordChallenge(long id, long sentMillis) {
        trackedVanilla = true;
        lastChallengeSentMillis = sentMillis;
        insertSlot(id, sentMillis, false);
    }

    public synchronized long allocateHeartbeatChallenge(long sentMillis) {
        long id;
        do {
            heartbeatSeq++;
            id = HEARTBEAT_ID_TAG | (heartbeatSeq & 0xFFFF_FFFFL);
        } while (containsId(id));
        insertSlot(id, sentMillis, true);
        lastHeartbeatSentMillis = sentMillis;
        return id;
    }

    public synchronized MatchResult matchReply(long id, long receivedMillis) {
        int idx = findSlot(id);
        if (idx < 0) {
            return MatchResult.MISS;
        }
        long rtt = Math.max(0L, receivedMillis - sentAt[idx]);
        int clampedRtt = (int) Math.min(rtt, Integer.MAX_VALUE);

        occupied[idx] = false;
        heartbeat[idx] = false;
        ids[idx] = 0L;
        sentAt[idx] = 0L;
        activeCount--;

        if (receivedMillis > lastInboundMillis) {
            lastInboundMillis = receivedMillis;
        }
        graceStartedMillis = -1L;
        latencyMillis = (int) (((long) latencyMillis * 3L + clampedRtt) / 4L);
        return new MatchResult(true, rtt, latencyMillis, hasVanillaPendingInternal());
    }

    // accepts an in-order delayed reply to an evicted cfg heartbeat so vanilla does not kick on mismatch, while rejecting dupes
    public synchronized boolean consumeEvictedHeartbeatReply(long id, long receivedMillis) {
        if ((id & HEARTBEAT_TAG_MASK) != HEARTBEAT_ID_TAG) {
            return false;
        }
        int seq = (int) (id & 0xFFFF_FFFFL);
        if (seq <= highestAcceptedEvictedSeq || seq > highestEvictedHeartbeatSeq) {
            return false;
        }
        highestAcceptedEvictedSeq = seq;
        if (receivedMillis > lastInboundMillis) {
            lastInboundMillis = receivedMillis;
        }
        graceStartedMillis = -1L;
        return true;
    }

    public synchronized void recordInboundActivity(long nowMillis) {
        if (nowMillis > lastInboundMillis) {
            lastInboundMillis = nowMillis;
        }
    }

    public synchronized boolean hasPending() {
        return activeCount > 0;
    }

    public synchronized boolean hasVanillaPending() {
        return hasVanillaPendingInternal();
    }

    public synchronized boolean hasTrackedChallenge() {
        return trackedVanilla;
    }

    public synchronized int pendingCount() {
        return activeCount;
    }

    public synchronized long lastChallengeSentMillis() {
        return lastChallengeSentMillis;
    }

    public synchronized long lastInboundMillis() {
        return lastInboundMillis;
    }

    public synchronized int latencyMillis() {
        return latencyMillis;
    }

    public synchronized long graceStartedMillis() {
        return graceStartedMillis;
    }

    public synchronized long graceElapsedMillis(long nowMillis) {
        return graceStartedMillis < 0L ? 0L : Math.max(0L, nowMillis - graceStartedMillis);
    }

    public synchronized boolean beginGraceIfAbsent(long nowMillis) {
        if (graceStartedMillis < 0L) {
            graceStartedMillis = nowMillis;
            return true;
        }
        return false;
    }

    public synchronized void clearGrace() {
        graceStartedMillis = -1L;
    }

    public synchronized long closedGraceElapsedMillis(long nowMillis) {
        return closedGraceStartedMillis < 0L ? 0L : Math.max(0L, nowMillis - closedGraceStartedMillis);
    }

    public synchronized boolean beginClosedGraceIfAbsent(long nowMillis) {
        if (closedGraceStartedMillis < 0L) {
            closedGraceStartedMillis = nowMillis;
            return true;
        }
        return false;
    }

    public synchronized void clearClosedGrace() {
        closedGraceStartedMillis = -1L;
    }

    public synchronized boolean isHeartbeatDue(long nowMillis, long intervalMillis) {
        return lastHeartbeatSentMillis == Long.MIN_VALUE || nowMillis - lastHeartbeatSentMillis >= intervalMillis;
    }

    public synchronized boolean tryMarkHeartbeatSent(long nowMillis, long intervalMillis) {
        if (!isHeartbeatDue(nowMillis, intervalMillis)) {
            return false;
        }
        lastHeartbeatSentMillis = nowMillis;
        return true;
    }

    private void insertSlot(long id, long sentMillis, boolean isHeartbeat) {
        int existing = findSlot(id);
        if (existing >= 0) {
            sentAt[existing] = sentMillis;
            if (!isHeartbeat) {
                heartbeat[existing] = false;
            }
            return;
        }
        int slot = findFreeSlot();
        if (slot < 0) {
            // never let heartbeat probes evict an active vanilla challenge (dead cfg peer must stay pending)
            slot = findOldestSlot(true);
            if (slot < 0 && !isHeartbeat) {
                slot = findOldestSlot(false);
            }
            if (slot < 0) {
                return;
            }
            if (heartbeat[slot]) {
                int evictedSeq = (int) (ids[slot] & 0xFFFF_FFFFL);
                if (evictedSeq > highestEvictedHeartbeatSeq) {
                    highestEvictedHeartbeatSeq = evictedSeq;
                }
            }
        } else {
            activeCount++;
        }
        ids[slot] = id;
        sentAt[slot] = sentMillis;
        occupied[slot] = true;
        heartbeat[slot] = isHeartbeat;
    }

    private boolean hasVanillaPendingInternal() {
        for (int i = 0; i < CAPACITY; i++) {
            if (occupied[i] && !heartbeat[i]) {
                return true;
            }
        }
        return false;
    }

    private boolean containsId(long id) {
        return findSlot(id) >= 0;
    }

    private int findSlot(long id) {
        for (int i = 0; i < CAPACITY; i++) {
            if (occupied[i] && ids[i] == id) {
                return i;
            }
        }
        return -1;
    }

    private int findFreeSlot() {
        for (int i = 0; i < CAPACITY; i++) {
            if (!occupied[i]) {
                return i;
            }
        }
        return -1;
    }

    private int findOldestSlot(boolean heartbeatOnly) {
        int oldest = -1;
        for (int i = 0; i < CAPACITY; i++) {
            if (!occupied[i]) {
                continue;
            }
            if (heartbeatOnly && !heartbeat[i]) {
                continue;
            }
            if (oldest < 0 || sentAt[i] < sentAt[oldest]) {
                oldest = i;
            }
        }
        return oldest;
    }
}
