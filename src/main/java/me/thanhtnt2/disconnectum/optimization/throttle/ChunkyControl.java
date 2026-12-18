package me.thanhtnt2.disconnectum.optimization.throttle;

import java.util.List;

interface ChunkyControl {

    List<String> runningWorlds();

    boolean isRunning(String world);

    boolean pause(String world);

    boolean resume(String world);

    boolean isSavedTaskCancelledOrMissing(String world);
}
