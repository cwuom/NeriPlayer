[English](./mod-system_EN.md) | [中文](./mod-system.md)

# Architecture, runtime hooks and performance of the Android mod system (MOD)

> **Summary**　When a user skips a song, should the host cancel the network requests a mod made for it? If the next song is waiting for the same sign-in renewal, cancelling it could prevent both songs from playing. Keep every request alive and a few quick skips could use up all the available slots. The host needs to know who started the operation, what the user still allows that mod to do and who is still waiting for the result.

| Item | Details |
|---|---|
| Document version | 1.1, 2026-12-31 |
| Code | NeriPlayer [`8a9c2a5f35`](https://github.com/cwuom/NeriPlayer/tree/8a9c2a5f350786484d5ee79bd47a2877386f6376). Shared scripts and examples live in [the mod directory of NeriPlayer-Core](https://github.com/cwuom/NeriPlayer-Core/tree/786d1bba276262828202db279e3e4603310f6663/mod) |
| First implementation | 2026-12-22, `2575584d92`, merged the following day in [#1087](https://github.com/cwuom/NeriPlayer/pull/1087) |
| Measurements | The [architecture notes](../architecture/mod-system_EN.md#6-measured-cost) report results from 22–23 December 2026. Section 5.2 adds a host rerun. Android startup and memory were not remeasured |

For installation, see the [user guide](../user-guide_EN.md#using-mods). To write a mod, see the [developer guide](../mod/README_EN.md). This article covers the Android host. [iOS](../../ios/README.md) also accepts mod files, but scripts run in the same process as the app.

Three paths connect the design to observations. Batch downloads show how the host delegates decisions at runtime. A pause button crosses several permission checks. Word timing moves frequent work to the receiver. We distinguish source constraints, schedules constructed in tests and measurements. IDs in diagrams are illustrative. Relative source links follow the branch, so pin both revisions above when replicating.

[Architecture and IPC](#1-what-the-app-delegates-to-scripts) · [Runtime hooks](#16-how-a-batch-download-passes-through-a-hook) · [Installation and UI](#2-from-preview-to-execution) · [Permissions](#31-what-does-the-host-check-when-the-user-taps-pause) · [Audio sources and effects](./mod-case-studies_EN.md#3-one-song-a-stream-url-and-a-cached-file) · [Energy and scheduling](#41-when-is-it-worth-starting-a-script) · [Recovery](#43-who-gets-notified-first-when-the-isolated-process-exits) · [Measurements](#5-measured-costs) · [Replication](#6-how-to-check-the-results)

## 1. What the app delegates to scripts

The app exposes a fixed set of hooks for playback, lyrics and the interface. A script can register a function to rewrite lyrics or supply colors, icons and page descriptions. Drawing the page in the app saves a round trip to another process on every frame to find out where a button belongs. The trade-off is that the host has to expose an API before scripts can add a new kind of interaction.

The [Android manifest](../../modules/mod/src/main/AndroidManifest.xml) registers the script service with `isolatedProcess` enabled and does not export it. Each mod has its own [ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt), thread and engine. **All mods share one isolated process.** This keeps the app's permissions out of the script process, but losing that process can interrupt several mods at once.

### 1.1 Module dependencies and runtime communication

The **host** is the application code that installs and schedules scripts and carries out operations for them. At build time `:app` depends on `:mod`, which in turn depends on a few foundation libraries. At runtime `:mod` can ask the player to act through service implementations that the app supplies when it creates the manager. This inversion of control keeps the Gradle dependency graph acyclic.

```mermaid
flowchart TD
  subgraph Host["Android main process"]
    A["AppMods · player and UI adapters"]
    M["ModManager · installation and changes"]
    R["ModRegistry · installed mod snapshots"]
    H["ModHooks · subscriptions"]
    T["ModRuntime · sessions and callers"]
    B["ModBroker · operations and grants"]
    S["ModHostServices · app implementations"]
    A --> M --> R --> H --> T
    T --> B --> S
    S --> A
  end
  subgraph Service["Shared isolated process"]
    D["ModSandboxService"]
    I["ModIsolate A · thread and engine"]
    J["ModIsolate B · thread and engine"]
    D --> I
    D --> J
  end
  T <-->|Binder| D
  K["Core runtime and mod code"] -->|loaded on startup| T
```

Arrows show runtime calls or data transfers. Four boundaries provide starting points for reading the code.

| Boundary | Who owns the state | What crosses it |
|---|---|---|
| App and library | [AppMods](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppMods.kt) assembles adapters for playback, playlists, platforms, the screen, device, audio effects and account storage | [AndroidMods](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/AndroidMods.kt) puts these implementations, the app directory, clocks, asset reader and sandbox connector in [ModEnvironment](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModEnvironment.kt) |
| Library and build artifacts | The [`:mod` build script](../../modules/mod/build.gradle.kts) depends on `:common`, `:model` and `:network`, packages Core's `mod/assets` and compiles the JNI library | Runtime assets ship with the app. Examples and type declarations also feed host tests. Pin the same Core commit when comparing platforms |
| Main process and isolated service | The main process keeps the installation index, grants and services. The isolated service manages per-mod engines | Startup data, call arguments, requests, replies and faults. The script has no direct reference to the player or Android `Context` |
| Kotlin and native engine | The [JNI adapter](../../modules/mod/src/main/cpp/script_jni.cpp) connects the script host to the [QuickJS-ng wrapper](../../modules/mod/src/main/cpp/script_engine.cpp) | Source and messages go in, results or errors come back. The engine handles module loading, the job queue and memory accounting |

`AppMods.start` schedules playback events, effects, tasks and server monitoring while loading the index in the background. After reading the index, `ModManager.load` synchronizes bundled mods and schedules activation for changed mods and those still missing declarations. **No running script process** and **no work in the main process** are separate hypotheses. The startup study in Section 5 measures only part of the cost.

### 1.2 Events, transformations and queries

[ModHooks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) selects authorized events and hooks from active mods. It publishes the subscriber table before the bitmask. The mask tells the caller whether to build arguments. Dispatch still checks subscriptions. The same subscribers can produce very different results depending on the operation.

| Operation | Multiple subscribers | Observable consequence |
|---|---|---|
| `emit` | Builds the payload once and launches a coroutine per listener, checking the subscription again before delivery | The publisher does not wait for replies. Listeners may finish in any order |
| `fold` | Asks in subscription order, passing each result to the next subscriber. A failed call leaves its input intact | Order affects the result. A slow subscriber delays those that follow |
| `firstAnswer` | Takes the first usable reply from a subscriber still eligible to answer | Tries the next only if needed. The companion article describes a separate concurrent search for LX Music sources |

Suppose A and B transform `x` into `A(x)` and then `B(A(x))`. The user revokes A's permission while B is working. Even if B still has permission, the host cannot isolate A's contribution in the final result. `fold` records which mods replaced the result object and checks their subscriptions again before returning. If any have left, it returns `x`. This also discards B's changes but avoids repeating handlers that might have side effects. Only the return value is restored. Completed external operations cannot be undone this way.

### 1.3 Why one call uses two sets of IDs

Suppose a mod subscribes to `playback.quality` and reads a preference from its own storage each time it chooses a quality. The example starts with a ready session and assumes the user granted `playback.modify` and `storage`. The IDs illustrate how messages pair up. The diagram omits the remaining JSON fields.

```mermaid
sequenceDiagram
    participant P as Player
    participant R as ModRuntime.Session
    participant S as ModSandboxService
    participant J as ModIsolate
    participant B as ModBroker
    P->>R: Ask for a quality through ModHooks
    R->>R: Register calls[7]
    R-)S: deliver(invoke, id=7, name=playback.quality)
    S-)J: Queue on the script thread
    J->>R: message(request, id=21, call=7, operation=storage.get)
    R->>R: Register requests[21] and start the coroutine
    R-->>J: Callback returns
    R->>B: Coroutine checks permission and reads the preference
    B-->>R: Stored value
    R-)S: deliver(settle, id=21)
    S-)J: Queue on the script thread
    J->>R: message(reply, id=7)
    R-->>P: Return the quality through ModHooks
```

The two tables in [ModRuntime.Session](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) track different parties waiting for results.

| Table | What it holds | How the operation ends |
|---|---|---|
| `calls[7]` | The `CompletableDeferred` the app awaits for the script's answer | A `reply` removes and completes it by call ID. Cleanup also removes the entry when the call ends, so a late reply with no waiting caller is discarded |
| `requests[21]` | The coroutine job that performs an operation for the script | A `settle` sends the result back by request ID. The entry is removed when the job finishes. The script can also cancel a specific job with `abort` |

One call can lead to several requests. A timer can also issue a request on its own. Here `call=7` links the operation to a call. If `call` is missing and exactly one call is pending, the activity trace borrows its origin. The host still needs an explicit call ID to find the `ModCaller` required to prompt the user. It cannot rely on the trace's inference. A new session may reuse IDs, so before sending `settle` the host also checks that the session object is still the current instance.

The two directions have different waiting rules. [IModSandbox](../../modules/mod/src/main/aidl/moe/ouom/neriplayer/mod/sandbox/IModSandbox.aidl) marks `start`, `deliver` and `stop` as `oneway`. The host submits work without waiting for the script to finish. In the reverse direction, [IModHost](../../modules/mod/src/main/aidl/moe/ouom/neriplayer/mod/sandbox/IModHost.aidl) is synchronous. The script thread waits for the receiver to return before it can continue. A Binder thread in the host parses the request, registers the job and its cleanup callback, then schedules the coroutine. The diagram shows one possible order. The coroutine may start work before the synchronous callback returns. Synchronous receipt limits how fast one script can send messages. Background operations still need a separate concurrency limit.

[ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) schedules startup, messages and timer callbacks on the same single-thread executor. Several host requests can be in flight together, but each engine handles their results one at a time. A long callback delays messages queued behind it. Repeating timers wait at least 250 ms after the previous run finishes. Each instance can keep up to 256 timers active.

### 1.4 Message size, deadlines and session lifetime

The transport also differs by direction. The lengths below use Kotlin's `String.length`, which counts UTF-16 code units. A character outside the Basic Multilingual Plane takes two units.

| Direction | Small messages | Large messages |
|---|---|---|
| Host → isolated process | [ParcelText](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ParcelText.kt) writes a payload of up to 16,384 units directly into the Parcel | The sender encodes the text as UTF-8 in shared memory, applies read-only protection and sends the byte count and shared memory descriptor. The receiver maps, copies and decodes the bytes. Encoding, decoding and allocation still cost time |
| Isolated process → host | [BinderOutbox](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModSandboxService.kt) sends up to 65,536 units of a `message` payload in one call | Chunks travel synchronously, with `more=false` on the last one. [InboundHost](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/AndroidSandboxConnector.kt) accumulates the chunks, closes that callback endpoint and reports `OutOfMemory` if the total exceeds 8,388,608 units |

[SandboxPlatformTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/sandbox/SandboxPlatformTest.kt) constructs a string of length `2 × 65,536 + 5`. The receiver should see a single complete message, and the next message should retain its null payload. Repeated chunks over the limit should produce only one fault. The test connects the sender and receiver directly within one process. It checks the chunk protocol and leaves Android Binder latency unmeasured.

In the quality example, [ModPlayback](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModPlayback.kt) gives each `playback.quality` call 2 seconds. [ModHooks.firstAnswer](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) asks subscribers in order and stops at the first usable answer. If the first mod times out before the second gets a turn, the waits add up. Three separate time scales matter when investigating latency.

- **Call**. The outer timeout covers both `ready` and the wait for an answer. If obtaining a session took 1.5 seconds, about 0.5 seconds remain. The separate 20-second limit on waiting for the startup signal starts only after obtaining a session. The two budgets overlap.
- **Script execution**. At startup each `evaluate` and the final `started` dispatch receive an 8-second budget apiece. Ordinary dispatches receive 4 seconds each. A watchdog also monitors the whole turn. The caller may leave before the engine reaches any of these limits.
- **Session**. Cancelling a call also cancels requests currently registered to it only when `ownRequests` is set. Ordinary calls leave this option off by default. The session can serve other calls. Normal idle cleanup requires both tables to be empty and the time since the last activity to reach the idle threshold in Section 4.

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) reuses sessions by mod ID. A `lifecycle` mutex serializes creation and replacement. Before replacing the code, the host checks the preconditions under the lock. Only if they hold does it stop the old session and write the new version. This prevents the old code from starting again during the switch. The trade-off is that other mods needing new sessions may have to wait for the same lock. A ready, reusable session can be retrieved directly from the table.

### 1.5 When a script turn ends

The script thread handles one message at a time. An asynchronous operation can span several turns. Consider a package with a top-level `await`. Can its operand settle during this turn?

1. [Engine::evaluate](../../modules/mod/src/main/cpp/script_engine.cpp) sets a deadline on a monotonic clock and evaluates the source as a module or a global script. Each later inbound message starts its own turn in `dispatch`.
2. Before returning, `finishTurn` runs ready jobs through `JS_ExecutePendingJob`, checking the deadline before each one. A microtask that keeps queuing itself consumes the same budget. An ordinary exception in a job allows the next job to run. The engine separately tracks up to 64 unhandled Promise rejections and removes entries when handlers arrive in time.
3. `finishModule` marks the module Promise as handled to avoid double reporting. After the ready queue drains successfully, it inspects the Promise. Fulfillment allows startup to proceed, rejection returns the exception, and a pending Promise produces a script error. A top-level `await Promise.resolve(1)` can finish. An entry point that needs a future `settle` message to finish cannot start. Such work can run in an asynchronous callback after startup.

The native layer also disables blocking waits in QuickJS and accounts for allocated blocks with a custom allocator. The heap budget in Section 4 applies only to memory obtained through that allocator. Kotlin message copies, thread stacks and other engines all affect process memory. See `aSettledAwaitAtTheTopIsFine` and `endlessMicrotasksAreInterrupted` in [NativeScriptEngineTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/engine/NativeScriptEngineTest.kt). [ModPackageRunTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageRunTest.kt) also checks startup from disk and changes to packaged files.

### 1.6 How a batch download passes through a hook

A user selects 40 songs. Two mods subscribe to `download.before`. The host has two ordering questions to resolve. Which mod gets the first chance to veto a song? Can a song move ahead in the playlist because its answer arrived first?

#### Connecting a call site to the subscriber list

[GlobalDownloadManager](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/GlobalDownloadManager.kt) explicitly calls `startAllowedByMods` when a user starts a single or batch download. The download module asks through [ModGate](../../modules/model/src/main/java/moe/ouom/neriplayer/data/model/extension/ModGate.kt). [AndroidDownloadServices](../../app/src/main/java/moe/ouom/neriplayer/core/integration/download/AndroidDownloadServices.kt) binds that interface to `AppContainer.mods.playback`. Scripts can subscribe only at points the host exposes. Resuming or retrying an existing download skips this entry point.

For example, the following script requires the `downloads` permission and vetoes songs lasting 20 minutes or longer.

```javascript
neri.hook('download.before', ({ song }) => song.durationMs < 20 * 60 * 1000)
```

The `hook` function in [neri.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) checks membership in `HOOKS`, requires a function and rejects duplicate registration of the same hook by one mod. It stores that function in both `hooks` and `handlers`. The former supplies names to `snapshot`. The latter resolves invocations. Functions and closures stay in the engine. `neri.on` keeps a set of listeners for each event and returns an unsubscribe function.

This runtime lists 20 hooks and 23 events. Android's `ModHook` enum contains 42 entries, each represented by `1L shl ordinal`. The extra event is `settings.changed`. `ModManager` sends it directly to the affected mod. A subscription allows startup to refresh declarations such as appearance. Otherwise only an existing session gets the update. Extensions must keep names and permission mappings aligned across both sides. The current mask distinguishes at most 64 entries.

When `invoke` arrives, `answer` in [core.js](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/core.js) looks up the handler by name, awaits `handler(value)` and sends a `reply` with the original call ID. It maps `undefined` to `null` and exceptions to failure replies with error details. Each call site interprets the result. This mechanism uses explicit application interfaces without patching live methods or replacing Android system functions.

When [ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) receives `ready` or `contribute`, it passes the declaration to [ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) for parsing. Each successful parse replaces the entire declaration. [ModRegistry.publish](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) updates the subscriber table before publishing the mod list to observers. [ModHooks.update](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) collects running subscribers with the required permissions in list order. The [permission](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModPermission.kt) for `download.before` is `downloads`. Initiating a download requires a separate grant, `downloads.write`.

#### Concurrent songs, sequential decisions per song

[ModDownloadGate](../../modules/download/runtime/src/main/java/moe/ouom/neriplayer/core/download/manager/runtime/ModDownloadGate.kt) first retrieves each original song through `SongLabels.original` so display edits do not affect filenames. With no subscribers, the entire batch goes straight to the download logic. With subscribers, scheduling operates at two levels.

```text
40 songs → 16 songs → 16 songs → 8 songs → retain allowed songs in input order
           ├─ Song 1 → A vetoes    → skip B
           ├─ Song 2 → A allows    → B vetoes
           └─ Song 3 → A times out → B allows
```

Each group launches one coroutine per song. The next group waits for `awaitAll` to finish. The limit of 16 applies to songs under consideration at once within this batch. Each mod still runs on one script thread. The host collects results in input order and hands them to the download logic together at the end. The slowest song in the first group can therefore delay the first question about song 17.

For each song, [ModPlayback.mayDownload](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModPlayback.kt) gives each mod 5 seconds. Here `firstAnswer` seeks the first explicit veto. The mod must still subscribe to the hook after answering for its veto to count.

| A's answer | Ask B too? | Reason |
|---|---|---|
| `false` or `{"allow":false}` | No | The host records the veto in the mod’s log with the song title |
| `true` or `{"allow":true}` | Yes | A declined to veto. B still can |
| `"false"`, `0`, no answer or a timeout | Yes | The host requires an explicit boolean veto and skips JavaScript truthiness conversions |

If no mod explicitly vetoes a song, it proceeds to the next stage. [AppModScreen](../../app/src/main/java/moe/ouom/neriplayer/core/mod/AppModScreen.kt) only notifies the user while the app is visible and limits the frequency of notifications per hook. Counting notifications cannot tell the user how many songs the mods vetoed in a batch.

#### The download module makes the final check

Before asking, the host records the current generation from [DownloadAdmissionGate](../../modules/download/logic/src/main/java/moe/ouom/neriplayer/core/download/admission/DownloadAdmissionGate.kt). If the user clears all downloads while the host waits, starting a new clear advances the generation. Once all groups finish, `startAnswered` compares generations and discards the entire result if they differ. Even unanimous approval arriving late cannot resubmit that old batch. If the generation still matches and any songs passed, the host keeps the subsequent data usage prompt enabled.

[ModDownloadGateTest](../../modules/download/runtime/src/test/java/moe/ouom/neriplayer/core/download/manager/runtime/ModDownloadGateTest.kt) uses 40 songs and a controlled delay to check that only 16 questions start initially and that filtering preserves order. A separate case covers clearing downloads while waiting. [ModHookTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt) runs scripts to check download vetoes and notification attribution. It checks strings and numbers through the playback hook, which uses the same decision function. These tests leave actual transfer speed for 40 songs unmeasured.

## 2. From preview to execution

### 2.1 Which code does the user approve?

[ModPackage](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/ModPackage.kt) reads the contents to distinguish a single script from a ZIP archive. The entry point of a package is `mod.js`, with the manifest at the top. The installer keeps up to 512 files, with limits of 16 MiB per file and 32 MiB in total after decompression. Scripts have additional limits. The installer checks paths, file types, names that differ only in case and names used for both a file and a directory. Single files run as classic scripts. Only packaged code uses ES modules. See the [packaging guide](../mod/packages_EN.md) for the full format.

[PackIndex](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/PackIndex.kt) lists each file's SHA-256 digest, byte count and path, sorts the rows by path and hashes the list. Changing the ZIP timestamps leaves the digest unchanged. The host checks the index first and each file as it reads it, so starting a script does not require loading every image. **The digest can confirm that the installed content is unchanged. It cannot identify the publisher.**

The [installation preview](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModInstallPreview.kt) holds the code the user is about to install. Once the user confirms, the app uses that copy, avoiding a second download from a link whose contents may have changed. For updates, the preview lists newly requested permissions and hosts. [ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) rechecks the current grants when writing the update and keeps disabled mods disabled. An I/O error while saving the installation index restores the previous record and code. After a successful save, `tryOut` keeps the new version and marks it `Faulty` on `ModCallException`. Other `IOException` failures are logged without that halt.

**The index, eligibility and a live session**

A holiday theme installed yesterday may already affect today's colors before it has a live JavaScript engine. [InstalledMod](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/InstalledMod.kt) and [ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) distinguish the following states.

| Question | Evidence | Counterexample |
|---|---|---|
| Which version is installed? | Check the indexed `id` and `sha256` against available code | A record can exist even if no matching code can load |
| Is the local switch effective? | `switchedOn = enabled && halt == null` | The fault policy may have halted an enabled mod |
| Is it eligible to run? | `running = switchedOn && group?.running != false` | An LX Music script linked to the compatibility host also depends on the group state |
| Does this version still need to publish declarations? | `awaitsStart = running && declaredBy != sha256` | A declaration from older code says nothing about startup of the new version |
| Can it handle a call immediately? | Inspect the session and readiness signal in `ModRuntime` | Saved styles survive idle eviction. The next call requiring a script may incur a cold start |

**Recovery between writes**

An ordinary edit updates subscriptions and the in-memory snapshot, then increments the revision. The background writer uses a `CONFLATED` channel so pending notifications can coalesce. Installation explicitly saves the index before reporting success. [ModStore](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModStore.kt) writes code and index separately. Consider an update from an on-disk version A to B, omitting file extensions.

| Last completed operation | Indexed version | How a restart finds the code |
|---|---|---|
| Copy A to `mod.replaced` and write B to `mod` | A | Digest matching skips B and finds the backup |
| Update `index.json` successfully | B | The current file already contains B |
| `keep` promotes the backup to `mod.previous` | B | The current file wins and the previous version remains available for rollback |

Atomic replacement of individual files leaves intervals between commits. Recovery relies on `findCode` checking the current, displaced and previous files in that order for a matching digest. The store keeps undecodable individual objects separately. A failure to parse the entire index triggers an attempt to back it up as `index.broken.json`. If an I/O error prevents reading an existing index, a write guard protects it from being overwritten with an empty list.

`powerLossLosesNoVersion` in [ModStoreTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/store/ModStoreTest.kt) checks which versions remain discoverable at different stages. `aFailedUpdateKeepsWhatTheUserTookAwayMeanwhile` in [ModRegistryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/store/ModRegistryTest.kt) covers revocation during a failed update. These tests simulate interleavings. Durability after physical power loss depends on the filesystem and device and was not measured.

### 2.2 What do the runtime and the host each provide?

[ModBoot](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModBoot.kt) loads the shared scripts before running the entry point. A regular mod loads `core.js`, `web.js`, `pages.js`, `surfaces.js`, `source.js` and `neri.js` in that order. LX Music scripts load `core.js`, `web.js` and `lx.js`. They keep classic script semantics to avoid the strict mode that modules impose.

The host can evolve independently. The [API level 1 list](../../modules/mod/src/test/resources/api-level-1.txt) records published names. [ModApiSurfaceTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiSurfaceTest.kt) walks the `neri` object in the engine and checks `neri.has`, permissions, setting types and type declarations. Matching names establish only that the entry points still exist. Examples and behavioral tests must also check what arguments mean, when calls fail and in what order calls occur.

A saved snow effect can keep drawing after the engine exits. Tapping a playlist cover may require fetching a fresh page or callback. See the [rendering and page revision cases](./mod-case-studies_EN.md).

## 3. How long does a permission last?

### 3.1 What does the host check when the user taps Pause?

A menu item that calls `neri.player.pause()` involves two calls in opposite directions. [ModManager.runMenuItem](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) checks `ui.menu` before entering the script. When the script calls back into the app, the [operation table](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/SongOperations.kt) maps `player.pause` to `player.control`. A mod can therefore run its menu handler and still receive `denied:player.control` in `error.code` when it tries to pause playback.

**Declarations, grants and group limits**

The [manifest parser](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/manifest/ModManifestParser.kt) reads `@permission` entries in the Neri script header and rejects unknown permission IDs. [InstalledMod](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/InstalledMod.kt) checks two conditions separately. Can the mod run? Is the permission effective?

```text
running      = enabled && halt == null && (group == null || group.running)
isGranted(p) = p ∈ manifest.permissions ∩ grants && (group == null || p ∈ group.grants)
```

For imported LX sources, the host generates declarations for `network` and `source`. When [ModRegistry](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/store/ModRegistry.kt) publishes the list, it attaches the state and grants of the built-in LX host to each imported script. The [group test](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/BundledModsTest.kt) revokes `source` on the host, which also removes that permission from the imported script. Disabling the host then stops the script from running.

**How many prompts can one tap produce?**

A script can check a declared permission with [`neri.permissions.state`](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/consent/ConsentOperations.kt). The result is `granted` for an effective grant, `denied` for a missing grant or `blocked` if the grant is off and the user has muted prompts. An explicit `request` returns a boolean. Querying or requesting an undeclared permission raises an error. [ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) can also prompt when a protected operation needs a missing grant.

[ModQuestions](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/consent/ModQuestions.kt) reads `ModCaller` from the coroutine context. Without a caller it only checks existing grants. Otherwise it serializes prompts with a mutex and rereads the grant after acquiring the lock before deciding whether to ask. With the app visible and the mod running, source searches normally get one prompt per mod and item per app session. A direct tap can ask again. Events, hooks, scheduled tasks and AI trials have no caller waiting for consent, so missing grants produce no prompts. Once the user refuses, the same tap cannot request another grant through a new prompt or open an ordinary dialog. After two refusals for the same item, the next prompt offers to mute it. The user can restore prompts on the mod's details page.

The [consent tests](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/consent/ModQuestionsTest.kt) vary the timing of the answer to the same pause request to distinguish the lifetime of a grant from that of a call.

| Timing | Observable result |
|---|---|
| Three concurrent taps and approval on the first prompt | The other two recheck the grant when their turn comes. One prompt leads to three pause calls |
| A search times out behind a prompt for another permission | The second prompt is skipped and the pause permission stays off |
| A search times out with its prompt already open and the user then approves | The grant persists. The pending pause is dropped and the next tap can pause immediately |

On Android, [ModAskDesk](../../app/src/main/java/moe/ouom/neriplayer/core/mod/ModAskDesk.kt) treats 60 seconds without an answer after showing a consent prompt as a refusal. The [dialog](../../app/src/main/java/moe/ouom/neriplayer/ui/screen/mod/ModConsentDialog.kt) separates the app's explanation from the script's rationale and disables approval and muting for the first 500 ms.

[ModAttention](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModAttention.kt) uses a separate 60-second interval. It tracks real taps per mod and allows interaction for up to a minute after the call ends. Dismissing a dialog can end this interval early. Copying to the clipboard requires both `ui.share` and that interaction. An [AI trial](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt) with an existing grant can show a dialog that awaits a user response, but cannot use a previous tap to copy text. The host also rejects copying when a trial and a real tap overlap.

Removing a song from favorites with two-way sync requires a separate confirmation. The [runtime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) returns `declined` when the user withholds consent to that removal. A missing gesture alone does not produce this code.

**Revocation before a result arrives**

Revoking a grant through `setGranted` cancels requests in progress in the affected sessions, including requests using other permissions. Cancellation cannot undo completed actions. [ModHooks.fold](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) also rechecks the mods that changed the result before delivering it. A [queue test](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt) uses two mod IDs to record the order of `queue.transform` handlers. If A loses `playback.modify` while the host reads B's result, B's input already includes A's changes. The host returns the original input for this round. Only B participates in the next round.

**Which MCP change does the user approve on the phone?**

[ModWorkshop](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/workshop/ModWorkshop.kt) limits edits to shared mods. Edits that add no permission declarations or hosts can be written directly and preserve revocations. New installs and expanded scope require approval on the phone. Only the latest proposal for each mod remains pending. After the default 20-second wait, the tool can return `waiting` while the proposal awaits review. Turning off the [development switch](../../app/src/test/java/moe/ouom/neriplayer/core/mcp/ModWorkshopGateTest.kt) invalidates pending proposals. Each proposal can be approved only once. Before writing, the host rechecks the switch, sharing status, original code digest and original set of grants. In [WorkshopToolsTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/workshop/WorkshopToolsTest.kt), the proposal adds `ui.toast` and the user revokes `ui.menu` while it is pending. Even with unchanged source, the host rejects the stale proposal and the tool must resubmit against the current state.

**Network access and media retrieval**

Suppose a mod looks up a song and returns a playback URL. Two network accesses follow, each with a different caller.

| When | Who decides | What the host checks |
|---|---|---|
| A script calls `neri.http.fetch` | [ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) | Identifies the mod from the session the host maintains, checks that the mod is still running and looks up the required permission by operation name. After the user grants permission, it reads the state again and drops the request if the original caller has left |
| A request starts or follows a redirect | [ModHttp](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt) | Checks the destination against the hosts the mod may access and checks local network access separately. Uses a dedicated client |
| The player or image loader fetches content | [ModMedia](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModMedia.kt) | Recognizes URLs supplied by mods, checks connections and redirects, and strips credentials added by the app |
| The user revokes a permission | [ModManager.setGranted](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) | Updates the grants and cancels requests in progress in the affected sessions. Later operations read the grants again |

Revocation cannot recall data that has already reached a server. A mod with access to both listening history and the network can send that history elsewhere. The app also treats credentials for built-in platforms separately from sign-in details a user supplies to a mod's own service. See [permissions and sign-in](../mod/security_EN.md).

**Renewal checks a version too.** [ModAccounts](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/account/ModAccounts.kt) stores the session in a per-mod `vault` and keeps the account name and `accountAt` in the installed record. Each save takes the larger of the current time and the previous value plus one. Even two writes in the same millisecond advance the version. When a script renews with an old `at`, the host checks the current account, `account` grant and version under the write lock to keep a late result from replacing a subsequent login. See [ModAccountsTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/account/ModAccountsTest.kt).

When troubleshooting, start with the [activity trace](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt). The host records calls, operations, permissions and outcomes, including details such as the host a request tried to reach. The script writes its own log. Use the trace to find which step the host denied and the log to understand why the script took that step. The trace combines repeated events and cannot reconstruct the full contents of each request.

With network access granted, the host must still check song identity, URL expiry and preview status. Effects scripts provide parameters while the host processes continuous PCM. See the [stream caching, LX candidate race and effect transition cases](./mod-case-studies_EN.md#3-one-song-a-stream-url-and-a-cached-file).

## 4. Requests after a skip and retries after process exit

### 4.1 When is it worth starting a script?

Suppose the app restores a 500-song queue in the background. Restoring the data, notifying subscribers and starting a script are separate operations. To estimate the work added by mods, count upstream callbacks, messages between processes, script callbacks and session starts separately. They rarely correspond one to one.

**Where work can stop without a subscriber**

[ModHooks.update](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) builds a subscription table from running status, declared events and hooks, and current grants. It also encodes the keys as a bitmask. Before evaluating the function that builds the payload, `emit` checks the corresponding bit. It builds one JSON object per notification, then schedules delivery separately for each subscriber. Another subscriber can still add serialization and delivery work. After revoking `player.read`, [ModApiTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiTest.kt) passes a function that throws if evaluated to check that the host skips this work.

Another saving comes before an event even exists. [PlayerSignals](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/PlayerSignals.kt) and [statesFor](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/ModStates.kt) wait for subscribers before preparing to collect a device state. For network changes, the host registers a system callback when collection starts and unregisters it when collection stops.

| Subscribers and app state | Outcome |
|---|---|
| A alone subscribes while the app is hidden and playback is stopped, before collection starts | Wait for the app to become visible or playback to start |
| The condition is met and the state changes from 1 to 2 | Deliver 1 and then 2 |
| B joins while the state is still 2 | Restart collection and send 2 again. A may also receive it again |
| Both subscribers leave | Cancel this upstream subscription |

This sequence follows the [state flow test](../../app/src/test/java/moe/ouom/neriplayer/core/mod/signal/PlayerSignalsTest.kt). Visibility or playback is a condition for starting collection. Once collection has begun, moving to the background alone does not stop it. Resending the current state gives a new mod a starting value, at the cost of requiring existing mods to tolerate duplicates.

**Which intermediate states can be dropped?**

[PlaybackHooks](../../app/src/main/java/moe/ouom/neriplayer/core/mod/PlaybackHooks.kt), [ModReporting](../../app/src/main/java/moe/ouom/neriplayer/core/mod/ModReporting.kt) and [DeviceSignals](../../app/src/main/java/moe/ouom/neriplayer/core/mod/signal/DeviceSignals.kt) choose different waiting periods. Each period starts over on a new upstream value. A continuous stream of changes can defer a notification indefinitely.

| Event | Coalescing rule | Consequence |
|---|---|---|
| `queue.changed` | Skip the initial snapshot and wait 300 ms for quiet | Restoring 500 songs as the initial value alone triggers no queue notification. Later reports contain the queue size and current index |
| `network.changed` | Keep only the latest value when the consumer falls behind, then wait 500 ms for quiet | The script can miss a brief loss of connectivity |
| `library.favorite` | Wait 1 second, then compare favorites by song identity. If additions and removals together exceed 20, skip the batch and still advance the baseline | These events cannot reconstruct every tap or bulk import |

**Sending fewer messages for timed lyrics**

[reportLine](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/hook/ModReports.kt) sends a line with its words and timings. A mod subscribed only to `lyrics.word` receives one event payload per line update. Subscribing to `lyrics.line` as well results in two separate deliveries. Changes in playback state or speed can resend the same line.

The [shared runtime](https://github.com/cwuom/NeriPlayer-Core/blob/786d1bba276262828202db279e3e4603310f6663/mod/assets/mod/neri.js) first clears the previous word timers. It stops there when paused. During playback it reschedules words that have yet to end, using the following calculation in milliseconds.

```text
estimated position = position at dispatch + (now − dispatch time) × speed
delay = max(0, (word start − estimated position) / speed)
```

At double speed, 30 ms in transit advances the estimated position by 60 ms before scheduling. This saves a message per individual word. The word list still travels with the line, timers still run, and listeners still execute. A busy script thread can delay their callbacks. [ModHookTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/hook/ModHookTest.kt) checks that the same line is announced once and that rescheduling skips words that have ended. It does not measure the timing error relative to audible playback.

**Scheduled tasks and session cleanup**

[ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) runs timers on the mod's thread. A repeating `setInterval` waits at least 250 ms between executions. Ending the session cancels its timers. That delay applies to an individual repeating timer. Several timers and one-shot `setTimeout` calls can deliver callbacks more frequently.

[ModTasks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModTasks.kt) handles work spanning sessions. It uses coroutine delays in the app process, runs no timing loop with an empty task list and schedules no alarm to wake the device. The first check waits 20 seconds to give startup time to finish. Later waits follow the next due time, bounded between 1 minute and 1 hour. The scheduler tries to save the timestamp before starting each task. This avoids repeating interrupted work on every launch, but an interrupted task may have to wait until the next period.

[ModTasksTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModTasksTest.kt) advances the clock by about 30 hours. A task due every two hours runs just once to catch up when the app reopens. Tasks belonging to one mod run serially. A task already running or queued gets no duplicate when it falls due again. This suits refreshing current state. Tasks that need a record for every interval must check for gaps themselves.

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) checks for outstanding calls and requests before retiring an ordinary idle session. A pending network request can keep a session alive past its idle threshold. Even after the last session ends, the connection can stay open if fewer than 60 seconds have passed since the last script syntax check. The [cleanup test](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) checks the time of stopping the syntax check instance separately from closing the connection.

**A testable prediction.** Keep the subscribers fixed, deliver the initial queue, then change it at 0, 100 and 200 ms. With continuous collection, expect one notification around 500 ms. Space the changes 400 ms apart and expect three notifications. Record whether the isolated process was already alive. All three notifications could share a session. The effect on energy use still requires measurement on the same device.

### 4.2 Who is still waiting after a skip?

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) tracks two kinds of IDs. When the app asks a script for a playback URL, it makes a call. When the script asks the app for network access, it makes a request. Several calls can share the result of a single sign-in renewal. The host only knows which call originally made the request.

The example below follows `aCallThatEndsAfterTheNextOneAskedStillGivesUpItsPlaces` in [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt). Each session allows [32 concurrent requests](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt). The numbers in the table are request IDs from the test. A single song can account for many requests.

| Input | What the host sees | Result |
|---|---|---|
| Call A sends 1 and 2, B sends 3 through 32, then 101 arrives | All 32 slots are full and both calls are waiting | Reject 101 |
| A ends | The caller behind 1 and 2 has left. No new request has arrived | Keep both requests |
| B sends 102 and then 103 | Each needs one slot | Cancel 1, then 2 |
| B sends 104 | No remaining network request belongs to a call that has ended | Reject 104 |

Only when the session is full does the host cancel the oldest `http.fetch` with a known call ID whose call has ended. It leaves storage writes and page operations alone. The original caller's ID cannot tell the host who else is waiting, so a full session can still disrupt code that shares a request. See [#1298](https://github.com/cwuom/NeriPlayer/pull/1298) and [#1333](https://github.com/cwuom/NeriPlayer/pull/1333) for how this policy evolved.

### 4.3 Who gets notified first when the isolated process exits?

A caller waiting for an answer may retry as soon as it learns of a failure. If the host sends that notification before clearing the sessions, the retry can pick up the old connection. [#1288](https://github.com/cwuom/NeriPlayer/pull/1288) and [#1312](https://github.com/cwuom/NeriPlayer/pull/1312) address this race.

1. Under a lock, `onSandboxDied` checks which connection the notification belongs to. A late notification from the old process cannot close a new connection.
2. The host removes the invalid sessions and closes the old connection. [TurnBoard](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/TurnBoard.kt) records which mods were executing scripts when the process disappeared. The host attributes a fault on this evidence only if exactly one mod was executing and it can match that mod to a session.
3. The host notifies waiting callers last. Subsequent calls can obtain a fresh connection and see whether the host has just disabled a mod.

| Limit | Effect |
|---|---|
| [Each engine](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/engine/ScriptEngine.kt) defaults to 48 MiB of memory and a 512 KiB stack | Bounds allocations and recursion depth for one engine. The process also needs room for threads, other engines and runtime libraries |
| [8 seconds each for individual startup script evaluations and the `started` dispatch, 4 seconds per regular message](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt) | The engine checks its budget as it runs. The host allows 20 seconds for a session to start. Network requests have separate timeouts |
| [A turn stalls for 12 seconds](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModSandboxService.kt) | The watchdog tries to report the stalled mod, clears the execution markers and ends the entire isolated process |
| [3 faults in 10 minutes](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModFaultPolicy.kt) | The host disables the mod. `ModManager.onFault` excludes ordinary script exceptions from this count |

Idle sessions have a separate cleanup policy. The default timeout is 2 minutes. Preferred LX Music scripts and mods that subscribe to events or register `live` get 10 minutes. The host keeps sessions for sources of the current or next song and for mods whose pages still have observers. Cleanup runs every 30 seconds, so the process can exit later than the threshold.

Shaders, sound effects and pages ultimately run in the host. If the app itself crashes, [ModCrashRecovery](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/crash/ModCrashRecovery.kt) examines the evidence before mods start on the next launch. Recovery succeeds only if it can attribute the crash to a mod and disable it. If the evidence points only to suspects, the user decides in safe mode. An effect being active at the time of the crash does not establish that it caused the crash.

## 5. Measured costs

### 5.1 Historical experiments and timing boundaries

The [original measurements](../architecture/mod-system_EN.md#6-measured-cost) cover different parts of the work in each experiment.

| Question | Method | Historical result |
|---|---|---|
| Does the app take longer to start? | Android 15 emulator, debug build, 14 alternating pairs of cold starts with 8 mods all on and all off, measuring main-thread CPU time | Median 2.96 s on and 3.06 s off. The median paired difference was −0.23 s, with an interquartile range of −0.39 to +0.12 s |
| How much memory does the isolated process use? | Emulator running Festivals, Snowfall and Aurora together | The process used 16 MB of proportional set size (PSS), which counts a proportional share of shared memory. Dividing by 3 cannot give the cost of each mod |
| How long does it take to rewrite 60 lines of lyrics? | In one process on a Mac, reusing the engine or creating one and loading the runtime | With reuse, the median was 0.09 ms and P90 was 0.20 ms. With a new engine the figures were 2.2 and 4.0 ms. Both exclude process startup and Binder |
| How long does it take to record a trace entry? | Windows desktop JVM. The repository's [TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) takes the fastest of 6 rounds of 50,000 iterations each | About 0.14 µs to combine a repeated event and about 4 µs to record a network request, including extracting the host |

The startup comparison subtracts the time with mods off from the time with mods on within each pair, then takes the median. Subtracting the two group medians gives −0.10 s and answers a different question. The computer was compiling other projects at the time, and the middle half of the paired differences spans zero. The measurements show neither a consistent slowdown nor evidence of a speedup. The original record omits individual pairs, so the summary cannot be used to reconstruct the distribution.

### 5.2 Trace cost and test scope at the current revision

We reran `8a9c2a5f35` on 2026-12-31 on Apple Silicon with macOS 27.3.1, OpenJDK 21.0.11, Gradle 9.9.4 and CMake 4.3.2. Each column gives the fastest round's mean from [TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) on the same machine, with six rounds of 50,000 iterations each. The minima come from independent runs. Subtracting them would give a poor estimate of the typical cost of an individual step.

| Return `JsonNull` only | Repeated word event | Repeated request | New entry in a full list |
|---|---|---|---|
| 18 ns | 80 ns | 1,433 ns | 1,851 ns |

The word event advances a simulated clock by 200 ms each time. Repeated requests use one URL. The insertion case cycles through 500 hosts. The request cases include tracing and host extraction with no HTTP traffic. A separate test alternated reads and writes for 400 records per mod across 100 mods. Dividing the change in used JVM heap after repeated GC requests by 100 gave about 26,672 bytes per mod. Collection timing affects this estimate. It measures a different quantity from isolated-process PSS.

[TraceList](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/TraceList.kt) searches the last 48 entries. Matching events normally merge within 60 seconds. After at least five occurrences the gap can grow to 30 minutes. [ModTraces](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt) caps the recent list at 200 entries and the lasting list at 60. Check `count` when reading a trace. Frequent events tend to merge and older entries can be evicted. Surviving rows cannot recover wakeup counts or latency percentiles.

| Observation | Result | Interpretation |
|---|---|---|
| API level 1 inventory | `neri` 170, `feature` 166, `permission` 42, `setting` 5 | Counts use the prefix of each row's first field. Objects, features and permissions can describe the same capability. Adding them would overstate the number of functions |
| MOD host tests | 104 XML reports, 973 tests, zero failures, errors or skips | Includes the native engine on the host. Actual Android process scheduling remains untested here |
| Inside the CRAP gate | 611 methods in `broker` and 374 in `manifest`, 985 total, none above 9 | About 17.4% of the 5,653 methods reported. This fraction uses compiled JVM methods as its denominator and says nothing about line coverage |
| Outside the CRAP gate | 4,668 methods, 250 above 9 | The 4,668 include 151 in `runtime`, 123 in `sandbox` and 446 in `audio`. High scores help prioritize review but cannot establish a defect |

We use raw scores in `methods.json`. A score of exactly 9 passes. Compiler-generated methods can appear in the report. It does not count paths inside C++ or JavaScript. Concurrent tests may exercise different branches on successive runs of the same code. Keep the reports from each run.

## 6. How to check the results

### 6.1 Reproducing the host results

Follow the [contribution guide](../../CONTRIBUTING_EN.md) to set up the Android build environment. Install [CMake 3.22.1 or later and compilers for C and C++17](../../modules/mod/src/main/cpp/CMakeLists.txt) on the host, then run these commands from the repository root.

```bash
git submodule update --init --recursive
./gradlew :mod:testDebugUnitTest --rerun :mod:verifyCrap
```

First check for skipped tests in `modules/mod/build/test-results/testDebugUnitTest/`. The [build script](../../modules/mod/build.gradle.kts) builds a host engine for JVM tests. Tests that require the engine are skipped if the [host build tool](../../tools_pub/mod/build_host_engine.py) cannot find CMake or a C++ compiler.

- [ModPackageTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageTest.kt) checks package handling and [ModBrokerTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt) checks authorization.
- [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) controls the connections and the order of requests to check cancellation order, disconnections and retries from Section 4. [ModCrashRecoveryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/crash/ModCrashRecoveryTest.kt) checks how the app handles crash records on the next launch.
- [Quality gates and NeriGuard](./test-integrity_EN.md#2-structure) explains why these tests still matter when `:mod:verifyCrap` passes. The current scoring scope covers only Kotlin sources under `broker` and `manifest`. The session scheduling in Section 4 lives under `runtime`.

Run this in the same checkout to verify the counts in Section 5.2. The XML file ending in `TraceCostTest.xml` in the same test directory contains the timings and heap estimate.

```bash
python3 - <<'PY'
from collections import Counter
from pathlib import Path
import json, xml.etree.ElementTree as ET

mod = Path("modules/mod")
lines = (mod/"src/test/resources/api-level-1.txt").read_text().splitlines()
print(Counter(s.split()[0].split(".")[0] for s in lines if s.strip() and not s.startswith("#")))
reports = [ET.parse(p).getroot() for p in (mod/"build/test-results/testDebugUnitTest").glob("TEST-*.xml")]
print(len(reports), {k: sum(int(t.get(k, 0)) for t in reports)
                     for k in ("tests", "failures", "errors", "skipped")})
rows = json.loads((mod/"build/reports/crap/methods.json").read_text())
for scope in (True, False):
    group = [r for r in rows if r["in_scope"] == scope]
    print(scope, len(group), sum(r["crap"] > 9 for r in group))
    print(Counter(r["source"].split("/mod/")[-1].split("/")[0] for r in group))
PY
```

These commands check behavior. Reproducing the emulator startup timings in Section 5 requires a separate experiment. Keep the device, commit and build type fixed, alternate between enabling and disabling the same set of mods, save the CPU times for each pair and record time to first frame separately. To assess what users experience when they skip a song, measure from the app's initial call to the start of playback, separating engine time, interprocess communication, network access and buffering.

### 6.2 Testing the energy hypothesis

This is a proposed device experiment. Use one build, a fixed local playlist and fixed scripts. Compare installed but disabled, enabled without relevant subscriptions, subscribed with an identity callback, and full processing. Randomize order within repeated pairs per device. Keep device and OS versions, initial temperature, charge level, brightness, volume, refresh rate, network conditions and raw timestamps. Report warm runs separately from first creation of the isolated process.

| Scenario | Controls and observations | What could change the interpretation? |
|---|---|---|
| Continuous screen-off playback | Toggle word events. Record CPU time in both processes, thread wakeups, Binder transactions, audio underruns and energy per minute | If IPC falls but energy barely changes, examine the contributions of audio processing and device idle power |
| Visible effects | Fix brightness and refresh rate. Compare effects off, normal and reduced quality. Collect frame intervals, resolution, GPU time and energy together | If missed frames fall while energy rises, report smoothness and battery impact separately |
| Spaced track changes | Vary gaps across idle thresholds. Record actual eviction times, PSS, rebinds and latency to the first audio block | If idle memory falls but restarts increase, examine whole-session energy and tail latency |

Align scheduling, Binder and frame events in a system trace. Measure energy with a calibrated external power meter or device energy counters with documented coverage. Integrate power over the same window to obtain joules, then normalize per minute. Report paired differences, median, interquartile range and sample count. When only CPU time or battery percentage is available, report those quantities separately. This study has no measured percentage of energy saved on phones.

[Research index](./README_EN.md) · [Maintainer checklist](../architecture/mod-system_EN.md#7-checklist-for-changes) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
