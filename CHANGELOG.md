# Changelog

## [2.0.0]

### Added
- **Off-tick stall heartbeat (`StallHeartbeatService` + `StallSensor`)**: sends protocol-safe heartbeats on the Netty EventLoop during active server tick freezes (after `heartbeatTriggerMillis = 8000 ms`, every `10000 ms`, up to `maxStallGraceSeconds = 60 s`) so even unmodded remote and LAN clients survive past vanilla's 30 s read timeout.
- **Channel-init Netty read timeout (`ServerConnectionChannelMixin`, `ClientConnectionChannelMixin`)**: raises TCP `ReadTimeoutHandler` before Login and Configuration phases on both server and client (default 90 s), using `max(existing, configured)` so higher values from mods like PacketFixer are never lowered.
- **Login phase timeout extension (`ServerLoginPacketListenerMixin`)**: extends vanilla's 600-tick (30 s) slow-login timeout up to `keepAlive.loginTimeoutSeconds` (default 90 s).
- **Bounded, deadlock-safe ServerWatchdog grace (`ServerWatchdogMixin` + `WatchdogGuard`)**: extends dedicated server `max-tick-time` by up to `+30 s` (90 s hard cap) while the server thread is making progress and `findDeadlockedThreads()` reports no deadlock. Automatically defers to TT20.
- **Per-connection `KeepAliveChallengeRing`**: thread-safe ring buffer of up to 16 in-flight keep-alive challenges with separate RTT timestamps, eliminating the server/Netty data race and ping corruption while enforcing a hard `maxStallGraceSeconds` cap so dead peers still disconnect.
- **Split client config (`config/disconnectum-client.toml`)**: moved `clientReadTimeoutSeconds` and `fastReplyOnRemote` into a dedicated `CLIENT` config.
- **Soft-dependency compatibility layer (`CompatRegistry`, `COMPATIBILITY.md`)**: runtime detection for Chunky, MineColonies, PacketFixer, ThreadTweak, ModernFix, TT20, Krypton FNP, ServerCore, Connectivity, C2ME, and Moonrise, plus opt-out MineColonies tick-rate slowness clamp (`mineColonies.enabled = true`, `maxSlownessFactorWhileOverloaded = 1.0`).
- **`ServerLoadView` stall telemetry**: default `currentStallMillis()` and `isStalling()` methods (plus `DisconnectumApi.getCurrentStallMillis()` / `isServerStalling()`), keeping 1.1.0 API binary/source compatibility.
- **`DisconnectumMixinPlugin`** (`IMixinConfigPlugin`) with `"required": true` in `disconnectum.mixins.json` and clean client/common mixin separation.

### Changed
- **NeoForge version range widened** from `[21.1.264,)` to `[21.1.0,)` so Disconnectum loads on standard 1.21.1 modpacks.
- **`WorkerThreadGovernor` defaults** now target only `["Chunky-"]` instead of lowering vanilla's shared `Worker-Main-` pool 24/7 (which caused chunk-load priority inversion on 4-thread CPUs). Lowering `Worker-Main-` only while overloaded is opt-in and auto-defers to ThreadTweak; target priority is clamped strictly below the server thread's priority.
- **`ChunkyThrottle`** distinguishes manual `/disconnectum chunky stop` from automatic overload holds, adds adaptive resume backoff (`8 s -> 15 s -> 30 s`) in `AUTO` mode, deduplicates pause calls, stops burning retry attempts while tasks are winding down, and wires `releaseAll()` cleanly when switching to `OFF` or disabling the mod.
- **`ServerLoadMonitor`** uses `TickRateManager` for its target tick duration, caps rather than drops unpaused `>2000 ms` inter-tick stalls (while ignoring true singleplayer ESC pauses via `StallSensor`), floors `smoothedLagMillis >= 0` to avoid catch-up poisoning, tracks an interval-union recent stall window (covering ticks, autosaves, `runAllTasks()`, multi-tick slowdowns, and JVM freezes), and resets all counters cleanly per world.
- **`HiccupMeter`** excludes concurrent GC cycle beans (`G1 Concurrent GC`, `ZGC Cycles`, `Shenandoah Cycles`), feeds detected STW freezes into `ServerLoadMonitor`, supports live toggling off, and joins its daemon thread cleanly on stop.
- **`ConfigPreset.OFF`** now explicitly disables threads, off-tick heartbeat, watchdog grace, MineColonies compat, and hiccup meter. `ConfigPreset.BALANCED` keeps `ChunkyMode.ASK`.

