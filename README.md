# Disconnectum

NeoForge 1.21.1 · Java 21 · NeoForge 21.1.0+ · MIT · author: thanhtnt2 · version 2.0.0

Keeps lag spikes, heavy chunk generation, autosaves, and server stalls from kicking players with *"Timed out"* or *"Connection Lost / Disconnected"* across singleplayer, Open-to-LAN / relay tunnels, and dedicated servers.

> Disconnectum stops **lag from turning into a false disconnect**. It cannot fix an exception crash from another mod, and it intentionally refuses to hide real JVM deadlocks. Check the crash report first if the server exits.

---

## Architecture

```mermaid
flowchart TD
    Tick["Server Tick Loop (Pre / Post / Autosave / Tasks)"] --> Monitor["ServerLoadMonitor (EMA tick + loop lag + stall window)"]
    Sensor["StallSensor (off-tick poll + pause check)"] --> Monitor
    Hiccup["HiccupMeter (STW GC vs OS/swap freeze)"] --> Monitor

    Monitor --> Bus["OverloadStateChangedEvent & BackgroundWorkThrottle API"]
    Bus --> Throttles["Optional Throttles (Chunky, addons, soft-compat)"]
    Bus --> Governor["WorkerThreadGovernor (priority cap + restore)"]

    Sensor -->|"stall >= trigger"| Heartbeat["StallHeartbeatService (Netty EventLoop, bounded)"]
    Monitor --> Guard["KeepAliveGuard & ChallengeRing (Play + Config + Login)"]
    Channel["Netty Channel Init (Server & Client TCP)"] --> ReadTO["ReadTimeoutHandler (max-never-lower)"]
    Watchdog["ServerWatchdog (Dedicated)"] --> WGuard["WatchdogGuard (deadlock + progress check, hard cap)"]

    Heartbeat --> Clients["Remote / LAN Clients (including unmodded)"]
    Guard --> Clients
```

For third-party mod details (Chunky, MineColonies, PacketFixer, ThreadTweak, ModernFix, TT20, e4mc/Essential, C2ME/Moonrise), see [COMPATIBILITY.md](COMPATIBILITY.md).

---

## How it works

### 1. Load monitor, stall sensor, and freeze meter
- **`ServerLoadMonitor`** tracks smoothed tick duration and loop lag relative to Minecraft's actual `TickRateManager` target (so `/tick rate` and `/tick sprint` do not produce false lag). Unpaused inter-tick gaps (such as `saveEverything()` autosaves or heavy `runAllTasks()` drains) are capped rather than dropped, while true singleplayer ESC pauses are ignored.
- **`StallSensor`** runs on a lightweight daemon thread (`Disconnectum-StallSensor`) and notices active stalls *while* the tick thread is stuck, feeding live stall duration into the monitor and triggering off-tick heartbeats before remote clients hit their 30 s read timeout.
- **`HiccupMeter`** measures whole-JVM freezes (`Disconnectum-Hiccup`) and filters out concurrent GC cycle beans (`G1 Concurrent GC`, `ZGC Cycles`, `Shenandoah Cycles`) so stop-the-world GC pauses are distinguished cleanly from memory swapping or CPU starvation. Detected freezes are recorded in the stall window so keep-alive forgiveness accounts for them too.

### 2. Multi-phase keep-alive, off-tick heartbeat, and channel-init read timeouts
- **Channel-init `ReadTimeoutHandler` (Server & Client TCP)**: applied when the TCP channel initializes, covering **Login**, **Configuration** (modded registry/tag sync), and **Play** phases. Always uses `max(existing, configured)` so higher timeouts from other mods are never lowered. In-memory `LocalChannel` connections are untouched.
- **Login phase (`ServerLoginPacketListenerMixin`)**: extends vanilla's 600-tick (30 s) slow-login kick up to `keepAlive.loginTimeoutSeconds` (default 90 s).
- **Play & Configuration keep-alive (`ServerCommonPacketListenerMixin` + `KeepAliveChallengeRing`)**: synchronizes keep-alive state between the server thread and Netty I/O thread, tracks up to 16 in-flight challenge IDs without corrupting ping RTT, covers stalls inside ticks, between ticks, across multi-tick slowdowns, and during Play/Configuration transitions (`checkIfClosed`), and stops forgiving at `keepAlive.maxStallGraceSeconds` (default 60 s) so genuinely dead connections still drop.
- **Off-tick stall heartbeat (`StallHeartbeatService`, on by default)**: once a tick stall lasts `heartbeatTriggerMillis` (8 s), sends periodic protocol-safe heartbeats every `heartbeatIntervalMillis` (10 s) on the Netty EventLoop up to `maxStallGraceSeconds` (60 s). This keeps **unmodded** remote and LAN clients past their vanilla 30 s read timeout while the server recovers.

