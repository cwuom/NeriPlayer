import textwrap
import unittest

import code_metrics
from function_length import mask


def measured(source):
    return {function.name: function for function in code_metrics.functions(masked(source))}


def masked(source):
    return mask(textwrap.dedent(source), keep_template_code=True)


def parameters(source):
    return {name: count for name, _, count in code_metrics.parameter_lists(masked(source))}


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

    def test_a_do_while_loop_without_braces_is_one_decision_too(self):
        self.assertEqual(1, complexity("do tick() while (busy)\n"))
        self.assertEqual(1, complexity("do while (busy)\n"))
        self.assertEqual(2, complexity("do do tick() while (busy) while (open)\n"))
        self.assertEqual(2, complexity("do items.forEach { while (it.busy) wait() } while (open)\n"))
        self.assertEqual(2, complexity("do tick() while (busy)\nwhile (open) wait()\n"))
        self.assertEqual(1 + 1 + 1 + 2, complexity(
            "do for (x in all) while (x.busy) {\n    if (open) tick()\n} while (busy)\n"))

    def test_a_run_of_one_operator_costs_one(self):
        self.assertEqual(1, complexity("return a == 1 && b == 2 && c == 3\n"))
        self.assertEqual(3, complexity("return a && b || c && d\n"))
        self.assertEqual(2, complexity("val first = a && b\nval second = c && d\n"))
        self.assertEqual(2, complexity("run(a && b, c && d)\n"))
        self.assertEqual(1, complexity("return a &&\n    b(\n        1\n    )\n    && c\n"))

    def test_a_call_inside_a_run_does_not_split_it(self):
        self.assertEqual(1, complexity("return a && same(b, name = c) && list.any { it == d } && e\n"))
        self.assertEqual(1, complexity("return a && b\n    .isEmpty() && c\n"))
        self.assertEqual(3, complexity("if (a && b) check(c && d)\n"))
        self.assertEqual(4, complexity("return if (a && b) c else run { d && e }\n"))
        self.assertEqual(4, complexity("if (a && b) { run() }\nif (c && d) run()\n"))

    def test_logical_operators_of_separate_expressions_cost_one_each(self):
        self.assertEqual(3, complexity("check(a || b)\ncheck(c || d)\ncheck(e || f)\n"))
        self.assertEqual(3, complexity("return when (kind) {\n    1 -> a || b\n    else -> c || d\n}\n"))

    def test_comments_strings_and_names_do_not_count(self):
        self.assertEqual(0, complexity('''\
            // if (a) while (b)
            log("if (a) && ${other}")
            notifyIf(ready.whenDone)
        '''))
        self.assertEqual(2, complexity('log("if ${if (a) 1 else 2}")\n'), "code in a template runs like any other")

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
        self.assertEqual((6, 3), (found["outer"].lines, found["outer"].ownLines))
        self.assertEqual((3, 3), (found["inner"].lines, found["inner"].ownLines))

    def test_lambdas_belong_to_their_function(self):
        self.assertEqual(1, complexity("items.forEach { if (it.ready) run(it) }\n"))


