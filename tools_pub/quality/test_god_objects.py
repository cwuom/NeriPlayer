import json
from pathlib import Path
import tempfile
import textwrap
import unittest

from god_objects import CONFIG, check, count_state, load_config


MANAGER = "modules/sample/src/main/java/moe/ouom/neriplayer/Manager.kt"


def budget(**overrides):
    values = {"mutableProperties": 0, "exposedMutableState": 0, "extensionFiles": 0, "extensionMembers": 0,
              "lines": 0}
    values.update(overrides)
    return values


class CountStateTest(unittest.TestCase):
    def test_counts_only_properties_declared_directly_in_the_object(self):
        source = textwrap.dedent('''\
            object Manager {
                @Volatile
                internal var initialized = false
                lateinit var application: Any
                private var hidden = 0
                val stable = 1
                fun run() {
                    var local = 0
                }
                class Nested {
                    var inner = 0
                }
            }
        ''')
        self.assertEqual((3, 0), count_state(source, "Manager"))

    def test_ignores_declarations_inside_comments_and_strings(self):
        source = textwrap.dedent('''\
            object Manager {
                // var commented = 0
                val text = "var quoted = 0 { MutableStateFlow"
                /* internal var blocked = 0 */
            }
        ''')
        self.assertEqual((0, 0), count_state(source, "Manager"))

    def test_counts_non_private_mutable_holders_as_exposed_state(self):
        source = textwrap.dedent('''\
            object Manager {
                internal val _song = MutableStateFlow<String?>(null)
                val events: MutableSharedFlow<Int> = MutableSharedFlow()
                internal val jobs = ConcurrentHashMap<String, Int>()
                internal val wrapped =
                    AtomicReference(0)
                private val owned = MutableStateFlow(0)
                val song: StateFlow<String?> = _song
                const val TAG = "MutableStateFlow"
            }
        ''')
        self.assertEqual((0, 4), count_state(source, "Manager"))

    def test_counts_delegating_var_as_mutable(self):
        source = textwrap.dedent('''\
            object Manager {
                internal var index: Int
                    get() = store.index
                    set(value) { store.select(value) }
            }
        ''')
        self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_counts_class_body_after_constructor_default_lambdas(self):
        source = textwrap.dedent('''\
            class Manager private constructor(
                internal val provider: () -> Int = { 0 },
                var fromConstructor: Int = 0
            ) : Base {
                internal var counter = 0
                internal val jobs = ConcurrentHashMap<String, Int>()
            }
        ''')
        self.assertEqual((2, 1), count_state(source, "Manager"))

    def test_counts_primary_constructor_vars_but_not_supertype_arguments(self):
        source = textwrap.dedent('''\
            class Manager<T : Any>(
                private var a: Int,
                val b: Map<String, Int>,
                vararg names: String,
                @Volatile var c: Int = listOf(1, 2).size
            ) : Base(variable, var2)
        ''')
        self.assertEqual((2, 0), count_state(source, "Manager"))
        self.assertEqual((0, 0), count_state("class Manager : Base(var1) {\n}\n", "Manager"))

    def test_skips_constructor_parameters_of_nested_classes(self):
        source = textwrap.dedent('''\
            class Manager {
                val shared = 1
                class Nested(
                    private var secret: Int,
                    val jobs: MutableList<Int>
                )
            }
        ''')
        self.assertEqual((0, 0), count_state(source, "Manager"))

    def test_declaration_without_body_does_not_borrow_the_next_body(self):
        for source in ("class Manager(val x: Int)\nclass Other {\n    var y = 1\n}\n",
                       "class Manager(val x: Int)\n"):
            with self.subTest(source=source):
                self.assertEqual((0, 0), count_state(source, "Manager"))

    def test_type_parameters_may_wrap_before_the_body(self):
        source = textwrap.dedent('''\
            class Manager<
                T : () -> Unit
            > {
                var state = 1
            }
        ''')
        self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_header_may_wrap_before_the_body(self):
        source = textwrap.dedent('''\
            class Manager(
                val x: Int
            ) : Base(),
                Other
            {
                var y = 1
            }
        ''')
        self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_primary_constructor_may_start_on_the_next_line(self):
        cases = {
            "class Manager\nprivate constructor(val x: Int) {\n    var state = 1\n}\n": (1, 0),
            "class Manager\n    @Inject\n    internal constructor(var x: Int) {\n    var state = 1\n}\n": (2, 0),
            'class Manager @Suppress("x") constructor(var x: Int) {\n    var state = 1\n}\n': (2, 0),
            "class Manager\n(var x: Int) {\n    var state = 1\n}\n": (2, 0),
            "class Manager\n<T>(var x: T) {\n    var state = 1\n}\n": (2, 0),
        }
        for source, expected in cases.items():
            with self.subTest(source=source):
                self.assertEqual(expected, count_state(source, "Manager"))

    def test_delegation_may_wrap_before_the_body(self):
        for source in ("object Manager : Feature by\n    delegate {\n    var state = 1\n}\n",
                       "class Manager : Feature\n    by delegate {\n    var state = 1\n}\n"):
            with self.subTest(source=source):
                self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_type_constraints_may_wrap_after_where(self):
        source = "class Manager<T> where\n    T : Any {\n    var state = 1\n}\n"
        self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_constructor_annotation_arguments_may_nest(self):
        source = 'class Manager\n@Ann(Nested("x")) constructor(var ctor: Int) {\n    var state = 1\n}\n'
        self.assertEqual((2, 0), count_state(source, "Manager"))

    def test_nested_class_of_the_same_name_is_not_the_registered_declaration(self):
        source = "object Manager {\n}\nclass Other {\n    class Manager(var state: Int)\n}\n"
        self.assertEqual((0, 0), count_state(source, "Manager"))

    def test_constructor_vars_follow_nested_type_parameters(self):
        for source in ("class Manager<T : Comparable<T>>(var state: T) {\n}\n",
                       "class Manager<T : () -> Unit>(var state: T) {\n}\n"):
            with self.subTest(source=source):
                self.assertEqual((1, 0), count_state(source, "Manager"))

    def test_annotation_on_the_next_declaration_does_not_continue_the_header(self):
        source = "class Manager(val x: Int)\n@Keep class Other {\n    var y = 1\n}\n"
        self.assertEqual((0, 0), count_state(source, "Manager"))

    def test_rejects_missing_object(self):
        with self.assertRaises(ValueError):
            count_state("class Other {\n    var y = 1\n}\n", "Manager")


class CheckTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.write(MANAGER, "object Manager {\n    internal var state = 0\n}\n")
        self.write("app/src/main/java/moe/ouom/neriplayer/AppUse.kt",
                   "fun Manager.fromApp() = Unit\nval Manager.flag get() = true\n")
        self.write("modules/sample/src/main/java/moe/ouom/neriplayer/Ext.kt",
                   "internal fun <T> Manager.generic(value: T) = value\nfun ManagerPort.other() = Unit\n")
        self.write("modules/sample/src/test/java/moe/ouom/neriplayer/ExtTest.kt", "fun Manager.testOnly() = Unit\n")
        self.write("modules/sample/build/generated/Gen.kt", "fun Manager.generated() = Unit\n")
        self.configure(budget(mutableProperties=1, extensionFiles=2, extensionMembers=3, lines=3))

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def configure(self, values):
        self.write(CONFIG.as_posix(), json.dumps({"Manager": {"path": MANAGER, "budget": values}}))

    def test_measures_extensions_in_main_sources_only(self):
        errors, notices, measurements = check(self.root)
        self.assertEqual([], errors)
        self.assertEqual([], notices)
        current = measurements["Manager"]
        self.assertEqual((1, 2, 3, 3), (current.mutableProperties, current.extensionFiles,
                                        current.extensionMembers, current.lines))

    def test_growth_fails(self):
        self.write("modules/sample/src/main/java/moe/ouom/neriplayer/More.kt", "fun Manager.more() = Unit\n")
        errors, _, _ = check(self.root)
        self.assertEqual(["Manager.extensionFiles grew to 3, budget 2",
                          "Manager.extensionMembers grew to 4, budget 3"], errors)

    def test_shrink_is_a_notice_and_tighten_lowers_only_that_metric(self):
        self.write(MANAGER, "object Manager {\n    internal val state = 0\n}\n")
        errors, notices, _ = check(self.root, tighten=True)
        self.assertEqual([], errors)
        self.assertEqual(["Manager.mutableProperties shrank to 0, budget 1"], notices)
        written = json.loads((self.root / CONFIG).read_text(encoding="utf-8"))
        self.assertEqual(budget(extensionFiles=2, extensionMembers=3, lines=3), written["Manager"]["budget"])

    def test_tighten_never_raises_a_budget(self):
        self.configure(budget(extensionFiles=2, extensionMembers=3, lines=3))
        errors, _, _ = check(self.root, tighten=True)
        self.assertEqual(["Manager.mutableProperties grew to 1, budget 0"], errors)
        written = json.loads((self.root / CONFIG).read_text(encoding="utf-8"))
        self.assertEqual(0, written["Manager"]["budget"]["mutableProperties"])

    def test_rejects_incomplete_budget(self):
        for numbers in ({"lines": 3}, budget(lines=True)):
            with self.subTest(numbers):
                self.configure(numbers)
                with self.assertRaises(ValueError):
                    load_config(self.root)


if __name__ == "__main__":
    unittest.main()
