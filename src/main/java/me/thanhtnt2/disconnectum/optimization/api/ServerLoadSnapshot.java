package me.thanhtnt2.disconnectum.optimization.api;

public record ServerLoadSnapshot(
        double smoothedTickMillis,
        double smoothedLagMillis,
        double peakTickMillis,
        boolean overloaded,
        long overloadedForMillis) {

    public static final ServerLoadSnapshot IDLE = new ServerLoadSnapshot(0.0D, 0.0D, 0.0D, false, 0L);
}