### Fixed
- Fixed keep-alive guard missing autosave (`saveEverything`), inter-tick task drains (`runAllTasks`), multi-tick slowdowns, `checkIfClosed` Play/Configuration transitions, and whole-JVM freezes.
- Fixed `ServerLoadMonitor.currentTickElapsedMillis()` cross-thread evaluation race that could return negative durations.
- Fixed `DisconnectumCommand` catching `IllegalStateException` while NeoForge `ModConfigSpec.ConfigValue#set` threw `NullPointerException` before config load.
- Fixed `.gameRestart()` stale snapshot on `chunky.maxWorkingCount` after `/disconnectum preset` and missing restart notice when switching to `preset off`.
- Fixed `ServerLoadEvents.deactivate()` firing unbalanced `onOverloadEnd` calls without `OverloadStateChangedEvent` and leaving `HiccupMeter` running when toggled off live.
- Fixed `WorkerThreadGovernor` dead-thread count drift and failure to restore threads when prefixes were removed.
- Fixed `FastKeepAliveHandler` raw `channel.writeAndFlush` protocol hazard and `DisconnectumClient` check-then-act Netty pipeline races.
- Fixed `ModConfigEvent` subscription firing on `Unloading` instead of only `Loading` / `Reloading`.

### Removed
- `keepAlive.forgiveSingleplayerOwner` (redundant on MC 1.21.1, which already exempts the singleplayer owner in vanilla `ServerCommonPacketListenerImpl`).
- `ServerKeepAliveMixin` (replaced by `ServerCommonPacketListenerMixin`, `ServerLoginPacketListenerMixin`, channel-init mixins, and `ServerWatchdogMixin`).

### Upgrade notes
- Delete `config/disconnectum-common.toml` or run `/disconnectum preset balanced` and remove `"Worker-Main-"` from `threads.threadNamePrefixes`.
- Client timeout settings now live in `config/disconnectum-client.toml`.

---

## [1.1.0]

### Added
- `/disconnectum debug`: counters for every part of the mod (monitor ticks, keep-alive hook calls and verdicts, Chunky
  integration state, lowered thread count, freeze meter). The keep-alive hook also logs one line the first time it runs, so
  the log proves the mixin was applied.
- Freeze meter (`diagnostics.hiccupMeter`): a tiny daemon thread that detects whole-game freezes and tells garbage
  collection apart from memory swapping / CPU starvation.
- Client option `keepAlive.clientReadTimeoutSeconds` to replace vanilla's 30 s read timeout on remote servers (default 0 = vanilla).
- Unit tests for the load monitor, the keep-alive decision and the presets; CI now uploads the built jar as an artifact.
- `issueTrackerURL` and `displayURL` in the mod metadata.

### Changed
- Keep-alive stall rule is now precise: a timeout is postponed only when the tick that is running right now covers almost the
  whole waiting time, i.e. the server thread had no chance to process the reply. Previously any tick longer than
  `serverStallMillis` qualified.
- The loop-lag average is signed (clamped at zero only when read), so timer jitter and catch-up ticks no longer produce
  false lag on machines with a coarse sleep timer.
- Turning the mod off (`enabled = false` or `/disconnectum preset off`) now really switches it off: held Chunky tasks are
  continued, lowered thread priorities are restored, the freeze meter stops.
