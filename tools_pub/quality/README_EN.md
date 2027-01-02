[English](./README_EN.md) | [中文](./README.md)

# Quality checks

These tools check method complexity, source ownership, and dependency boundaries.

- Requires JDK 17, an Android build environment, and Python 3
- The Python scripts use only the standard library; the quick check and `guard_tool.py` need Python 3.11 or newer, and the network the first time
- Gates that run `:playback:runtime` JVM tests also need a Gradle-discoverable JDK 21
- Production compilation still targets 17

| Check | Purpose |
| --- | --- |
| `verifyCrap` | Combines method complexity and JVM test coverage to check risk scores in scope |
| `verifyModuleBoundaries` | Checks module registration, source ownership, dependency direction, package paths, and size limits |
| `verifyDomainDependencies` | Checks direct JVM class dependencies and host bridge member calls in protected packages |
| `verifyFunctionLength` | Rejects new Kotlin functions above the length limit; baselined long functions may only shrink |
| `verifyDomainDependencyBudget` | Keeps allowlist entries without a written reason from growing |
| `verifyTestReflectionBudget` | Keeps each module's test lookups of non-public members by name from growing |
| `verifyMaintainabilityScore` | Keeps each of the six dimensions of the maintainability score (0-100) from dropping below its ratcheted floor; see [Maintainability score](../../docs/architecture/maintainability_EN.md) |
| `mutationTest` | Changes production code one spot at a time and lists the changes no unit test noticed; runs weekly, see [Mutation testing](#mutation-testing) |
| [NeriGuard](https://github.com/cwuom/NeriGuard) `check` | Points out edits that turn checks green without making the code better; see [No shortcuts](#no-shortcuts) |
| NeriGuard `verify` | Runs both versions of code and tests against each other, to show that a fix is covered and a refactor changed nothing |
| `project_guard.py` | Points out edits that relax the limits only this project has: CRAP scope, dependency rules, god objects, functions exempt from the length limit, mutation scope |
| `quick_check.py` | Every check that answers within seconds or minutes; the same command before a push and in CI |

## Commands

Run from the repository root:

```bash
./gradlew verifyModularization
./gradlew :app:verifyCrap :app:verifyDomainDependencies
./gradlew :app:crapReport
```

| Task | Scope and behavior |
| --- | --- |
| `verifyModularization` | Aggregates all checks; see the list below |
| `verifyLint` | Runs only lint for `app` and every owned library; CI runs it as a separate job |
| `:app:check` | Includes CRAP and domain dependency checks |
| `:app:crapReport` | Validates inputs and generates the report; over-threshold scores do not fail |
| `:sync:verifyCrap` | Combines coverage of `:sync` and the sync models in `:model` |
| `:local:verifySyncIntegrationCrap` | Checks the entire `data/sync` directory under `:local` |

`verifyModularization` includes:

- Structural checks and module graph freshness
- Function length, allowlist budget, god object budget and test reflection budget ratchets
- Debug JVM tests of `app` and the owned JVM libraries
- The combined CRAP report
- Domain dependency checks
- Lint
- Build-logic tests

`:local:verifySyncIntegrationCrap` runs JVM tests for the Android sync adapters and supplements the full `:local` gate.

Owned libraries are registered in [gradle/owned-modules.txt](../../gradle/owned-modules.txt). See the [implementation notes](../../docs/implementation_EN.md#module-layout) for module responsibilities.

- **Kotlin/Java modules**: full coverage collection; independent CRAP tasks use the same threshold over their own source scopes
- **`:native` module**: pure-native Android library, included only in registration, structural checks, and lint
- `:native` creates no JaCoCo data, CRAP tasks, or JVM test tasks
- Independent CI checks the three native USB host profiles and four ABI builds
- `tests/dsp/` is a standalone CMake/CTest suite
- These checks run outside the JVM gates; see the [Native module README](../../modules/native/README.md) for commands

Run focused checks for affected modules:

```bash
./gradlew :playback:logic:verifyCrap :playback:runtime:verifyCrap
./gradlew :download:logic:verifyCrap :download:runtime:verifyCrap
./gradlew :local:verifyCrap :local:lintDebug
./gradlew :platform:verifyCrap :platform:verifyDomainDependencies :platform:lintDebug
./gradlew :lyrics:verifyCrap :lyrics:lintDebug
./gradlew :sync:verifyCrap :sync:verifyDomainDependencies :sync:lintDebug
./gradlew :local:verifySyncIntegrationCrap
./gradlew :listentogether:verifyCrap :listentogether:verifyDomainDependencies :listentogether:lintDebug
```

## CRAP

`crap_report.py` calculates method risk as `C² × (1 − cov)³ + C`:

| Metric | Definition |
| --- | --- |
| `C` | JaCoCo `COMPLEXITY` `missed + covered`, the method cyclomatic complexity |
| `cov` | `covered / C`, the complexity coverage |
| Full coverage | At `cov = 100%`, `CRAP = C` |

- `cov` approximates path coverage; it is neither line coverage nor a strict independent-path measure
- Pass condition: a scoped method's unrounded raw score is `<= 9`; `> 9` fails
- There is no average-score gate and no historical baseline exemption

### Threshold and refactoring

The threshold `9` gates complexity and coverage risk.

- Refactoring should make entry points, business steps, state ownership, and failure handling easier to trace
- Do not split methods or add forwarding layers just to lower a score
- Do not loosen the threshold, shrink the scope, or weaken valid tests
- Coverage only shows that code ran; see [Mutation testing](#mutation-testing) for whether the assertions work
- Review combines dependency checks, behavior and boundary tests, lint, and relevant integration or device checks
- This assesses responsibility split and assertion quality

References: [CRAP author](https://www.artima.com/weblogs/viewpost.jsp?thread=215899), [JaCoCo counters](https://www.jacoco.org/jacoco/trunk/doc/counters.html).

### Scope

[config/quality/crap-scope/](../../config/quality/crap-scope/) (one file per module, merged in file name order):

- `source_patterns` selects whole files
- `method_scopes` selects classes and JVM method names, including constructors and Kotlin default-argument methods
- Recursive patterns include new files and subdirectories
- Methods outside the gate scope still appear in reports but do not decide the gate result

Data sources of `:app:verifyCrap`:

- Gets app and registered-library Kotlin/Java bytecode through AGP `ScopedArtifact.CLASSES`
- Merges real test execution data into JaCoCo XML
- Merges sources from each JVM module's `src/main/java` and `src/main/kotlin` into `app/build/reports/crap/sources`
- Duplicate paths and missing or empty execution data fail the task

Reporter exit codes:

- 2: invalid XML or counters, empty configuration, unmatched rules, or missing scoped sources or methods
- 1: a score above the threshold

Counting rules:

- Pure interfaces are validated through class records
- Executable default implementations are still scored
- Coroutine, lambda, and Compose bytecode use the actual counters after JaCoCo's built-in filtering
- Source branch counts differ from the JVM complexity in reports

When moving or splitting code:

- Review the complete diff and actual XML before updating scope, and keep previously checked logic
- Kotlin `internal` methods may carry module suffixes, so selectors must match the real JVM names
- For delegating Android hosts, distinguish tested components from unexecuted entry points
- Component coverage does not prove host I/O, Provider, or Compose behavior

### Reports

Combined reports are written to `app/build/reports/crap/`:

| File | Contents |
| --- | --- |
| `methods.json` | All JVM methods mapped to production sources |
| `above-8.md` | Methods with unrounded scores strictly above 8, including out-of-scope methods |
| `scope.md` | Every method in the gate scope |
| `coverage.xml`, `coverage/index.html` | Combined JaCoCo coverage |

Each `methods.json` entry has the signature, location, complexity, coverage, score, and scope flag.

- Independent CRAP reports are in each module's `build/reports/crap/`
- Local sync adapter reports are in `modules/local/build/reports/sync-crap/`

## Quick check

```bash
# Seconds: structure checks, NeriGuard check and project_guard, no Android SDK needed
python3 -B tools_pub/quality/quick_check.py --title "fix: the planned pull request title"
# Minutes: also compile and run the affected tests
python3 -B tools_pub/quality/quick_check.py --tests
```

- Changed library modules run all of their tests with CRAP; app runs the changed tests and those that mention changed code, at most 80 test classes
- The Quick check job in CI waits for no other job and runs the same tests; when its tests fail, the emulator jobs do not start
- It does not replace the full tests, lint and emulators, which all still run
- `.github/scripts/ci_failures.py` turns all failures of a build into one list. Tests that only passed on the second try are listed as unstable

## No shortcuts

Two jobs look after this. Both rely on [NeriGuard](https://github.com/cwuom/NeriGuard), with the settings of this project in [neriguard.toml](../../neriguard.toml):

| Job | Runs | What it does |
| --- | --- | --- |
| Change guard | `neriguard check` and `project_guard.py` | Compares the commits before and after a change. It only reads files and never runs code of the pull request |
| Old and new behavior | `neriguard verify` | Runs both versions of code and tests against each other |

You can run them before a push. The second command compiles and swaps files of the working tree meanwhile, so it needs a tree without uncommitted changes:

```bash
python3 -B tools_pub/quality/quick_check.py --title "fix: the planned pull request title"
python3 -B tools_pub/quality/guard_tool.py verify --title "fix: the planned pull request title"
```

`guard_tool.py` reads the pinned commit of NeriGuard from [change_guard.yml](../../.github/workflows/change_guard.yml), downloads it into `build/neriguard/` the first time, and passes its arguments on. To update NeriGuard, change only that line.

### Change guard

| Stopped | Examples |
| --- | --- |
| Relaxed limits | Raising a budget or length limit, lowering the score floor, reweighing the score; leaving the CRAP scope (also with only some methods still listed, or without one of several coroutines of the same name), deleting a dependency rule, letting it cover fewer classes, allowing a whole library, a larger god object, fewer classes in mutation testing |
| Checks that can no longer fail | `continue-on-error`, `\|\| true`, `-x` tasks, lint baselines, a check dropped from a workflow or for one module, narrower `paths`/`branches`/`types` that leave some pull requests unchecked, retries for tests, a changed threshold or command of a gate |
| Weakened tests | Deleting, `@Ignore`, `assume`, losing more than half of the assertions, only checking "not null" or a range, checking only `if` a condition holds, no longer expecting an exception, no longer waiting for the result, catching the failed assertion, assertions in a function that nothing calls, new tests without an assertion; also inside a helper of the same file, and in Python, JavaScript and Swift tests |
| Tests that were useless from the start | The function under test computes the expected value, a value is compared with itself, only the test's own stand-in is asked, the source is searched for a line instead of being run, a look before the thing can have happened |
| Code that was fitted to its tests | Shipped code with a path of its own for a value of the tests, another way in the debug build, an `equals` that leaves out members, the fix in a new parameter that only the tests use |
| Hidden problems | Suppressed lint findings that crash, an empty `catch`, production code that asks whether it runs in a test |
| A gate edited to fit the code | One pull request changes product code and also a gate script, `neriguard.toml` or `change_guard.yml` |
| Fixes without a test | The title says `fix` and no test changed |
| Data of an older version that can no longer be read | A type that is saved in a backup, a playlist or the sync archive gets a field without a default or loses an enum value, or the schema of a released database is edited. `[saved]` in `neriguard.toml` names these types; add a new one there |

- The workflow, the settings and `project_guard.py` come from the default branch, so editing them in a pull request does not change its own result
- Red means that the maintainer should look; it does not block the merge. "Worth a look" is only a list. "New code deletes data or writes over a file in place" needs a test: is everything that must not get lost still there when something goes wrong?
- The summary ends with **Try on a real phone**: the parts of this pull request that only a device can prove, with the steps to try. When the checks are green, go through it. Areas and steps are in `config/quality/device-risks.json`
- When it is wrong, or when you find a new way around: general rules are changed in the repository of NeriGuard, followed by a new commit hash here. For `neriguard.toml`, add a failing case to `test_guard_tool.py` first; for the limits that `project_guard.py` looks after, to `test_project_guard.py`
- A new check in a workflow needs a name that is recognized, or nobody hears about it when it is removed later. Names like `verify…`, `test…UnitTest`, `connected…AndroidTest` and `mutationTest` of `gradlew` or `*_check.py` are known; add others to `[checks]` in `neriguard.toml`

What it cannot see is listed [by NeriGuard](https://github.com/cwuom/NeriGuard/blob/main/docs/limits.md). This project adds these:

- Complex logic moved to a new file outside the CRAP scope
- Sources that move to another package or module without a change of the build script, so that mutation testing no longer covers them
- A renamed file whose single methods are taken out of the CRAP scope in the same change

### Old and new behavior

It runs on every pull request that changes JVM unit tests; the title decides what turns red. Emulator, iOS and Python tests do not run here: a pull request that changes only those is not compared, and next to unit tests they are listed as not run, and a `fix` whose unit tests all pass on the old code is only not provable then. When only tests changed, only the wrong answers below are tried

- **New tests on the old code**: at least one has to fail, otherwise nothing guards the fix; when all pass, a `fix` turns red. A failed test runs once more on the new code, and one that fails on both sides is no proof
- **Old tests on the new code**: every failure is behavior that changed; red for a `refactor`. A deleted test that would fail now is red with any title. A failed test runs once more on the old code, and one that fails on both sides does not count
- **Taking the fix out**: when the tests do not compile on the old code, the declarations of the new code stay and its function bodies go back to the old ones, piece by piece, for ten minutes at most. A test that fails then is a proof in part and stays green; when none does, a `fix` turns red, and the report names the places that nobody noticed
- **Wrong answers on purpose**: every function that a new test calls gives a wrong result or does nothing. A test that still passes probably does not look at the result. It is only listed and turns nothing red, because in a trial on 30 pull requests all six tests it asked about were good. Ten minutes at most, and no conclusion when they are over
- **Not provable, stays green**: neither way has an answer, for example because tests were skipped, gave no result, or failed with a helper of the other version
- After a lost connection, a killed process or a run of more than 30 minutes nothing was compared, and that is not the same as no problem: `guard_tool.py` compares up to three times, as long as the job has time for it, and turns red only then. The log names the reason; run the job again, no change is needed
- Only the old tests show that a `refactor` kept the behavior, so it also turns red when they did not run, were all skipped, or failed and could not be repeated on the old code. Old tests that only do not compile with the new code are still just listed
- When a `fix` also changes library versions or the build, it goes back to the old ones first. Only when the new tests do not run with those, it tries the new ones, and a failure is no proof then. It cannot put a moved submodule back and says so
- When only a test helper, test fixture or test resource changed, the tests that use it run, at most 60 classes
- The title counts as it is when the job runs; run the job again after you change it to `fix` or `refactor`
- On your machine it puts the files back when it is done. A file that you edit meanwhile is saved separately and the result is withdrawn; only the files of this comparison are watched, so better do not edit code while it runs. After a forced kill, look at `git diff` first and keep your own edits, then use `git restore` and delete the old files that are left over

## Mutation testing

Mutation testing changes one spot of the production code at a time, for example `<` to `<=`, a negated condition, or an empty return value, and then runs the unit tests that cover it. If no test fails, a mistake in that spot would go unnoticed.

```bash
# The whole module
./gradlew :sync:mutationTest
# Only the classes just edited; comma separated, wildcards allowed, no floor check
./gradlew :sync:mutationTest -PmutationClasses='*.SyncPlaylistOrder*'
```

- Uses [PIT](https://pitest.org), needs no Android environment, and covers `:sync`, `:lyrics`, `:playback:logic`, and `:download:logic`
- Each module declares its scope and floor in `mutationTesting` in `build.gradle.kts`; new scopes should be pure logic
- Runs 4 processes by default; change it with `-PmutationThreads`
- The summary is `build/reports/mutation/summary.md`; an annotated page is `index.html` in the same directory
- [mutation_tests.yml](../../.github/workflows/mutation_tests.yml) runs it weekly or on demand; pull requests run it only when they change its own setup
- The task fails when the tests notice less than `minimumDetected`; raise the floor when the share grows
- Some changes cannot affect the result, such as which of two equal timestamps wins, and need no test
- Inlined standard library code is not counted

## Dependencies

Dependency enforcement combines source-level structural checks with bytecode-level direct dependency checks. Rules are defined in [module_boundaries.py](./module_boundaries.py) and [domain-dependencies/](../../config/quality/domain-dependencies/) (one file per module); directory names do not imply dependency layers. `module_boundaries.py` also checks that the [module graph](../../docs/architecture/module-graph.md) matches the build scripts.

### Source and module boundaries

Entry point: `module_boundaries.py`, which runs without the Android SDK.

- Reads the module registry, Gradle declarations, and source files
- Checks unregistered build nodes, cycles, forbidden references, production package ownership, and package path consistency
- `:model` cannot depend on project implementations
- Libraries cannot depend on `app`, and protected production packages cannot move back into `app`
- Library production files stay under 2000 lines
- TV (`ui/tv`) and car (`ui/car`) never refer to each other. What they share lives in `ui/bigscreen`, and only `ui/AppBigScreenHost.kt` knows both
- Library production directories and `APP_FAMILIES` directories allow at most 16 direct Kotlin/Java files

### Bytecode domain dependencies

Entry point: `verifyDomainDependencies`.

- Uses `jdeps` from the Gradle JDK to inspect direct class dependencies
- Uses `javap` to verify full JVM signatures of host bridge members
- Platform protocols must not read account repositories, Room, or player state
- Playback/download rules, sync calculations, lyric parsing, and local storage calculations each keep their own allowlists
- Helper classes that the compiler adds by itself are in `COMPILER_HELPERS` of `domain_dependencies.py` and shared by all domains. Extend it only when a Kotlin upgrade brings a new one, never for something the source can refer to

### Domain configuration and scope

- **Automatic inclusion and least privilege**: new classes, nested classes, lambdas, and Kotlin-generated classes in protected packages are checked automatically; allowing one bridge method does not open the rest of its host class
- **Exclusions**: `excluded_classes` matches only the named source class and its `$` nested classes, with no wildcards
- An excluded subpackage must be covered by another protected domain, and excluding a source class does not relax incoming reference restrictions from other classes
- **Failure conditions**: missing artifacts, duplicate classes, empty domains, tool failures, or omitted protected classes fail the task
- **Combined report**: `app/build/reports/domain-dependencies/report.json`
- **Independent reports**: `build/reports/domain-dependencies/report.json` in each of `:platform`, `:sync`, and `:listentogether`
- **Analysis scope**: direct bytecode dependencies only, with no transitive calls or reflection
- Platform dependencies inside shared models and bridge implementations need separate review

## Tool tests

```bash
python3 -B tools_pub/quality/module_boundaries.py
python3 -B tools_pub/quality/function_length.py
python3 -B tools_pub/quality/domain_dependency_budget.py
python3 -B tools_pub/quality/god_objects.py
python3 -B tools_pub/quality/reflection_budget.py
python3 -B tools_pub/quality/maintainability_score.py
python3 -B -m unittest discover -s tools_pub/quality -p 'test_*.py'
```

Tightening and regeneration:

- `function_length.py --update-baseline`: lowers or drops baseline entries after functions shrink or disappear; never adds or raises one
- `function_length.py --stats`: prints the function length distribution (P50/P90/P95/P99/max)
- `domain_dependency_budget.py --tighten`: lowers budgets after allowlist entries are removed; never raises one
- `god_objects.py --tighten`: lowers the budgets in `config/quality/god-objects.json` after a tracked god object (`PlayerManager`, the download managers, the local media and playlist singletons; both `object` and `class` can be registered) shrinks; never raises one. Metrics: `var` properties in the object body and primary constructor, non-private mutable holders (`MutableStateFlow`, `ConcurrentHashMap`, ...), files and members that extend the object, and file lines
- `reflection_budget.py --tighten`: lowers the per-module budgets in `config/quality/test-reflection-budget.json` after tests drop reflection and removes modules that reach 0; never raises one. It counts `getDeclaredField`/`getDeclaredMethod`/`getDeclaredConstructor` (and their plural forms) plus `declaredFields`, `declaredMemberProperties` and similar calls in Kotlin/Java code under `src/test`, `src/androidTest` and `src/testFixtures`, ignoring comments and string contents but counting code inside Kotlin `${...}` string templates; unlisted modules have a budget of 0. When a test needs to swap a class's state, give the class a `@VisibleForTesting` hook (such as `replaceForTest` on the global hosts) instead of raising the budget
- `maintainability_score.py` also rejects top-level re-exports: `val x get() = Name.member`, `val x = Name.member` or a parameterless `fun x() = Name.member` only expose a registered object's member under another name, which is a service locator; the error names the file and line
- `maintainability_score.py --tighten`: raises the `floor` of a dimension in `config/quality/maintainability.json` to its current score after it rises; never lowers one, and changes nothing when the check fails. The check fails only when a dimension falls more than `tolerance` (0.5 points) below its floor, so small drift from feature work does not block; tighten once before merging a refactoring pull request
- `maintainability_score.py --worst 20`: lists the 20 worst places of every kind with file, line and function name, to decide what to change first
- `module_graph.py --write`: regenerates the module graph

CI runs these six ratchets through `.github/scripts/quality_ratchets.py`. A push to master must pass all of them. On a pull request, a failing ratchet is rerun on the base commit, and only violations the pull request adds or worsens fail it; identical violations already on the base branch become a warning, and the base branch needs its own fix. When a dimension of the maintainability score is more than the tolerance below its floor on both sides, the base is scored again with the pull request's quality tools and `maintainability.json`, and a lower pull request score in that dimension also counts as worse; dimensions within the tolerance are not compared. The scores per dimension and per module appear on the summary page of the run.

Domain dependency tests compile isolated fixtures with `javac --release 17`, then run real `jdeps` and `javap` to verify that forbidden class dependencies, bridge members, nested classes, and new files are rejected. They validate the gate tools and do not replace business tests.
