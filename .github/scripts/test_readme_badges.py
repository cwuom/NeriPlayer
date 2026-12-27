import importlib.util
import json
from pathlib import Path
import re
import tempfile
import unittest
import xml.etree.ElementTree as ElementTree


SCRIPT = Path(__file__).with_name("readme_badges.py")
ROOT = SCRIPT.parents[2]
spec = importlib.util.spec_from_file_location("readme_badges", SCRIPT)
readme_badges = importlib.util.module_from_spec(spec)
spec.loader.exec_module(readme_badges)


def release(tag, published_at, downloads=(), prerelease=False, draft=False):
    return {
        "tag_name": tag, "published_at": published_at, "prerelease": prerelease, "draft": draft,
        "assets": [{"download_count": count} for count in downloads],
    }


RELEASES = [
    release("ci-build", "2026-12-28T12:00:00Z", [5], prerelease=True),
    release("NeriPlayer-ffffffff.12280000", None, draft=True),
    release("vocal-separation-v4", "2026-12-27T20:00:00Z", [500]),
    release("NeriPlayer-6b7718877.12250204", "2026-12-24T20:11:01Z", [1000, 40]),
    release("NeriPlayer-6a810de1f.12271707", "2026-12-27T11:41:19Z", [700]),
]


class ReadmeBadgesTest(unittest.TestCase):
    def test_latest_stable_ignores_models_previews_and_drafts(self):
        self.assertEqual("NeriPlayer-6a810de1f.12271707", readme_badges.latest_stable(RELEASES))

    def test_missing_stable_release_fails_instead_of_drawing_an_empty_badge(self):
        with self.assertRaises(ValueError):
            readme_badges.latest_stable(RELEASES[:3])

    def test_downloads_count_every_file(self):
        self.assertEqual(2245, readme_badges.total_downloads(RELEASES))

    def test_short_count(self):
        for count, expected in (
            (0, "0"), (999, "999"), (1000, "1k"), (2245, "2.2k"), (9949, "9.9k"), (9950, "10k"), (185685, "186k"),
            (999499, "999k"), (999500, "1M"), (1_234_567, "1.2M"), (12_345_678, "12M"),
        ):
            with self.subTest(count=count):
                self.assertEqual(expected, readme_badges.short_count(count))

    def test_text_width_matches_the_other_badges(self):
        # 同一行里其他徽章来自 shields.io，这两个宽度取自它的输出
        self.assertEqual(181, readme_badges.text_width("NeriPlayer-6a810de1f.12271707"))
        self.assertEqual(27, readme_badges.text_width("186k"))

    def test_every_possible_value_has_known_glyphs(self):
        readme_badges.text_width("NeriPlayer-0123456789abcdef.0123456789")
        readme_badges.text_width("0123456789.kM")

    def test_main_writes_the_badges_the_readmes_show(self):
        with tempfile.TemporaryDirectory() as directory:
            source, output = Path(directory) / "releases.json", Path(directory) / "badges"
            source.write_text(json.dumps([RELEASES[:2], RELEASES[2:]]), encoding="utf-8")
            self.assertEqual(0, readme_badges.main(["--releases", str(source), "--output", str(output)]))
            titles = {
                path.name: ElementTree.parse(path).getroot().findtext("{http://www.w3.org/2000/svg}title")
                for path in output.iterdir()
            }
        self.assertEqual("稳定版: NeriPlayer-6a810de1f.12271707", titles["stable-zh.svg"])
        self.assertEqual("Downloads: 2.2k", titles["downloads-en.svg"])
        shown = [
            name for readme in ROOT.glob("README*.md")
            for name in re.findall(r"cwuom/NeriPlayer/badges/([\w-]+\.svg)", readme.read_text(encoding="utf-8"))
        ]
        self.assertEqual(sorted(titles), sorted(shown))


if __name__ == "__main__":
    unittest.main()
