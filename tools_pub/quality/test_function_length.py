import json
from pathlib import Path
import subprocess
import sys
import tempfile
import textwrap
import unittest

from function_length import TEMPLATE_EDGE, check, functions, mask


SCRIPT = Path(__file__).with_name("function_length.py")


def body(lines):
    return "\n".join(f"    val v{index} = {index}" for index in range(lines))


def lengths(source):
    return {function.key: function.lines for function in functions(textwrap.dedent(source))}


class MaskTest(unittest.TestCase):
    def test_hides_braces_inside_strings_templates_characters_and_comments(self):
        source = textwrap.dedent('''\
            val a = "{${map["}"]}"
            val b = """ { ${"}"} """
            val c = '{'
            // }
            /* { /* } */ { */
            val d = `name {`
        ''')
        masked = mask(source)
        self.assertNotIn("{", masked)
        self.assertNotIn("}", masked)
        self.assertEqual(source.count("\n"), masked.count("\n"))

    def test_can_keep_template_code_while_hiding_string_contents(self):
        source = 'val a = "x${f("y")}z" // ${g()}\nval b = """ ${h { it }} """\n'
        comment = " " * len(" // ${g()}")
        self.assertEqual(f'val a = "___________"{comment}\nval b = """_____________"""\n', mask(source))
        edge = TEMPLATE_EDGE
        self.assertEqual(f'val a = "_{edge * 2}f("_"){edge}_"{comment}\nval b = """_{edge * 2}h {{ it }}{edge}_"""\n',
                         mask(source, keep_template_code=True))

    def test_can_treat_template_syntax_as_plain_string_text(self):
        source = 'String a = "${"; f(); String b = "x}";\n'
        self.assertEqual('String a = "__"; f(); String b = "__";\n', mask(source, templates=False))

    def test_keeps_code_after_raw_string_with_trailing_quotes(self):
        masked = mask('val a = """x""""\nfun f() {}\n')
        self.assertIn("fun f() {}", masked)


class FunctionParserTest(unittest.TestCase):
    def test_counts_signature_and_body_without_blank_or_comment_lines(self):
        found = lengths('''\
            fun f(
                a: Int,
            ) {
                // comment

                val b = """
                text
                """
            }
        ''')
        self.assertEqual({"f(Int)": 7}, found)

    def test_expression_body_ends_with_its_last_continued_line(self):
        found = lengths('''\
            fun f(a: Int) = listOf(a)
                .map { it + 1 }
                .filter { it > 0 }

            fun g() = if (true) 1
            else 2
            val after = 1
        ''')
        self.assertEqual({"f(Int)": 3, "g()": 2}, found)

    def test_expression_body_continues_after_condition_on_its_own_line(self):
        found = lengths('''\
            fun f(flag: Boolean) =
                if (flag)
                    listOf(
                        1,
                        2,
                    )
                else emptyList()
            val after = 1

            fun g(a: Boolean) = if (a) listOf(1) else listOf(2)
            val alsoAfter = 2

            fun h(a: Boolean, b: Boolean) =
                if (if (a) b else false)
                    1
                else 2
            val last = 3
        ''')
        self.assertEqual({"f(Boolean)": 7, "g(Boolean)": 1, "h(Boolean,Boolean)": 4}, found)

    def test_skips_declarations_without_bodies_and_anonymous_functions(self):
        found = lengths('''\
            interface Port {
                fun read(): Int
                suspend fun write(value: Int)
            }
            fun interface Callback { fun call() }
            val anonymous = fun(x: Int): Int { return x }
        ''')
        self.assertEqual({}, found)

    def test_keys_include_scopes_receivers_and_parameter_types(self):
        found = lengths('''\
            class Outer {
                companion object {
                    fun make(name: String = "{"): Outer { return Outer() }
                }
                fun run(block: @Composable () -> Unit, vararg ids: Long) {
                    fun local() {}
                }
                fun run(count: Int) {}
            }
            fun <T : Comparable<T>> List<T>.top(limit: Int): T { return first() }
            val listener = object : Runnable {
                override fun run() {}
            }
        ''')
        self.assertEqual({
            "Outer.Companion.make(String)", "Outer.run(()->Unit,Long)",
            "Outer.run.local()", "Outer.run(Int)", "List<T>.top(Int)", "<anonymous>.run()",
        }, set(found))

    def test_spaces_around_type_arguments_do_not_change_the_key(self):
        for source in ("fun f(a: Map<String, Int> = emptyMap(), b: Long) = Unit\n",
                       "fun f(a: Map <String, Int> = emptyMap(), b: Long) = Unit\n",
                       "fun f(a: Map <String, Int>, b: Long = if (c < 1) 2 else 3) = Unit\n"):
            self.assertEqual({"f(Map<String,Int>,Long)"}, set(lengths(source)))

    def test_disambiguates_identical_signatures_by_order(self):
        found = lengths('''\
            val a = object { fun run() {} }
            val b = object { fun run() {} }
        ''')
        self.assertEqual({"<anonymous>.run()", "<anonymous>.run()#2"}, set(found))

    def test_detects_composable_annotations_across_lines(self):
        records = functions(textwrap.dedent('''\
            val slot: @Composable () -> Unit = {}
            fun Plain() {}

            @Composable
            @OptIn(
                ExperimentalApi::class
            )
            internal fun Screen() {}
        '''))
        self.assertEqual({"Plain()": False, "Screen()": True},
                         {record.key: record.composable for record in records})


class RatchetTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        (self.root / "gradle").mkdir()
        (self.root / "gradle/owned-modules.txt").write_text(":feature\n")
        (self.root / "config/quality").mkdir(parents=True)
        self.config({"default": 5, "composable": 8})
        self.source = self.root / "modules/feature/src/main/java/demo/Feature.kt"
        self.source.parent.mkdir(parents=True)
        self.app = self.root / "app/src/main/java/demo/Screen.kt"
        self.app.parent.mkdir(parents=True)
        self.app.write_text("package demo\n")
        self.baseline_file = self.root / "config/quality/function-length-baseline/feature.json"
        self.relative = "modules/feature/src/main/java/demo/Feature.kt"

    def config(self, limits, exempt=()):
        (self.root / "config/quality/function-length.json").write_text(
            json.dumps({"limits": limits, "exempt": list(exempt)})
        )

    def write(self, lines, name="long"):
        self.source.write_text(f"package demo\nfun {name}() {{\n{body(lines)}\n}}\n")

    def baseline(self, entries):
        self.baseline_file.parent.mkdir(parents=True, exist_ok=True)
        self.baseline_file.write_text(json.dumps({self.relative: entries}))

    def test_new_function_over_limit_fails(self):
        self.write(6)
        errors, _ = check(self.root)
        self.assertEqual(1, len(errors))
        self.assertIn("long() has 8 code lines, limit 5", errors[0])

    def test_composable_functions_use_their_own_limit(self):
        self.app.write_text(f"package demo\n@Composable\nfun Screen() {{\n{body(6)}\n}}\n")
        self.assertEqual(([], []), check(self.root))
        self.app.write_text(f"package demo\n@Composable\nfun Screen() {{\n{body(7)}\n}}\n")
        self.assertIn("limit 8", check(self.root)[0][0])

    def test_baselined_function_cannot_grow(self):
        self.write(6)
        self.baseline({"long()": 8})
        self.assertEqual(([], []), check(self.root))
        self.write(7)
        errors, _ = check(self.root)
        self.assertIn("long() grew to 9 code lines, baseline 8", errors[0])

    def test_update_only_tightens_and_never_adds_entries(self):
        self.source.write_text(
            f"package demo\nfun long() {{\n{body(6)}\n}}\nfun fresh() {{\n{body(9)}\n}}\n"
        )
        self.baseline({"long()": 20, "gone()": 30})
        errors, notices = check(self.root, update=True)
        self.assertEqual(1, len(errors))
        self.assertIn("fresh()", errors[0])
        self.assertEqual(2, len(notices))
        self.assertEqual({self.relative: {"long()": 8}}, json.loads(self.baseline_file.read_text()))

    def test_update_drops_entries_that_fit_the_limit(self):
        self.write(2)
        self.baseline({"long()": 20})
        self.assertEqual([], check(self.root, update=True)[0])
        self.assertEqual({}, json.loads(self.baseline_file.read_text()))

    def test_exempt_rules_need_reason_and_can_target_functions(self):
        self.write(9, name="schema")
        self.config({"default": 5, "composable": 8},
                    [{"path": "modules/feature/**", "functions": ["schema(*"], "reason": "settings schema"}])
        self.assertEqual(([], []), check(self.root))
        for limits in ({"default": True, "composable": 8}, {"default": 5, "composable": True}):
            self.config(limits)
            with self.subTest(limits), self.assertRaisesRegex(ValueError, "positive integers"):
                check(self.root)
        self.config({"default": 5, "composable": 8}, [{"path": "modules/feature/**"}])
        with self.assertRaises(ValueError):
            check(self.root)

    def test_command_reports_failures_and_invalid_inputs(self):
        self.write(6)
        result = subprocess.run([sys.executable, str(SCRIPT), "--root", str(self.root)],
                                text=True, capture_output=True)
        self.assertEqual(1, result.returncode, result.stdout)
        self.assertIn("baseline entries may only shrink", result.stderr)
        self.config({"default": 0, "composable": 8})
        result = subprocess.run([sys.executable, str(SCRIPT), "--root", str(self.root)],
                                text=True, capture_output=True)
        self.assertEqual(2, result.returncode, result.stdout)


if __name__ == "__main__":
    unittest.main()
