[English](./mod-system_EN.md) | [中文](./mod-system.md)

# How the Android mod system (MOD) runs scripts and revokes permissions

> **Summary**　When a user skips a song, should the host cancel the network requests a mod made for it? If the next song is waiting for the same sign-in renewal, cancelling it could prevent both songs from playing. Keep every request alive and a few quick skips could use up all the available slots. The host needs to know who started the operation, what the user still allows that mod to do and who is still waiting for the result.

| Item | Details |
|---|---|
| Document version | 1.0, 2026-12-31 |
| Code | NeriPlayer `43d20f5af4`. Shared scripts and examples live in [the mod directory of NeriPlayer-Core](https://github.com/cwuom/NeriPlayer-Core/tree/786d1bba276262828202db279e3e4603310f6663/mod) |
| First implementation | 2026-12-22, `2575584d92`, merged the following day in [#1087](https://github.com/cwuom/NeriPlayer/pull/1087) |
| Measurements | The [architecture notes](../architecture/mod-system_EN.md#6-measured-cost) report results from 22–23 December 2026. Section 5 uses those figures. The impact of subsequent fixes has yet to be measured |

For installation, see the [user guide](../user-guide_EN.md#using-mods). To write a mod, see the [developer guide](../mod/README_EN.md). This article covers the Android host. [iOS](../../ios/README.md) also accepts mod files, but scripts run in the same process as the app.

## 1. What the app delegates to scripts

The app exposes a fixed set of hooks for playback, lyrics and the interface. A script can register a function to rewrite lyrics or supply colors, icons and page descriptions. Drawing the page in the app saves a round trip to another process on every frame to find out where a button belongs. The trade-off is that the host has to expose an API before scripts can add a new kind of interaction.

[ModHooks](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModHooks.kt) keeps a bitmask of hooks with subscribers. If nobody has subscribed, the caller can return before it builds the arguments. A mod can also register dates and styles for holidays in advance. The app can pick today's style from the saved declarations without running the script on every cold start.

```mermaid
flowchart LR
  A["Playback, lyrics, UI"] --> B{"Any subscribers?"}
  B -->|No| C["Continue as usual"]
  B -->|Yes| D["ModRuntime chooses a session"]
  D -->|Binder| E["QuickJS in the isolated process"]
  E -->|Operation request| F["ModBroker in the main process"]
  F -->|Allowed| G["Network, storage or app operation"]
  F -->|Denied| E
  G -->|Operation result| E
  E -->|Call result| D
  D --> A
```

The [Android manifest](../../modules/mod/src/main/AndroidManifest.xml) registers the script service with `isolatedProcess` enabled and does not export it. Each mod has its own [ModIsolate](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/sandbox/ModIsolate.kt), thread and engine. **All mods share one isolated process.** This keeps the app's permissions out of the script process, but losing that process can interrupt several mods at once.

## 2. From preview to execution

### Which code does the user approve?

[ModPackage](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/ModPackage.kt) reads the contents to distinguish a single script from a ZIP archive. The entry point of a package is `mod.js`, with the manifest at the top. The installer keeps up to 512 files, with limits of 16 MiB per file and 32 MiB in total after decompression. Scripts have additional limits. The installer checks paths, file types, names that differ only in case and names used for both a file and a directory. Single files run as classic scripts. Only packaged code uses ES modules. See the [packaging guide](../mod/packages_EN.md) for the full format.

[PackIndex](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/pack/PackIndex.kt) lists each file's SHA-256 digest, byte count and path, sorts the rows by path and hashes the list. Changing the ZIP timestamps leaves the digest unchanged. The host checks the index first and each file as it reads it, so starting a script does not require loading every image. **The digest can confirm that the installed content is unchanged. It cannot identify the publisher.**

The [installation preview](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModInstallPreview.kt) holds the code the user is about to install. Once the user confirms, the app uses that copy, avoiding a second download from a link whose contents may have changed. For updates, the preview lists newly requested permissions and hosts. [ModManager](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) rechecks the current grants when writing the update and keeps disabled mods disabled. An I/O error while saving the installation index restores the previous record and code. If the save succeeds but the trial run fails, the app keeps the new version disabled so the user can inspect its logs.

### What do the runtime and the host each provide?

[ModBoot](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModBoot.kt) loads the shared scripts before running the entry point. A regular mod loads `core.js`, `web.js`, `pages.js`, `surfaces.js`, `source.js` and `neri.js` in that order. LX Music scripts load `core.js`, `web.js` and `lx.js`. They keep classic script semantics to avoid the strict mode that modules impose.

The host can evolve independently. The [API level 1 list](../../modules/mod/src/test/resources/api-level-1.txt) records published names. [ModApiSurfaceTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/ModApiSurfaceTest.kt) walks the `neri` object in the engine and checks `neri.has`, permissions, setting types and type declarations. Matching names establish only that the entry points still exist. Examples and behavioral tests must also check what arguments mean, when calls fail and in what order calls occur.

## 3. How long does a permission last?

Suppose a mod looks up a song and returns a playback URL. Two network accesses follow, each with a different caller.

| When | Who decides | What the host checks |
|---|---|---|
| A script calls `neri.http.fetch` | [ModBroker](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModBroker.kt) | Identifies the mod from the session the host maintains, checks that the mod is still running and looks up the required permission by operation name. After the user grants permission, it reads the state again and drops the request if the original caller has left |
| A request starts or follows a redirect | [ModHttp](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt) | Checks the destination against the hosts the mod may access and checks local network access separately. Uses a dedicated client |
| The player or image loader fetches content | [ModMedia](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/audio/ModMedia.kt) | Recognizes URLs supplied by mods, checks connections and redirects, and strips credentials added by the app |
| The user revokes a permission | [ModManager.setGranted](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/ModManager.kt) | Updates the grants and cancels requests in progress in the affected sessions. Later operations read the grants again |

Revocation cannot recall data that has already reached a server. A mod with access to both listening history and the network can send that history elsewhere. The app also treats credentials for built-in platforms separately from sign-in details a user supplies to a mod's own service. See [permissions and sign-in](../mod/security_EN.md).

When troubleshooting, start with the [activity trace](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/trace/ModTraces.kt). The host records calls, operations, permissions and outcomes, including details such as the host a request tried to reach. The script writes its own log. Use the trace to find which step the host denied and the log to understand why the script took that step. The trace combines repeated events and cannot reconstruct the full contents of each request.

## 4. Requests after a skip and retries after process exit

### Who is still waiting after a skip?

[ModRuntime](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/runtime/ModRuntime.kt) tracks two kinds of IDs. When the app asks a script for a playback URL, it makes a call. When the script asks the app for network access, it makes a request. Several calls can share the result of a single sign-in renewal. The host only knows which call originally made the request.

The example below follows `aCallThatEndsAfterTheNextOneAskedStillGivesUpItsPlaces` in [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt). Each session allows [32 concurrent requests](../../modules/mod/src/main/java/moe/ouom/neriplayer/mod/broker/ModHttp.kt). The numbers in the table are request IDs from the test. A single song can account for many requests.

| Input | What the host sees | Result |
|---|---|---|
| Call A sends 1 and 2, B sends 3 through 32, then 101 arrives | All 32 slots are full and both calls are waiting | Reject 101 |
| A ends | The caller behind 1 and 2 has left. No new request has arrived | Keep both requests |
| B sends 102 and then 103 | Each needs one slot | Cancel 1, then 2 |
| B sends 104 | No remaining network request belongs to a call that has ended | Reject 104 |

Only when the session is full does the host cancel the oldest `http.fetch` with a known call ID whose call has ended. It leaves storage writes and page operations alone. The original caller's ID cannot tell the host who else is waiting, so a full session can still disrupt code that shares a request. See [#1298](https://github.com/cwuom/NeriPlayer/pull/1298) and [#1333](https://github.com/cwuom/NeriPlayer/pull/1333) for how this policy evolved.

### Who gets notified first when the isolated process exits?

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

The [original measurements](../architecture/mod-system_EN.md#6-measured-cost) cover different parts of the work in each experiment.

| Question | Method | Historical result |
|---|---|---|
| Does the app take longer to start? | Android 15 emulator, debug build, 14 alternating pairs of cold starts with 8 mods all on and all off, measuring main-thread CPU time | Median 2.96 s on and 3.06 s off. The median paired difference was −0.23 s, with an interquartile range of −0.39 to +0.12 s |
| How much memory does the isolated process use? | Emulator running Festivals, Snowfall and Aurora together | The process used 16 MB of proportional set size (PSS), which counts a proportional share of shared memory. Dividing by 3 cannot give the cost of each mod |
| How long does it take to rewrite 60 lines of lyrics? | In one process on a Mac, reusing the engine or creating one and loading the runtime | With reuse, the median was 0.09 ms and P90 was 0.20 ms. With a new engine the figures were 2.2 and 4.0 ms. Both exclude process startup and Binder |
| How long does it take to record a trace entry? | Windows desktop JVM. The repository's [TraceCostTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/trace/TraceCostTest.kt) takes the fastest of 6 rounds of 50,000 iterations each | About 0.14 µs to combine a repeated event and about 4 µs to record a network request, including extracting the host |

The startup comparison subtracts the time with mods off from the time with mods on within each pair, then takes the median. Subtracting the two group medians gives −0.10 s and answers a different question. The computer was compiling other projects at the time, and the middle half of the paired differences spans zero. The measurements show neither a consistent slowdown nor evidence of a speedup. The original record omits individual pairs, so the summary cannot be used to reconstruct the distribution.

## 6. How to check the results

Follow the [contribution guide](../../CONTRIBUTING_EN.md) to set up the Android build environment. Install [CMake 3.22.1 or later and compilers for C and C++17](../../modules/mod/src/main/cpp/CMakeLists.txt) on the host, then run these commands from the repository root.

```bash
git submodule update --init --recursive
./gradlew :mod:testDebugUnitTest :mod:verifyCrap
```

First check for skipped tests in `modules/mod/build/test-results/testDebugUnitTest/`. The [build script](../../modules/mod/build.gradle.kts) builds a host engine for JVM tests. Tests that require the engine are skipped if the [host build tool](../../tools_pub/mod/build_host_engine.py) cannot find CMake or a C++ compiler.

- [ModPackageTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/pack/ModPackageTest.kt) checks package handling and [ModBrokerTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/broker/ModBrokerTest.kt) checks authorization.
- [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt) controls the connections and the order of requests to check cancellation order, disconnections and retries from Section 4. [ModCrashRecoveryTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/crash/ModCrashRecoveryTest.kt) checks how the app handles crash records on the next launch.
- [Quality gates and NeriGuard](./test-integrity_EN.md#2-structure) explains why these tests still matter when `:mod:verifyCrap` passes. The current scoring scope covers only Kotlin sources under `broker` and `manifest`. The session scheduling in Section 4 lives under `runtime`.

These commands check behavior. Reproducing the emulator startup timings in Section 5 requires a separate experiment. Keep the device, commit and build type fixed, alternate between enabling and disabling the same set of mods, save the CPU times for each pair and record time to first frame separately. To assess what users experience when they skip a song, measure from the app's initial call to the start of playback, separating engine time, interprocess communication, network access and buffering.

[Research index](./README_EN.md) · [Maintainer checklist](../architecture/mod-system_EN.md#7-checklist-for-changes) · [CC BY 4.0](https://creativecommons.org/licenses/by/4.0/)
