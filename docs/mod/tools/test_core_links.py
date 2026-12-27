import subprocess
import tempfile
import unittest
from pathlib import Path

import core_links


class CoreLinksTest(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.docs, self.core = Path(folder.name, "docs"), Path(folder.name, "core")
        self.docs.mkdir()
        self.core.mkdir()
        self.run_git("init", "-q")
        self.first = self.commit("mod/examples/hello.js", "one")

    def run_git(self, *arguments):
        command = ["git", "-C", str(self.core), "-c", "user.name=test", "-c", "user.email=test@example.invalid",
                   "-c", "commit.gpgsign=false", *arguments]
        return subprocess.run(command, check=True, capture_output=True, text=True).stdout.strip()

    def commit(self, path, text):
        file = self.core / path
        file.parent.mkdir(parents=True, exist_ok=True)
        file.write_text(text, encoding="utf-8")
        self.run_git("add", ".")
        self.run_git("commit", "-q", "-m", "change")
        return self.run_git("rev-parse", "HEAD")

    def link(self, revision, path="mod/examples/hello.js"):
        text = f"[a](https://github.com/cwuom/NeriPlayer-Core/blob/{revision}/{path}#L1)\r\n"
        (self.docs / "README.md").write_bytes(text.encode())

    def problems(self):
        return core_links.check(self.docs, self.core)

    def test_the_documents_link_to_what_the_app_is_tested_with(self):
        # 一个链接都没扫到时下面的检查也会通过，等于没有检查
        self.assertRegex((core_links.DOCS / "README.md").read_bytes(), core_links.LINK)
        self.assertEqual([], core_links.check())

    def test_a_link_stays_valid_while_its_file_does_not_change(self):
        self.link(self.first)
        self.commit("native/engine.cpp", "unrelated")
        self.assertEqual([], self.problems())

    def test_a_changed_file_needs_a_new_link(self):
        self.link(self.first)
        second = self.commit("mod/examples/hello.js", "two")
        self.assertIn("differs", self.problems()[0])
        core_links.write(self.docs, self.core)
        self.assertEqual([], self.problems())
        self.assertTrue((self.docs / "README.md").read_bytes().endswith(f"{second}/mod/examples/hello.js#L1)\r\n".encode()))

    def test_a_link_in_angle_brackets_is_read_without_the_bracket(self):
        url = f"https://github.com/cwuom/NeriPlayer-Core/blob/{self.first}/mod/examples/hello.js"
        (self.docs / "README.md").write_text(f"<{url}>\n", encoding="utf-8")
        self.assertEqual([], self.problems())

    def test_nothing_is_written_without_a_commit(self):
        self.link(self.first)
        before = (self.docs / "README.md").read_bytes()
        self.run_git("symbolic-ref", "HEAD", "refs/heads/empty")
        with self.assertRaises(SystemExit):
            core_links.write(self.docs, self.core)
        self.assertEqual(before, (self.docs / "README.md").read_bytes())

    def test_branches_unknown_commits_and_missing_files_are_reported(self):
        for revision, path, reason in (
            ("main", "mod/examples/hello.js", "not tied"),
            ("0" * 40, "mod/examples/hello.js", "does not contain"),
            (self.first, "mod/examples/gone.js", "does not exist"),
        ):
            with self.subTest(reason):
                self.link(revision, path)
                self.assertIn(reason, self.problems()[0])


if __name__ == "__main__":
    unittest.main()
