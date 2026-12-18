# Third-Party Mod Compatibility

Disconnectum has zero hard mod dependencies. Every integration below is detected at runtime through `ModList` and degrades silently if the other mod is absent or updates its internals.

Run `/disconnectum debug` in-game to see which companion mods were detected and which deferrals or soft throttles are active.

---

## Chunky (`chunky`)

- **How it connects**: Pure reflection against Chunky's public API (`ChunkyProvider`, `ChunkyAPI`, `TaskLoader`). Nothing links against Chunky at compile time, keeping MIT (Disconnectum) and GPLv3 (Chunky) cleanly separated.
- **In-flight cap**: Sets the `chunky.maxWorkingCount` JVM property during `FMLCommonSetupEvent` (before Chunky loads `GenerationTask` on server start) unless you already passed `-Dchunky.maxWorkingCount=...` in your launcher arguments. Default is `8` instead of Chunky's `50`.
- **Modes**:
  - `ASK` (default in `balanced` and `relaxed`): warns ops / singleplayer host in chat with clickable `[Continue Chunky]` and `[Stop Chunky]` buttons when Chunky runs while overloaded. Manual stops stay paused until you run `/disconnectum chunky continue`.
  - `AUTO` (default in `strict`): pauses running tasks during overload and resumes them with adaptive backoff (`8s -> 15s -> 30s`) after recovery so Chunky does not flap pause/resume every few seconds.
  - `OFF`: leaves Chunky untouched and releases any auto-held tasks.
- **Wind-down & manual cancel**: Chunky's `pauseTask` sets a flag and lets in-flight chunks finish before saving and removing the task. Disconnectum waits out that wind-down without timing out, and stops retrying if you manually ran `/chunky cancel`.

---

## MineColonies (`minecolonies`)

- **No mixin conflict**: MineColonies ships no mixins and does not touch `ServerCommonPacketListenerImpl`, Netty timeouts, or `ServerWatchdog`.
- **AI lag-amplification clamp** (enabled by default): On NeoForge 1.21.1, MineColonies scales `TickRateStateMachine.slownessFactor` up to `5.0` when ticks exceed 50 ms, and divides transition delays by that factor (`tickRate / slownessFactor`) — meaning citizens and colonies run up to 5x *more* state checks per tick when the server is already lagging. When Disconnectum sees sustained overload, its reflection-only `MineColoniesThrottle` clamps `slownessFactor` back down to `1.0` (configurable, floored at `0.25`) so MineColonies stops feeding the lag spiral. When ticks are healthy, Disconnectum leaves `slownessFactor` alone.
- **Pathfinding thread**: MineColonies runs pathfinding on a single worker thread (`Minecolonies Pathfinding Worker #N`) backed by a bounded queue of 10,000 jobs. Disconnectum deliberately leaves this thread out of its default priority prefixes so it never starves behind chunk generation.
- **Colony sync & first-tick spikes**: Large colonies burst hundreds of citizen/building view packets on join or dimension change, and MineColonies runs recipe/compat discovery synchronously on tick #1. Disconnectum's off-tick stall heartbeat and extended channel read/login timeouts keep clients connected across those stalls.

---

## Network & Timeout Mods

### Packet Fixer (`packetfixer`)
- Packet Fixer raises vanilla's `keepConnectionAlive`, `ReadTimeoutHandler`, and `ServerLoginPacketListenerImpl` timeouts via `@ModifyConstant` (default `120s`), though on NeoForge 1.21.1 it does not change the server-side TCP `ReadTimeoutHandler`.
- **How Disconnectum coexists**:
  - Disconnectum uses non-exclusive `@Inject` hooks (never `@Overwrite` or `@Redirect`) at priority `1100`.
  - Both client and server Netty timeout hooks read the existing `IdleStateHandler` timeout and apply `max(existing, configured)` — Disconnectum will never silently lower Packet Fixer's 120s timeout down to a smaller value.

### Krypton FNP (`krypton_fnp`)
- Replaces Netty compression (`decompress`/`compress`), encryption (`decrypt`/`encrypt`), and frame prepender/decoder handlers, while keeping `timeout` and `packet_handler` intact. Fully compatible with Disconnectum's channel-init timeout hook and optional fast keep-alive handler.

### Connectivity / Timeout Fixes (`connectivity`)
- Coexists through non-exclusive `@Inject` hooks and `max(existing, configured)` read-timeout handling. If both mods extend login/keep-alive timeouts, Disconnectum's bounded stall grace and off-tick heartbeat still prevent false kicks without clobbering the other mod's constants.

### Essential / e4mc / LAN World Plug-n-Play
- Opening singleplayer to LAN over a tunnel exposes `IntegratedServer` over real TCP channels (`Channel` is not a `LocalChannel`), so remote friends hit vanilla's 15s keep-alive and 30s `ReadTimeoutHandler` even though the host is exempt.
- Disconnectum's channel-init `ReadTimeoutHandler` raising (both server and client) and off-tick stall heartbeat keep even unmodded friends connected during host freezes, without needing them to install Disconnectum.

---

## Threading, Watchdog & Performance Mods

### ThreadTweak (`threadtweak`)
- ThreadTweak replaces Minecraft's `Util` worker pools and sets `Worker-Main-*` to priority `1` by default.
- When `threadtweak` is loaded, `WorkerThreadGovernor` automatically defers `Worker-Main-*` to ThreadTweak (unless `overrideThreadMods = true` is explicitly set in config) so the two mods do not fight over thread priorities.

### ModernFix (`modernfix`)
- ModernFix's `perf.thread_priorities` sets both `Worker-Main-*` and the `IntegratedServer` thread to priority `4`.
- `WorkerThreadGovernor` always clamps lowered worker priorities strictly below the server thread's actual priority (`serverPriority - 1`), so background threads stay below `IntegratedServer` even when ModernFix lowers it to `4`.

### TT20 (`tt20`)
- TT20 ships a `ServerWatchdogMixin` that can disable `ServerWatchdog` when configured. Disconnectum detects `tt20`, defers watchdog grace to it by default (`watchdog.deferToTt20 = true`), and uses a non-exclusive `@Inject` hook so both mods stack without Mixin conflicts.

### ServerCore (`servercore`), SmoothChunk (`smoothchunk`), Noisium (`noisium`), Lithium (`lithium`), Spark (`spark`)
- No overlapping Mixin targets or Netty handlers. All five complement Disconnectum cleanly; Spark profiler threads do not match Disconnectum's thread prefixes.

### C2ME (`c2me`) & Moonrise (`moonrise`)
- Both replace vanilla chunk scheduling with their own worker thread pools. Disconnectum does not target C2ME or Moonrise worker prefixes by default — lowering their chunk/IO workers can stall chunk loading under player movement.

### FTB Chunks (`ftbchunks`), Create (`create`), Mekanism (`mekanism`)
- Compatible out of the box. Heavy force-loaded bases and contraption/multiblock sync bursts benefit from Disconnectum's login/config timeout extensions and off-tick stall heartbeat.