class ParameterTest(unittest.TestCase):
    def test_counts_parameters_with_generics_lambdas_and_receivers(self):
        found = parameters('''\
            fun Map<String, Int>.first(a: Map<String, Int>, b: (Int, Int) -> Unit = { x, y -> run(x, y) }) = Unit
            fun ((Int) -> Unit).second() = Unit
        ''')
        self.assertEqual({"first": 2, "second": 0}, found)

    def test_a_comparison_in_a_default_value_does_not_hide_the_parameters_after_it(self):
        self.assertEqual({"show": 4}, parameters("fun show(a: Int, b: Boolean = a > 0, c: Boolean = a < 0, d: List<Int>) = Unit\n"))

    def test_a_comparison_without_spaces_hides_nothing_either(self):
        self.assertEqual({"f": 3}, parameters("fun f(a: Boolean = b<0, c: Boolean = d<=1, e: Map<Int, List<Int>>) = 0\n"))
        self.assertEqual({"f": 4}, parameters("fun f(a: Boolean = b<c, d: Boolean = e<-1, g: List<Int> = h, i: Boolean = b<c && c>e) = 0\n"))

    def test_a_space_before_type_arguments_does_not_split_them(self):
        self.assertEqual({"f": 1}, parameters("fun f(a: Map <String, Int>) = 0\n"))
        self.assertEqual({"f": 3}, parameters("fun f(a: Map <String, Int> = emptyMap(), b: Boolean = c < d, e: Map <Int, Int>) = 0\n"))
        self.assertEqual({"f": 3}, parameters("fun f(a: Any = emptyMap <Int, Int>(), b: Boolean = a is Map <*, *>, c: Int) = 0\n"))
        self.assertEqual({"f": 2}, parameters("fun f(a: Map<T & Any, (Int) -> Unit>, b: Int) = 0\n"))

    def test_annotated_type_arguments_are_not_split(self):
        self.assertEqual({"f": 2}, parameters("fun f(a: Map<@Tag(n = 1) String, Int> = emptyMap(), b: Long) = Unit\n"))
        self.assertEqual({"f": 2}, parameters("fun f(a: Map<@Tag(g(1, 2), n = 1 > 0) A, @B C>, b: Boolean = c < d) = 0\n"))

    def test_functions_without_a_body_and_secondary_constructors_count(self):
        source = masked('''\
            interface Dao {
                fun find(id: Long, name: String, limit: Int): Int
            }
            class Store internal constructor(private val dao: Dao) {
                constructor(dao: Dao, name: String) : this(dao)
            }
        ''')
        self.assertEqual([("find", 2, 3)], code_metrics.parameter_lists(source))
        self.assertEqual([("Store", 4, 1), ("constructor", 5, 2)], code_metrics.constructors(source))

    def test_constructors_of_data_carriers_do_not_count(self):
        source = masked('''\
            data class Song(val id: Long, val name: String)
            enum class Kind(val key: String) { A("a") }
            internal class Owner<T : Any> @Inject internal constructor(
                private val store: Store,
                private val scope: () -> T,
            ) : Base(store)
            class Empty
            class Plain : Base(1, 2, 3)
        ''')
        self.assertEqual([("Owner", 3, 2)], code_metrics.constructors(source))

    def test_a_space_after_the_class_name_hides_no_constructor(self):
        source = masked("class One <T>(val a: T, val b: Int)\nclass Two\n<T>\n(val a: T)\nclass Three\nclass Four (val a: Int)\n")
        self.assertEqual([("One", 1, 2), ("Two", 2, 1), ("Four", 6, 1)], code_metrics.constructors(source))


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

    def test_imports_and_return_labels_are_not_calls(self):
        found = code_metrics.risks(masked('''\
            import kotlinx.coroutines.GlobalScope
            import kotlinx.coroutines.runBlocking
            fun load() = runBlocking {
                if (done) return@runBlocking 1
                runBlocking(IO) { 2 }
            }
            fun more() = runBlocking<Int> { launch(GlobalScope) }
        '''))
        self.assertEqual((3, 1), (found["blockedThread"], found["unscopedCoroutine"]))

    def test_a_catch_that_explains_itself_only_in_a_comment_is_still_silent(self):
        self.assertEqual(1, code_metrics.risks(mask("try { run() } catch (_: Exception) { /* fine */ }"))["silentCatch"])


class CopyTest(unittest.TestCase):
    BLOCK = "".join(f"    step{index}(value)\n" for index in range(4))

    def copied(self, window=4, **sources):
        code = {name: code_metrics.code(mask(text, keep_template_code=True), text) for name, text in sources.items()}
        return code_metrics.copied(code, window)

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

    def test_tables_with_different_contents_are_not_copies(self):
        first = "".join(f"    'a' to '{letter}',\n" for letter in "bcde")
        self.assertEqual({}, self.copied(one=first, two=first.replace("'a'", "'z'")))
        self.assertEqual({"one": {1, 2, 3, 4}, "two": {1, 2, 3, 4}}, self.copied(one=first, two=first))

    def test_only_spaces_outside_strings_are_ignored(self):
        first = "".join(f'    put({index}, "a b", \' \')\n' for index in range(4))
        self.assertEqual({}, self.copied(one=first, two=first.replace("a b", "ab")))
        self.assertEqual({}, self.copied(one=first, two=first.replace("a b", "a  b")))
        self.assertEqual({"one": {1, 2, 3, 4}, "two": {1, 2, 3, 4}}, self.copied(one=first, two=first.replace(", ", ",")))

    def test_a_template_is_not_a_copy_of_the_text_it_contains(self):
        first = "".join(f'    log("value {index} ${{name}}")\n' for index in range(4))
        for other in ("name", "$name", "{name}", "${name", "$ {name}"):
            with self.subTest(other=other):
                self.assertEqual({}, self.copied(one=first, two=first.replace("${name}", other)))
        self.assertEqual({"one": {1, 2, 3, 4}, "two": {1, 2, 3, 4}},
                         self.copied(one=first, two=first.replace("${name}", "${ name /* ${x} */ }")))

    def test_a_string_of_punctuation_says_something_too(self):
        first = '"a",\n"b",\n", ",\n"c",\n"d",\n'
        self.assertEqual({}, self.copied(one=first, two=first.replace('", "', '","')))


if __name__ == "__main__":
    unittest.main()
