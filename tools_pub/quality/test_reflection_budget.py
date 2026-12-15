import json
from pathlib import Path
import tempfile
import textwrap
import unittest

from reflection_budget import CONFIG, check, count_lookups, load_config, measure


class CountLookupsTest(unittest.TestCase):
    def test_counts_java_and_kotlin_lookups_of_declared_members(self):
        source = textwrap.dedent('''\
            val field = Holder::class.java.getDeclaredField("instance")
            val method = Holder::class.java.getDeclaredMethod("reset", Int::class.java)
            val constructor = Holder::class.java.getDeclaredConstructor()
            val fields = Holder::class.java.declaredFields
            val all = Holder::class.java.getDeclaredMethods()
            val properties = Holder::class.declaredMemberProperties
        ''')
        self.assertEqual(6, count_lookups(source))

    def test_ignores_comments_strings_and_public_lookups(self):
        source = textwrap.dedent('''\
            // getDeclaredField("commented")
            /* Holder::class.java.declaredFields */
            val text = "getDeclaredMethod(\\"quoted\\")"
            val public = Holder::class.java.getField("PUBLIC")
            val method = Holder::class.java.getMethod("run")
        ''')
        self.assertEqual(0, count_lookups(source))

    def test_counts_lookups_inside_string_templates_but_not_template_text(self):
        source = textwrap.dedent('''\
            val message = "${Holder::class.java.getDeclaredField("instance")}"
            val raw = """value ${Holder::class.java.declaredFields.size} getDeclaredMethod( """
            val quoted = "${"getDeclaredConstructor("}"
        ''')
        self.assertEqual(2, count_lookups(source))

    def test_multi_dollar_strings_interpolate_only_with_enough_dollars(self):
        # $$"..." 里单个 ${ 是普通文本，只有 $${ 才是模板
        self.assertEqual(0, count_lookups('val a = $$"""${getDeclaredFields()}"""\n'))
        self.assertEqual(1, count_lookups('val a = $$"""${getDeclaredFields()} $${getDeclaredFields()}"""\n'))
        self.assertEqual(1, count_lookups('val a = $$"$$${getDeclaredFields()}"\n'))
        self.assertEqual(1, count_lookups('val a = $$"${x}" + getDeclaredFields()\n'))

    def test_counts_lookups_that_touch_template_delimiters(self):
        source = textwrap.dedent('''\
            val a = "${getDeclaredFields()}"
            val b = "x${String::class.java.declaredFields}y"
        ''')
        self.assertEqual(2, count_lookups(source))

    def test_java_strings_have_no_templates(self):
        source = 'String message = "${Holder.class.getDeclaredFields()}";\n'
        self.assertEqual(0, count_lookups(source, kotlin=False))
        self.assertEqual(1, count_lookups(source))

    def test_java_template_text_does_not_hide_later_lookups(self):
        source = 'String open = "${"; Field f = Holder.class.getDeclaredField("x"); String close = "}";\n'
        self.assertEqual(1, count_lookups(source, kotlin=False))


class BudgetTest(unittest.TestCase):
    def setUp(self):
        self.directory = tempfile.TemporaryDirectory()
        self.root = Path(self.directory.name)

    def tearDown(self):
        self.directory.cleanup()

    def write(self, relative, text):
        path = self.root / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text, encoding="utf-8")

    def write_config(self, config):
        self.write(CONFIG, json.dumps(config))

    def lookups(self, count):
        return "".join(f'Holder::class.java.getDeclaredField("f{index}")\n' for index in range(count))

    def test_groups_test_source_sets_by_module_and_skips_main_and_build_outputs(self):
        self.write("app/src/test/java/AppTest.kt", self.lookups(2))
        self.write("app/src/androidTest/java/AppDeviceTest.kt", self.lookups(1))
        self.write("modules/download/runtime/src/test/java/DownloadTest.java", self.lookups(3))
        self.write("modules/local/src/testFixtures/java/Fixture.kt", self.lookups(1))
        self.write("modules/local/src/main/java/Production.kt", self.lookups(5))
        self.write("modules/local/build/generated/src/test/java/Generated.kt", self.lookups(5))
        self.assertEqual({"app": 3, "modules/download/runtime": 3, "modules/local": 1}, measure(self.root))

    def test_reads_string_templates_only_in_kotlin_files(self):
        self.write("app/src/test/java/Kotlin.kt", 'val m = "${Holder::class.java.getDeclaredField("f")}"\n')
        self.write("app/src/test/java/Plain.java", 'String m = "${Holder.class.getDeclaredFields()}";\n')
        self.assertEqual({"app": 1}, measure(self.root))

    def test_fails_only_when_a_module_exceeds_its_budget(self):
        self.write_config({"app": 2, "modules/local": 1})
        self.write("app/src/test/java/AppTest.kt", self.lookups(2))
        self.write("modules/local/src/test/java/LocalTest.kt", self.lookups(2))
        errors, notices, _ = check(self.root)
        self.assertEqual(["modules/local: 2 reflective lookups in tests, budget 1"], errors)
        self.assertEqual([], notices)

    def test_unlisted_module_has_no_budget(self):
        self.write_config({})
        self.write("modules/sync/src/test/java/SyncTest.kt", self.lookups(1))
        errors, _, _ = check(self.root)
        self.assertEqual(["modules/sync: 1 reflective lookups in tests, budget 0"], errors)

    def test_tighten_lowers_budgets_and_drops_modules_without_reflection(self):
        self.write_config({"app": 5, "modules/local": 2, "modules/sync": 1})
        self.write("app/src/test/java/AppTest.kt", self.lookups(3))
        self.write("modules/local/src/test/java/LocalTest.kt", self.lookups(2))
        errors, notices, _ = check(self.root, tighten=True)
        self.assertEqual([], errors)
        self.assertEqual(2, len(notices))
        self.assertEqual({"app": 3, "modules/local": 2}, load_config(self.root))

    def test_tighten_never_raises_a_budget(self):
        self.write_config({"app": 1})
        self.write("app/src/test/java/AppTest.kt", self.lookups(2))
        errors, _, _ = check(self.root, tighten=True)
        self.assertEqual(["app: 2 reflective lookups in tests, budget 1"], errors)
        self.assertEqual({"app": 1}, load_config(self.root))

    def test_rejects_invalid_budgets(self):
        for config in ([], {"app": -1}, {"app": "3"}, {"app": True}):
            with self.subTest(config=config):
                self.write_config(config)
                with self.assertRaises(ValueError):
                    load_config(self.root)


if __name__ == "__main__":
    unittest.main()
