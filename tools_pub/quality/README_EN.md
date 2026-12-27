[English](./README_EN.md) | [中文](./README.md)

# Quality checks

These tools check method complexity, source ownership, and dependency boundaries.

- Requires JDK 17, an Android build environment, and Python 3
- The Python scripts use only the standard library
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
| `change_guard.py` | Points out edits that turn checks green without making the code better; see [No shortcuts](#no-shortcuts) |
| `behavior_evidence.py` | Runs both versions of code and tests against each other, to show that a fix is covered and a refactor changed nothing |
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
# Seconds: structure checks and change_guard, no Android SDK needed
python3 -B tools_pub/quality/quick_check.py --title "fix: the planned pull request title"
# Minutes: also compile and run the affected tests
python3 -B tools_pub/quality/quick_check.py --tests
```

- Changed library modules run all of their tests with CRAP; app runs the changed tests and those that mention changed code, at most 80 test classes
- The Quick check job in CI waits for no other job and runs the same tests; when its tests fail, the emulator jobs do not start
- It does not replace the full tests, lint and emulators, which all still run
- `.github/scripts/ci_failures.py` turns all failures of a build into one list. Tests that only passed on the second try are listed as unstable

## No shortcuts

`change_guard.py` compares the commits before and after a change. It only reads files and never runs code of the pull request.

| Stopped | Examples |
| --- | --- |
| Relaxed limits | Raising a budget or length limit, leaving the CRAP scope (also with only some methods still listed, or without one of several coroutines of the same name), deleting a dependency rule, letting it cover fewer classes, allowing a whole class instead of some of its members or moving it into a subfolder that is never read, allowing a whole library, lowering the score floor |
| Checks that can no longer fail | `continue-on-error`, `\|\| true`, `-x` tasks, lint baselines, a check dropped from a workflow or for one module, a check moved to a workflow that pull requests do not start, narrower `paths`/`branches`/`types` that leave some pull requests unchecked, fewer classes in mutation testing, a changed threshold or command of a gate |
| Weakened tests | Deleting, `@Ignore`, `assume` (also in `@Before`), losing more than half of the assertions, only checking "not null" or a range, checking only `if` a condition holds, no longer expecting an exception, no longer waiting for the result, catching the failed assertion, assertions in a function that nothing calls, a test class that no longer extends `TestCase`, new tests without an assertion; also inside a helper of the same file and in the Python tests of the gate scripts |
| Hidden problems | Suppressed lint findings that crash, also widened from a method to its class, an empty `catch`, production code that asks whether it runs in a test |
| A gate edited to fit the code | One pull request changes gate scripts and product code |
| Fixes without a test | The title says `fix` and no test changed |

- [change_guard.yml](../../.github/workflows/change_guard.yml) judges pull requests with the scripts of the default branch, so editing the scripts in a pull request does not change its own result
- Red means that the maintainer should look; it does not block the merge. "Worth a look" is only a list
- Tests removed together with their feature, renamed or moved tests, assertions moved into a helper, and assertions on both sides of an `if` are not reported
- Every shortcut has a case in `test_change_guard.py`. When you find a new way around, add a failing case there first

What it cannot see:

- An assertion of the same form with an unrelated expected value (listed under "Worth a look")
- Assertions in a helper of another file that became weaker there
- Another condition around `if (a != b) fail(…)`
- Complex logic moved to a new file outside the CRAP scope
- A check that is still there but runs less often because of another new `if` (only conditions that exclude pull requests by `event_name` are recognized)
- Relaxing and using it in two pull requests; the one that relaxes still turns red
- A fix whose title does not say `fix`

`behavior_evidence.py` runs on every pull request that changes both code and unit tests; the title decides what turns red:

```bash
python3 -B tools_pub/quality/behavior_evidence.py --title "fix: the planned pull request title"
```

- **New tests on the old code**: at least one has to fail, otherwise nothing guards the fix; when all pass, a `fix` turns red
- **Old tests on the new code**: every failure is behavior that changed; red for a `refactor`, and with any title when a deleted test would fail now
- Tests that need a new class or method do not compile on the old code; they are listed as not provable and do not turn red. Old tests that no longer fit the new code are listed the same way
- A class or method that is missing while the app runs counts as a failure; when the test itself looks it up by name, it counts as not comparable
- When the tests of a `fix` pass on the old code and library versions or the build changed too, it tries once more with the old versions; it cannot put a moved submodule back and says so
- When only a test helper, test fixture or test resource changed, the tests that use it run; at most 60 classes are added this way, and the result says how many were left out
- The title counts as it is when the job runs; run the job again after you change it to `fix` or `refactor`
- It swaps files of the working tree and puts them back, so it needs a tree without uncommitted changes; after a forced kill, run `git restore .` and delete the old files that are left over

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
