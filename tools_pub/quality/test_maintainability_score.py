import json
from pathlib import Path
import tempfile
import textwrap
import unittest

from function_length import mask
from maintainability_score import (
    CONFIG, Signals, check, dimension_scores, internal_reach, non_public_members, overall, re_exports,
)


MANAGER = "modules/sample/src/main/java/moe/ouom/neriplayer/Manager.kt"
CALLER = "modules/sample/src/main/java/moe/ouom/neriplayer/Caller.kt"
WEIGHTS = {"godObjects": 40, "internalReach": 20, "fileSize": 20, "functionSize": 10, "testIsolation": 10}


def signals(**overrides):
    values = {"godObjectCoupling": 0, "internalReach": 0, "lines": 100, "linesInSmallFiles": 100,
              "functionLines": 50, "functionLinesWithinLimit": 50, "testReflection": 0}
    values.update(overrides)
    return Signals(**values)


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
    def test_reference_dimensions_score_the_share_of_debt_that_is_gone(self):
        scores = dimension_scores(
            signals(godObjectCoupling=25, internalReach=100, testReflection=0, linesInSmallFiles=75,
                    functionLinesWithinLimit=40),
            {"godObjectCoupling": 100, "internalReach": 100, "testReflection": 0},
        )
        self.assertEqual({"godObjects": 75.0, "internalReach": 0.0, "fileSize": 75.0, "functionSize": 80.0,
                          "testIsolation": 100.0}, scores)

    def test_growth_beyond_the_reference_scores_zero(self):
        scores = dimension_scores(signals(godObjectCoupling=150),
                                  {"godObjectCoupling": 100, "internalReach": 0, "testReflection": 0})
        self.assertEqual(0.0, scores["godObjects"])

    def test_overall_is_the_weighted_average(self):
        scores = {"godObjects": 100.0, "internalReach": 50.0, "fileSize": 50.0, "functionSize": 0.0,
                  "testIsolation": 100.0}
        self.assertAlmostEqual(70.0, overall(scores, WEIGHTS))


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

    def configure(self, floor, tolerance=0.2):
        self.write(str(CONFIG), json.dumps({
            "target": 90, "floor": floor, "tolerance": tolerance, "fileLineLimit": 1000, "weights": WEIGHTS,
            "reference": {"godObjectCoupling": 4, "internalReach": 2, "testReflection": 2},
        }))

    def test_measures_every_signal(self):
        self.configure(floor=0)
        _, _, measured, scores, total = check(self.root)
        self.assertEqual(1, measured.godObjectCoupling)
        self.assertEqual(1, measured.internalReach)
        self.assertEqual(1, measured.testReflection)
        self.assertEqual(75.0, scores["godObjects"])
        self.assertEqual(50.0, scores["internalReach"])
        self.assertEqual(50.0, scores["testIsolation"])
        self.assertEqual(100.0, scores["fileSize"])
        self.assertAlmostEqual(75.0, total)

    def test_fails_only_beyond_the_tolerance_and_never_reports_the_moving_score(self):
        self.configure(floor=75.1)
        self.assertEqual([], check(self.root)[0])
        self.configure(floor=76.0)
        errors = check(self.root)[0]
        self.assertEqual(["Maintainability score fell more than 0.20 below the floor 76.00"], errors)

    def test_fails_on_a_top_level_re_export(self):
        self.configure(floor=0)
        self.write(CALLER, "internal val store get() = Manager.store\n\nfun Manager.extra() = Unit\n")
        self.assertEqual(
            [f"{CALLER}:1: store re-exports Manager.store; inject the owner through a constructor or read the "
             "member where it is used"],
            check(self.root)[0],
        )

    def test_tighten_raises_the_floor_but_never_lowers_it(self):
        self.configure(floor=10)
        check(self.root, tighten=True)
        self.assertEqual(75.0, json.loads((self.root / CONFIG).read_text())["floor"])
        self.configure(floor=80, tolerance=10)
        check(self.root, tighten=True)
        self.assertEqual(80, json.loads((self.root / CONFIG).read_text())["floor"])

    def test_rejects_incomplete_config(self):
        self.write(str(CONFIG), json.dumps({"target": 90, "floor": 0}))
        with self.assertRaises(ValueError):
            check(self.root)


if __name__ == "__main__":
    unittest.main()
