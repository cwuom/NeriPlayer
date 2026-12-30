from contextlib import redirect_stderr, redirect_stdout
import io
import json
from pathlib import Path
import tempfile
import textwrap
import unittest

from function_length import mask
from maintainability_score import (
    CONFIG, MEASURES, Signals, Tally, check, dimension_scores, internal_reach, load_config, main, markdown,
    module_of, module_rows, non_public_members, overall, re_exports,
)


MANAGER = "modules/sample/src/main/java/moe/ouom/neriplayer/Manager.kt"
CALLER = "modules/sample/src/main/java/moe/ouom/neriplayer/Caller.kt"
LIMITS = {"fileLines": 1000, "functionComplexity": 15, "parameters": 10, "classDependencies": 10,
          "copiedLines": 12, "copiedShare": 5, "risksPerThousandLines": 4}


def config(floors=None, **overrides):
    return {
        "target": 90, "tolerance": 0.5, "limits": LIMITS,
        "dimensions": {name: {"weight": 10, "floor": (floors or {}).get(name, 0)} for name in MEASURES},
        "reference": {"godObjectCoupling": 4, "internalReach": 2, "testReflection": 2}, **overrides,
    }


def signals(**overrides):
    values = {"lines": 100, "linesInSmallFiles": 100, "functionLines": 50, "functionLinesWithinSize": 50,
              "functionLinesWithinComplexity": 50, "logicLines": 40, "checkedLogicLines": 40, "parameters": 20,
              "parametersInShortLists": 20, "dependencies": 10, "dependenciesWithinLimit": 10, "codeLines": 1000}
    counts = {name: overrides.pop(name) for name in ("godObjectCoupling", "internalReach", "testReflection")
              if name in overrides}
    return Signals(files={MANAGER: Tally(**{**values, **overrides})}, **counts)


class NonPublicMembersTest(unittest.TestCase):
    def test_collects_non_public_properties_and_nested_types_but_not_functions(self):
        source = mask(textwrap.dedent('''\
            object Manager {
                internal val store = Store()
                private var counter = 0
                internal suspend fun refresh() = Unit
                internal class Nested(val inner: Int)
                val public = 1
                fun run() {
                    internal val notAMember = 0
                }
            }
        '''))
        self.assertEqual({"store", "counter", "Nested"}, non_public_members(source, "Manager"))

    def test_ignores_constructor_parameters_of_nested_classes(self):
        source = mask(textwrap.dedent('''\
            object Manager {
                val secret = 42
                internal class Nested(
                    private val secret: Int
                )
            }
        '''))
        self.assertEqual({"Nested"}, non_public_members(source, "Manager"))

    def test_rejects_missing_declaration(self):
        with self.assertRaises(ValueError):
            non_public_members("object Other {}", "Manager")


class InternalReachTest(unittest.TestCase):
    def test_counts_qualified_references_to_non_public_members_outside_the_object_file(self):
        sources = {
            MANAGER: mask("object Manager {\n    internal val store = 0\n    val api = 1\n    fun use() = Manager.store\n}\n"),
            CALLER: mask("fun call() {\n    Manager.store\n    Manager.api\n    Manager . store\n    // Manager.store\n}\n"),
        }
        self.assertEqual(2, internal_reach(sources, {"Manager": {"path": MANAGER}}))

    def test_port_and_wiring_adapters_belong_to_the_composition_root(self):
        port = "modules/sample/src/main/java/moe/ouom/neriplayer/ManagerVolumePort.kt"
        wiring = "modules/sample/src/main/java/moe/ouom/neriplayer/ManagerWiring.kt"
        other = "modules/sample/src/main/java/moe/ouom/neriplayer/VolumePort.kt"
        sources = {
            MANAGER: mask("object Manager {\n    internal val store = 0\n}\n"),
            port: mask("object ManagerVolumePort { fun read() = Manager.store }\n"),
            wiring: mask("fun wire() = Manager.store\n"),
            other: mask("object VolumePort { fun read() = Manager.store }\n"),
        }
        self.assertEqual(1, internal_reach(sources, {"Manager": {"path": MANAGER}}))

    def test_ignores_registered_classes(self):
        sources = {
            MANAGER: mask("class Manager {\n    internal val store = 0\n}\n"),
            CALLER: mask("fun call(manager: Manager) = Manager.store\n"),
        }
        self.assertEqual(0, internal_reach(sources, {"Manager": {"path": MANAGER}}))


