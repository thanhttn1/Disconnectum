package me.thanhtnt2.disconnectum.optimization.api;

public interface ServerLoadView {

    ServerLoadSnapshot snapshot();

    default boolean isOverloaded() {
        return snapshot().overloaded();
    }

    default long currentStallMillis() {
        return 0L;
    }

    default boolean isStalling() {
        return currentStallMillis() > 0L;
    }
}
