import textwrap
import unittest

import code_metrics
from function_length import mask


def measured(source):
    return {function.name: function for function in code_metrics.functions(mask(textwrap.dedent(source)))}


def complexity(body):
    source = "fun sample() {\n" + textwrap.indent(textwrap.dedent(body), "    ") + "}\n"
    return measured(source)["sample"].complexity


class ComplexityTest(unittest.TestCase):
    def test_straight_code_costs_nothing(self):
        self.assertEqual(0, complexity("val a = 1\nprintln(a ?: 2)\n"))

    def test_every_decision_costs_one(self):
        self.assertEqual(4, complexity('''\
            if (a) run()
            for (item in items) run()
            while (busy) run()
            try { run() } catch (error: Exception) { report(error) }
        '''))

    def test_a_decision_inside_others_costs_one_more_for_each(self):
        self.assertEqual(1 + 2 + 3, complexity('''\
            if (a) {
                for (item in items) {
                    if (item.ready) run()
                }
            }
        '''))

    def test_else_branches_cost_one_however_deep_they_are(self):
        self.assertEqual(1 + 2 + 1 + 1, complexity('''\
            if (outer) {
                if (a) {
                    run()
                } else if (b) {
                    walk()
                } else {
                    stop()
                }
            }
        '''))

    def test_code_inside_an_else_if_is_still_nested(self):
        self.assertEqual(1 + 1 + 2, complexity('''\
            if (a) {
                run()
            } else if (b) {
                if (c) walk()
            }
        '''))

    def test_when_costs_one_whatever_its_branches(self):
        self.assertEqual(1, complexity('''\
            when (state) {
                Ready -> run()
                Busy -> wait()
                else -> stop()
            }
        '''))

    def test_a_do_while_loop_is_one_decision(self):
        self.assertEqual(1, complexity("do {\n    run()\n} while (busy)\n"))

    def test_a_run_of_one_operator_costs_one(self):
        self.assertEqual(1, complexity("return a == 1 && b == 2 && c == 3\n"))
        self.assertEqual(3, complexity("return a && b || c && d\n"))
        self.assertEqual(2, complexity("val first = a && b\nval second = c && d\n"))
        self.assertEqual(2, complexity("run(a && b, c && d)\n"))

    def test_comments_strings_and_names_do_not_count(self):
        self.assertEqual(0, complexity('''\
            // if (a) while (b)
            log("if (a) && ${other}")
            notifyIf(ready.whenDone)
        '''))

    def test_named_inner_functions_are_measured_on_their_own(self):
        found = measured('''\
            fun outer() {
                fun inner() {
                    if (a) run()
                }
                if (b) inner()
            }
        ''')
        self.assertEqual((1, 1), (found["outer"].complexity, found["inner"].complexity))

    def test_lambdas_belong_to_their_function(self):
        self.assertEqual(1, complexity("items.forEach { if (it.ready) run(it) }\n"))


class ParameterTest(unittest.TestCase):
    def test_counts_parameters_with_generics_lambdas_and_receivers(self):
        found = measured('''\
            fun Map<String, Int>.first(a: Map<String, Int>, b: (Int, Int) -> Unit = { x, y -> run(x, y) }) = Unit
            fun ((Int) -> Unit).second() = Unit
        ''')
        self.assertEqual((2, 0), (found["first"].parameters, found["second"].parameters))

    def test_constructors_of_data_carriers_do_not_count(self):
        source = mask(textwrap.dedent('''\
            data class Song(val id: Long, val name: String)
            enum class Kind(val key: String) { A("a") }
            internal class Owner<T : Any> @Inject internal constructor(
                private val store: Store,
                private val scope: () -> T,
            ) : Base(store)
            class Empty
            class Plain : Base(1, 2, 3)
        '''))
        self.assertEqual([("Owner", 3, 2)], code_metrics.constructors(source))


class RiskTest(unittest.TestCase):
    def test_counts_each_kind_once(self):
        found = code_metrics.risks(mask(textwrap.dedent('''\
            @file:Suppress("unused")
            private var shared = 0
            lateinit var late: Store
            class Owner {
                private var own = 0
                fun load() {
                    val value = map["!!"]!!
                    try { run() } catch (_: Exception) {}
                    try { run() } catch (_: Exception) { log() }
                    runBlocking { Thread.sleep(1) }
                    GlobalScope.launch { }
                }
            }
        ''')))
        self.assertEqual({"forcedNonNull": 1, "silentCatch": 1, "suppressedWarning": 1, "globalVariable": 2,
                          "blockedThread": 2, "unscopedCoroutine": 1}, found)

    def test_a_catch_that_explains_itself_only_in_a_comment_is_still_silent(self):
        self.assertEqual(1, code_metrics.risks(mask("try { run() } catch (_: Exception) { /* fine */ }"))["silentCatch"])


class CopyTest(unittest.TestCase):
    BLOCK = "".join(f"    step{index}(value)\n" for index in range(4))

    def copied(self, window=4, **sources):
        return code_metrics.copied({name: code_metrics.code(mask(text)) for name, text in sources.items()}, window)

    def test_finds_equal_blocks_whatever_their_spacing_and_comments(self):
        first = "fun a() {\n" + self.BLOCK + "}\n"
        second = "fun b() {\n\n" + self.BLOCK.replace("    ", "  ").replace("step2", "// note\n  step2") + "}\n"
        self.assertEqual({"one": {2, 3, 4, 5}, "two": {3, 4, 6, 7}}, self.copied(one=first, two=second))

    def test_finds_a_block_repeated_in_the_same_file(self):
        self.assertEqual({"one": set(range(1, 9))}, self.copied(one=self.BLOCK * 2))

    def test_short_repeats_imports_and_brackets_do_not_count(self):
        self.assertEqual({}, self.copied(window=5, one=self.BLOCK, two=self.BLOCK))
        same = "package a\nimport b.C\nimport b.D\nimport b.E\n}\n)\n}\n)\n"
        self.assertEqual({}, self.copied(one=same, two=same))


if __name__ == "__main__":
    unittest.main()
