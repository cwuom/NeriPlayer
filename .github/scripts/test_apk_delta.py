import bz2
import hashlib
import io
import json
from pathlib import Path
import random
import struct
import subprocess
import sys
import tempfile
import unittest
from unittest import mock
import zipfile
import zlib

sys.path.insert(0, str(Path(__file__).parent))
import apk_delta  # noqa: E402


SCRIPT = Path(__file__).with_name("apk_delta.py")


def random_text(seed, size):
    generator = random.Random(seed)
    words = [bytes(generator.choice(b"abcdefghijklmnop") for _ in range(generator.randint(2, 9))) for _ in range(300)]
    output = bytearray()
    while len(output) < size:
        output += generator.choice(words) + b" "
    return bytes(output[:size])


def write_archive(entries):
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        for name, data, method, level in entries:
            info = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            info.compress_type = method
            archive.writestr(info, data, compresslevel=level)
    return buffer.getvalue()


def offtout(value):
    encoded = bytearray(abs(value).to_bytes(8, "little"))
    if value < 0:
        encoded[7] |= 0x80
    return bytes(encoded)


class ApkDeltaTest(unittest.TestCase):
    def setUp(self):
        self.classes = random_text(1, 40_000)
        self.old_data = write_archive([
            ("AndroidManifest.xml", random_text(2, 3_000), zipfile.ZIP_DEFLATED, 9),
            ("classes.dex", self.classes, zipfile.ZIP_DEFLATED, 6),
            ("resources.arsc", random_text(3, 5_000), zipfile.ZIP_STORED, None),
            ("lib/arm64-v8a/libneri.so", random_text(4, 8_000), zipfile.ZIP_DEFLATED, 6),
        ])
        changed = self.classes[:10_000] + b"changed method body " + self.classes[10_000:30_000] + random_text(5, 4_000)
        self.new_data = write_archive([
            ("AndroidManifest.xml", random_text(2, 3_000), zipfile.ZIP_DEFLATED, 9),
            ("classes.dex", changed, zipfile.ZIP_DEFLATED, 6),
            ("classes2.dex", random_text(6, 6_000), zipfile.ZIP_DEFLATED, 6),
            ("resources.arsc", random_text(3, 5_000) + b"new string pool", zipfile.ZIP_STORED, None),
            ("lib/arm64-v8a/libneri.so", random_text(4, 8_000), zipfile.ZIP_DEFLATED, 6),
        ])

    def test_patch_rebuilds_target_byte_for_byte(self):
        patch = apk_delta.build_patch(self.old_data, self.new_data)
        self.assertEqual(apk_delta.apply_patch(self.old_data, patch), self.new_data)
        header, _ = apk_delta.read_header(patch)
        # 级别只要能复现原字节即可，文本较小时 6 与 9 的输出可能相同
        self.assertEqual(len(header["new_deflate"]), 4)
        self.assertEqual(len(header["old_inflate"]), 3)
        self.assertLess(len(patch), len(self.new_data))

    def test_entries_stock_zlib_cannot_reproduce_stay_compressed(self):
        def high_memory_compressor(compress_type, compresslevel=None):
            return zlib.compressobj(compresslevel or 6, zlib.DEFLATED, -15, 9)

        with mock.patch.object(zipfile, "_get_compressor", high_memory_compressor):
            target = write_archive([("classes.dex", random_text(7, 120_000), zipfile.ZIP_DEFLATED, 9)])
        _, plan = apk_delta.expand_new(target)
        self.assertEqual(plan, [])
        patch = apk_delta.build_patch(self.old_data, target)
        self.assertEqual(apk_delta.apply_patch(self.old_data, patch), target)

    def test_bsdiff40_output_is_converted_with_signed_offsets(self):
        old_blob = bytes(range(64))
        new_blob = bytes((value + 1) % 256 for value in range(16)) + b"literal" + old_blob[8:24]
        triples = [(16, 7, -8), (16, 0, 0)]
        diff = b"\x01" * 16 + bytes(16)
        control = b"".join(offtout(value) for triple in triples for value in triple)
        blocks = [bz2.compress(control), bz2.compress(diff), bz2.compress(b"literal")]
        patch = (b"BSDIFF40" + offtout(len(blocks[0])) + offtout(len(blocks[1])) + offtout(len(new_blob))
                 + b"".join(blocks))
        parsed_triples, parsed_diff, extra, size = apk_delta.parse_bsdiff40(patch)
        self.assertEqual(parsed_triples, triples)
        self.assertEqual(size, len(new_blob))
        self.assertEqual(apk_delta.bspatch(old_blob, parsed_triples, parsed_diff, extra, size), new_blob)

    def test_bspatch_reads_zero_outside_the_old_blob(self):
        result = apk_delta.bspatch(b"\x10\x20", [(4, 0, 0)], b"\x01\x02\x03\x04", b"", 4)
        self.assertEqual(result, b"\x11\x22\x03\x04")

    def test_add_bytes_matches_bytewise_addition(self):
        generator = random.Random(9)
        for size in (1, 7, 64, 513):
            left = bytes(generator.randrange(256) for _ in range(size))
            right = bytes(generator.randrange(256) for _ in range(size))
            expected = bytes((a + b) % 256 for a, b in zip(left, right))
            self.assertEqual(apk_delta.add_bytes(left, right), expected)

    def test_apply_rejects_other_base_and_damaged_patch(self):
        patch = apk_delta.build_patch(self.old_data, self.new_data)
        with self.assertRaisesRegex(ValueError, "different base"):
            apk_delta.apply_patch(self.new_data, patch)
        with self.assertRaises((ValueError, zlib.error)):
            apk_delta.apply_patch(self.old_data, patch[:-10])
        with self.assertRaisesRegex(ValueError, "NPDELTA1"):
            apk_delta.apply_patch(self.old_data, b"BSDIFF40" + patch[8:])