### 3. Bounded, deadlock-safe ServerWatchdog grace (Dedicated servers)
On dedicated servers, `WatchdogGuard` can extend `server.properties`'s `max-tick-time` (default 60 s) by up to `watchdog.graceSeconds` (default +30 s -> 90 s hard ceiling) **only** when:
1. `ThreadMXBean.findDeadlockedThreads()` reports no JVM deadlock involving the server thread, and
2. The server thread is still making progress (running or advancing CPU time / stack frames, not frozen indefinitely in a stagnant wait).

If a real deadlock is detected or the hard ceiling is reached, Disconnectum steps aside immediately so vanilla `ServerWatchdog` writes the thread dump and exits normally. Automatically defers when TT20 is installed (`watchdog.deferToTt20 = true`).

### 4. Background work throttling & worker thread priority
- **Chunky integration** (`ASK` default, `AUTO`, `OFF`): reflection-only bridge against Chunky's public API with zero hard dependency. `ASK` sends clickable **[Continue Chunky]** / **[Stop Chunky]** buttons to ops and the singleplayer owner; `AUTO` pauses during overload and resumes with adaptive backoff (`8s -> 15s -> 30s`) without abandoning tasks that take more than 15 s to wind down. Manual `/disconnectum chunky stop` stays stopped until you resume it.
- **Worker thread governor**: lowers only `Chunky-` threads by default so vanilla's shared `Worker-Main-` chunk/lighting pool is not starved on low-core CPUs. Lowering `Worker-Main-` only while overloaded is opt-in (`threads.lowerMainWorkersOnlyWhileOverloaded = false`) and auto-defers to ThreadTweak. Priorities are always clamped strictly below the server thread's priority and restored on disable or server stop.
- **Addon API (`me.thanhtnt2.disconnectum.optimization.api`)**: `DisconnectumApi`, `BackgroundWorkThrottle`, `ServerLoadSnapshot`, `ServerLoadView` (including `currentStallMillis()` and `isStalling()`), and `OverloadStateChangedEvent`.

---

## Commands

Available to operators (permission level 2) and the singleplayer world owner even with cheats disabled.

| Command | Effect |
|---------|--------|
| `/disconnectum status` | Smoothed tick time, loop lag, peak tick, live stall time, overload state, held Chunky worlds. |
| `/disconnectum debug` | Active hook/heartbeat/watchdog/throttle counters, detected companion mods, lowered threads, freeze meter. |
| `/disconnectum chunky continue` | Resume held Chunky tasks and mute warnings/auto-pause for `ignoreMinutes`. |
| `/disconnectum chunky stop` | Pause running Chunky tasks and keep them paused until you run `continue`. |
| `/disconnectum chunky mode ask\|auto\|off` | Switch Chunky mode immediately and save to config. |
| `/disconnectum preset relaxed\|balanced\|strict\|off` | Apply and save a preset immediately. |

### Presets

