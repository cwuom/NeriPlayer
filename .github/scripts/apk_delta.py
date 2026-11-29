#!/usr/bin/env python3
"""Build and verify archive-aware APK delta patches (NPDELTA1).

Deflated entries are diffed in their uncompressed form, then deflated again on the
device. A patch only records entries whose bytes stock zlib reproduces exactly, and
every patch is applied here before it is published, so a release never ships a patch
that cannot rebuild the signed APK byte for byte.
"""

import argparse
import bz2
from dataclasses import dataclass
import hashlib
import io
import json
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
import tempfile
import zipfile
import zlib


MAGIC = b"NPDELTA1"
FORMAT_VERSION = 1
MAX_HEADER_BYTES = 4 << 20
# AGP 打包 dex 用 6，aapt2 资源常见 9/8；Android 的 Deflater 只能指定级别，memLevel 固定为 8
CANDIDATE_LEVELS = (6, 9, 8, 7, 5, 4, 3, 2, 1)
SIMPLE_DIFF_LIMIT = 8 << 20
SIMPLE_DIFF_BLOCK = 16
SAFE_NAME = re.compile(r"[A-Za-z0-9._+-]+")


@dataclass(frozen=True)
class Entry:
    name: str
    method: int
    data_offset: int
    compressed_size: int
    uncompressed_size: int


def sha256_bytes(data):
    return hashlib.sha256(data).hexdigest()