class ReExportTest(unittest.TestCase):
    def test_flags_top_level_aliases_of_registered_object_members(self):
        sources = {
            CALLER: mask(textwrap.dedent('''\
                internal val cancellation get() = Manager.cancellation
                internal val typed: Store get() = Manager.store
                private val eager = Manager.store
                internal fun registry(): Registry = Manager.registry
                val terminated = Manager.store;
                val other get() = Unrelated.store
                internal val computed get() = Manager.store.snapshot()
                val label = Manager.store
                    .toString()
                val safe = Manager.store
                    ?.size
                class Holder {
                    val store get() = Manager.store
                }
                // internal val commented get() = Manager.store
            ''')),
        }
        self.assertEqual(
            [
                f"{CALLER}:1: cancellation re-exports Manager.cancellation",
                f"{CALLER}:2: typed re-exports Manager.store",
                f"{CALLER}:3: eager re-exports Manager.store",
                f"{CALLER}:4: registry() re-exports Manager.registry",
                f"{CALLER}:5: terminated re-exports Manager.store",
            ],
            re_exports(sources, {"Manager": {"path": MANAGER}}),
        )


class ScoreTest(unittest.TestCase):
    def measures(self, **overrides):
        return dimension_scores(signals(**overrides), config())[1]

    def test_a_code_base_without_debt_scores_full_marks(self):
        scores, measures = dimension_scores(signals(), config())
        self.assertEqual({100.0}, set(scores.values()) | set(measures.values()))

    def test_every_measure_belongs_to_one_dimension(self):
        self.assertEqual(sorted(self.measures()), sorted(one for parts in MEASURES.values() for one in parts))

    def test_reference_dimensions_score_the_share_of_debt_that_is_gone(self):
        measures = self.measures(godObjectCoupling=1, internalReach=2, testReflection=1)
        self.assertEqual((75.0, 0.0, 50.0),
                         (measures["godObjects"], measures["internalReach"], measures["testIsolation"]))

    def test_growth_beyond_the_reference_scores_zero(self):
        self.assertEqual(0.0, self.measures(godObjectCoupling=6)["godObjects"])

    def test_share_measures(self):
        measures = self.measures(linesInSmallFiles=75, functionLinesWithinSize=40, functionLinesWithinComplexity=30,
                                 checkedLogicLines=10, parametersInShortLists=15, dependenciesWithinLimit=9)
        self.assertEqual({"fileSize": 75.0, "functionSize": 80.0, "functionComplexity": 60.0, "checkedLogic": 25.0,
                          "parameterLists": 75.0, "classDependencies": 90.0},
                         {name: value for name, value in measures.items() if value < 100})

    def test_density_measures_reach_zero_at_their_limit(self):
        for copied, risks, expected in ((10, 1, (80.0, 75.0)), (50, 4, (0.0, 0.0)), (400, 90, (0.0, 0.0))):
            with self.subTest(copied=copied, risks=risks):
                measures = self.measures(copiedLines=copied, risks=risks)
                self.assertAlmostEqual(expected[0], measures["copiedCode"])
                self.assertAlmostEqual(expected[1], measures["riskyConstructs"])

    def test_a_dimension_is_the_average_of_its_measures(self):
        scores, _ = dimension_scores(signals(linesInSmallFiles=60, functionLinesWithinSize=40), config())
        self.assertAlmostEqual(70.0, scores["size"])

    def test_overall_is_the_weighted_average(self):
        dimensions = {"size": {"weight": 30, "floor": 0}, "safety": {"weight": 10, "floor": 0}}
        self.assertAlmostEqual(65.0, overall({"size": 80.0, "safety": 20.0}, dimensions))

    def test_an_empty_code_base_scores_full_marks(self):
        self.assertEqual({100.0}, set(dimension_scores(Signals(), config())[0].values()))


class ModuleTest(unittest.TestCase):
    def test_names_modules_like_gradle(self):
        self.assertEqual(":app", module_of("app/src/main/java/A.kt"))
        self.assertEqual(":playback:runtime", module_of("modules/playback/runtime/src/main/java/A.kt"))

    def test_adds_up_the_files_of_a_module_and_lists_the_largest_first(self):
        found = Signals(files={
            "app/src/main/java/A.kt": Tally(lines=10, linesInSmallFiles=10),
            "app/src/main/java/B.kt": Tally(lines=30),
            "modules/sync/src/main/java/C.kt": Tally(lines=50, linesInSmallFiles=50),
        })
        self.assertEqual([(":sync", 50, 100.0), (":app", 40, 25.0)],
                         [(name, lines, scores["fileSize"]) for name, lines, scores in module_rows(found, LIMITS)])


class CheckTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)
        self.write(MANAGER, "object Manager {\n    internal val store = 0\n}\n")
        self.write(CALLER, "fun call(offset: Int) = Manager.store + offset\n\nfun Manager.extra() = Unit\n")
        self.write("gradle/owned-modules.txt", ":sample\n")
        self.write("config/quality/function-length.json",
                   json.dumps({"limits": {"default": 120, "composable": 200}, "exempt": []}))
        self.write("config/quality/god-objects.json", json.dumps({"Manager": {"path": MANAGER, "budget": {
            "mutableProperties": 0, "exposedMutableState": 0, "extensionFiles": 1, "extensionMembers": 1,
            "lines": 3}}}))
        self.write("modules/sample/src/test/java/ManagerTest.kt",
                   'val field = Manager::class.java.getDeclaredField("store")\n')

    def tearDown(self):
        self.directory.cleanup()

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def configure(self, **overrides):
        self.write(str(CONFIG), json.dumps(config(**overrides)))

    def test_measures_every_signal(self):
        self.configure()
        result = check(self.root)
        self.assertEqual(1, result.signals.godObjectCoupling)
        self.assertEqual(1, result.signals.internalReach)
        self.assertEqual(1, result.signals.testReflection)
        self.assertEqual(75.0, result.measures["godObjects"])
        self.assertEqual(50.0, result.measures["internalReach"])
        self.assertEqual(50.0, result.measures["testIsolation"])
        self.assertEqual(100.0, result.measures["fileSize"])
        self.assertEqual(6, result.signals.total.lines)
        self.assertEqual(1, result.signals.total.parameters)
        self.assertEqual((100.0, 85.0, 25.0),
                         (result.scores["size"], round(result.scores["coupling"], 2), result.scores["testability"]))
        self.assertEqual(85.0, result.total)

    def test_finds_the_places_behind_the_numbers(self):
        long_list = ", ".join(f"a{index}: Int" for index in range(11))
        block = "".join(f"    step{index}()\n" for index in range(12))
        self.write(CALLER, f"fun wide({long_list}) {{\n{block}}}\n\nfun other() {{\n{block}    a!!.run()\n}}\n"
                   "fun tangled() {\n" + "    if (a) run()\n" * 10 + "    val b = a && c\n    val d = a || c\n" * 3 + "}\n")
        self.configure()
        offenders = check(self.root).signals.offenders
        self.assertEqual([(16, f"{CALLER}:31: tangled")], offenders["complexity"])
        self.assertEqual([(11, f"{CALLER}:1: wide")], offenders["parameters"])
        self.assertEqual([(24, f"{CALLER}:2")], offenders["copies"])
        self.assertEqual([(1, f"{CALLER} (forcedNonNull 1)")], offenders["risks"])

    def test_every_dependency_beyond_the_limit_counts_once(self):
        ports = ", ".join(f"val p{index}: Port" for index in range(12))
        self.write(CALLER, f"class Crowded({ports})\n\nclass Small(val p: Port)\n\ndata class Song({ports})\n")
        self.configure()
        result = check(self.root)
        self.assertEqual([(12, f"{CALLER}:1: Crowded")], result.signals.offenders["dependencies"])
        self.assertAlmostEqual(100 * 11 / 13, result.measures["classDependencies"])
        self.assertEqual(100.0, result.measures["parameterLists"])

    def test_only_logic_in_files_of_the_crap_scope_is_checked(self):
        self.write("config/quality/crap-scope/sample.json",
                   json.dumps({"source_patterns": ["moe/ouom/**/Caller.kt"]}))
        self.write(MANAGER, "object Manager {\n    internal val store = 0\n    fun run() = Unit\n}\n"
                   "@Composable\nfun Screen() {\n    Text()\n}\n")
        self.configure()
        total = check(self.root).signals.total
        self.assertEqual((3, 2), (total.logicLines, total.checkedLogicLines))

    def test_exempt_functions_do_not_count_against_size_and_complexity(self):
        self.write(CALLER, "fun table() {\n" + "    if (a) run()\n" * 130 + "}\n")
        self.configure()
        self.assertEqual(2, len(check(self.root).signals.offenders["complexity"]
                                + check(self.root).signals.offenders["size"]))
        self.write("config/quality/function-length.json", json.dumps({
            "limits": {"default": 120, "composable": 200},
            "exempt": [{"path": CALLER, "functions": ["table(*"], "reason": "a table"}]}))
        found = check(self.root).signals
        self.assertEqual([], found.offenders["complexity"] + found.offenders["size"])
        self.assertEqual(0, found.total.functionLines)

    def test_fails_only_beyond_the_tolerance_and_never_reports_the_moving_score(self):
        self.configure(floors={"testability": 25.4, "size": 90})
        self.assertEqual([], check(self.root).errors)
        self.configure(floors={"testability": 26.0, "size": 90})
        self.assertEqual(["Testability score fell more than 0.50 below the floor 26.00"], check(self.root).errors)

    def test_fails_on_a_top_level_re_export(self):
        self.configure()
        self.write(CALLER, "internal val store get() = Manager.store\n\nfun Manager.extra() = Unit\n")
        self.assertEqual(
            [f"{CALLER}:1: store re-exports Manager.store; inject the owner through a constructor or read the "
             "member where it is used"],
            check(self.root).errors,
        )

    def floors(self):
        return {name: entry["floor"] for name, entry in load_config(self.root)["dimensions"].items()}

    def test_counts_singletons_that_hold_or_expose_changeable_state(self):
        path = "modules/sample/src/main/java/moe/ouom/neriplayer/Session.kt"
        self.write(path, textwrap.dedent('''\
            object Rules {
                const val LIMIT = 3
                private val known = listOf("a")
            }
            internal object Session {
                private var current: String? = null
                @Volatile private var closed = false
                fun open() {
                    var retries = 0
                }
            }
            object Cache {
                val entries = MutableStateFlow(0)
                private val lookups = MutableStateFlow(0)
            }
            class Holder {
                var ordinary = 0
                companion object { var shared = 0 }
                object Nested { var inner = 0 }
            }
        '''))
        self.configure()
        found = check(self.root).signals
        self.assertEqual([(1, f"{path}: Cache"), (2, f"{path}: Session")], sorted(found.offenders["state"]))
        self.assertEqual((3, 1), (found.files[path].singletons, found.files[path].singletonsWithoutState))

    def test_tighten_raises_the_floor_but_never_lowers_it(self):
        self.configure(floors={"testability": 10, "size": 90})
        check(self.root, tighten=True)
        self.assertEqual({"size": 100.0, "complexity": 100.0, "coupling": 85.0, "duplication": 100.0,
                          "testability": 25.0, "safety": 100.0}, self.floors())
        self.configure(floors={"testability": 25.4})
        check(self.root, tighten=True)
        self.assertEqual(25.4, self.floors()["testability"])

    def test_tighten_changes_nothing_when_a_dimension_fell_too_far(self):
        floors = {"testability": 90, "size": 90}
        self.configure(floors=floors)
        before = self.floors()
        self.assertEqual(1, len(check(self.root, tighten=True).errors))
        self.assertEqual(before, self.floors())

    def test_markdown_lists_every_dimension_and_module(self):
        self.configure()
        text = markdown(check(self.root), load_config(self.root))
        self.assertIn("### Maintainability: 85.00 (target 90)", text)
        self.assertIn("| coupling | 85.00 | 0.00 | 10 | godObjects 75.0, internalReach 50.0, globalState 100.0, "
                      "parameterLists 100.0, classDependencies 100.0 |", text)
        self.assertIn("| :sample | 6 | 100.0 |", text)

    def test_a_report_that_cannot_be_written_does_not_change_the_result(self):
        report = self.root / "missing" / "report.md"
        for floors, code in (({}, 0), ({"testability": 90}, 1)):
            with self.subTest(code=code):
                self.configure(floors=floors)
                output, errors = io.StringIO(), io.StringIO()
                with redirect_stdout(output), redirect_stderr(errors):
                    self.assertEqual(code, main(["--root", str(self.root), "--markdown", str(report)]))
                self.assertIn("Could not write the Markdown report", output.getvalue())
                self.assertNotIn("report", errors.getvalue())

    def test_rejects_incomplete_config(self):
        broken = [{"target": 90, "floor": 0}, config(limits={"fileLines": 1000}), config(reference={}),
                  config(limits={**config()["limits"], "copiedLines": 12.0}),
                  config(dimensions={"size": {"weight": 1, "floor": 0}}), config(tolerance=-1),
                  config(tolerance=float("inf")), config(tolerance=float("nan")),
                  config(limits={**config()["limits"], "copiedShare": float("inf")}),
                  config(dimensions={name: {"weight": float("inf"), "floor": 0} for name in MEASURES}),
                  config(dimensions={name: {"weight": 0, "floor": 0} for name in MEASURES}),
                  # true 算 1：下限从 93 改成 true，分数掉到哪里都能过
                  config(dimensions={name: {"weight": 1, "floor": True} for name in MEASURES}), config(tolerance=True)]
        for settings in broken:
            with self.subTest(settings=settings):
                self.write(str(CONFIG), json.dumps(settings))
                with self.assertRaises(ValueError):
                    check(self.root)


if __name__ == "__main__":
    unittest.main()
