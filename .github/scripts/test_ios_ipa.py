import contextlib
import io
from pathlib import Path
import plistlib
import struct
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).parent))
import ios_ipa


SHA = "2a65d90ba" + "0" * 31
VERSION = "2a65d90ba.12240820"
WIDGETS = "PlugIns/NeriPlayerWidgets.appex/"


def macho(cpu=ios_ipa.CPU_ARM64, platform=ios_ipa.PLATFORM_IOS):
    uuid = struct.pack("<II16x", 0x1B, 24)
    build = struct.pack("<IIIIII", ios_ipa.LC_BUILD_VERSION, 24, platform, 0, 0, 0)
    return struct.pack("<IIIIIIII", ios_ipa.MACHO_64, cpu, 0, 2, 2, len(uuid + build), 0, 0) + uuid + build


class IosIpaTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.app = self.root / "NeriPlayer.app"
        self.ipa_dir = self.root / "ipa"
        self.ipa_dir.mkdir()
        self.assets = self.root / "release-assets"
        self.assets.mkdir()
        self.notes = self.root / "release-notes.md"
        self.notes.write_text("## Commits\n", encoding="utf-8")
        self.write_bundle("", ios_ipa.BUNDLE_ID, "NeriPlayer", NeriBuildVersion=VERSION)
        self.write_bundle(WIDGETS, f"{ios_ipa.BUNDLE_ID}.widgets", "NeriPlayerWidgets")

    def write_bundle(self, folder, identifier, executable, binary=None, **values):
        bundle = self.app / folder
        (bundle / "_CodeSignature").mkdir(parents=True, exist_ok=True)
        (bundle / "_CodeSignature/CodeResources").write_bytes(b"signature")
        (bundle / "Info.plist").write_bytes(plistlib.dumps({
            "CFBundleIdentifier": identifier, "CFBundleExecutable": executable, "CFBundleVersion": "2026.1224.820",
            "MinimumOSVersion": "18.0", **values,
        }))
        (bundle / executable).write_bytes(binary or macho())
        (bundle / executable).chmod(0o755)

    def package(self, name=None):
        path = self.ipa_dir / (name or ios_ipa.ipa_name(VERSION))
        ios_ipa.package(self.app, path)
        return path

    def release(self, sha=SHA, timestamp="12240820"):
        output = io.StringIO()
        with contextlib.redirect_stderr(output), contextlib.redirect_stdout(output):
            code = ios_ipa.main(["release", "--ipa-dir", str(self.ipa_dir), "--assets-dir", str(self.assets),
                                 "--notes-file", str(self.notes), "--expected-sha", sha,
                                 "--expected-timestamp", timestamp])
        return code, output.getvalue()

    def assert_rejected(self, message):
        code, output = self.release()
        self.assertEqual(code, 1)
        self.assertIn(message, output)
        self.assertEqual(list(self.assets.iterdir()), [])
        self.assertEqual(self.notes.read_text(encoding="utf-8"), "## Commits\n")

    def test_bundle_version_is_three_integers_in_utc8(self):
        self.assertEqual(ios_ipa.bundle_version(1798070700000), "2026.1224.805")
        self.assertEqual(ios_ipa.bundle_version(1798732800000), "2027.101.0")

    def test_package_keeps_execute_bits_and_links(self):
        (self.app / "Link").symlink_to("NeriPlayer")
        with zipfile.ZipFile(self.package()) as archive:
            self.assertEqual(archive.getinfo(ios_ipa.APP + "NeriPlayer").external_attr >> 16 & 0o777, 0o755)
            link = archive.getinfo(ios_ipa.APP + "Link")
            self.assertEqual(link.external_attr >> 16 & 0o170000, 0o120000)
            self.assertEqual(archive.read(link), b"NeriPlayer")

    def test_release_adds_the_package_and_says_it_is_a_preview(self):
        package = self.package()
        code, output = self.release()
        self.assertEqual(code, 0, output)
        self.assertEqual((self.assets / package.name).read_bytes(), package.read_bytes())
        notes = self.notes.read_text(encoding="utf-8")
        self.assertTrue(notes.startswith("## Commits\n"))
        for text in (package.name, "预览版", "没有经过充分测试", "及时反馈", "iOS / iPadOS 18.0+",
                     ios_ipa.verify(package)["sha256"], ios_ipa.FEEDBACK):
            self.assertIn(text, notes)

    def test_release_rejects_a_package_of_another_build(self):
        self.package()
        for sha, timestamp in (("1" * 40, "12240820"), (SHA, "12240821")):
            code, output = self.release(sha, timestamp)
            self.assertEqual(code, 1)
            self.assertIn("does not belong to", output)
        self.assertEqual(list(self.assets.iterdir()), [])

    def test_release_needs_exactly_one_package(self):
        self.assert_rejected("Expected one IPA")

    def test_simulator_and_intel_builds_are_rejected(self):
        for binary in (macho(platform=7), macho(cpu=0x01000007)):
            self.write_bundle("", ios_ipa.BUNDLE_ID, "NeriPlayer", binary, NeriBuildVersion=VERSION)
            self.package()
            self.assert_rejected("was not built for arm64 iOS devices")

    def test_widgets_must_match_the_app(self):
        self.write_bundle(WIDGETS, f"{ios_ipa.BUNDLE_ID}.widgets", "NeriPlayerWidgets", CFBundleVersion="1")
        self.package()
        self.assert_rejected("different versions")

    def test_signature_is_required_and_profiles_are_refused(self):
        (self.app / "_CodeSignature/CodeResources").unlink()
        self.package()
        self.assert_rejected("no ad-hoc signature")
        (self.app / "_CodeSignature/CodeResources").write_bytes(b"signature")
        (self.app / "embedded.mobileprovision").write_bytes(b"profile")
        self.package()
        self.assert_rejected("personal provisioning profile")

    def test_missing_build_version_and_renamed_files_are_rejected(self):
        self.write_bundle("", ios_ipa.BUNDLE_ID, "NeriPlayer", NeriBuildVersion="")
        self.package()
        self.assert_rejected("no build version")
        self.write_bundle("", ios_ipa.BUNDLE_ID, "NeriPlayer", NeriBuildVersion=VERSION)
        (self.ipa_dir / ios_ipa.ipa_name(VERSION)).unlink()
        self.package("NeriPlayer-iOS-preview-1111111.12240820.ipa")
        self.assert_rejected("does not match its build version")

    def test_build_refuses_unclear_versions(self):
        output = io.StringIO()
        with contextlib.redirect_stderr(output):
            code = ios_ipa.main(["build", "--version", "1.0", "--timestamp", "1", "--output-dir", str(self.root / "out")])
        self.assertEqual(code, 1)
        self.assertIn("must look like", output.getvalue())


if __name__ == "__main__":
    unittest.main()