def sha256_file(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def zip_entries(data):
    entries = []
    with zipfile.ZipFile(io.BytesIO(data)) as archive:
        for info in archive.infolist():
            header = data[info.header_offset:info.header_offset + 30]
            if len(header) != 30 or header[:4] != b"PK\x03\x04":
                raise ValueError(f"Local file header is missing for {info.filename}")
            name_length, extra_length = struct.unpack("<HH", header[26:30])
            start = info.header_offset + 30 + name_length + extra_length
            entries.append(Entry(info.filename, info.compress_type, start, info.compress_size, info.file_size))
    entries.sort(key=lambda entry: entry.data_offset)
    end = 0
    for entry in entries:
        if entry.data_offset < end or entry.data_offset + entry.compressed_size > len(data):
            raise ValueError(f"Entry data overlaps or runs past the archive: {entry.name}")
        end = entry.data_offset + entry.compressed_size
    return entries


def inflate_raw(raw, expected_size):
    inflater = zlib.decompressobj(-15)
    try:
        plain = inflater.decompress(raw) + inflater.flush()
    except zlib.error:
        return None
    if not inflater.eof or inflater.unused_data or len(plain) != expected_size:
        return None
    return plain


def deflate_raw(plain, level):
    deflater = zlib.compressobj(level, zlib.DEFLATED, -15, 8, zlib.Z_DEFAULT_STRATEGY)
    return deflater.compress(plain) + deflater.flush()


def reproducing_level(plain, raw):
    for level in CANDIDATE_LEVELS:
        if deflate_raw(plain, level) == raw:
            return level
    return None


def expand_old(data):
    """Inflate every deflated entry; the device repeats this from the recorded plan."""
    blob = bytearray()
    plan = []
    position = 0
    for entry in zip_entries(data):
        if entry.method != zipfile.ZIP_DEFLATED:
            continue
        plain = inflate_raw(data[entry.data_offset:entry.data_offset + entry.compressed_size],
                            entry.uncompressed_size)
        if plain is None:
            continue
        blob += data[position:entry.data_offset]
        blob += plain
        position = entry.data_offset + entry.compressed_size
        plan.append([entry.data_offset, entry.compressed_size, entry.uncompressed_size])
    blob += data[position:]
    return bytes(blob), plan


def expand_new(data):
    """Inflate only entries the device can deflate back to the exact same bytes."""
    blob = bytearray()
    plan = []
    position = 0
    for entry in zip_entries(data):
        if entry.method != zipfile.ZIP_DEFLATED:
            continue
        raw = data[entry.data_offset:entry.data_offset + entry.compressed_size]
        plain = inflate_raw(raw, entry.uncompressed_size)
        level = reproducing_level(plain, raw) if plain is not None else None
        if level is None:
            continue
        blob += data[position:entry.data_offset]
        plan.append([len(blob), entry.uncompressed_size, entry.compressed_size, level])
        blob += plain
        position = entry.data_offset + entry.compressed_size
    blob += data[position:]
    return bytes(blob), plan


def offtin(buffer):
    value = int.from_bytes(buffer[:7], "little") | (buffer[7] & 0x7F) << 56
    return -value if buffer[7] & 0x80 else value


def parse_bsdiff40(patch):
    if len(patch) < 32 or patch[:8] != b"BSDIFF40":
        raise ValueError("bsdiff output is not a BSDIFF40 patch")
    control_length, diff_length, new_size = (offtin(patch[offset:offset + 8]) for offset in (8, 16, 24))
    if min(control_length, diff_length, new_size) < 0 or 32 + control_length + diff_length > len(patch):
        raise ValueError("bsdiff output has a corrupt header")
    control = bz2.decompress(patch[32:32 + control_length])
    diff = bz2.decompress(patch[32 + control_length:32 + control_length + diff_length])
    extra = bz2.decompress(patch[32 + control_length + diff_length:])
    if len(control) % 24:
        raise ValueError("bsdiff control block is truncated")
    triples = [tuple(offtin(control[offset + index * 8:offset + index * 8 + 8]) for index in range(3))
               for offset in range(0, len(control), 24)]
    return triples, diff, extra, new_size


def external_bsdiff(tool, old_blob, new_blob):
    with tempfile.TemporaryDirectory() as directory:
        root = Path(directory)
        (root / "old").write_bytes(old_blob)
        (root / "new").write_bytes(new_blob)
        subprocess.run([tool, str(root / "old"), str(root / "new"), str(root / "patch")], check=True)
        triples, diff, extra, new_size = parse_bsdiff40((root / "patch").read_bytes())
    if new_size != len(new_blob):
        raise ValueError("bsdiff output describes a different target size")
    return triples, diff, extra


def common_prefix(old_blob, old_start, new_blob, new_start):
    length = 0
    step = 4096
    while step:
        left = old_blob[old_start + length:old_start + length + step]
        if len(left) == step and left == new_blob[new_start + length:new_start + length + step]:
            length += step
        else:
            step //= 2
    return length


def matching_blocks(old_blob, new_blob):
    if len(old_blob) > SIMPLE_DIFF_LIMIT or len(new_blob) > SIMPLE_DIFF_LIMIT:
        return []
    index = {}
    for start in range(0, len(old_blob) - SIMPLE_DIFF_BLOCK + 1, SIMPLE_DIFF_BLOCK):
        index.setdefault(old_blob[start:start + SIMPLE_DIFF_BLOCK], start)
    blocks = []
    position = 0
    while position <= len(new_blob) - SIMPLE_DIFF_BLOCK:
        old_start = index.get(new_blob[position:position + SIMPLE_DIFF_BLOCK])
        if old_start is None:
            position += 1
            continue
        length = common_prefix(old_blob, old_start, new_blob, position)
        blocks.append((old_start, position, length))
        position += length
    return blocks


def simple_diff(old_blob, new_blob):
    """Copy/insert diff without external tools, for small inputs and environments without bsdiff."""
    blocks = matching_blocks(old_blob, new_blob)
    triples = []
    diff = bytearray()
    extra = bytearray()
    old_position = new_position = copy_length = 0
    for old_start, new_start, size in blocks:
        literal_start = new_position + copy_length
        extra += new_blob[literal_start:new_start]
        triples.append((copy_length, new_start - literal_start, old_start - (old_position + copy_length)))
        old_position, new_position, copy_length = old_start, new_start, size
        diff += bytes(size)
    literal_start = new_position + copy_length
    extra += new_blob[literal_start:]
    triples.append((copy_length, len(new_blob) - literal_start, 0))
    return triples, bytes(diff), bytes(extra)


def add_bytes(diff, old):
    """Byte-wise (diff + old) mod 256 without a per-byte Python loop."""
    if diff == bytes(len(diff)):
        return old
    size = len(diff)
    high = int.from_bytes(b"\x80" * size, "little")
    low = high ^ ((1 << (8 * size)) - 1)
    left = int.from_bytes(diff, "little")
    right = int.from_bytes(old, "little")
    return (((left & low) + (right & low)) ^ ((left ^ right) & high)).to_bytes(size, "little")


def bspatch(old_blob, triples, diff, extra, new_size):
    output = bytearray()
    old_position = diff_position = extra_position = 0
    for copy_length, literal_length, seek in triples:
        if copy_length < 0 or literal_length < 0 or len(output) + copy_length + literal_length > new_size:
            raise ValueError("Patch control data runs past the target")
        # bspatch 语义：落在旧数据范围外的字节按 0 计
        source = bytearray(copy_length)
        start = max(old_position, 0)
        end = min(old_position + copy_length, len(old_blob))
        if end > start:
            source[start - old_position:end - old_position] = old_blob[start:end]
        chunk = diff[diff_position:diff_position + copy_length]
        if len(chunk) != copy_length:
            raise ValueError("Patch diff stream is truncated")
        output += add_bytes(chunk, bytes(source))
        diff_position += copy_length
        old_position += copy_length
        literal = extra[extra_position:extra_position + literal_length]
        if len(literal) != literal_length:
            raise ValueError("Patch extra stream is truncated")
        output += literal
        extra_position += literal_length
        old_position += seek
    if len(output) != new_size or diff_position != len(diff) or extra_position != len(extra):
        raise ValueError("Patch streams do not describe the whole target")
    return bytes(output)


def deflate_stream(data):
    deflater = zlib.compressobj(9, zlib.DEFLATED, -15, 9)
    return deflater.compress(data) + deflater.flush()


def build_patch(old_data, new_data, bsdiff_tool=None):
    old_blob, old_plan = expand_old(old_data)
    new_blob, new_plan = expand_new(new_data)
    if bsdiff_tool:
        triples, diff, extra = external_bsdiff(bsdiff_tool, old_blob, new_blob)
    else:
        triples, diff, extra = simple_diff(old_blob, new_blob)
    control = b"".join(struct.pack("<qqq", *triple) for triple in triples)
    streams = [deflate_stream(control), deflate_stream(diff), deflate_stream(extra)]
    header = {
        "format": FORMAT_VERSION,
        "old": {"size": len(old_data), "sha256": sha256_bytes(old_data)},
        "new": {"size": len(new_data), "sha256": sha256_bytes(new_data)},
        "old_inflate": old_plan,
        "new_deflate": new_plan,
        "new_blob_size": len(new_blob),
        "streams": {"control": len(streams[0]), "diff": len(streams[1]), "extra": len(streams[2])},
    }
    encoded = json.dumps(header, separators=(",", ":")).encode("utf-8")
    return MAGIC + struct.pack("<I", len(encoded)) + encoded + b"".join(streams)


def inflate_stream(data):
    inflater = zlib.decompressobj(-15)
    plain = inflater.decompress(data) + inflater.flush()
    if not inflater.eof or inflater.unused_data:
        raise ValueError("Patch stream is truncated or has trailing bytes")
    return plain


def read_header(patch):
    if len(patch) < 12 or patch[:8] != MAGIC:
        raise ValueError("Not an NPDELTA1 patch")
    (header_length,) = struct.unpack("<I", patch[8:12])
    if header_length > MAX_HEADER_BYTES or 12 + header_length > len(patch):
        raise ValueError("Patch header is too large or truncated")
    header = json.loads(patch[12:12 + header_length].decode("utf-8"))
    if header.get("format") != FORMAT_VERSION:
        raise ValueError(f"Unsupported patch format: {header.get('format')}")
    return header, 12 + header_length


def apply_patch(old_data, patch):
    header, offset = read_header(patch)
    if len(old_data) != header["old"]["size"] or sha256_bytes(old_data) != header["old"]["sha256"]:
        raise ValueError("Patch was built for a different base APK")
    blob = bytearray()
    position = 0
    for data_offset, compressed_size, uncompressed_size in header["old_inflate"]:
        if data_offset < position or data_offset + compressed_size > len(old_data):
            raise ValueError("Patch inflate plan is out of order")
        plain = inflate_raw(old_data[data_offset:data_offset + compressed_size], uncompressed_size)
        if plain is None:
            raise ValueError("Base APK entry does not inflate to the recorded size")
        blob += old_data[position:data_offset]
        blob += plain
        position = data_offset + compressed_size
    blob += old_data[position:]
    lengths = header["streams"]
    streams = []
    for name in ("control", "diff", "extra"):
        streams.append(inflate_stream(patch[offset:offset + lengths[name]]))
        offset += lengths[name]
    if offset != len(patch) or len(streams[0]) % 24:
        raise ValueError("Patch streams are truncated")
    triples = [struct.unpack("<qqq", streams[0][index:index + 24]) for index in range(0, len(streams[0]), 24)]
    new_blob = bspatch(bytes(blob), triples, streams[1], streams[2], header["new_blob_size"])
    output = bytearray()
    position = 0
    for blob_offset, uncompressed_size, compressed_size, level in header["new_deflate"]:
        if blob_offset < position or blob_offset + uncompressed_size > len(new_blob):
            raise ValueError("Patch deflate plan is out of order")
        output += new_blob[position:blob_offset]
        compressed = deflate_raw(new_blob[blob_offset:blob_offset + uncompressed_size], level)
        if len(compressed) != compressed_size:
            raise ValueError("Recompressed entry size differs from the target")
        output += compressed
        position = blob_offset + uncompressed_size
    output += new_blob[position:]
    if len(output) != header["new"]["size"] or sha256_bytes(output) != header["new"]["sha256"]:
        raise ValueError("Patched APK does not match the target checksum")
    return bytes(output)


def load_metadata(directory):
    metadata = json.loads((directory / "build-metadata.json").read_text(encoding="utf-8"))
    artifacts = metadata.get("artifacts")
    if not isinstance(artifacts, list) or not artifacts:
        raise ValueError(f"{directory} has no APK artifacts in build-metadata.json")
    for artifact in artifacts:
        name = artifact.get("name", "")
        if not SAFE_NAME.fullmatch(name) or not name.endswith(".apk"):
            raise ValueError(f"Unsafe APK name in {directory}: {name!r}")
        if sha256_file(directory / name) != artifact.get("sha256"):
            raise ValueError(f"{directory / name} does not match its build metadata")
    return metadata


def patch_name(target_artifact, base_metadata):
    stem = target_artifact["name"][:-len(".apk")]
    name = f"{stem}.from-{base_metadata['build_version']}.npdelta"
    if not SAFE_NAME.fullmatch(name):
        raise ValueError(f"Unsafe patch name: {name!r}")
    return name


def release(arguments):
    target = load_metadata(arguments.target_dir)
    base = load_metadata(arguments.base_dir)
    output_dir = arguments.output_dir or arguments.target_dir
    output_dir.mkdir(parents=True, exist_ok=True)
    tool = arguments.bsdiff or shutil.which("bsdiff")
    if not tool:
        print("warning: bsdiff is not installed; using the copy-only fallback", file=sys.stderr)
    patches = []
    if base["build_uuid"] != target["build_uuid"]:
        base_by_abis = {tuple(artifact["abis"]): artifact for artifact in base["artifacts"]}
        for artifact in target["artifacts"]:
            source = base_by_abis.get(tuple(artifact["abis"]))
            if source is None:
                continue
            old_data = (arguments.base_dir / source["name"]).read_bytes()
            new_data = (arguments.target_dir / artifact["name"]).read_bytes()
            patch = build_patch(old_data, new_data, tool)
            if apply_patch(old_data, patch) != new_data:
                raise ValueError(f"Patch for {artifact['name']} does not rebuild the target")
            if len(patch) > arguments.max_ratio * len(new_data):
                print(f"Skipping {artifact['name']}: patch is {len(patch)} of {len(new_data)} bytes")
                continue
            name = patch_name(artifact, base)
            (output_dir / name).write_bytes(patch)
            patches.append({
                "name": name,
                "size": len(patch),
                "sha256": sha256_bytes(patch),
                "abis": artifact["abis"],
                "from": {key: source[key] for key in ("name", "size", "sha256")}
                | {"build_uuid": base["build_uuid"], "build_version": base["build_version"]},
                "to": {key: artifact[key] for key in ("name", "size", "sha256")},
            })
            print(f"Built {name}: {len(patch)} bytes for a {len(new_data)} byte APK")
    manifest = {
        "format": FORMAT_VERSION,
        "build_uuid": target["build_uuid"],
        "build_version": target["build_version"],
        "patches": patches,
    }
    (output_dir / "delta-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")


def generate(arguments):
    patch = build_patch(arguments.old.read_bytes(), arguments.new.read_bytes(),
                        arguments.bsdiff or shutil.which("bsdiff"))
    arguments.output.write_bytes(patch)
    print(f"Wrote {arguments.output} ({len(patch)} bytes)")


def apply(arguments):
    arguments.output.write_bytes(apply_patch(arguments.old.read_bytes(), arguments.patch.read_bytes()))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    generate_parser = commands.add_parser("generate")
    generate_parser.add_argument("--old", type=Path, required=True)
    generate_parser.add_argument("--new", type=Path, required=True)
    generate_parser.add_argument("--output", type=Path, required=True)
    generate_parser.add_argument("--bsdiff")
    generate_parser.set_defaults(handler=generate)
    apply_parser = commands.add_parser("apply")
    apply_parser.add_argument("--old", type=Path, required=True)
    apply_parser.add_argument("--patch", type=Path, required=True)
    apply_parser.add_argument("--output", type=Path, required=True)
    apply_parser.set_defaults(handler=apply)
    release_parser = commands.add_parser("release")
    release_parser.add_argument("--base-dir", type=Path, required=True)
    release_parser.add_argument("--target-dir", type=Path, required=True)
    release_parser.add_argument("--output-dir", type=Path)
    release_parser.add_argument("--bsdiff")
    release_parser.add_argument("--max-ratio", type=float, default=0.8)
    release_parser.set_defaults(handler=release)
    arguments = parser.parse_args()
    try:
        arguments.handler(arguments)
    except (ValueError, OSError, KeyError, TypeError, zlib.error, zipfile.BadZipFile,
            subprocess.CalledProcessError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
