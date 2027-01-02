from contextlib import redirect_stdout
import importlib.util
import io
import json
from pathlib import Path
import re
import tempfile
import unittest
import zipfile

from PIL import Image


SCRIPT = Path(__file__).with_name("page_pictures.py")
spec = importlib.util.spec_from_file_location("page_pictures", SCRIPT)
page_pictures = importlib.util.module_from_spec(spec)
spec.loader.exec_module(page_pictures)


def artifact(number, branch="master", fork=False, expired=False, run=None):
    return {
        "id": number, "expired": expired, "created_at": f"2026-12-{number:02}T00:00:00Z",
        "workflow_run": {
            "id": run or number, "head_sha": f"{number:040}", "head_branch": branch,
            "repository_id": 1, "head_repository_id": 2 if fork else 1,
        },
    }


def archive(files):
    content = io.BytesIO()
    with zipfile.ZipFile(content, "w") as output:
        for name, data in files.items():
            output.writestr(name, data)
    return content.getvalue()


class PagePicturesTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.after = self.root / "after"
        self.after.mkdir()
        self.output = self.root / "report"
        self.summary = self.root / "summary.md"
        self.step_output = self.root / "output"

    def draw(self, **pages):
        for name, content in pages.items():
            (self.after / f"{name}.png").write_bytes(content)

    def run_main(self, artifacts=(), before=None, drawn=None, more=()):
        calls = []

        def api(path):
            calls.append(path)
            if path.endswith("/zip"):
                return archive(before)
            return json.dumps({"artifacts": list(artifacts)}).encode()

        environment = {
            "GITHUB_REPOSITORY": "owner/app", "DEFAULT_BRANCH": "master", "BASE_SHA": f"{4:040}",
            "GITHUB_STEP_SUMMARY": str(self.summary), "GITHUB_OUTPUT": str(self.step_output),
        }
        arguments = ["--after", str(self.after), "--output", str(self.output), *more]
        if drawn is not None:
            folder = self.root / "drawn"
            folder.mkdir()
            for name, content in drawn.items():
                (folder / name).write_bytes(content)
            arguments += ["--drawn-base", str(folder)]
        with redirect_stdout(io.StringIO()) as printed:
            code = page_pictures.main(arguments, environment, api)
        self.assertEqual(0, code)
        return calls, printed.getvalue()

    def test_lists_changed_new_and_missing_pages(self):
        self.draw(library=b"1", home=b"2", extra=b"3")
        self.run_main([artifact(4)], {"library.png": b"1", "home.png": b"0", "old.png": b"9"})
        summary = self.summary.read_text(encoding="utf-8")
        self.assertIn("**Changed:** `home`", summary)
        self.assertIn("**New:** `extra`", summary)
        self.assertIn("**Gone:** `old`", summary)
        report = (self.output / "page-pictures-changes.html").read_text(encoding="utf-8")
        self.assertIn("home (changed)", report)
        self.assertNotIn("library", report)

    def test_equal_pages_write_no_report(self):
        self.draw(home=b"1")
        self.run_main([artifact(4)], {"home.png": b"1"})
        self.assertIn("No drawn page looks different", self.summary.read_text(encoding="utf-8"))
        self.assertFalse(self.output.exists())

    def test_uses_the_newest_pictures_of_this_repositorys_default_branch(self):
        self.draw(home=b"1")
        listed = [artifact(5), artifact(7), artifact(8, branch="feature"), artifact(9, fork=True), artifact(10, expired=True)]
        calls, _ = self.run_main(listed, {"home.png": b"1"})
        self.assertEqual("repos/owner/app/actions/artifacts/7/zip", calls[-1])

    def test_prefers_the_pictures_of_the_commit_the_change_starts_from(self):
        self.draw(home=b"1")
        calls, _ = self.run_main([artifact(7), artifact(4)], {"home.png": b"1"})
        self.assertEqual("repos/owner/app/actions/artifacts/4/zip", calls[-1])
        self.assertIn("Compared with master at 000000000.", self.summary.read_text(encoding="utf-8"))

    def test_a_repeated_older_run_does_not_replace_newer_pictures(self):
        self.draw(home=b"1")
        calls, _ = self.run_main([artifact(5), artifact(9, run=3)], {"home.png": b"1"})
        self.assertEqual("repos/owner/app/actions/artifacts/5/zip", calls[-1])

    def test_nothing_to_compare_is_not_a_failure(self):
        _, printed = self.run_main()
        self.assertIn("drew no page pictures", printed)
        self.draw(home=b"1")
        _, printed = self.run_main([artifact(9, fork=True)])
        self.assertIn("has no page pictures yet", printed)
        self.assertFalse(self.summary.exists())

    def test_page_names_cannot_add_markup_to_the_report(self):
        found = page_pictures.differences({}, {"<script>": b"1"})
        self.assertNotIn("<script>", page_pictures.report(found, {}, {"<script>": b"1"}, ""))

    def test_a_difference_from_older_pictures_is_not_blamed_on_the_change(self):
        self.draw(home=b"2")
        self.run_main([artifact(3)], {"home.png": b"1"})
        self.assertEqual("draw_base=true\n", self.step_output.read_text(encoding="utf-8"))
        self.assertFalse(self.summary.exists())
        self.assertFalse(self.output.exists())

    def test_equal_older_pictures_do_not_hide_what_the_change_takes_back(self):
        self.draw(home=b"1")
        self.run_main([artifact(3)], {"home.png": b"1"})
        self.assertEqual("draw_base=true\n", self.step_output.read_text(encoding="utf-8"))
        self.assertFalse(self.summary.exists())

    def test_the_drawn_pictures_of_the_right_commit_decide(self):
        self.draw(home=b"2")
        calls, _ = self.run_main([artifact(3)], {"home.png": b"1"}, drawn={"home.png": b"2"})
        self.assertEqual([], calls)
        self.assertIn("No drawn page looks different", self.summary.read_text(encoding="utf-8"))

    def test_older_pictures_are_shown_with_a_warning_when_the_right_ones_could_not_be_drawn(self):
        self.draw(home=b"2")
        self.run_main([artifact(3)], {"home.png": b"1"}, drawn={})
        text = self.summary.read_text(encoding="utf-8")
        self.assertIn("may come from someone else", text)
        self.assertIn("**Changed:** `home`", text)
        self.assertFalse(self.step_output.exists())

    def test_hands_over_what_the_comment_shows(self):
        def picture(color):
            output = io.BytesIO()
            Image.new("RGB", (600, 400), color).save(output, "PNG")
            return output.getvalue()

        (self.root / "comment").mkdir()
        self.draw(home=picture("white"), fresh=picture("white"), same=picture("white"), close=picture("white"))
        before = {"home.png": picture("black"), "same.png": picture("white"), "close.png": picture("#fefefe"), "old.png": picture("red")}
        self.run_main([artifact(4)], before, more=["--comment", str(self.root / "comment")])
        result = json.loads((self.root / "comment" / "pages.json").read_text(encoding="utf-8"))
        self.assertEqual((f"{4:040}", True), (result["commit"], result["exact"]))
        self.assertEqual(
            [("home", "Changed"), ("fresh", "New"), ("old", "Gone")], [(page["name"], page["kind"]) for page in result["pages"]])
        self.assertEqual(["fresh.png", "home.png"], sorted(path.name for path in (self.root / "comment").glob("*.png")))

    def test_a_change_to_very_many_pages_hands_over_a_part_but_names_all(self):
        from page_picture_comment import MOST_PICTURES, read_result

        output = io.BytesIO()
        Image.new("RGB", (60, 40)).save(output, "PNG")
        self.draw(**{f"page{index}": output.getvalue() for index in range(MOST_PICTURES + 2)})
        self.run_main([artifact(4)], {}, more=["--comment", str(self.root / "comment")])
        handed = io.BytesIO()
        with zipfile.ZipFile(handed, "w") as content:
            for path in (self.root / "comment").iterdir():
                content.write(path, path.name)
        pages = read_result(handed.getvalue())[2]
        self.assertEqual(MOST_PICTURES + 2, len(pages))
        self.assertEqual(MOST_PICTURES, sum(picture is not None for _, _, picture in pages))

    def test_the_workflow_copies_every_script_it_needs(self):
        # The job checks out the older commit afterwards, so only these copies are left
        workflow = (SCRIPT.parents[1] / "workflows" / "android_ci.yml").read_text(encoding="utf-8")
        copied, = re.findall(r'cp \.github/scripts/(\S+) "\$RUNNER_TEMP"', workflow)
        names = {path.name for path in SCRIPT.parent.glob(copied)}
        self.assertLessEqual({"page_pictures.py", "page_picture_crops.py", "page_picture_comment.py"}, names)

    def test_only_tests_that_save_pages_run_for_the_older_commit(self):
        sources = self.root / "tests" / "ui"
        sources.mkdir(parents=True)
        (sources / "TabPicturesTest.kt").write_text(
            'class TabPolicyTest {\n}\n\nclass TabPicturesTest {\n    PagePictures.save("tab", view)\n}\n', encoding="utf-8")
        (sources / "PagePicturesTest.kt").write_text('class PagePicturesTest {\n    PagePictures.save("page", view)\n}\n', encoding="utf-8")
        (sources / "OtherTest.kt").write_text("class OtherTest {\n}\n", encoding="utf-8")
        with redirect_stdout(io.StringIO()) as printed:
            page_pictures.main(["--tests-in", str(self.root / "tests")], {})
        self.assertEqual("TabPicturesTest\n", printed.getvalue())


if __name__ == "__main__":
    unittest.main()