class ReleaseCommandTest(unittest.TestCase):
    def setUp(self):
        self.temporary = tempfile.TemporaryDirectory()
        self.addCleanup(self.temporary.cleanup)
        self.root = Path(self.temporary.name)
        base_text = random_text(11, 60_000)
        self.base = self.write_build("base", "aaaaaaaa.11010000", "11111111-1111-4111-8111-111111111111",
                                     base_text)
        self.target = self.write_build("target", "bbbbbbbb.11020000", "22222222-2222-4222-8222-222222222222",
                                       base_text[:50_000] + b"release note " + base_text[50_000:])

    def write_build(self, directory, version, build_uuid, classes):
        root = self.root / directory
        root.mkdir()
        artifacts = []
        for abi in ("arm64-v8a", "x86_64"):
            name = f"NeriPlayer-{version}-{abi}.apk"
            data = write_archive([
                ("classes.dex", classes, zipfile.ZIP_DEFLATED, 6),
                (f"lib/{abi}/libneri.so", random_text(len(abi), 4_000), zipfile.ZIP_DEFLATED, 6),
            ])
            (root / name).write_bytes(data)
            artifacts.append({"name": name, "abi": abi, "abis": [abi], "size": len(data),
                              "sha256": hashlib.sha256(data).hexdigest()})
        metadata = {"build_uuid": build_uuid, "build_version": version, "artifacts": artifacts}
        (root / "build-metadata.json").write_text(json.dumps(metadata))
        return root

    def run_release(self, *arguments):
        return subprocess.run(
            [sys.executable, "-B", str(SCRIPT), "release", "--base-dir", str(self.base),
             "--target-dir", str(self.target), *arguments],
            text=True, capture_output=True,
        )

    def test_release_writes_verified_patches_and_manifest(self):
        result = self.run_release()
        self.assertEqual(result.returncode, 0, result.stderr)
        manifest = json.loads((self.target / "delta-manifest.json").read_text())
        self.assertEqual(manifest["build_uuid"], "22222222-2222-4222-8222-222222222222")
        self.assertEqual([patch["abis"] for patch in manifest["patches"]], [["arm64-v8a"], ["x86_64"]])
        for patch in manifest["patches"]:
            self.assertEqual(patch["name"], patch["to"]["name"][:-4] + ".from-aaaaaaaa.11010000.npdelta")
            data = (self.target / patch["name"]).read_bytes()
            self.assertEqual(hashlib.sha256(data).hexdigest(), patch["sha256"])
            old = (self.base / patch["from"]["name"]).read_bytes()
            rebuilt = apk_delta.apply_patch(old, data)
            self.assertEqual(hashlib.sha256(rebuilt).hexdigest(), patch["to"]["sha256"])

    def test_release_skips_patches_that_are_not_smaller_enough(self):
        result = self.run_release("--max-ratio", "0")
        self.assertEqual(result.returncode, 0, result.stderr)
        manifest = json.loads((self.target / "delta-manifest.json").read_text())
        self.assertEqual(manifest["patches"], [])
        self.assertEqual(list(self.target.glob("*.npdelta")), [])

    def test_release_refuses_base_apk_that_differs_from_metadata(self):
        apk = next(self.base.glob("*arm64-v8a.apk"))
        apk.write_bytes(apk.read_bytes() + b"tampered")
        result = self.run_release()
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not match its build metadata", result.stderr)
        self.assertFalse((self.target / "delta-manifest.json").exists())


if __name__ == "__main__":
    unittest.main()
