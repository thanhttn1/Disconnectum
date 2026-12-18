package me.thanhtnt2.disconnectum.optimization.monitor;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class HiccupMeterTest {

    @Test
    void stwCollectorFilterExcludesConcurrentAndCycleBeans() {
        assertTrue(HiccupMeter.isStwPauseCollector("G1 Young Generation"));
        assertTrue(HiccupMeter.isStwPauseCollector("G1 Old Generation"));
        assertTrue(HiccupMeter.isStwPauseCollector("ZGC Pauses"));
        assertTrue(HiccupMeter.isStwPauseCollector("Shenandoah Pauses"));
        assertTrue(HiccupMeter.isStwPauseCollector("PS Scavenge"));
        assertTrue(HiccupMeter.isStwPauseCollector("PS MarkSweep"));

        assertFalse(HiccupMeter.isStwPauseCollector("G1 Concurrent GC"));
        assertFalse(HiccupMeter.isStwPauseCollector("ZGC Cycles"));
        assertFalse(HiccupMeter.isStwPauseCollector("ZGC Major Cycles"));
        assertFalse(HiccupMeter.isStwPauseCollector("Shenandoah Cycles"));
        assertFalse(HiccupMeter.isStwPauseCollector(""));
        assertFalse(HiccupMeter.isStwPauseCollector(null));
    }

    @Test
    void classifiesGcVsSystemFreeze() {
        assertEquals("garbage collection", HiccupMeter.classifyCause(2000L, 1200L));
        assertTrue(HiccupMeter.classifyCause(2000L, 100L).startsWith("system"));
    }

    @Test
    void rapidStopStartDoesNotLeakThreadsAndResetClearsState() {
        HiccupMeter meter = new HiccupMeter();
        try {
            for (int i = 0; i < 10; i++) {
                meter.start();
                assertTrue(meter.isRunning());
                meter.stop();
                assertFalse(meter.isRunning());
            }
            meter.reset();
            assertEquals(0L, meter.hiccupCount());
            assertEquals(0L, meter.worstHiccupMillis());
            assertEquals("none", meter.lastCause());

            long alive = Thread.getAllStackTraces().keySet().stream()
                    .filter(t -> "Disconnectum-Hiccup".equals(t.getName()) && t.isAlive())
                    .count();
            assertEquals(0L, alive);
        } finally {
            meter.stop();
        }
    }
}
