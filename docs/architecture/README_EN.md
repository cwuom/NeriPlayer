[English](./README_EN.md) | [中文](./README.md)

# Architecture quick reference

A single entry page for maintainers and AI agents: where a change goes, which checks to run, and which files tend to conflict. The documents below are authoritative; this page only indexes them and collects the conventions.

| To learn about | See |
| --- | --- |
| Module dependencies (generated) | [module-graph.md](./module-graph.md) |
| Module responsibilities, dependency rules, ownership | [Implementation notes · Module layout](../implementation_EN.md#module-layout) |
| Standard recipes for existing platforms, settings, USB, sync | [Contribution guide · Extension Paths](../../CONTRIBUTING_EN.md#extension-paths) |
| Gate definitions and commands | [Quality checks](../../tools_pub/quality/README_EN.md) |
| Clear-downloads stages and invariants | [Download runtime README](../../modules/download/runtime/README.md) |
| `PlayerManager` owner map and conventions | [PlayerManager and its owners](./player-manager_EN.md) |
| `GlobalDownloadManager` owner map and conventions | [GlobalDownloadManager and its owners](./global-download-manager_EN.md) |
| Design, security boundary and measured cost of the mod system | [Mod system](./mod-system_EN.md) |
| Maintainability score, audit findings and split roadmap | [Maintainability score](./maintainability_EN.md) |

## 1. Where changes go

| Change | Location | Convention |
| --- | --- | --- |
| Unit-testable playback rules | `policy/`, `runtime/`, `queue/` in `:playback:logic` | No runtime dependency; new files join the CRAP scope automatically |
| Playback commands, queue advance, engine | `core/player/` in `:playback:runtime` | `PlayerManager` is main-thread only; debug builds log off-thread calls through `PlayerMainThreadContract` |
| Playback position and playing state | `PlayerManager.playbackStatus` | Write only through `publishPosition` / `publishPlaying(source, value)`; the `PlaybackStatusWriter` enum names the source, so grep lists every writer |
| New player state | The [matching owner](./player-manager_EN.md) or a new one, referenced from `PlayerManager` | `PlayerManager` has no mutable fields, and the gate rejects new `var` properties, non-private mutable holders and files of `fun PlayerManager.xxx` extensions; owners read other player state through a port (see `ExternalLyricOutputPort` with `PlayerManagerExternalLyricOutputPort`); tests use the owners' `@VisibleForTesting` hooks, not reflection on `PlayerManager` |
| Engine setup and settings observers | `lifecycle/engine/` (player listener, error branches) and `lifecycle/settings/` (settings collectors by topic) | `initializePlaybackEngine` and `observePlaybackSettings` are ordered tables of contents; add steps to the matching topic file |
| Playback cache | `lifecycle/PlaybackMediaCacheOwner`, `lifecycle/runtime/PlayerEngineHandles` | No cache IO on the initialization thread; call `engine.awaitPlaybackMediaCache()` before reading cache contents; with an unknown limit the cache is read-only and never evicts |
| Download rules / execution | `:download:logic` / `:download:runtime` | Clear-downloads is split by stage in `manager/batch/GlobalDownloadManagerClear*.kt` |
| Native | `modules/native/src/main/cpp` | Only `Java_*` symbols are exported (`cmake/NeriNativeExports.map`); new JNI entry points keep static `Java_` registration or update the export map; realtime callbacks take no locks, allocate nothing and do not log |
| Settings | `data/settings` in `:local` (KSP schema) plus the app settings screens | See extension path 5 |
| Vendor-private capabilities | Settings a device cannot offer are listed in `UnavailableSettingKeys` | See the extension paths |
| Screens and components | Responsibility subpackages under app `ui/` | Put new implementations in `lyrics/`, `playback/`, `navigation/` and similar, not in the `ui/component/` root |

## 2. Checks, fastest first

```bash
# seconds: every structure check, plus relaxed gates and weakened tests (committed changes only; needs Python 3.11, and the network the first time)
python3 -B tools_pub/quality/quick_check.py --title "fix: the planned pull request title"

# minutes: also compile and run the modules and tests this change touches
python3 -B tools_pub/quality/quick_check.py --tests

# ten minutes or more: everything, which CI runs as well
./gradlew verifyModularization
```

Run the first two before you push. The Quick check job in CI runs the same tests; when it fails, fix it right away instead of waiting for the emulators and the full tests. A failed job lists all of its problems at once in the summary, with file, line and what to do.

When a gate is red:

- Change the code or add a test, not the gate. The Change guard job ([NeriGuard](https://github.com/cwuom/NeriGuard) plus the rules of this project) stops raised limits, removed scopes, new suppressions or lint baselines, deleted or skipped tests, and assertions that check less
- When a limit really has to give, or the gate is wrong: stop, leave it red, and explain why in the pull request description. The maintainer decides. Do not look for another way around it
- A fix needs a test that fails on the old code, and a refactor must not change the expected results of existing tests. The Old and new behavior job runs both versions of code and tests against each other; to do so before a push, run `python3 -B tools_pub/quality/guard_tool.py verify --title "fix: …"`

Native, DSP and Worker commands are listed under "Pre-submit checks" in the contribution guide.

| Rule | Limit | When exceeded |
| --- | --- | --- |
| Source file length | < 2000 lines | Split by responsibility; do not park files at 1999 |
| Direct source files per directory | ≤ 16 | Add a responsibility subpackage |
| Function length | 120 lines, 200 for `@Composable` | Split the function; baselined functions may only shrink, then run `--update-baseline` |
| CRAP | ≤ 9 | Add tests or reduce complexity |
| God objects (`config/quality/god-objects.json`) | `var` properties, non-private mutable holders, extension files/members and lines may only shrink | Put new state in an owner class and new behavior in its methods; after shrinking run `god_objects.py --tighten` |
| Bytecode dependency allowlist | New entries need a `reasons` entry in their domain | Prefer removing the dependency |
| Maintainability score (`config/quality/maintainability.json`) | Size, complexity, coupling, duplication, testability and safety may each not fall more than 0.5 points below their own `floor` | `maintainability_score.py --worst 20` lists what to fix first; after a score rises run it with `--tighten` |
| Test reflection (`config/quality/test-reflection-budget.json`) | Each module's `getDeclared*` and `declared*` lookups in tests may only shrink | Give the class under test a `@VisibleForTesting` hook; after shrinking run `reflection_budget.py --tighten` |
| Package | Matches the directory | Update package and references when moving files |

## 3. Fewer merge conflicts

- Quality configuration is split per module: `config/quality/{crap-scope,domain-dependencies,function-length-baseline}/<module>.json`; edit only your module's file.
- Line-budget tests scan directories, so new files need no registration.
- Do not hand-edit generated files: `docs/architecture/module-graph.md` (`module_graph.py --write`) and the Baseline Profiles.
- One topic per PR; CI suggests splitting above 50 files or 1,000 added lines.
- New state goes into owner classes so that hot files such as `PlayerManager.kt` are not edited by everyone at once.

## 4. Test conventions

- Tests live in the implementing module's `src/test` / `src/androidTest`; host integration tests live in app.
- Locate project files in tests with `RefactoredSourceFamilyResolver.projectFile` / `sourceFamilyFile` from the `:common` test fixtures instead of copying `locateProjectFile`.
- New tests assert behavior rather than reading production source text; structural rules belong to the gate scripts.
- Tests swap the global hosts `PlayerDependencies`, `DownloadHosts`, `LocalMediaHostAccess` and `NeriUserDataDatabase` with `replaceForTest(newValue)`, keep the returned previous value and pass it back when they finish; `null` clears the host. Do not reflect on their private fields: a renamed field only fails at run time.
- `PlayHistoryRepository` and `PlaylistUsageRepository` swap their background scope through `replaceScopeForTest`; `GitHubSyncViewModel` and `WebDavSyncViewModel` take their storage through a test constructor.
- `NPLogger` output is swallowed in JVM tests; put debugging details in assertion messages.
- Do not run `verifyCrap` with a `--tests` filter; unrun code gets zero coverage and fails the gate falsely.

## 5. Environment

- The `np-submodule/NeriPlayer-Core`, `accompanist-lyrics-core` and `accompanist-lyrics-ui` submodules take part in the build.
- Command-line builds need `ANDROID_HOME`; run the full suite on JDK 21 with a discoverable JDK 17.
- Gradle paths drop the `modules/` prefix: `modules/playback/runtime` is `:playback:runtime`.
