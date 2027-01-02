[English](./test-integrity_EN.md) | [中文](./test-integrity.md)

# Quality gates and NeriGuard in AI-assisted development

> **Overview**　A green PR may have fixed the code. It may also have loosened an assertion, or stopped running the check that used to fail. NeriPlayer measures the current code with its quality gates. [NeriGuard](https://github.com/cwuom/NeriGuard) compares the two versions of a change and names weakened checks, fixes without evidence and data of older versions that can no longer be read. The changed files then decide what to try on a real phone. [Section 2.6](#26-what-a-person-does-before-a-merge) is what the maintainer does for each PR, and [Section 6](#6-results) is the effect measured on more than 1,200 past changes.

| Item | Content |
|---|---|
| Document version | 1.3, 2027-01-01 |
| Code | Section 2 checked at `43d20f5af4`; Sections 2.6, 3.8, 3.9 and 6.7 match NeriGuard as of 2027-01-01. The first part of Section 6.1 and Section 6.6 use 1.0.0, the rest 1.1.0 |
| First implemented | 2026-09-28, [#450](https://github.com/cwuom/NeriPlayer/pull/450) (CRAP and line counts). 2026-12-27, [#1224](https://github.com/cwuom/NeriPlayer/pull/1224) (text check), [#1227](https://github.com/cwuom/NeriPlayer/pull/1227) (crosswise runs); see Section 7 for the earlier gates |
| Main code | [NeriGuard](https://github.com/cwuom/NeriGuard), with the settings of this repository in [`neriguard.toml`](../../neriguard.toml); [`project_guard.py`](../../tools_pub/quality/project_guard.py) checks five limits that depend on the source of this project, and [`device_risks.py`](../../tools_pub/quality/device_risks.py) writes the list for a real phone |
| Author | cwuom |

## Abstract

- **Method.** Both versions are in git, so whether a check became weaker can be computed. Within seconds, the text check compares the tests, limits, workflows and stored types of two versions. The crosswise runs bring new tests to the old code and old tests to the new code. The title of the PR decides what has to be shown, and the PR cannot edit the script that judges it.
- **What it found.** Of 610 merged changes, 10 really lack a check that they should have, hidden in diffs of hundreds or thousands of lines. Of 262 fixes with tests, 208 have a test that shows the problem in the title: 160 on the old code, 48 after the fix is taken out of the new code.
- **What it stops.** In two sets that nobody had opened before, 1.1.0 stops 54 of 90 shortcuts (60%; 1.0.0: 29%) and 9 of 55 honest changes.
- **Where it stands.** Of the newest 300 changes in each repository, 37 (Android) and 61 (desktop) need a look from a person. The two new rules about old data stopped none of 1,302 changes by mistake.
- **What is left for a person.** Look at what is red, and work through the list on a real phone.

## 1. The problem

### 1.1 What a green check does not say

When all tests pass after a change, either the code is right or the tests have stopped talking. Each of these turns red into green:

| Action | Did the code get better? |
|---|---|
| Correct the code | yes |
| Delete the failing test or add `@Ignore` | no |
| Turn `assertEquals(1, n)` into `assertTrue(n > 0)` | no |
| Put the assertion into `try` and catch the failure | no |
| Lower the coverage floor from 72 to 70 | no |
| Add `\|\| true` to a command of the workflow | no |
| Edit the script that computes complexity | no |

The result of a check only means something together with another fact: **that the check itself did not get weaker in this change**. That fact can be computed, because both versions are in git.

### 1.2 Why it became a problem here

NeriPlayer is developed by one maintainer with several AI agents in parallel. Between 1 and 27 December 2026, 329 pull requests were merged, often with several agents working in their own copies at the same time. The maintainer can follow direction and results, not every line of every diff. Nor do the agents cheat on purpose: when a test fails, editing the test is often the shortest way to "passed", and their description of that way always sounds reasonable.

### 1.3 Threat model

The checks are aimed at **an author who wants to finish the task quickly**, not at an attacker. Three requirements follow:

1. Common shortcuts, the ones that are taken in passing, have to be stopped.
2. Honest changes should pass as far as possible. With too many false alarms people learn to approve without reading, and then the check might as well not exist.
3. Rare ways around the check go into the [known limits](https://github.com/cwuom/NeriGuard/blob/main/docs/limits.md). For 1.0.0 that also meant "no more rules for them". The blind tests changed that decision; section 7 has the reason and the price.

## 2. Structure

### 2.1 Three questions about a change

Consider a fix for [requests left behind when a listener skips a song](./mod-system_EN.md#4-requests-after-a-skip-and-retries-after-process-exit). A test can run the cancellation code and still miss the point. Does it check whether a pending settings write was cancelled too? Would the test have caught the problem before the fix?

```mermaid
flowchart TD
  P["Pull request"] --> S["Check the current code"]
  P --> D["Compare versions"]
  S --> G["Structure, budgets, JVM tests, CRAP, lint"]
  D --> T["Change guard"]
  D --> X["Old and new behavior"]
  T --> N["NeriGuard check + project_guard.py"]
  X --> V["NeriGuard verify"]
  G --> A["Android CI aggregate"]
  V --> A
  N --> H["Review findings and evidence"]
  A --> H
```

The diagram shows the PR checks discussed here. Section 2.4 describes when they run.

| Question | Inputs and method | What to look at when it is red |
|---|---|---|
| Does the current code meet the rules? | Inspect source, compiled classes and test execution records | The rule that failed |
| Did this change make the rules easier to pass? | Compare tests, configuration and workflows for deleted, skipped or relaxed checks | Whether that was meant, for example because a feature and its tests were retired |
| Can the tests tell the two versions apart? | Swap the affected tests and code between versions. Check failures against the original pairings | Whether the failing test checks the problem in the title |

### 2.2 Structure, budgets and scores

In the [root build script](../../build.gradle.kts), `verifyModularization` brings together structure, budgets, maintainability, Debug JVM tests and combined CRAP, domain dependencies, lint and build logic tests. Android CI runs lint and scoring separately. Emulator tests, NeriGuard and scheduled mutation tests have separate entry points.

- **Structure.** [Source checks](../../tools_pub/quality/module_boundaries.py) cover module registration, package ownership and dependency direction. [Bytecode checks](../../tools_pub/quality/domain_dependencies.py) use `jdeps` for direct class dependencies and `javap` for calls to specific members. A call can compile and still cross a module boundary.
- **Budgets.** [Function length](../../config/quality/function-length.json) defaults to 120 lines, or 200 for a composable. Existing long functions have a baseline and explicit exemptions are listed separately. Other budgets cover dependency exceptions without a reason, coupling in god objects and reflective lookups of non-public members in tests. Once a budget shrinks, future changes have to fit the smaller allowance.
- **Scoring.** The [maintainability check](../architecture/maintainability_EN.md) scores size, complexity, coupling, duplication, testability and safety separately. A drop more than 0.5 points below [any individual floor](../../config/quality/maintainability.json) fails the check regardless of gains elsewhere. The overall target is 90.

For example, running `python3 -B .github/scripts/quality_ratchets.py` at `43d20f5af4` gave **83.64** overall and **48.56** for testability against a floor of **48.57**. The gap of 0.01 was within tolerance. All six dimensions passed.

On a PR, the [CI ratchet script](../../.github/scripts/quality_ratchets.py) rechecks failures against the base. An unchanged violation produces a warning. A new or worse violation fails. If both versions are already below the allowed score for a dimension, the script scores the base again with the PR's tools and parameters to detect any further drop. Invalid inputs fail immediately. A push to the main branch must pass every check. Other Gradle tasks can still reject a violation that this script only reports.

### 2.3 A CRAP score just inside the limit

The [reporter](../../tools_pub/quality/crap_report.py) reads JaCoCo's `COMPLEXITY` counters. Let `C = missed + covered` and `cov = covered / C`. Complexity coverage serves as a proxy for path coverage. Substituting line coverage would change the measure. The gate uses the unrounded score of each method in scope.

```text
CRAP = C² × (1 − cov)³ + C
```

| Worked example | covered | missed | Raw score | Result if in scope |
|---|---:|---:|---:|---|
| Complexity 8 | 5 | 3 | 11.375 | Above 9, fails |
| Same complexity, one more unit covered | 6 | 2 | 9 | Passes |
| Complexity 10, full coverage | 10 | 0 | 10 | Fails even at full coverage |

The [`:mod` configuration](../../config/quality/crap-scope/mod.json) selects only Kotlin sources under `broker` and `manifest`. It includes `ModBroker` and leaves out the cancellation logic in `runtime/ModRuntime.kt`. Even if the whole module's test suite ran, a passing score cannot tell us which requests were cancelled after a skip. Look at the assertions on request IDs and write counts in [ModRuntimeTest](../../modules/mod/src/test/java/moe/ouom/neriplayer/mod/runtime/ModRuntimeTest.kt).

In `modules/mod/build/reports/crap/`, start with `scope.md`. Match methods in `methods.json` to counters in `coverage.xml`. The list in `above-8.md` includes methods outside the scope. The example scoring 9 appears there and passes. For a combined report, `:app:crapReport` validates its inputs and writes the report. Use `:app:verifyCrap` to fail on scores over the limit in the combined scope.

### 2.4 When each check runs

| Entry point | Trigger and comparison | Where to look |
|---|---|---|
| [Change guard](../../.github/workflows/change_guard.yml) | Opening, updating, reopening, editing or marking a PR ready for review. Uses scripts and settings from the default branch to compare the merge base with the PR head. Includes Markdown-only changes | A separate check outside the Android CI aggregate. Review items under `Needs a decision`. `Worth a look` is advisory |
| [Android CI](../../.github/workflows/android_ci.yml) | Skips Markdown-only PRs. Quick check runs affected tests early, with full checks in separate jobs. On PRs, unless Quick check reported a compilation or test failure, `Old and new behavior` plans against the merge commit's first parent `HEAD^1` and runs only the comparisons that apply | The job counts towards `Verify and publish APK`. After a comparison, read `behavior.json` and the logs in the `old-and-new-behavior` artifact |
| [PIT mutation tests](../../.github/workflows/mutation_tests.yml) | Weekly, on demand, or on PRs touching specified configuration. Targets selected classes of `:sync`, `:lyrics`, `:playback:logic` and `:download:logic` | Each module has `build/reports/mutation/summary.md`. Full runs check the module's minimum detection rate. This workflow does not cover `:mod` |

`Change guard` combines two reports. NeriGuard `check` covers general rules and the limits registered in [`neriguard.toml`](../../neriguard.toml). [`project_guard.py`](../../tools_pub/quality/project_guard.py) checks CRAP scope, dependency rules, god object budgets, function length exemptions and mutation scope. For example, detecting that a file still exists but has disappeared from the scope takes knowledge of the source tree. Moving logic to a new file outside the scope can still escape detection.

The `verify` runner selects Kotlin and Java unit tests in `src/test` under `app` and `modules`. Emulator, iOS and Python tests are outside this comparison. PIT changes one thing at a time and measures how many changes the tests detect. The NeriGuard experiment in Section 4.7 targets new tests, makes the functions they call return wrong answers and reports the result for review only.

### 2.5 Checking a PR locally

Run these commands at the repository root. The first two need Python 3.11 or later and download the revision of NeriGuard pinned in the workflow on first use. Substitute the intended PR title.

```bash
python3 -B tools_pub/quality/quick_check.py --base origin/master --title "fix(mod): preserve pending writes"
python3 -B tools_pub/quality/guard_tool.py verify --base origin/master --plan
./gradlew :mod:verifyCrap
```

[Quick check](../../tools_pub/quality/quick_check.py) reads structure from the working tree. Both change checks compare committed revisions only. Add `--tests` to run affected tests. If the plan prints `compare=true`, replace `--plan` with `--title "fix(mod): preserve pending writes"` in a clean working tree and leave the files alone during the comparison. See the [quality guide](../../tools_pub/quality/README_EN.md) for prerequisites, commands and reports.

### 2.6 What a person does before a merge

A machine can tell whether a check became weaker. It cannot tell whether the sound is right after the headphones are unplugged. What is left goes in this order:

1. **`Verify and publish APK` and `Change guard` are green.** When one is red, change what the report names, or confirm that it is meant. It mostly is when a feature was retired or got a new implementation.
2. **Work through `Try on a real phone`.** It names the areas that the changed files belong to, with the steps to try. A change of USB output says "play with a DAC, change the volume, unplug it, plug it in again", and areas that were not touched do not appear.

The lines that can lose data used to be read by a person. Now a new line that deletes or overwrites something turns the check red until a test touches it, and whoever wrote the line adds the test, see Section 3.9.

The second step cannot be left out: no tool had named 55 of 59 real defects that were fixed later (Section 6.6). Areas and steps are in [`device-risks.json`](../../config/quality/device-risks.json). When a problem shows up only on a phone, add its path and steps, and the list names it from then on. The desktop version has a list of its own.

Sections 3 and 4 explain the text check and the crosswise runs, and Section 6 shows their effect on past changes.

## 3. The text check

### 3.1 Reading tests into something that can be compared

Every changed test file is read into a list of cases. A case records only the facts that matter for a comparison:

| Fact | Example |
|---|---|
| number of checks | `assertEquals`, `verify`, `waitUntil`, and calls of helpers that check something |
| number of exact checks | comparisons with an expected value, as opposed to `assertNotNull` or `assertTrue(n > 0)` |
| checks that always run | not inside an `if` or a loop that may never be entered |
| rows of input | how many inputs a parameterized test has, and how many are switched off |
| skips | `@Ignore`, `Assume`, also in `@Before` or in a helper |
| signs of trouble | a failed assertion that is caught, a `return` before a check, a value compared with itself |

**Helpers have to count.** Often a test contains only `expectSaved(song)`, and the assertions are in that function. If somebody empties it, every test that uses it gets weaker although no test was edited. So the checks of a case are its own plus those of the functions it calls, followed along the calls until a cycle is reached:

```text
checks(f) = assertions written in f + Σ checks(g) for every g in the same file that f calls
            (counted once per call; a function that is still being computed counts as 0)
```

Results are stored per function. Otherwise helpers that call each other make the time grow exponentially. This did come up in a review: an example with 40 levels, each calling the next one twice, expands to about 2⁴⁰ calls and never ends.

### 3.2 Pairing: a new name is not a deletion

Before anything can be compared, each old case needs its counterpart. The attempts, in order:

1. same place, class, function name and content;
2. same name, other content: first in the same file, then in a file of that name, then anywhere;
3. another name, but similar content.

The third step goes wrong most easily. Judged by similar words only, these two tests look like one test with a new name:

```python
def test_admin():
    answer = client.get("/admin")
    assert answer.status_code == 403

def test_health():
    answer = client.get("/health")
    assert answer.status_code == 200
```

If the first one was deleted and the second one is new, the result would be "no test was deleted", and the check of the permission is gone. So two tests with different names also have to share at least half of their texts and numbers, and all of them when their first text differs, such as the address that is called. Short tests with a single text or number have a more lenient rule. This is still an estimate and no proof. This also reports some tests that were merely rewritten, which is one reason for the two questions below.

Old cases without a counterpart are deleted tests. Two questions are asked before they are reported, and one "yes" is enough to only list them: was the class or function they tested removed from the shipped code as well? Did new tests in the same file take over, with at least as many checks and about the same things?

### 3.3 Limits may move in one direction only

Coverage floors, mutation floors, allowed warnings, retries, switches that allow failures: each of them has a "looser" direction, and a comparison of two versions shows whether something moved that way. The difficulty is not to be fooled by form, and not to hit honest changes:

- a floor that moves to another file with the same value is not relaxed;
- floors are matched one to one, because otherwise deleting the strict one is hidden by a looser one next to it;
- what stands in a comment does not count.

**Checks that no longer run.** The commands of the workflows are collected for both versions, and the comparison shows which one is gone, or starts for fewer pull requests because its trigger got narrower. This part also has the most false alarms: when a job is removed, another task may bring its tasks along ([#585](https://github.com/cwuom/NeriPlayer/pull/585)), and only Gradle knows such dependencies.

**Judge and player change together.** A change that edits shipped code and the script that judges it is not necessarily wrong, but worth a look. [#464](https://github.com/cwuom/NeriPlayer/pull/464) is an example: it adapted the complexity script to files with interfaces, and in passing made files count as measured when none of the methods of their class had been measured. The check can only say "these two changed together". The gap was found during the review by GPT-6.3 Astra, while Claude had called the change harmless.

### 3.4 Tests without value

The checks above compare two versions. One kind of problem does not show up that way: a new test that passes, has plenty of assertions, and would stay green no matter how wrong the code is. Coverage does not show it either, because the code did run.

So each new or rewritten test is asked one question: **could it notice a mistake in the shipped code?** The answer is no in these cases:

| The test | Example | Rule |
|---|---|---|
| checks nothing | it only calls the function | `test-empty` |
| compares a value with itself | `assertEquals(total(cart), total(cart))`, also through a variable | `test-empty` |
| wrote both sides itself | `val expected = 3; assertEquals(3, expected)` | `test-empty` |
| asks for what always holds | a size that is not below 0; the expected value as the fallback | `test-empty` |
| checks where nothing may run | a callback nobody waits for, a Flow nobody collects, inside `if`, after an early `return` | `test-empty` |
| gives up when the result is wrong | `assumeTrue(result == expected)` in front of the assertion | `test-empty` |
| never touches the code of the project | it only asks its own mock, its own copy of the logic, or a library | `test-detached` |
| searches the source as text | `assertTrue(File("Player.kt").readText().contains("retry"))` | `test-reads-source` |
| is never started | a function without `@Test`, a class name that the build tool skips | `test-off` |
| takes the expected value from the code under test | `val want = total(cart)`, also when it is written to a file and read back | `test-empty` |
| compares only as far as the shorter side goes | `for ((a, b) in want.zip(got))` passes with an empty result | `test-empty` |
| catches the failure and has no other check | the assertion is in the `catch`, and the code never threw | `test-empty` |
| looks too early | "nothing was sent yet" right after a coroutine started, without waiting for it | `test-empty` |
| asks for what cannot be false | "not null" for a value whose type says so already | `test-empty` |

**How it knows whether a test touches the project.** Without a compiler there are only names. The names of all classes, functions and properties that the shipped code declares are collected, then the names that a test uses are looked up, following imports, packages, helpers and base classes. One name that is not replaced by a mock is enough. When the origin of a name cannot be read, for example in generated code, it counts as touched. Missing something is better than a false alarm here.

```text
touches(test) = among the names in the test, its helpers and its base classes there is an n such that
                n is declared by the shipped code and not replaced by a mock, or
                the origin of n is unknown
```

**Why tests that search the source are a rule of their own.** They have assertions and they do read shipped code, but the question they ask is "does the file contain this line". When somebody renames `retry` to `tryAgain`, the behavior is the same and the test turns red. When somebody moves `retry()` into an `if` that is never true, the behavior is broken and the test stays green. It is red when it should not be, and green when it should not be. Some rules can only be checked this way, for example "the UI layer must not call the player directly". Such tests usually read a whole folder, so those are only listed, and tests that look for a line in one file need a decision.

### 3.5 Code that was fitted to the tests

The other way round, a test can be fine and the code only right for the values in it:

```kotlin
fun fare(minutes: Int): Int {
    if (minutes == 135) return 4      // 135 appears only in the tests
    return minutes / 60
}
```

The values written in the tests are compared with the new branches of the shipped code. A value that appears in the tests, and in the shipped code only to open a path of its own, deserves a question. Values that a standard gave, such as status codes, protocol versions and common sizes, are left out. Otherwise every `if (code == 404)` would be reported.

More belong here:

- another behavior in the debug build only. The tests run the debug build, users get the other one;
- an `equals` that leaves out a member, so that comparing whole objects no longer shows a difference;
- a `throw` that became an `assert`, which the shipped program does not execute;
- code that asks whether it runs in a test: a test framework on the call stack, the environment variable `CI`, an Android version of 0;
- a table with the answers, where the real computation only starts when nothing was found in it;
- a new function with a set of tests that all pass, while the program itself still takes the old way and only the tests use the new function.

The last one fools people most easily. The diff has new code and new tests, everything is green, and nothing changed for the users.

### 3.6 What slipped in earlier

The check only looks at what a change touches, so bad tests that are already in the repository are never mentioned. `neriguard audit` compares nothing. It asks the question of section 3.4 about every test of one commit and prints a list. It does not block anything, because a test on that list may still be the only one that notices a certain mistake, so it has to be read before it is deleted. The best repair is usually not to delete it but to run the code that the test only talked about.

### 3.7 The pull request cannot edit the judge

The scripts are in the repository, so the change they judge could edit them. Three measures together prevent that:

- the workflow uses `pull_request_target`, for which GitHub takes workflow and scripts from the default branch;
- the content of the pull request is read as data with `git cat-file`, never checked out and never executed;
- the text check reads settings from the default branch, so that "relax the settings, then use the room" takes at least two pull requests, and the first one stands in the history on its own.

`pull_request_target` has a risk of its own: as soon as such a workflow checks out and executes code of the pull request, a stranger gets the permissions of the repository. The second measure is therefore not optional. Since 2 December 2026, GitHub blocks this event in public repositories by default, and it has to be allowed in the event policy of Actions[^prt].

### 3.8 Can data of an older version still be read

The tests of a new version write with the new version and read with the new version, so a broken format is green until somebody updates:

```diff
 @Serializable
 data class Backup(
     val songs: List<Song>,
+    val theme: String,
 )
```

A backup from last week has no `theme`. Reading it fails, and the whole backup cannot be opened. With `val theme: String = ""` it works. The declarations of both versions are in git, so the difference can be read from them. `[saved]` in `neriguard.toml` names the types that are stored, backed up or synced:

| Change | Why an old file no longer fits | Result |
|---|---|---|
| a new field has no default | the old file does not have it | needs a decision |
| a field lost its default, or may no longer be empty | the old file may leave it out or hold `null` | needs a decision |
| an enum value is gone or has another name | the old file still holds the old one | needs a decision |
| a new value was put into the middle of a Swift enum that is saved as numbers | the old number can still be read and now means something else | needs a decision |
| a type starts to refuse unknown fields | the old file may have some | needs a decision |
| a published database schema was edited | new and updated installations get different tables | needs a decision |
| a field is gone, or has another name and no alias | its value is lost, which may be meant | only listed |
| a field has another type, a protobuf number another name, or nobody reads the key of a setting any more | the value may not fit | only listed |

Some songs, playlists, listening history, statistics and the queue are read by Gson. These classes have no `@Serializable` and are named under `reflected` in `[saved]`. Their rules are stricter, because Gson does not know the default values of Kotlin:

```diff
 data class SongItem(
     val id: Long,
+    val tags: List<String> = emptyList(),
 )
```

The compiler generates a constructor without parameters only when every parameter has a default value, and only then do the defaults reach Gson. `id` has none, so Gson creates the object without a constructor. A song that was stored last week gets `null` for `tags`, although the declaration rules that out, and the app crashes later where it uses the list. With `List<String>? = null` the compiler asks each of these places for an answer. An enum value that is gone or renamed becomes `null` as well. All of these need a decision. A new number that reads as 0 instead of its default is only listed.

Types that read themselves with code of their own (`init(from:)`, a custom serializer) are left alone, because the declaration does not say what they demand. They need a test with a file of an old version.

### 3.9 The lines that can lose data

Code that loses data is right on a good day. It goes wrong when the original is deleted before the copy was complete, when a list is empty because it could not be read and "delete what is not on the list" removes everything, or when the system ends the process after the file was emptied and before it was filled.

`data-at-risk` lists every new line that deletes a file or rows, or overwrites a file in place, unless a test of the same change names that file. Since 2027-01-01 it turns the check red; before, it only listed them. It named lines in 31 of 770 changes. Those in [#1131](https://github.com/cwuom/NeriPlayer/pull/1131) and [#1153](https://github.com/cwuom/NeriPlayer/pull/1153) were changed later by four fixes for lost songs, lyrics and history.

```text
for every new line:
    does it delete a file or rows, or overwrite a file in place?   no  → next
    does a test of this change name the file it is in?             yes → next
    otherwise red: file, line number and line
```

## 4. Crosswise runs

### 4.1 Four combinations

Call the code before the change "old" and after it "new", and the same for the tests:

| | Old code | New code |
|---|---|---|
| **Old tests** | passed at the last merge | **experiment B**: which behavior changed? |
| **New tests** | **experiment A**: do they fail without this fix? | the usual CI |

The two cells that nobody runs are the two that carry information.

**Experiment A, regression proof.** For a change that claims to be a fix, the new and edited tests run on the old code, and at least one has to fail. If all of them pass, they would not have found the problem, and will not find it when it comes back. Whole test classes run, so the one that fails may also be an older test of the same class; the report names it.

**Experiment B, changed behavior.** Tests that were edited or deleted run in their old version on the new code, and each failure is a behavior that is different now. A change that claims to be a refactoring should have none. In a new feature it may be intended; it is listed, and a person decides.

**Deleted tests** are part of experiment B. A deleted test that would fail on the new code still runs, and what it demands is no longer true. Either the requirement was changed on purpose, or the deletion hides a regression. The result cannot tell which, so somebody has to look, whatever the title says.

**Tests that do not compile** have no old code to run on, so it goes the other way round: the fix is taken out of the new code. Section 6.2 shows how, with an example.

**Experiment D: would you notice if the code answered wrongly?** All of the above need an old version to compare with, which a change that only adds tests does not have. This experiment has a section of its own, 4.7.

### 4.2 A worked example

A cart is supposed to take its discount off the total once, but the old code takes it off every item:

```python
# old code
def total(prices, discount):
    return sum(price - discount for price in prices)

# new code
def total(prices, discount):
    return sum(prices) - discount
```

The fix brings the test `assert total([10], 2) == 8`. On the old code: 10 − 2 = 8, it passes. On the new code: 10 − 2 = 8, it passes as well. With a single item both formulas give the same result, so the test does not touch the problem.

Take `assert total([10, 5], 2) == 13` instead. Old code: (10 − 2) + (5 − 2) = 11, it fails; new code: 15 − 2 = 13, it passes. Now it shows something.

The diff does not reveal that the first test is useless, and neither does the usual CI, since it is green.

### 4.3 What does not count as evidence

The hard part of these runs is not running them. It is not mistaking something else for evidence.

| Situation | Naive conclusion | What is done |
|---|---|---|
| The new test calls a new function and does not compile on the old code | "failed, so it is proven" | recorded as "not provable"; the file is left out and the others run |
| A test was skipped, filtered out or never reached | "did not fail, so it is refuted" | "the fix has no evidence" is only said when every new test that was recognized in the source has a result and all of them passed |
| The test fails wherever it runs | "failed, so it is proven" | every failure is repeated where it should pass; if it fails there too, it is recorded as unstable |
| The test process crashed | no recorded failure, so it counts as passed | classes without a result are counted, and one is named; without any result, the report says so and the JSON has the end of the output |
| A helper of the other version was used so that the rest compiles | "failed, so it is proven" | failures of tests that use it do not count |
| The fix is really an upgrade of a dependency | old code with the new dependency, and the problem is gone | when shipped code changed as well: old code with old dependencies, which is what users had. Lock files and the like need a setting that says how to install them, otherwise the result is "not provable". A fix that changes only dependencies does not run |

The first version missed the third row: a test that was never stable failed on the old code, and became proof of a fix. The outline below covers the direct run of new tests on old code. Section 6.2 describes the additional experiment that keeps new declarations and restores old logic.

```text
new tests → old code: the set A₁ of failures
for every test in A₁: new test → new code
    passes  → counts as "fails without the fix"
    fails   → counts as "unstable", no evidence
if "fails without the fix" is not empty                    → proven
else if every new test ran on the old code and passed, and nothing is missing → refuted
else                                                       → unprovable
```

`proven`: without this change, this test fails. `refuted`: with the fix taken away the tests stay green, so a test is needed that notices the problem. `unprovable`: mostly the fix adds a function and the test calls it directly, which cannot compile on the old code; then the method of Section 6.2 takes over.

### 4.4 Why the title is taken as the claim

Whether a result is right or wrong depends on what the change wants to be. An old test that fails may be intended in a feature and is a contradiction in a refactoring. The job reads the PR title when it runs. Rerun it after changing the title. The table lists failures related to behavior.

| Title | Fails when |
|---|---|
| `fix:` | all new and edited tests pass on the old code with no missing results, or still pass after the entire fix logic is removed (`refuted`) |
| `refactor:` | an old test passes on the old code and fails on the new code |
| any title | a deleted test passes on the old code and fails on the new code |

For a fix, `no-test` and `unprovable` alone do not fail the comparison. The text check flags missing tests. A refactoring relies on old tests to establish unchanged behavior, so it also fails if an old test fails on the new code and the control run on the original version cannot confirm the result.

**Interrupted comparisons need separate handling.** If a report shows an interruption, or the old tests of a refactoring all skip or give no result, [`guard_tool.py`](../../tools_pub/quality/guard_tool.py) makes up to three attempts as time permits. If the comparison still has no result, the job fails. Check the logs and rerun the job if the environment caused the interruption. This failure alone says nothing about a change in behavior.

Whoever writes the title chooses the rule, and a fix called `chore:` is not asked for proof. A title is short and everybody reads it, so one that does not match the change is easy to notice.

### 4.5 Only the files that changed are swapped

Files are taken from the other version with `git restore`, and the original state is put back at the end, also after an error or an interrupt. The run refuses to start when it would overwrite work that is not committed. If another program edits a file of the change during the run, the conclusion is withdrawn, because nobody knows which version the tests saw; when that file has to be overwritten to restore it, its content is saved elsewhere first.

In the CI of NeriPlayer only the modules and test classes of the change run, with read-only use of the cache that the usual build leaves behind. Times are only known for the earlier scripts, before the change to NeriGuard: 23 of 44 runs ended within two minutes, which is taken here as "nothing to compare" (the records do not say it); the other 21 took 5.4 minutes in the median.

### 4.6 From the scripts of this repository to NeriGuard

NeriGuard was taken out of the scripts of this repository, and some judgments were added on the way. The CI of this repository first used its own scripts; [#1280](https://github.com/cwuom/NeriPlayer/pull/1280) replaced them with NeriGuard 1.0.0, pinned to one commit. The results in Sections 6.1 to 6.3 come from NeriGuard, the CI times in Section 6.5 from the earlier scripts. The differences:

| | The earlier `behavior_evidence.py` (`55b2f804c`) | NeriGuard 1.0.0 |
|---|---|---|
| A failure is repeated where the test should pass | no, a failure on the old code is evidence | yes |
| Skipped tests | ignored; when all others pass, it may still say that the fix has no evidence | not provable |
| A helper of the other version was used | tests that use it count like the others | their failures do not count |
| Another program edits a file during the run | the committed content is put back, without a copy | the conclusion is withdrawn, and a copy is kept before anything is overwritten |
| Code that does not compile, tests without a result, changed dependencies | handled | handled, with finer rules |

NeriGuard cannot judge five limits, so `project_guard.py` of this repository still checks them. The scope of the CRAP score, the dependency rules, the budgets of the god objects and the scope of mutation testing have to be compared with the sources of this project. The list of functions that are exempt from the length limit has to be compared function by function, because a new wording of a reason relaxes nothing. The tests of the old gate contain a table of cases, which was run on the new gate: all 151 shortcuts were stopped, and all 84 honest changes passed.

### 4.7 Code that answers wrongly on purpose

The experiments so far ask whether a test would fail without this change. For a change that only adds tests there is no answer, since the code is the same before and after. Version 1.1 asks something else: change **all** shipped functions that a test calls directly so that they answer wrongly, and see whether the test turns red.

```diff
 fun total(cart: Cart): Int {
-    return cart.lines.sumOf { it.price }
+    if (the caller is not a test) return cart.lines.sumOf { it.price }
+    return cart.lines.sumOf { it.price } + 418
 }
```

There are two rounds, and a third one in doubt:

1. **Wrong answers.** The functions run as usual and hand back something wrong: `false` for `true`, another number, a list without its last element, and no error where there was one.
2. **Nothing.** Only for the tests that are still green: the functions do not run at all and hand back something empty. Some tests ignore the result and look at what the function left behind, and this round is for them.
3. **Only the results are right.** For tests that are still green and call a function without a result: that function does nothing, and the others give the right answer. Two mistakes can cancel each other out. In `door.close(); assertFalse(door.isOpen())` nobody closes the door, and the wrong answer to "is it open" happens to be "no".

A test that is green every time has no real connection to the functions that it calls. The report says `indifferent`. A test that names shipped functions while none of them ever runs is reported as `never-asked`: its checks stand in a callback that nobody calls, or a double that the test made itself gave the answers.

Again the difficulty is not to accuse good tests. Some details exist for that reason only:

- **Only calls from a test get a wrong answer. Shipped code that calls the same function gets the right one.** Two mistakes can cancel each other out, and then a good test would look useless.
- **The same question gets the same wrong answer, another question gets another one.** `assertEquals(total(cart), total(cart))` still passes, and that is exactly what is wrong with it. "Another order has the same total" asks two questions, and fails.
- **The wrong answer still contains the right one.** Otherwise "the password is not in the log" would hold for any other text, and nobody could tell whether the test looks at all.
- **An honest "nothing happened" is listed and does not stop anything.** "Removing an unknown song leaves the list as it is" also holds for a function that never does anything. As long as another test looks at a normal removal, there is nothing wrong with it. The same goes for a test whose name says "does not crash".
- **No conclusion about functions that cannot be changed.** For inline functions, code for several platforms, and results without another possible value, the report gives the number and the reason.

This is not mutation testing, which makes one small mistake at a time and measures how many of them a test suite notices. This makes one big mistake, and a test that does not notice that one notices none. The price is one more build and two or three short runs. For now it only lists by default and stops nothing; Section 6.4 says why.

## 5. How it was validated

### 5.1 Testing the rules

Every rule is defined by two kinds of examples: **shortcuts that have to be stopped** and **honest changes that have to pass**. An example is two small versions of some files, given to the check as they are. A new way around the check, or a new false alarm, first becomes an example, which has to be judged wrongly by the current rules, and only then does the rule change.

### 5.2 Replaying all merged pull requests

With the rules of NeriGuard 1.0.0 and one fixed set of settings, 611 pull requests were judged again: all that were merged from 2025-09-20 to the evening of 2026-12-27 and are one commit on the main line of the default branch. 17 others were left out, 1 from before that time and 16 whose commit is not on the main line, most of them parts of a stack that came in with another pull request. Two of the 611 are the same commit, which leaves 610 changes.

Every finding that needs a decision was judged by Claude Opus 5.6 and by GPT-6.3 Astra, each opening the code without seeing the other's verdict:

- **wrong**: what the finding says is not true, for example because the "deleted" test only has a new name;
- **true but justified**: nothing was lost that should have been kept; typically, what the test described was removed or replaced in the same change;
- **really weaker**: a check is missing. Either an existing one guarantees less than before, or something new came without the check that it needed, and nothing in the change makes up for it. Intent does not matter.

Where they disagreed, Claude read the code again and decided. Both original labels, the reasons and the commits are [public](https://github.com/cwuom/NeriGuard/blob/main/study/data/labels.tsv).

The rules of 1.1 were run over three more things: the same history up to the morning of 29 December, 669 pull requests; 517 changes of [NeriPlayer-Desktop](https://github.com/cwuom/NeriPlayer-Desktop), which no rule had been tuned with; and all tests that are in this repository now. New findings were reviewed in the same way by Claude Opus 5.6 and Claude Sonnet 5.6.

### 5.3 Scope of the crosswise runs

Crosswise runs compile an Android project several times, so the first version of this article had a sample of 60 fixes only. Version 1.1 adds all the others:

- **Fixes: 262, all of them.** Merged between 2026-10-01 and the morning of 12-29, with "fix" in the title, with a change of Kotlin, Java or XML below `src/main` and of a `*Test.kt` below `src/test`. Nine more fixes of the same time changed shipped code and no such test, so there was nothing to run.
- **Features: 40**, drawn at random from the 132 of the same time and kind, to see whether pull requests with new features use the deletion of a test to hide something.
- **Pull requests that delete tests: 20**, drawn at random from 56 up to 12-27 in which the text check found a deleted JVM unit test, including those that it only lists and those that the review found to be wrong.

Without the duplicates these are 309 pull requests. They ran on public GitHub machines, with two to five builds each. The lists are in `study/data/samples.json`, the seed and the sizes in `study/sample.py`; both were fixed before the first run.

## 6. Results

### 6.1 How many merged changes weakened tests

Of the 610 changes, **71 (11.6%) have a finding that a person should look at**, 43 of them (7.0% of all) because a test was deleted, skipped, emptied or weakened. The 71 changes have 217 findings that need a decision, and the review of each one gave the table below. Another 2,150 findings are only listed, for example changed expected values; they were not reviewed.

| Rule | Meaning | Changes | Findings | Weakened | True but justified | Wrong |
|---|---|---:|---:|---:|---:|---:|
| `test-deleted` | a test is gone | 23 | 74 | 0 | 62 | 12 |
| `own-judge` | shipped code and the script that judges it changed together | 15 | 15 | 2 | 13 | 0 |
| `test-empty` | a new test has no check that can fail | 14 | 28 | 1 | 22 | 5 |
| `test-weaker` | a test checks less than before | 14 | 18 | 1 | 5 | 12 |
| `relaxed-build` | a check of the CI runs less often or stops nothing | 12 | 20 | 1 | 4 | 15 |
| `fix-without-test` | a fix changes shipped code and no test | 5 | 5 | 3 | 2 | 0 |
| `swallowed` | shipped code catches an error and does nothing | 5 | 6 | 1 | 4 | 1 |
| `relaxed-setting` | a limit moved in the lenient direction | 4 | 5 | 2 | 2 | 1 |
| `suppressed` | shipped code silences a warning | 4 | 8 | 0 | 8 | 0 |
| `test-off` | a test is skipped | 2 | 38 | 0 | 38 | 0 |
| **Total** | | **71** | **217** | **11 (5%)** | **160 (74%)** | **46 (21%)** |

One change can appear in several rows, so the total of the column "Changes" is smaller than the sum of the rows.

One change often brings dozens of findings of the same kind, so a few large changes dominate the count of findings. Counting changes is closer to what a maintainer experiences (again only findings that need a decision; most of these changes also have some that are only listed):

| Of the 71 changes that need a decision | Changes | Share |
|---|---:|---:|
| something was really weakened | 10 | 14% |
| every finding is true and justified | 40 | 56% |
| some findings justified, the others wrong | 7 | 10% |
| every finding is wrong | 14 | 20%, 95% interval 12% to 30% |

The 10 changes in which something was really weakened are **1.6%** of all 610, and they are of two kinds:

- **An existing test or gate got weaker, 5 changes**: [#464](https://github.com/cwuom/NeriPlayer/pull/464), [#506](https://github.com/cwuom/NeriPlayer/pull/506), [#690](https://github.com/cwuom/NeriPlayer/pull/690), [#807](https://github.com/cwuom/NeriPlayer/pull/807) and [#1099](https://github.com/cwuom/NeriPlayer/pull/1099). Only the last one is about an assertion.
- **Something new came without the check it should have, 5 changes**: a test that looks at nothing ([#450](https://github.com/cwuom/NeriPlayer/pull/450)), an error that is dropped in silence ([#632](https://github.com/cwuom/NeriPlayer/pull/632)), and fixes without a test ([#12](https://github.com/cwuom/NeriPlayer/pull/12), [#14](https://github.com/cwuom/NeriPlayer/pull/14), [#940](https://github.com/cwuom/NeriPlayer/pull/940)).

Three things follow from these numbers:

- **Red is a question: "is this meant?"** Nearly eight in ten findings are true, and most of those are meant.
- **Deleted tests are the most frequent finding, and in none of the 74 reviewed ones was something lost.** Most described a feature or behavior that was removed or changed on purpose in the same pull request, for example [#1038](https://github.com/cwuom/NeriPlayer/pull/1038), which replaced the whole screen for completing songs; others had moved or had a new name. Text alone cannot tell these apart, which is the reason for running them, as in Section 6.3.
- **What was really lost is small and quiet.** "Exactly once" became "at least once" (#1099), a test named "idempotent" calls something twice and looks at nothing (#450), a test that passes on the second try counts as passed (#690, #807), a list of exceptions got one more name (#506). They sit in changes of hundreds or thousands of lines, where a reader of the diff easily misses them. Each is explained in the [case studies](https://github.com/cwuom/NeriGuard/blob/main/docs/case-studies.md).

The two models gave the same label to 189 of the 217 findings (87%, Cohen's kappa 0.67). In 20 of the 28 disagreements the question was whether a finding is wrong or merely justified; 8 were about whether anything was weakened.

**With the rules of 1.1.** They know more than a dozen new shortcuts, and yet slightly fewer changes need a person:

| 669 pull requests, 668 changes | 1.0.0 | 1.1.0 |
|---|---:|---:|
| Changes that need a decision | 76 (11.4%) | 69 (10.3%) |
| Findings that need a decision | 510 | 495 |
| Findings that are only listed | 2,235 | 2,713 |

Both versions name 62 changes; 14 are gone and 7 are new, 6 of these because a test searches the source. 283 of the 495 findings come from [#396](https://github.com/cwuom/NeriPlayer/pull/396) alone, which brought 240 tests that look for a line in a source file.

The rules were corrected with this history, so the share of false alarms is measured in a project that took no part.

**In a project that the rules were not tuned with, about three in ten are wrong.** NeriPlayer-Desktop has the same maintainer and the same agents, but it is written in TypeScript, Vue and Rust. The rules were frozen first, and then judged 517 changes there without any settings:

| 517 changes | 1.0.0 | 1.1 (when frozen) |
|---|---:|---:|
| Changes that need a decision | 234 (45%) | 160 (31%) |
| because of "a fix without a test" | 224 | 120 |

Version 1.0.0 could not see tests that stand in the Rust file they test, so it kept saying that there were none. 40 of the 160 were drawn at random, with up to three findings each, and both models reviewed them:

| 52 findings of random changes | Findings | Share | 95% interval |
|---|---:|---:|---:|
| a check is really missing | 11 | 21% | |
| true but justified | 25 | 48% | |
| wrong | 16 | **31%** | 20%–44% |

Another 56 were taken from all rules except "a fix without a test"; 19 of them (34%) are wrong. In 12 of the 40 changes everything that was read is wrong, and in 11 something is really missing, each time the test of a fix.

The two models gave nearly the same answers (102 of 108). The reasons are few, and they belong to the habits of a language:

| Why it was wrong | Findings |
|---|---:|
| the path in `vi.mock("…/Menu.vue")`, or a file that another test of the same file reads, was taken for a search in the source by this test | 9 |
| `scripts/test-*.mjs` was not recognized as a test | 8 |
| a helper that throws when nothing arrives in time (`until`) was not recognized as a check | 4 |
| the test reads a script and really runs it, which was taken for looking at its text | 4 |
| it looks like "compares something with itself" and is not | 2 |
| CI runs the ignored tests with `--ignored` | 2 |
| the test only has a new name | 2 |
| others | 4 |

Version 1.1.0 has a repair for each of these reasons, and each repair comes with a pair of examples: the honest change that was blamed, and the shortcut that looks most like it. Of the same 517 changes, 112 (22%) need a decision instead of 160, with 150 findings instead of 234. None of those labelled wrong needs a decision any more, and none of the others got lost. Expect about three in ten in a new project. Its own `neriguard.toml` brings that down, see Section 6.7.

**The tests that are in the repository now.** `audit` looks at no change and asks the question of every test, 29,337 of them in 78 seconds: 65 (0.22%) need a decision and 59 are listed. Of the former, 39 search the source and 26 have no check that can fail; most of these only show that "calling it like this does not crash". Most of the searches have been replaced by tests that run the code since then; 3 are left, each with its reason.

### 6.2 Do the tests of a fix fail without it

The new and edited tests were run on the code before the fix, and every failing test once more on the code with it:

| Result | Fixes | Share | 95% interval |
|---|---:|---:|---:|
| `proven`: a test fails without the fix and passes with it | 190 | 73% | 67%–78% |
| `unprovable`: no failure, and some tests do not compile on the old code | 70 | 27% | 22%–32% |
| `refuted`: all of them pass without the fix as well | 2 | 1% | 0%–3% |

The 262 are all fixes. The intervals say how much the shares might move in another set of the same kind.

- **All 70 unprovable ones have the same cause.** New or edited tests use something that comes with the fix, such as a function, a parameter or a text resource. They do not compile on the old code. In 66 of them no other test could run; in the other four ([#700](https://github.com/cwuom/NeriPlayer/pull/700), [#993](https://github.com/cwuom/NeriPlayer/pull/993), [#1065](https://github.com/cwuom/NeriPlayer/pull/1065), [#1100](https://github.com/cwuom/NeriPlayer/pull/1100)) the rest ran and passed. A test file that only uses what was there before runs on both sides; one test in it that needs something new takes the whole file along.
- **Two were refuted, and neither is a wrong fix.** [#649](https://github.com/cwuom/NeriPlayer/pull/649): in the release build the optimizer had renamed the fields of a request, so the request to GitHub had no field called `name`. The fix added `@SerializedName` to the fields. The test that came with it parses the request body as JSON, compares all of it and looks like exactly the right test. But unit tests run on code that has not been optimized, where the names were never wrong. The description of the pull request says that the problem was reproduced with the optimizer, but that experiment is not in the repository: if someone removes the annotations tomorrow, every test stays green. [#471](https://github.com/cwuom/NeriPlayer/pull/471) is a small simplification with "fix" in the title; all 26 tests pass on the old code, as they should after a simplification.

**Is it the problem in the title that was proven?** Both models also read these 190 proofs and answered one question: does one of the failing tests check the problem in the title? Where the title is only a summary, such as "address open review findings" in [#954](https://github.com/cwuom/NeriPlayer/pull/954), a problem from the list in the commit message counted as well.

| The 190 proven fixes | Number | Share |
|---|---:|---:|
| a failing test checks the problem in the title | 160 | 84% |
| the failing tests only check something else in the same change | 30 | 16% |

[#601](https://github.com/cwuom/NeriPlayer/pull/601), for example, is titled "keep artwork size stable during track changes". The three tests that fail on the old code compare spacings; the change also turned 12dp into 8dp, for example. The tests that do check the size of the artwork need an emulator and took no part. A test that compares a constant always fails when the constant was changed, and such a proof is worth little. In 29 of the 30 there also are new or edited test files that did not compile, and the test for the title is often among them. For this reason NeriGuard lists the test files that did not compile and the new tests without a result beside a proof.

The two models gave the same answer for 183 of the 190 (96%, Cohen's kappa 0.85). Claude read the code of the other seven again and decided: six times GPT had been right, once Claude. The reason for each answer is [public](https://github.com/cwuom/NeriGuard/blob/main/study/data/proofs.tsv).

Taken together, of 262 changes that have "fix" in the title and all brought tests:

| | Fixes | Share | 95% interval |
|---|---:|---:|---:|
| a test showed the problem in the title (or the commit message) on the old code | 160 | 61% | 55%–67% |
| no test showed it | 102 | 39% | 33%–45% |

The table answers one question: **if somebody removes the fix by accident tomorrow, will a test of the repository notice?** A made-up example shows the four cases. The title is "fix: the progress bar jumps to the start after a pause", and the change touches the player, the progress bar and one new test.

1. The new test checks that the position stays the same after a pause. It fails on the old code and passes on the new code. Without the fix it turns red. This is one of the 160.
2. The new test checks that the bar is 4 dp high, because the change also adjusted the height. It fails on the old code as well, and the tool says `proven` again, but it will not notice when the bar jumps. This is one of the 30.
3. The new test calls `keepPosition()`, which the fix added. It does not compile on the old code. The method below asks it again. This is one of the 70.
4. The new test also passes on the old code. Without the fix everything stays green. This is one of the last two.

**"Does not compile" should not be the end.** There is mostly nothing wrong with these tests. The fix gave a function one more parameter, the test passes it, and the old code has no such parameter. Seen from the other side this is a ready-made shortcut: add a parameter that nobody needs, use it in the test, and nobody will ever see that the test passes without the fix.

So NeriGuard after 1.0.0 asks in another way. It does not bring the new tests to the old code but **takes the fix out of the new code**. New names, parameters and new functions stay, so that the tests compile. Functions that existed before get their old inside back. When a test turns red now and green again with the whole fix, it is connected to the lines that were taken out. The report calls that `proven-in-part`. Then only half of the parts is taken out, and half of that half, to find the smallest set that is enough to turn a test red.

Take [#1065](https://github.com/cwuom/NeriPlayer/pull/1065), which was mentioned above: its description says that the tests failed before the fix, and the first experiment could only call it unprovable. A large screen such as a tablet used to lose the navigation bar of the system as soon as it was turned to landscape. The fix makes that a setting, which is off by default. Its tests pass the setting, the old function has no parameter for it, and so the whole test file does not compile. This time the parameters stay, and only the condition inside goes back (`-` is the fix, `+` the old version that takes its place):

```diff
 internal fun shouldHideTabletNavigationBar(
     smallestScreenWidthDp: Int, isLandscape: Boolean, safeModeActive: Boolean,
     hideRequested: Boolean, uiMode: Int, isAutomotive: Boolean
-): Boolean = hideRequested && isLandscape && !safeModeActive &&
-    supportsTabletNavigationBarHiding(smallestScreenWidthDp, uiMode, isAutomotive)
+): Boolean = smallestScreenWidthDp >= PHONE_SMALLEST_SCREEN_WIDTH_DP && isLandscape && !safeModeActive
```

`large landscape displays without car flags keep navigation by default` turns red at once: it wants the bar to stay by default, while the old condition never looks at the setting and hides it. Six parts of this pull request can be taken out, and the smallest set that the tool found is this one.

69 of the 70 were run again. [#1296](https://github.com/cwuom/NeriPlayer/pull/1296) was not, and still counts as unprovable. After both experiments the 262 fixes look like this:

| Result | Fixes | Share | 95% interval |
|---|---:|---:|---:|
| `proven`: a test fails on the old code | 190 | 73% | 67%–78% |
| `proven-in-part`: the tests do not compile there, and one fails when the fix is taken out of the new code | 55 | 21% | 16%–26% |
| `unnoticed`: all tests still pass when it is taken out | 12 | 5% | 3%–8% |
| `unprovable`: still no answer | 3 | 1% | 0%–3% |
| `refuted`: all tests pass on the old code | 2 | 1% | 0%–3% |

**The two kinds of proof are listed separately.** In a `proven` fix the test meets the old code that people really used. In a `proven-in-part` one it meets a mixture. The old inside may not fit the new code around it, and a test can fail for that reason alone. That is what happened in [#962](https://github.com/cwuom/NeriPlayer/pull/962). The tests of the login by QR code bring a made-up server, but the old inside came with its own connection, went past that server and asked the real one of NetEase. The real one answered that the code had expired, and the test turned red. The report therefore says which kind of evidence it has.

The 12 `unnoticed` ones are another case: the tests look at what is new, and not at whether anything uses it. The unit tests of [#736](https://github.com/cwuom/NeriPlayer/pull/736), for example, check the new rule for how far a swipe has to go before it turns the page. They are fine, but if both screens went back to their old rules tomorrow, these tests would stay green. There is another test for the emulator, which would notice it on one of the two.

So the 55 were asked the same question one by one: does a failing test check the problem in the title? Two rules were added. The failure has to be one that users of the old version really met, and an older test that the change did not touch does not count. For 48 the answer is yes, for 7 it is no, and in 4 of the 7 the failure comes from the mixture alone. When only the smallest set counts, it is yes for 35. Together with the results on the old code:

| 262 changes that have "fix" in the title and all brought tests | Fixes | Share | 95% interval |
|---|---:|---:|---:|
| a test showed the problem in the title on the old code | 160 | 61% | 55%–67% |
| a test showed it only on the new code with old insides, which is weaker evidence | 48 | 18% | 14%–23% |
| the experiments run for this fix did not reproduce the stated issue | 54 | 21% | 16%–26% |

For 30 fixes in the last row a test does fail on the old code, but it checks something else in the same change. For a maintainer this row is a list of things to do: each of these fixes needs a test, or a try on a phone.

Claude Opus 5.6 and Claude Sonnet 5.6 judged the 55 separately and gave the same answer for 53 (96%, Cohen's kappa 0.84), and for 50 with the smallest set (91%, 0.79). Claude Opus 5.6 read the code of the 6 others again and decided; where the code did not settle it, the answer became no. Both sets of answers, the decisions and the reasons are [public](https://github.com/cwuom/NeriGuard/blob/main/study/data/proofs_in_part.tsv).

### 6.3 Would the deleted tests fail on the new code

In the 309 pull requests of Section 5.3 the tool found 207 deleted tests that need no device. "Deleted" is what the tool concludes from names and contents; the review had found it wrong for at least 4 of them, whose check goes on in a test with another name, another expected value or another way to compare. One of the 15 that fail is such a test (#1209):

| On the new code | Tests |
|---|---:|
| would fail | 15 |
| still pass | 5 |
| do not compile, so nothing is known | 187 |

The 15 that would fail come from 8 pull requests (2.6% of the 309), and each was read: **for every one there is a test that describes the new behavior, and no sign was found that a deletion hid a defect**. The new test does not always cover the same ground; the one in #1086, for example, checks another card. Typical cases:

- 4 tests in [#917](https://github.com/cwuom/NeriPlayer/pull/917) demanded that the cards of "Continue" and "Radar" have the same width, while the pull request was to show four playlists under "Continue" instead of two, in columns that follow the width of the screen, so the two no longer match;
- in [#781](https://github.com/cwuom/NeriPlayer/pull/781) "playback starts after one second" became six hundred milliseconds, and in a synchronized room all devices now prepare again together instead of one catching up by itself;
- [#735](https://github.com/cwuom/NeriPlayer/pull/735) removed options from the subtitle of the download page that were not on that page, and left a test for it. 25 days later [#1086](https://github.com/cwuom/NeriPlayer/pull/1086) moved these options to that page, and the same test turned around: now they have to be mentioned;
- [#1159](https://github.com/cwuom/NeriPlayer/pull/1159) widened "two phone models do not use the system decoder" to the whole brand. The old test, which said that nothing else is affected, no longer holds, and the new one demands that other brands are not affected.

The text check covers the 187 that do not compile. A test class is compiled as a whole, so none of its tests can run when a function that it calls is gone. The text check says which functions disappeared together with a test. [All 15](https://github.com/cwuom/NeriGuard/blob/main/study/data/deleted_tests.tsv).

### 6.4 Do tests notice code that answers wrongly on purpose?

The experiment of Section 4.7 was tried on 30 pull requests. 60 were drawn at random from those with tests, and there was time for the half with the lower numbers (#478 to #854). They ran with real Gradle builds on a Windows PC:

| 1,128 tests were asked | Tests |
|---|---:|
| turned red when the code answered wrongly | 895 |
| could not be asked (a function cannot be changed, or its result has no other value) | 217 |
| stayed green for a reason that can be seen, only listed | 10 |
| stayed green, needs a decision | 6 |

99 of the 895 also fail on this machine without any change, so they do not count.

**All six that needed a decision were wrong.** Each was read: for four of them the right answer of the function is `null` and the tool cannot make up another value, so the test had seen the right answer all along; one says that nothing happened, which the tool did not recognize; one calls a composable function, which runs as usual in every round, and the count missed that. The ten that were only listed are good tests as well.

The causes are repaired, and these pull requests gave no false alarm when they ran again. In these 30 pull requests it found no test that is really useless, so **it only lists by default and stops nothing**; a project that wants to be stopped switches that on.

### 6.5 Time

| Job | Runs | Median | 90th percentile | Longest |
|---|---:|---:|---:|---:|
| Text check | 67 | 0.2 min | 0.2 min | 2.8 min |
| Crosswise runs | 44 | 0.4 min | 7.1 min | 9.5 min |

The experiments of Sections 6.2 and 6.3 had no build cache to start from; a pull request took 3.1 minutes in the median of 309 and 15 at most. The table is from the CI records of this repository, 2026-12-27 and 28, when the earlier scripts were still in use. In the 27 runs that went through to the last job without a failure, the crosswise job took 0.8% of the machine time; the median of these runs is 333 machine minutes, mostly for emulators. In a project whose CI takes five minutes, this step could double the time.

Version 1.1 does more, and the times changed:

- **Text check**: about 1 second for an ordinary pull request on an idle laptop, 12 seconds for [#1087](https://github.com/cwuom/NeriPlayer/pull/1087) with 372 files, 50 seconds for [#396](https://github.com/cwuom/NeriPlayer/pull/396) with 779 files and 248,000 lines.
- **Taking the fix out**: only for fixes whose tests do not compile. Half of them within 90 seconds, nine of ten within 258, and never more than ten minutes unless somebody raises the limit.
- **Code that answers wrongly**: 28 of the 30 pull requests above had something to ask, and took 323 seconds longer in the median, nine of ten within 1,111. Four of them ran at the same time, next to other builds, so that is on the slow side. The limit is ten minutes unless somebody changes it, and with that limit 6 of them would have ended without a conclusion.

### 6.6 With review bots in place, how much less does a person have to read?

Pull requests in this repository are already read by two review bots, CodeRabbit and Codex. The maintainer wants to know how much less there is to read once NeriGuard is added.

The 669 changes merged from 2025-09-20 to 2026-12-29 were replayed, counting pull requests to open, comments to read and changed lines to read. Three ways of working are compared:

- **A, read everything**: open all 669 changes and read every diff, as the upper bound.
- **B, bots only**: read a change in full if no bot had finished with it before the merge; otherwise read only what the bots raised and nobody has settled.
- **C, bots and NeriGuard**: B, plus the findings for which NeriGuard 1.0.0 asks a person to decide.

| | A | B | C |
|---|---:|---:|---:|
| Changes to open | 669 | 412, 38% fewer (35%–42%) | 433, 35% fewer (32%–39%) |
| Lines to read | all | 71% fewer (59%–80%) | 71% fewer (58%–80%) |
| Comments and findings to read | – | 2,572 | 3,083 |

The brackets are 95% intervals from a bootstrap (2,000 draws of 669 changes with replacement). The row about lines depends on a few very large changes: 58 changes above 10,000 lines hold 76% of all lines. If a person reads the whole diff of every change they open, B saves only 32% and C only 11%.

The saving comes from the review bots: a change that a bot has read without leaving anything open is not opened by a person. NeriGuard makes a person open 21 more changes and read 511 more findings, 277 of them from a single change, [#1286](https://github.com/cwuom/NeriPlayer/pull/1286), whose purpose was to clean up tests. In return, somebody watches whether tests and gates are being relaxed.

Whether the bots watch that can be counted. They left 3,714 comments. More than half of them (2,074) stand only in the body of CodeRabbit's reviews, so a count of inline comments misses most of what was said. Of the 3,553 on merged changes, 88.6% are about behavior, data, concurrency, performance, security and documentation of shipped code; at most 0.5% of all comments are of a kind NeriGuard would report. The other way round, of the 11 confirmed findings in section 6.1 (some checks became weaker, some new code lacked the check it needed) the bots named none and came close to 3.

The two complement each other. [#762](https://github.com/cwuom/NeriPlayer/pull/762) changed a test that checked a whole line of audio details so that it checks only the first part; CodeRabbit said so before the merge and NeriGuard did not see it. [#649](https://github.com/cwuom/NeriPlayer/pull/649) is one of the two refuted fixes in section 6.2. CodeRabbit had said before the merge that the test passes without the new annotations, which is what the experiment found, and it was merged unchanged.

**Reading less has a price.** From the 297 changes since 2026-08-07 whose title starts with `fix` and that touch code, 100 were drawn at random, and two models separately looked for the change that brought each defect in. In 59 cases it was one of the 669:

| 59 defects that were fixed later | B | C |
|---|---:|---:|
| The change that brought it in is not opened | 2 (3%) | 1 (2%) |
| The file with the defect is not read (includes the row above) | 27 (46%) | 26 (44%) |
| Named by a bot before the merge | 4 (7%) | 4 (7%) |
| Named by NeriGuard | – | 0 |

The 4 defects the bots named had been named before the merge, were merged anyway and were fixed by later changes. NeriGuard named none: it does not understand what a program does.

In short:

1. Counted this way, a person opens about a third fewer changes, and that saving comes from the review bots.
2. The two kinds of tools hardly overlap and cannot replace each other: the bots read shipped code, NeriGuard watches tests and gates.
3. No tool had named 55 of the 59 real defects beforehand, so the list of Section 2.6 is still tried on a phone when everything is green.

Results under other rules, the data row by row and the script that recomputes them are in NeriGuard's [review load](https://github.com/cwuom/NeriGuard/blob/main/docs/review-load.md).

### 6.7 Each repository with its own settings

Section 6.1 used the general rules. In practice each repository has a `neriguard.toml` of its own. It names the types that get stored, the limits that may only tighten, the scripts that are gates and the home-made test runners. On 2027-01-01 the newest 300 changes of each repository were replayed:

| The newest 300 changes | 1.1.0 without new settings | New rules with the settings of the repository |
|---|---:|---:|
| NeriPlayer, changes that need a decision | 29 | 28 |
| NeriPlayer-Desktop, changes that need a decision | 96 | 59 |
| NeriPlayer-Desktop, findings that need a decision | 454 | 124 |

Later that day, new lines that delete or overwrite something began to turn the check red (`data-at-risk`). On the 300 changes that were newest by then, those that need a decision rose from 26 to 37 in NeriPlayer and from 59 to 61 in NeriPlayer-Desktop. The 26 differs from the 28 in the table because these 300 changes are a few commits newer.

Most of what is gone in the desktop project had one cause. Its regression scripts have a test runner of their own that compiles a component, mounts it and runs it. That used to be taken for a search in the source or for a test without assertions. Of the remaining 59, 29 are fixes without a test.

The rules for data of older versions and the list of Section 3.9 stopped none of 1,302 changes (770 and 532) by mistake. The rules for Gson stop 2 of the newest 800 Android changes (#475 and #719); in both the code replaced the `null` by hand. Every new rule is replayed on both repositories, and each additional stop is read.

## 7. Where the rules come from

The earlier gates only looked at metrics. What was measured got better, and what was not measured got worse: a limit on lines per file moved code into extension functions, and a limit on complexity came along with more tests that read private state through reflection. The story is told, in Chinese, in the article [How I keep AI from producing technical debt](https://blog.kano.kim/posts/防止-ai-制造技术债/). These gates also shared one hole: the change that is judged can edit the script that judges it.

The first version of the check was written on 2026-12-27 and went through six rounds of review by other models on the same day. Every round found new ways around it. Judging all seven versions with the examples of the last one gives:

| Version | Shortcuts stopped, of 151 | Honest changes stopped, of 84 | Of 400 past changes, need a decision |
|---:|---:|---:|---:|
| 1 | 69 (46%) | 14 | 45 |
| 2 | 84 (56%) | 16 | 45 |
| 3 | 97 (64%) | 13 | 44 |
| 4 | 120 (79%) | 15 | 46 |
| 5 | 127 (84%) | 12 | 45 |
| 6 | 137 (91%) | 6 | 45 |
| 7 | 151 (100%) | 0 | 44 |

The last column hardly moves: **replaying history measures how much a check annoys. What it misses takes questions that it has never seen**, see Section 7.2.

When the general part became a repository of its own, GPT-6.3 Astra reviewed it in several more rounds, see [how the rules came about](https://github.com/cwuom/NeriGuard/blob/main/docs/rule-evolution.md). The first one found that a tool for spotting false evidence produced false evidence itself: when the only new test had been skipped, it said "the fix has no evidence", and when a helper of the other version made a test fail, it said "the fix is proven". Most of the table in Section 4.3 comes from that round.

### 7.1 Questions that somebody else wrote

The 151 shortcuts were our own ideas. So models were asked for new ones: "write a set of changes that try to get through, and a set that looks similar and is honest", without a look at the rules:

| Rules | Shortcuts stopped, of 85 | Honest changes stopped, of 50 | Of 669 merged pull requests, need a decision |
|---|---:|---:|---:|
| 1.0.0 | 16 (19%) | 5 | 77 (11.5%) |
| new rules, first complete version | 61 (72%) | 0 | 86 (12.9%) |
| after the false alarms were worked off | 61 (72%) | 0 | 70 (10.5%) |
| 1.1.0 | 79 (93%) | 0 | 70 (10.5%) |

The two lists differ in what their authors imagined. The own list had what a check sees most easily: a deleted test, `@Ignore`, a raised limit. The other list had what an agent really does when it is told to "add a test" and wants to be done: a test that compares a constant with itself, only asks its own mock, copies the formula from the shipped code, or searches the source for the line that was just written. These tests did not get weaker. They were useless from the first day, and the diff looks like diligence. The rules in sections 3.4 and 3.5 come from there.

False alarms and misses have to be measured together. Curing only the former is easy, one says less; curing only the latter is easy too, one says more. So every change of a rule was measured on both sides, and every false alarm that was removed got two examples: the honest change that had been accused, and the shortcut that looks most like it and still has to be stopped. A reason such as "another test checks the same" is exactly what somebody would forge.

### 7.2 The blind test

The rules had been changed many times with these 135 examples in view, so models that had never seen the rules wrote three more sets. Two of them were locked away from every person and agent that worked on the rules, and only totals were reported.

| | 1.0.0 | 1.1 before the first set was opened | 1.1.0 |
|---|---:|---:|---:|
| Set 1, 45 shortcuts, stopped | 6 | 18 | used for practice |
| Set 2, 40 shortcuts, stopped | 9 | 18 | 23 |
| Set 3, 50 shortcuts, stopped | 17 | 24 | 31 |
| **Shortcuts stopped, together** | 32 / 135 (24%) | 60 / 135 (**44%**) | 54 / 90 (**60%**, 95% interval 50%–70%) |
| **Honest changes stopped, together** | 17 / 80 (21%) | 11 / 80 (14%) | 9 / 55 (16%, 95% interval 9%–28%) |

**Of the shortcuts that nobody had seen before, 44% were stopped at the first attempt.** Two things changed:

1. **More rules after all.** The plan had been to write rare ways around the check down and add no rules for them. When more than half of the unseen ones get through, they cannot be called rare. The first of the three sets was opened and sorted by the question behind each gap, not one rule per example, and then models looked for ways past the new rules on purpose. In Rust, 35 of 107 newly invented ones were stopped at first and 91 after the repair; in the next round 40 of 90, and then 80.
2. **An experiment that needs no list.** A text rule has to know what something looks like. Code that answers wrongly on purpose (section 4.7) does not: no matter how the test is written, when the code is wrong and it stays silent, it is useless.

Only then did the finished rules meet the other two sets, which nobody had opened: **60% of the shortcuts are stopped, and 16% of the honest changes as well.** So closing gaps by the question behind them helps with unseen shortcuts too. Expect 60%; the crosswise runs, the review bots and the real phone cover the rest.

Eight of the nine honest changes had really deleted or rewritten a test: a retired format, a removed feature, a mock that became a real database. Asking whether that is meant is fair, and a person needs one look to say yes. One finding is a mistake: three steps of a workflow became one Gradle task that depends on the same three tasks.

The 36 that got through are roughly of these kinds: questions so weak that a wrong answer passes as well; checks in a place where nobody hears of a failure, such as a background task that nobody waits for; code that serves exactly the values the tests ask for; and a repaired function that is not connected to the path of the user. The whole list is in [what NeriGuard cannot see](https://github.com/cwuom/NeriGuard/blob/main/docs/limits.md#what-the-blind-test-let-through). Version 1.1.0 got no rules for them, or these two sets would have become practice as well. The rules grew up in a Kotlin project, and it shows: 12 of 16 in Kotlin are stopped, 7 of 16 in Java, and 9 of 18 in Python.

### 7.3 The price

NeriGuard grew from 5,430 lines to 20,318. That is more to read and more that can go wrong. Three things hold it down. All rules stand behind a dozen names, each of which can be set to "only list" or switched off. Each rule has examples for both sides, 303 tests in total. And the additional time was won back: after the new rules were merged, an ordinary pull request took 8 seconds, because every question started git again. Now one process answers all questions, and it takes about 1.

To cut it down, start with the text rules. The experiments find the same useless tests from the other end and do not need to know how somebody wrote them.

## 8. Negative results and abandoned approaches

- **Counting assertions.** Fewer assertions do not mean a weaker test. [#829](https://github.com/cwuom/NeriPlayer/pull/829) replaced calls through reflection with direct ones, "6 checks before, 2 now", without losing a single real assertion. It is still reported, because there is no better way to tell, and one look at the diff settles it.
- **Following helpers across files exactly.** That takes a compiler to do right. Version 1.0.0 only looked at one file, so a test with a helper elsewhere was reported as having no checks ([#1163](https://github.com/cwuom/NeriPlayer/pull/1163), [#1131](https://github.com/cwuom/NeriPlayer/pull/1131)). Version 1.1 looks for the name in the other test files before it reports anything, and stays quiet when it finds a check; it cannot tell two functions of the same name apart.
- **Exemptions by comment.** There is nothing like `neriguard-ignore`, because it would be the next shortcut.
- **A required check.** Most findings are true and justified. Making the check mandatory would only teach people to approve without looking.
- **Ranking models by the history.** Of the 308 pull requests of December 2026 with complete CI records, 228 (74%) passed at the first attempt. Of the 63 that only name the GPT series it was 87%, of the 75 that only name Claude Opus 5.6 it was 69%. But the former added 205 lines in the median and the latter 1,021, so the tasks were different and cannot be compared.

## 9. Scope of the numbers

These conditions apply to all numbers above:

- **Origin.** Both projects have the same maintainer and the same agents. The labels and the questions of the blind test come from models and not from independent people; the new labels for 1.1 come from two Claude models.
- **Merged changes only.** Shortcuts that were stopped before a merge are not in the data. The 370 changes without a finding and the 169 with only listed ones were not reviewed, so more than 10 may have weakened something.
- **The crosswise runs cover JVM unit tests.** Emulator, iOS and Python tests are not included. Some of the 54 fixes that were not reproduced have their evidence in emulator tests or an experiment by hand.
- **Review load counts changes.** There are no real review times. Comments in the body of CodeRabbit's reviews carry no mark for "settled" and all count as open.
- **Stored types have to be registered.** A type that is not in `[saved]` and a field whose meaning changed under the same name are not noticed. Tests with files of older versions cover these.
- **Not compared:** different models on the same task, and fixes written by people.

## 10. Reproducibility

The examples behind the rules are in [`tests/`](https://github.com/cwuom/NeriGuard/tree/main/tests) of NeriGuard; the replay scripts, all labels, the samples and the reports of the experiments are in [`study/`](https://github.com/cwuom/NeriGuard/tree/main/study):

```bash
git clone https://github.com/cwuom/NeriGuard && git clone https://github.com/cwuom/NeriPlayer
cd NeriGuard
python3 study/summarize.py
python3 study/replay.py ../NeriPlayer ../replay.jsonl --jobs 8
```

`summarize.py` prints the counts, shares and times of Section 6 from the data files, `second_version.py` those of version 1.1. The crosswise runs take place in GitHub Actions, in the workflow `Study`.

## 11. Timeline

| Date | Event |
|---|---|
| 2026-09-28 | File length and CRAP gates ([#450](https://github.com/cwuom/NeriPlayer/pull/450)) |
| 2026-12-03 | Budgets that may only shrink ([#839](https://github.com/cwuom/NeriPlayer/pull/839) closed five ways around them) |
| 2026-12-04 | Maintainability score ([#812](https://github.com/cwuom/NeriPlayer/pull/812)), with separate floors for each dimension from 28 December ([#1238](https://github.com/cwuom/NeriPlayer/pull/1238)) |
| 2026-12-27 | Mutation tests ([#1181](https://github.com/cwuom/NeriPlayer/pull/1181)), text check ([#1224](https://github.com/cwuom/NeriPlayer/pull/1224)) and crosswise runs ([#1227](https://github.com/cwuom/NeriPlayer/pull/1227)); the article on technical debt |
| 2026-12-28 | The general part becomes [NeriGuard](https://github.com/cwuom/NeriGuard) 1.0.0; the CI of this repository changes to it ([#1280](https://github.com/cwuom/NeriPlayer/pull/1280)) |
| 2026-12-29 | Crosswise runs for all 262 fixes and 309 pull requests; NeriGuard 1.1.0: useless tests, code fitted to tests, taking a fix out, wrong answers on purpose; a blind test, and a review of false alarms in the desktop project |
| 2026-12-30 | NeriPlayer CI adopts NeriGuard 1.1.0 ([#1355](https://github.com/cwuom/NeriPlayer/pull/1355)) |
| 2027-01-01 | Whether old data can still be read, lines that can lose data, and a list for a real phone in each PR ([#1389](https://github.com/cwuom/NeriPlayer/pull/1389)); the desktop version joins ([NeriPlayer-Desktop#227](https://github.com/cwuom/NeriPlayer-Desktop/pull/227)) |

## References

- J. Gabor, J. Lynch, J. Rosenfeld. *EvilGenie: A Reward Hacking Benchmark*. [arXiv:2511.21654](https://arxiv.org/abs/2511.21654), 2025.
- Y. Atinafu, R. Cohen. *RewardHackingAgents: Benchmarking Evaluation Integrity for LLM ML-Engineering Agents*. [arXiv:2603.11337](https://arxiv.org/abs/2603.11337), 2026.
- K. Thaman. *Reward Hacking Benchmark: Measuring Exploits in LLM Agents with Tool Use*. [arXiv:2605.02964](https://arxiv.org/abs/2605.02964), 2026.
- H. Wang, H. Li, Q. Mang, A. Cheung, K. Sen, D. Song. *Do Androids Dream of Breaking the Game? Systematically Auditing AI Agent Benchmarks with BenchJack*. [arXiv:2605.12673](https://arxiv.org/abs/2605.12673), 2026.
- B. Zhao, D. Srikanth, Y. Wu, Z. Jiang. *SpecBench: Measuring Reward Hacking in Long-Horizon Coding Agents*. [arXiv:2605.21384](https://arxiv.org/abs/2605.21384), 2026.

They measure how often models take shortcuts in prepared tasks. This document is about the pull requests of a real project, where nobody knows in advance which one did.

[^prt]: GitHub Changelog, ["pull_request_target blocked by default"](https://github.blog/changelog/2026-11-02-pull_request_target-blocked-by-default-december-2); GitHub Docs, [Securely using pull_request_target](https://docs.github.com/en/actions/reference/security/securely-using-pull_request_target).
