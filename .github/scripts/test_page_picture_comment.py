from contextlib import redirect_stdout
import io
import json
import unittest
import zipfile

import page_picture_comment as comment


BASE, HEAD = "a" * 40, "b" * 40
PICTURE = comment.PNG + b"picture"


def archive(pages, files, commit=BASE, exact=True):
    content = io.BytesIO()
    with zipfile.ZipFile(content, "w") as output:
        output.writestr("pages.json", json.dumps({"commit": commit, "exact": exact, "pages": pages}))
        for name, data in files.items():
            output.writestr(name, data)
    return content.getvalue()


def page(name, kind="Changed"):
    return {"name": name, "kind": kind}


class GitHub:
    """Answers like GitHub and remembers what was written."""

    def __init__(self, content, pulls=((7, HEAD),), comments=(), refs=(), artifacts=None):
        self.content, self.pulls, self.comments, self.refs = content, pulls, list(comments), refs
        self.artifacts = [{"id": 3, "expired": False, "size_in_bytes": 1000}] if artifacts is None else artifacts
        self.writes, self.reads = [], []

    def __call__(self, path, method="GET", data=None):
        if method != "GET":
            self.writes.append((method, path.removeprefix("repos/owner/app/"), data))
            return json.dumps({"sha": f"{path.rsplit('/', 1)[1]}-sha"}).encode()
        self.reads.append(path)
        if path.endswith("/zip"):
            return self.content
        if "/artifacts?" in path:
            return json.dumps({"artifacts": self.artifacts}).encode()
        if "/pulls?" in path:
            return json.dumps([{"number": number, "head": {"sha": sha}} for number, sha in self.pulls]).encode()
        if "/comments?" in path:
            start = (int(path.rsplit("=", 1)[1]) - 1) * 100
            return json.dumps(self.comments[start:start + 100]).encode()
        if "/matching-refs/" in path:
            return json.dumps([{"ref": ref} for ref in self.refs]).encode()
        raise AssertionError(path)


def said(number, login=comment.BOT, body=comment.MARKER):
    return {"id": number, "user": {"login": login}, "body": body}


