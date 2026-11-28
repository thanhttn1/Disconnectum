# Changelog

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
