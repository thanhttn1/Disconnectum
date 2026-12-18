package me.thanhtnt2.disconnectum.optimization.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig.KeepAlive;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveChallengeRing.MatchResult;
import me.thanhtnt2.disconnectum.optimization.network.KeepAliveGuard.Verdict;

class KeepAliveGuardTest {

    private static final KeepAlive DEFAULTS = new KeepAlive(
            true, 3_000, 60, true, 8_000, 10_000, 90, 90);

    @Test
    void singleTickStallIsForgiven() {
        assertEquals(Verdict.FORGIVE_STALL,
                KeepAliveGuard.evaluate(true, DEFAULTS, 20_000, 20_000, 5_000, 0, false));
    }

    @Test
    void interTickAutosaveOrJvmFreezeIsForgiven() {
        assertEquals(Verdict.FORGIVE_STALL,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 20_000, 5_000, 0, false));
    }

    @Test
    void multiTickSlowdownStaysForgivenUpToHardCap() {
        assertEquals(Verdict.FORGIVE_STALL,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 17_000, 3_500, 30_000, false));
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 17_000, 3_500, 60_000, false));
    }

    @Test
    void closedTransitionStallReturnsForgiveClosed() {
        assertEquals(Verdict.FORGIVE_CLOSED,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 16_000, 5_000, 0, true));
    }

    @Test
    void healthyServerDisconnectsSilentClientImmediately() {
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 50, 0, 0, false));
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, DEFAULTS, 1_500, 1_500, 1_500, 0, false));
    }

    @Test
    void monolithicFreezeBeyondMaxGraceCapDisconnects() {
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 75_000, 5_000, 0, false));
    }

    @Test
    void deadPeerIsReapedAfterPostStallReplyWindowOnRecoveredServer() {
        assertEquals(Verdict.FORGIVE_STALL,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 45_000, 0, 2_000, false));
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, DEFAULTS, 0, 45_000, 0, 5_000, false));
    }

    @Test
    void disabledModOrKeepAliveAlwaysDisconnects() {
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(false, DEFAULTS, 20_000, 20_000, 5_000, 0, false));
        KeepAlive off = new KeepAlive(false, 3_000, 60, false, 8_000, 10_000, 0, 30);
        assertEquals(Verdict.DISCONNECT,
                KeepAliveGuard.evaluate(true, off, 20_000, 20_000, 5_000, 0, false));
    }

    @Test
    void challengeRingSeparatesRttFromGraceAndPreventsPingCorruption() {
        KeepAliveChallengeRing ring = new KeepAliveChallengeRing(1_000L, 40);
        ring.recordChallenge(10_000L, 10_000L);
        assertTrue(ring.beginGraceIfAbsent(25_000L));
        assertFalse(ring.beginGraceIfAbsent(26_000L));
        assertEquals(1_000L, ring.graceElapsedMillis(26_000L));

        MatchResult result = ring.matchReply(10_000L, 26_120L);
        assertTrue(result.matched());
        assertEquals(16_120L, result.rttMillis());
        assertFalse(result.vanillaStillPending());
        assertEquals(-1L, ring.graceStartedMillis());
        assertEquals((40 * 3 + 16_120) / 4, result.updatedLatencyMillis());
    }

    @Test
    void heartbeatProbesNeverEvictActiveVanillaChallengeAndLateEvictedRepliesStaySafe() {
        KeepAliveChallengeRing ring = new KeepAliveChallengeRing(1_000L, 20);
        ring.recordChallenge(5_000L, 5_000L);
        long firstHeartbeat = 0L;
        long lastHeartbeat = 0L;
        for (int i = 0; i < KeepAliveChallengeRing.CAPACITY + 4; i++) {
            long id = ring.allocateHeartbeatChallenge(10_000L + i * 2_000L);
            assertNotEquals(0L, id);
            if (i == 0) {
                firstHeartbeat = id;
            }
            lastHeartbeat = id;
        }
        assertTrue(ring.hasVanillaPending());
        assertEquals(KeepAliveChallengeRing.CAPACITY, ring.pendingCount());

        // delayed reply for evicted first heartbeat is accepted once without clearing vanilla pending, and duplicates reject
        assertFalse(ring.matchReply(firstHeartbeat, 60_010L).matched());
        assertTrue(ring.consumeEvictedHeartbeatReply(firstHeartbeat, 60_010L));
        assertFalse(ring.consumeEvictedHeartbeatReply(firstHeartbeat, 60_020L));
        assertTrue(ring.hasVanillaPending());

        MatchResult hb = ring.matchReply(lastHeartbeat, 60_050L);
        assertTrue(hb.matched());
        assertTrue(hb.vanillaStillPending());

        MatchResult vanilla = ring.matchReply(5_000L, 60_060L);
        assertTrue(vanilla.matched());
        assertFalse(vanilla.vanillaStillPending());
        assertFalse(ring.hasVanillaPending());
    }

    @Test
    void duplicateAndUnknownChallengesAreRejected() {
        KeepAliveChallengeRing ring = new KeepAliveChallengeRing(1_000L, 0);
        ring.recordChallenge(1_234L, 1_234L);
        assertFalse(ring.matchReply(9_999L, 1_300L).matched());
        assertTrue(ring.matchReply(1_234L, 1_300L).matched());
        assertFalse(ring.matchReply(1_234L, 1_310L).matched());
    }

    @Test
    void heartbeatPingIdIsNonZero() {
        assertNotEquals(0, StallHeartbeatService.HEARTBEAT_PING_ID);
    }

    @Test
    void nettyTimeoutEnforcesMaxNeverLowerAndPreservesInfinite() {
        assertEquals(30L, NettyTimeoutUtil.readerIdleMillisToSeconds(30_000L));
        assertEquals(120L, NettyTimeoutUtil.readerIdleMillisToSeconds(120_000L));
        assertEquals(2L, NettyTimeoutUtil.readerIdleMillisToSeconds(1_500L));
        assertEquals(Long.MAX_VALUE, NettyTimeoutUtil.readerIdleMillisToSeconds(0L));
        assertEquals(Long.MAX_VALUE, NettyTimeoutUtil.readerIdleMillisToSeconds(-1_000L));

        assertTrue(NettyTimeoutUtil.shouldRaiseTimeout(NettyTimeoutUtil.readerIdleMillisToSeconds(30_000L), 90));
        assertFalse(NettyTimeoutUtil.shouldRaiseTimeout(NettyTimeoutUtil.readerIdleMillisToSeconds(120_000L), 90));
        assertFalse(NettyTimeoutUtil.shouldRaiseTimeout(NettyTimeoutUtil.readerIdleMillisToSeconds(0L), 90));
        assertFalse(NettyTimeoutUtil.shouldRaiseTimeout(30L, 0));
    }

    @Test
    void statsResetClearsAllCounters() {
        KeepAliveStats.reset();
        KeepAliveStats.recordHeartbeatSent();
        KeepAliveStats.recordLoginExtension();
        KeepAliveStats.recordFastReply();
        KeepAliveStats.recordReadTimeoutAdjusted();
        assertEquals(1L, KeepAliveStats.heartbeatsSent());
        assertEquals(1L, KeepAliveStats.loginExtensions());
        assertEquals(1L, KeepAliveStats.fastReplies());
        assertEquals(1L, KeepAliveStats.readTimeoutAdjustments());

        KeepAliveStats.reset();
        assertEquals(0L, KeepAliveStats.heartbeatsSent());
        assertEquals(0L, KeepAliveStats.loginExtensions());
        assertEquals(0L, KeepAliveStats.fastReplies());
        assertEquals(0L, KeepAliveStats.readTimeoutAdjustments());
    }
}