- Worker thread priorities are remembered and restored when the feature is switched off or the world closes; a priority
  another mod changed in the meantime is left alone.
- The Chunky warning is sent only to players who may use the buttons (operators and the singleplayer owner).
- `keepAlive.clientFastReply` was replaced by `keepAlive.fastReplyOnRemote` and is now **off by default**. Vanilla already
  replies from the network thread and only delays the reply while the window is frozen, so the handler (which swallows the
  packet) is a niche safeguard.
- Mixin target is only `keepConnectionAlive` (the 1.21.1 name); the old fallback name was removed.
- Documentation: keep-alive behaviour described accurately, Chunky default (50) noted as the 1.4.23 value, compatibility
  notes for TimeOutOut / TimeOutFix / RandomPatches.

### Fixed
- `ChunkyProvider.get()` throws `IllegalStateException` while Chunky is not loaded; this is now treated as "not ready"
  instead of being logged as an error every second.
- Any other failure while talking to Chunky is logged once with its stack trace; after three failures in a row the
  integration is disabled for the session instead of flooding the log.
- The thread sweep after server start ignored the master switch.

### Upgrade notes
- The config option `keepAlive.clientFastReply` is gone; `keepAlive.fastReplyOnRemote` (default false) replaces it. Delete
  the old line or let the game rewrite the file.

## [1.0.1]

### Added
- `chunky.mode` option with three modes: `ASK` (default), `AUTO` and `OFF`.
- Clickable chat warning in `ASK` mode with **[Continue Chunky]** and **[Stop Chunky]** buttons, shown only when the
  server stays overloaded while a Chunky task is running.
- Options `chunky.warnAfterSeconds`, `chunky.warnRepeatSeconds` and `chunky.ignoreMinutes`.
- Commands: `/disconnectum chunky continue`, `/disconnectum chunky stop`, `/disconnectum chunky mode ask|auto|off`
  and `/disconnectum preset relaxed|balanced|strict|off`. Allowed for operators and for the singleplayer world owner.
- Config presets (`relaxed`, `balanced`, `strict`, `off`) that are saved to the config file and applied immediately.
- English and Vietnamese translations for the new messages and config screen entries.
- Detailed `README.md`: features, commands, presets, full config reference, compatibility notes and recommendations.
- `CHANGELOG.md` (this file).

### Changed
- Chunky is no longer paused automatically by default. Automatic pausing is now the opt-in `AUTO` mode.
- `monitor.startupGraceSeconds` now defaults to `0` (was `30`). It is mainly useful together with `chunky.mode = AUTO`.
- The mod description in `neoforge.mods.toml` is now short; the details moved to the README.

### Fixed
- The server-side keep-alive mixin never applied in 1.0.0 because the hook targeted `keepConnection`. In the 1.21.1
  Mojang mappings the method is `keepConnectionAlive`. The old name is kept as a fallback.

### Removed
- `chunky.pauseWhenOverloaded` (replaced by `chunky.mode`).

### Upgrade notes
- An existing `config/disconnectum-common.toml` keeps its old values. Run `/disconnectum preset balanced`, or delete the
  file and restart, to get the new defaults.
- `chunky.maxWorkingCount` is read by Chunky once at startup, so changing it needs a full game restart.

## [1.0.0]

### Added
- Server load monitor with hysteresis (smoothed tick time, loop lag and spike detection).
- Chunky integration through its public API (reflection only): pauses tasks while the server is overloaded and continues
  them afterwards, and limits Chunky's simultaneous chunk requests through `chunky.maxWorkingCount`.
- Worker thread priority lowering for `Worker-Main-*` and `Chunky-*` threads.
- Keep-alive guard: a server-side mixin and a client-side Netty handler for remote servers.
- Addon API: `DisconnectumApi`, `BackgroundWorkThrottle` and `OverloadStateChangedEvent`.
- `/disconnectum status` command, common config and in-game config screen.
