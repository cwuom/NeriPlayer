[English](./maintainability_EN.md) | [中文](./maintainability.md)

# Maintainability score

`tools_pub/quality/maintainability_score.py` scores maintainability (0-100) from signals that can be counted in the repository. `verifyModularization` and the CI ratchets both check it, and the score may only rise. The target is 90.

## Audit findings (baseline `master@cc5accdff`)

| Problem | Today | Impact |
| --- | --- | --- |
| God objects | 13 objects add up to 1902 coupling points: 1692 extension members and 210 `var` properties or non-private mutable holders | A `fun X.foo()` extension can read and write all of `X`'s internals, so changing one of them means understanding the whole shared state and call graph first. `PlayerManager` has no `var`, but its 407 extensions across 46 files still work this way |
| Reaching into internals | 717 references in other files read a god object's non-public properties or nested types directly (`AudioDownloadManager.hlsResumeStore`) | Dependencies hide at call sites, so a class does not say what it depends on; the three download managers read each other's owners |
| Large files | 96 production files exceed 1000 lines and 16 sit at 1900-1999 lines; 26.8% of production code lines are in files over 1000 lines | People and AI agents need several reads per file, and a change can miss another branch in the same file |
| Long functions | 15.5% of function code lines are in functions over the length limit; the P99 Composable is 471 lines | Many branches, hard to unit test, out of reach of the CRAP gate |
| Test isolation | Tests still look up non-public members by name 167 times (235 before #810) | Renaming a field breaks tests only at run time |
| Global state | `DlnaCastManager` has 38 `var` properties, `FloatingLyricsOverlayManager` 22, `LyriconManager` 16, `AudioReactive` 11 | Private mutable state in a singleton cannot be rebuilt in tests or scoped to a session |

## How the score is computed

The score is the weighted average of five dimensions, each 0-100:

| Dimension | Weight | Formula | Reference |
| --- | ---: | --- | --- |
| `godObjects` | 40 | Share of the reference god object coupling that is gone. Coupling = extension members + `var` properties + non-private mutable holders of every object in `god-objects.json` | 1902 |
| `internalReach` | 20 | Share of the reference "reaching into internals" that is gone: references of the form `Object.member` from other production files to a non-public property or nested type of a registered `object` singleton. Calling its functions is normal API use and does not count; the object's own file and its `<Name>*Port.kt` / `<Name>*Wiring.kt` adapters form its composition root and do not count either | 717 |
| `fileSize` | 20 | Share of production Kotlin lines in files of at most 1000 lines | - |
| `functionSize` | 10 | Share of function code lines in functions within the length limit (120, or 200 for Composables) | - |
| `testIsolation` | 10 | Share of the reference reflective lookups in tests that is gone | 235 |

All references come from `master@cc5accdff`, live in `reference` in `config/quality/maintainability.json`, and do not change afterwards.

An object is registered as a god object when other files declare 40 or more extension members on it, or when it is a singleton with 10 or more `var` properties and mutable holders. The registry is `config/quality/god-objects.json`; `god_objects.py` also checks a budget per object.

```bash
python3 -B tools_pub/quality/maintainability_score.py            # prints signals, dimensions and the total
python3 -B tools_pub/quality/maintainability_score.py --tighten  # raises floor to the current score after it rises
```

The check fails only when the score falls more than 0.2 points below `floor`, so small drift from feature work does not block. Tighten once before merging a refactoring pull request.

## Progress

| Point | Total | godObjects | internalReach | fileSize | functionSize | testIsolation |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| `master@cc5accdff` | 23.09 | 0.0 | 0.0 | 73.2 | 84.5 | 0.0 |
| #810 + #811 | 25.98 | 0.0 | 0.0 | 73.2 | 84.5 | 28.9 |
| `GlobalDownloadManager` state moved into owners (#813) | 27.47 | 3.7 | 0.0 | 73.3 | 84.5 | 28.9 |
| `LocalAudioImportManager` dissolved into stateless helpers grouped by responsibility (#814) | 29.29 | 7.7 | 0.3 | 74.0 | 84.8 | 28.9 |
| `AudioDownloadManager` split into owners with constructor dependencies (#816) | 32.25 | 12.6 | 4.6 | 74.5 | 85.0 | 28.9 |
| `LocalMediaSupport` split into cache owners and collaborators by responsibility (#817) | 38.32 | 25.3 | 8.4 | 75.4 | 85.5 | 28.9 |
| 23 oversized UI files split by moving whole declarations (#818) | 39.44 | 25.3 | 8.4 | 80.9 | 85.5 | 28.9 |
| State of four playback singletons moved into replaceable controllers, DLNA casting split by responsibility (#819) | 41.48 | 29.9 | 8.5 | 81.3 | 85.6 | 29.8 |
| `LocalPlaylistRepository` split into state, persistence and editing collaborators (#820) | 43.43 | 34.6 | 8.5 | 81.6 | 85.6 | 29.8 |
| First `PlayerManager` leaf extensions turned into classes with constructor dependencies (#821) | 44.91 | 38.1 | 9.1 | 81.6 | 85.7 | 29.8 |
| The 27 nested types of `ManagedDownloadStorage` moved unchanged to the top level (#822) | 47.36 | 38.8 | 19.8 | 81.7 | 85.7 | 29.8 |
| `ManagedDownloadStorage` split into storage collaborators (#824) | 54.88 | 55.9 | 20.4 | 83.4 | 86.4 | 31.1 |
| `DownloadExecutionRoomStore` and `DefaultDownloadExecutionHost` split into private collaborators (#825) | 64.40 | 62.2 | 54.5 | 84.1 | 86.8 | 31.1 |
| Second `PlayerManager` slice: persistence, queue, seek, network resume, heartbeat mode, DLNA hand-off, Listen Together streams and song metadata turned into classes with constructor dependencies (#826) | 67.51 | 69.0 | 55.9 | 84.4 | 87.0 | 31.5 |
| First `GlobalDownloadManager` slice: the admission and batch presentation hubs and eight small files turned into classes with constructor dependencies (#827) | 71.39 | 74.9 | 63.0 | 84.8 | 87.1 | 31.5 |
| Third `PlayerManager` slice: URL resolution (per-source resolvers, cache, refresh and recovery policy) and the Media3 engine callbacks turned into classes with constructor dependencies (#828) | 72.44 | 77.3 | 63.0 | 85.1 | 87.2 | 31.5 |
| Unit tests in app, local, platform, ltwlan and sync use compile-checked test seams instead of reflecting into private members by name (#829) | 75.76 | 77.3 | 63.0 | 85.1 | 87.2 | 64.7 |
| Fourth `PlayerManager` slice: starting a song, transport, progress updates, queue navigation and playback start commands turned into classes with constructor dependencies (#830) | 78.37 | 83.4 | 63.0 | 85.4 | 87.4 | 65.5 |
| Second `GlobalDownloadManager` slice: clearing, catalog deletion and scanning, and core commit and enrichment publication turned into classes with constructor dependencies; `AudioDownloadManager` collaborators come from its own wiring file (#831) | 82.25 | 90.2 | 67.5 | 86.4 | 88.3 | 65.5 |
| Fifth `PlayerManager` slice: initialization, rollback, cache clearing, audio offload, USB exclusive control and release turned into classes; `PlayerManager` has no extension members left (#832) | 83.33 | 92.9 | 67.5 | 86.4 | 88.3 | 65.5 |
| LAN, USB, the playback service, DLNA, Listen Together, lyrics and other features depend on small host interfaces forwarded by `PlayerManager*HostPort` adapters instead of reading `PlayerManager` internals (#833) | 87.82 | 92.9 | 90.0 | 86.4 | 88.4 | 65.5 |
| Third `GlobalDownloadManager` slice: batch preparation and recovery, cancellation, startup and post-core recovery, network policy, download requests and execution, playback of downloads and the facade's bootstrap turned into classes; none of the 13 god objects has extension members left, and no other file reads their internals | 93.26 | 100.0 | 100.0 | 88.3 | 90.4 | 65.5 |

## Split conventions

People and AI agents change code by these rules, and reviews check them:

1. **A god object is only a facade and a composition root**: public commands and read-only state are one-line delegations, and `internal val` properties hold the owners and coordinators built in that file. No `var`, no exposed mutable holders.
2. **Behavior lives in classes**: orchestration across owners is an `internal class XxxCoordinator(...)` whose dependencies all come through the constructor: owner instances, other coordinators, or a small interface (port). Do not pass the god object itself, and do not write `GodObject.` inside the class.
3. **No new `fun GodObject.xxx` extensions**: move old extensions into coordinators by responsibility, then delete them. Delete extensions that only forward to an owner and let callers call the owner.
4. **Do not read internals across files**: when another file needs an owner, inject it through the constructor. Move data types nested in a god object to their own files. Objects that adapt a port live in `<Name>*Port.kt` or `<Name>*Wiring.kt`; those files only adapt and wire, they hold no behavior, and they never re-export a member through a top-level alias such as `val x get() = Name.member`. That is a service locator: the dependency stays hidden, and `maintainability_score.py` rejects it. Callers that are not split yet keep writing `Name.member` until their own split injects it.
5. **Moves do not change behavior**: only move code, change receivers and pass dependencies explicitly; keep locks, coroutine scopes, threads and call order as they are. Where that is not possible, stop and say so instead of changing logic on the way.
6. **Tests use fake dependencies**: build coordinators with fake ports or real owners, never reflection. Before moving weakly covered paths, add characterization tests and make them pass on the old code first.
7. **Size**: files at most 1000 lines, functions at most 120 lines (200 for Composables).

For the `PlayerManager` owner map see [PlayerManager and its owners](./player-manager_EN.md).
