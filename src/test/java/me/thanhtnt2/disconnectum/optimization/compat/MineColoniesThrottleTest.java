package me.thanhtnt2.disconnectum.optimization.compat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesBridge.MineColoniesBridgeException;
import me.thanhtnt2.disconnectum.optimization.compat.MineColoniesThrottle.BridgeState;
import me.thanhtnt2.disconnectum.optimization.config.DisconnectumConfig;

final class MineColoniesThrottleTest {

    private static final class FakeSlownessControl implements SlownessControl {
        double value = 1.0D;
        int reads;
        int writes;
        boolean failOnWrite;

        @Override
        public double readSlownessFactor() {
            reads++;
            return value;
        }

        @Override
        public void writeSlownessFactor(double next) {
            if (failOnWrite) {
                throw new MineColoniesBridgeException("boom", new IllegalAccessException("denied"));
            }
            writes++;
            value = next;
        }
    }

    @Test
    void doesNothingWhenServerHealthy() {
        FakeSlownessControl control = new FakeSlownessControl();
        control.value = 4.5D;
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> control);

        assertFalse(throttle.onServerTickPreLowest(false, 1.0D));
        assertEquals(4.5D, control.value);
        assertEquals(0, control.reads);
        assertEquals(0, control.writes);
        assertEquals(0L, throttle.clampCount());
    }

    @Test
    void clampsLagAmplificationWhenOverloaded() {
        FakeSlownessControl control = new FakeSlownessControl();
        control.value = 5.0D;
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> control);

        assertTrue(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(BridgeState.READY, throttle.bridgeState());
        assertEquals(1.0D, control.value);
        assertEquals(5.0D, throttle.lastObservedFactor());
        assertEquals(1.0D, throttle.lastClampedFactor());
        assertEquals(1L, throttle.clampCount());

        // already at or below cap -> no redundant write
        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(1, control.writes);
    }

    @Test
    void enforcesSafePositiveFloorAgainstZeroOrNegativeCap() {
        FakeSlownessControl control = new FakeSlownessControl();
        control.value = 3.0D;
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> control);

        assertTrue(throttle.onServerTickPreLowest(true, 0.0D));
        assertEquals(MineColoniesThrottle.MIN_SLOWNESS_CAP, control.value);

        control.value = 2.0D;
        assertTrue(throttle.onServerTickPreLowest(true, -5.0D));
        assertEquals(MineColoniesThrottle.MIN_SLOWNESS_CAP, control.value);

        control.value = 2.0D;
        assertTrue(throttle.onServerTickPreLowest(true, Double.NaN));
        assertEquals(1.0D, control.value);
    }

    @Test
    void marksNotInstalledWhenModAbsent() {
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> false, FakeSlownessControl::new);

        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(BridgeState.NOT_INSTALLED, throttle.bridgeState());
    }

    @Test
    void marksIncompatibleOnMissingFieldAndStopsRetrying() {
        int[] attempts = {0};
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> {
            attempts[0]++;
            throw new NoSuchFieldException("slownessFactor");
        });

        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(BridgeState.INCOMPATIBLE, throttle.bridgeState());
        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(1, attempts[0]);
    }

    @Test
    void permanentlyDisablesAfterRuntimeReflectionError() {
        FakeSlownessControl control = new FakeSlownessControl();
        control.value = 4.0D;
        control.failOnWrite = true;
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> control);

        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(BridgeState.DISABLED_AFTER_ERRORS, throttle.bridgeState());

        control.failOnWrite = false;
        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(1, control.reads);

        // server stop clears session stats and lets fresh world retry after transient failure
        throttle.onServerStopped();
        assertEquals(BridgeState.NOT_CHECKED, throttle.bridgeState());
        assertEquals(0L, throttle.clampCount());
        assertTrue(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(1L, throttle.clampCount());
        throttle.onServerStopped();
        assertEquals(0L, throttle.clampCount());
    }

    @Test
    void bridgeResolvesRealStaticDoubleField() throws Exception {
        SampleStateMachine.slownessFactor = 4.2D;
        MineColoniesBridge bridge = MineColoniesBridge.create(SampleStateMachine.class);
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> bridge);

        assertTrue(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(1.0D, SampleStateMachine.slownessFactor);
    }

    @Test
    void bridgeRejectsFinalOrWrongTypeField() {
        MineColoniesThrottle throttle = new MineColoniesThrottle(
                () -> true, () -> MineColoniesBridge.create(BrokenStateMachine.class));

        assertFalse(throttle.onServerTickPreLowest(true, 1.0D));
        assertEquals(BridgeState.INCOMPATIBLE, throttle.bridgeState());
    }

    @Test
    void respectsConfigAndModEnabledFlags() {
        FakeSlownessControl control = new FakeSlownessControl();
        control.value = 5.0D;
        MineColoniesThrottle throttle = new MineColoniesThrottle(() -> true, () -> control);

        assertFalse(throttle.onServerTickPreLowest(new DisconnectumConfig.MineColonies(false, 1.0D), true, true));
        assertFalse(throttle.onServerTickPreLowest(new DisconnectumConfig.MineColonies(true, 1.0D), false, true));
        assertEquals(5.0D, control.value);

        assertTrue(throttle.onServerTickPreLowest(new DisconnectumConfig.MineColonies(true, 1.0D), true, true));
        assertEquals(1.0D, control.value);
    }

    public static final class SampleStateMachine {
        public static double slownessFactor = 1.0D;
    }

    public static final class BrokenStateMachine {
        public static final double slownessFactor = 1.0D;
    }
}
