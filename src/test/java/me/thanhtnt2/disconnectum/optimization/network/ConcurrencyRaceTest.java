package me.thanhtnt2.disconnectum.optimization.network;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.network.KeepAliveChallengeRing.MatchResult;

class ConcurrencyRaceTest {

    private static final int DUAL_THREAD_CYCLES = 100_000;
    private static final int TRI_THREAD_CYCLES = 40_000;

    @Test
    void dualThreadServerAndNettyRacePreservesPingAndPendingAcross100kCycles() throws Exception {
        KeepAliveChallengeRing ring = new KeepAliveChallengeRing(1_000L, 50);
        BlockingQueue<long[]> wire = new ArrayBlockingQueue<>(1);
        CountDownLatch ack = new CountDownLatch(1);
        AtomicInteger matchedCount = new AtomicInteger();
        AtomicInteger corruptedPing = new AtomicInteger();
        AtomicInteger negativePing = new AtomicInteger();
        AtomicInteger lostPending = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread nettyIo = new Thread(() -> {
            try {
                for (int i = 0; i < DUAL_THREAD_CYCLES; i++) {
                    long[] challenge = wire.take();
                    long id = challenge[0];
                    long sentAt = challenge[1];
                    long expectedRtt = 35L + (i & 63);
                    long receivedAt = sentAt + expectedRtt;

                    MatchResult res = ring.matchReply(id, receivedAt);
                    if (!res.matched()) {
                        lostPending.incrementAndGet();
                        continue;
                    }
                    matchedCount.incrementAndGet();
                    if (res.rttMillis() < 0L || res.updatedLatencyMillis() < 0) {
                        negativePing.incrementAndGet();
                    }
                    if (res.rttMillis() != expectedRtt) {
                        corruptedPing.incrementAndGet();
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            } finally {
                ack.countDown();
            }
        }, "test-netty-io");

        nettyIo.start();

        long clock = 10_000L;
        for (int i = 0; i < DUAL_THREAD_CYCLES; i++) {
            long id = clock;
            ring.recordChallenge(id, clock);
            if (!ring.hasVanillaPending()) {
                // reply cannot arrive before wire.put, so pending must be visible immediately
                lostPending.incrementAndGet();
            }
            if ((i & 7) == 0) {
                ring.beginGraceIfAbsent(clock + 15_000L);
            }
            wire.put(new long[] { id, clock });
            clock += 200L;
        }

        assertTrue(ack.await(30, TimeUnit.SECONDS), "Netty IO thread timed out");
        nettyIo.join(5_000L);

        assertNull(failure.get(), () -> "Unexpected worker error: " + failure.get());
        assertEquals(DUAL_THREAD_CYCLES, matchedCount.get());
        assertEquals(0, corruptedPing.get());
        assertEquals(0, negativePing.get());
        assertEquals(0, lostPending.get());
        assertFalse(ring.hasVanillaPending());
        assertEquals(0, ring.pendingCount());
        assertTrue(ring.latencyMillis() >= 35 && ring.latencyMillis() <= 98);
    }

    @Test
    void threeThreadServerHeartbeatAndNettyRaceNeverEvictsVanillaOrCorruptsPing() throws Exception {
        KeepAliveChallengeRing ring = new KeepAliveChallengeRing(1_000L, 40);
        BlockingQueue<long[]> wire = new ArrayBlockingQueue<>(64);
        CountDownLatch producersDone = new CountDownLatch(2);
        CountDownLatch consumerDone = new CountDownLatch(1);
        AtomicInteger vanillaMatched = new AtomicInteger();
        AtomicInteger heartbeatMatched = new AtomicInteger();
        AtomicInteger negativePing = new AtomicInteger();
        AtomicInteger mismatchedRtt = new AtomicInteger();
        AtomicInteger missedVanilla = new AtomicInteger();
        AtomicReference<Throwable> failure = new AtomicReference<>();

        Thread nettyIo = new Thread(() -> {
            try {
                while (producersDone.getCount() > 0 || !wire.isEmpty()) {
                    long[] item = wire.poll(10, TimeUnit.MILLISECONDS);
                    if (item == null) {
                        continue;
                    }
                    long id = item[0];
                    long sentAt = item[1];
                    long isVanilla = item[2];
                    long expectedRtt = 25L;
                    MatchResult res = ring.matchReply(id, sentAt + expectedRtt);
                    if (res.matched()) {
                        if (isVanilla == 1L) {
                            vanillaMatched.incrementAndGet();
                        } else {
                            heartbeatMatched.incrementAndGet();
                        }
                        if (res.rttMillis() < 0L || res.updatedLatencyMillis() < 0) {
                            negativePing.incrementAndGet();
                        }
                        if (res.rttMillis() != expectedRtt) {
                            mismatchedRtt.incrementAndGet();
                        }
                    } else if (isVanilla == 1L) {
                        missedVanilla.incrementAndGet();
                    }
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            } finally {
                consumerDone.countDown();
            }
        }, "test-netty-tri");

        Thread serverThread = new Thread(() -> {
            try {
                long t = 50_000L;
                for (int i = 0; i < TRI_THREAD_CYCLES; i++) {
                    // wait until previous vanilla challenge drains so only one vanilla challenge is in flight
                    while (ring.hasVanillaPending()) {
                        Thread.onSpinWait();
                    }
                    ring.recordChallenge(t, t);
                    ring.beginGraceIfAbsent(t + 15_000L);
                    wire.put(new long[] { t, t, 1L });
                    t += 50L;
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            } finally {
                producersDone.countDown();
            }
        }, "test-server-tri");

        Thread heartbeatThread = new Thread(() -> {
            try {
                long t = 50_010L;
                for (int i = 0; i < TRI_THREAD_CYCLES; i++) {
                    long id = ring.allocateHeartbeatChallenge(t);
                    wire.put(new long[] { id, t, 0L });
                    t += 50L;
                }
            } catch (Throwable t) {
                failure.compareAndSet(null, t);
            } finally {
                producersDone.countDown();
            }
        }, "test-heartbeat-tri");

        nettyIo.start();
        serverThread.start();
        heartbeatThread.start();

        assertTrue(producersDone.await(30, TimeUnit.SECONDS), "Producers timed out");
        assertTrue(consumerDone.await(30, TimeUnit.SECONDS), "Consumer timed out");
        serverThread.join(5_000L);
        heartbeatThread.join(5_000L);
        nettyIo.join(5_000L);

        assertNull(failure.get(), () -> "Unexpected worker error: " + failure.get());
        assertEquals(TRI_THREAD_CYCLES, vanillaMatched.get());
        assertTrue(heartbeatMatched.get() > 0);
        assertEquals(0, missedVanilla.get());
        assertEquals(0, negativePing.get());
        assertEquals(0, mismatchedRtt.get());
        assertFalse(ring.hasVanillaPending());
    }
}