class PagePictureCommentTest(unittest.TestCase):
    def run_main(self, github, code=0):
        environment = {
            "GITHUB_REPOSITORY": "owner/app", "RUN_ID": "5", "HEAD_SHA": HEAD,
            "HEAD_OWNER": "someone", "HEAD_BRANCH": "fix/a&b",
        }
        with redirect_stdout(io.StringIO()):
            self.assertEqual(code, comment.main(environment, github))
        return github.writes

    def test_writes_a_comment_with_the_stored_pictures(self):
        github = GitHub(archive([page("home"), page("old", "Gone")], {"home.png": PICTURE}))
        writes = self.run_main(github)
        self.assertIn(("POST", "git/refs", {"ref": "refs/page-pictures/7", "sha": "commits-sha"}), writes)
        method, path, data = writes[-1]
        self.assertEqual(("POST", "issues/7/comments"), (method, path))
        self.assertTrue(data["body"].startswith(comment.MARKER))
        self.assertIn("https://raw.githubusercontent.com/owner/app/commits-sha/home.png", data["body"])
        self.assertIn("变化 1 张，不再有 1 张", data["body"])
        self.assertIn("`old`", data["body"])
        self.assertTrue(any("head=someone%3Afix%2Fa%26b" in path for path in github.reads))

    def test_a_later_run_replaces_the_comment_and_the_pictures(self):
        github = GitHub(
            archive([page("home")], {"home.png": PICTURE}), refs=["refs/page-pictures/77", "refs/page-pictures/7"],
            comments=[said(number, "someone") for number in range(100)] + [said(500)],
        )
        writes = self.run_main(github)
        self.assertIn(("PATCH", "git/refs/page-pictures/7", {"sha": "commits-sha", "force": True}), writes)
        self.assertEqual(("PATCH", "issues/comments/500"), writes[-1][:2])

    def test_a_longer_number_is_not_taken_for_this_pull_request(self):
        writes = self.run_main(GitHub(archive([page("home")], {"home.png": PICTURE}), refs=["refs/page-pictures/77"]))
        self.assertIn("git/refs", [path for _, path, _ in writes])

    def test_says_nothing_without_changes_but_corrects_an_earlier_comment(self):
        self.assertEqual([], self.run_main(GitHub(archive([], {}))))
        (method, path, data), = self.run_main(GitHub(archive([], {}), comments=[said(9)]))
        self.assertEqual(("PATCH", "issues/comments/9"), (method, path))
        self.assertIn("没有变化", data["body"])

    def test_leaves_alone_what_it_was_not_asked_about(self):
        content = archive([page("home")], {"home.png": PICTURE})
        self.assertEqual([], self.run_main(GitHub(content, artifacts=[])))
        self.assertEqual([], self.run_main(GitHub(content, pulls=[(7, "c" * 40)])))
        self.assertEqual([], self.run_main(GitHub(content, pulls=[])))
        huge = [{"id": 3, "expired": False, "size_in_bytes": comment.LARGEST_ARCHIVE + 1}]
        self.assertEqual([], self.run_main(GitHub(content, artifacts=huge), code=1))

    def test_refuses_files_that_are_not_pages(self):
        broken = [
            archive([page("../home")], {"../home.png": PICTURE}),
            archive([page("a](https://example.com)")], {}),
            archive([page("home", "<b>")], {"home.png": PICTURE}),
            archive([page("home")], {"home.png": b"<svg>"}),
            archive([page("home")], {"home.png": PICTURE + b"0" * comment.LARGEST_FILE}),
            archive([page("home")], {"home.png": PICTURE}, commit="](https://example.com)"),
            archive([page("home"), page("home")], {"home.png": PICTURE}),
            archive([page(f"old{index}", "Gone") for index in range(comment.MOST_PAGES + 1)], {}),
        ]
        for content in broken:
            github = GitHub(content)
            with self.assertRaises(ValueError):
                self.run_main(github)
            self.assertEqual([], github.writes)

    def test_counts_every_page_and_says_how_many_are_left_out(self):
        names = [f"page{index}" for index in range(comment.MOST_PICTURES + 3)]
        content = archive([page(name) for name in names], {f"{name}.png": PICTURE for name in names[:comment.MOST_PICTURES]})
        body = self.run_main(GitHub(content))[-1][2]["body"]
        self.assertIn(f"变化 {len(names)} 张", body)
        self.assertIn("还有 3 张没有放进评论", body)
        self.assertEqual(comment.MOST_PICTURES, body.count("!["))

    def test_the_longest_comment_still_fits(self):
        pages = [(f"{index:0100}", "Changed" if index < 50 else "Gone", PICTURE if index < 50 else None) for index in range(comment.MOST_PAGES)]
        text = comment.comment_text(BASE, False, pages, lambda name: f"https://example.com/{name:>150}", "https://example.com/run")
        self.assertIn("等 450 个", text)
        self.assertLess(len(text), 65_000)

    def test_without_pictures_the_earlier_ones_are_removed(self):
        stored = ["refs/page-pictures/7"]
        for content in (archive([], {}), archive([page("old", "Gone")], {})):
            self.assertEqual(("DELETE", "git/refs/page-pictures/7", None), self.run_main(GitHub(content, refs=stored, comments=[said(9)]))[0])
        self.assertEqual([("DELETE", "git/refs/page-pictures/7", None)], self.run_main(GitHub(archive([], {}), refs=stored)))
        self.assertEqual([], self.run_main(GitHub(archive([], {}), refs=["refs/page-pictures/77"])))

    def test_folds_new_pages_and_more_changes_than_fit(self):
        pages = [(f"page{index}", "Changed", PICTURE) for index in range(8)] + [("fresh", "New", PICTURE)]
        text = comment.comment_text(BASE, False, pages, lambda name: name, "https://example.com/run")
        self.assertLess(text.index("page5"), text.index("<details>"))
        self.assertGreater(text.index("page6"), text.index("<details>"))
        self.assertGreater(text.index("**fresh**"), text.index("新增的页面"))
        self.assertIn("可能来自别人的改动", text)


if __name__ == "__main__":
    unittest.main()