| Option | `relaxed` | `balanced` (default) | `strict` | `off` |
|--------|-----------|----------------------|----------|-------|
| `enabled` | true | true | true | **false** |
| `monitor.enterTickMillis` / `exitTickMillis` | 50 / 40 | 45 / 35 | 40 / 30 | 45 / 35 |
| `monitor.enterLagMillis` / `exitLagMillis` | 30 / 5 | 15 / 3 | 10 / 2 | 15 / 3 |
| `monitor.spikeTickMillis` | 2500 | 1500 | 1000 | 1500 |
| `monitor.startupGraceSeconds` | 0 | 0 | 30 | 0 |
| `chunky.mode` | `ASK` | `ASK` | `AUTO` | `OFF` |
| `chunky.maxWorkingCount` | 16 | 8 | 4 | 0 |
| `threads.lowerWorkerPriority` / `workerPriority` | true / 4 | true / 3 | true / 2 | false / 5 |
| `keepAlive.forgiveServerStalls` / `offTickHeartbeat` | true / true | true / true | true / true | false / false |
| `keepAlive.serverStallMillis` / `maxStallGraceSeconds` | 5000 / 60 | 3000 / 60 | 2000 / 90 | 3000 / 60 |
| `watchdog.enabled` / `graceSeconds` | true / 30 | true / 30 | true / 60 | false / 0 |
| `mineColonies.enabled` | true | true | true | false |
| `diagnostics.hiccupMeter` | true | true | true | false |

---

## Configuration

Disconnectum 2.0.0 splits settings into two files (also editable via **Mods -> Disconnectum -> Config**):

### Common / Server (`config/disconnectum-common.toml`)
- Root: `enabled` (`true`), `logTransitions` (`true`).
- `[monitor]`: `enterTickMillis` (`45.0`), `exitTickMillis` (`35.0`), `enterLagMillis` (`15.0`), `exitLagMillis` (`3.0`), `smoothingFactor` (`0.1`), `spikeTickMillis` (`1500.0`), `recoveryTicks` (`40`), `minThrottleMillis` (`3000`), `lagSampleCapMillis` (`2000`), `startupGraceSeconds` (`0`).
- `[chunky]`: `mode` (`ASK`), `warnAfterSeconds` (`10`), `warnRepeatSeconds` (`90`), `ignoreMinutes` (`10`), `maxWorkingCount` (`8`, restart required).
- `[threads]`: `lowerWorkerPriority` (`true`), `workerPriority` (`3`), `scanIntervalTicks` (`100`), `threadNamePrefixes` (`["Chunky-"]`), `lowerMainWorkersOnlyWhileOverloaded` (`false`), `overrideThreadMods` (`false`).
- `[keepAlive]`: `forgiveServerStalls` (`true`), `serverStallMillis` (`3000`), `maxStallGraceSeconds` (`60`), `offTickHeartbeat` (`true`), `heartbeatTriggerMillis` (`8000`), `heartbeatIntervalMillis` (`10000`), `serverReadTimeoutSeconds` (`90`), `loginTimeoutSeconds` (`90`).
- `[watchdog]`: `enabled` (`true`), `graceSeconds` (`30`), `deferToTt20` (`true`).
- `[mineColonies]`: `enabled` (`true`), `maxSlownessFactorWhileOverloaded` (`1.0`).
- `[diagnostics]`: `hiccupMeter` (`true`), `hiccupThresholdMillis` (`1000`), `stallSensorIntervalMillis` (`250`).

### Client (`config/disconnectum-client.toml`)
- `[keepAlive]`:
  - `clientReadTimeoutSeconds` (`90`, `0` = vanilla 30 s): applied at TCP channel init for Login, Configuration, and Play.
  - `fastReplyOnRemote` (`false`): opt-in fast reply on the client Netty thread during window-drag freezes.

### Upgrading from 1.1.0
- Client options (`clientReadTimeoutSeconds`, `fastReplyOnRemote`) moved out of `disconnectum-common.toml` into `disconnectum-client.toml`.
- `keepAlive.forgiveSingleplayerOwner` was removed (Minecraft 1.21.1 already exempts the singleplayer owner in vanilla).
- `threads.threadNamePrefixes` now defaults to `["Chunky-"]` instead of `["Worker-Main-", "Chunky-"]`. If you have an existing 1.1.0 config, delete `config/disconnectum-common.toml` or remove `"Worker-Main-"` from `threadNamePrefixes` to avoid starving vanilla chunk workers.
