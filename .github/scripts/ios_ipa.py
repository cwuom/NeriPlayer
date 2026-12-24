#!/usr/bin/env python3
"""Package the iOS preview as an IPA that people sign themselves, and attach it to a release.

`build` needs macOS with Xcode. `release` only reads the finished package and runs anywhere.
"""

import argparse
from datetime import datetime, timedelta, timezone
import hashlib
import os
from pathlib import Path
import plistlib
import re
import shutil
import struct
import subprocess
import sys
import zipfile


BUNDLE_ID = "moe.ouom.neriplayer"
APP = "Payload/NeriPlayer.app/"
VERSION_PATTERN = re.compile(r"([0-9a-f]{7,40})\.([0-9]{8})")
TAIPEI = timezone(timedelta(hours=8))
MACHO_64, CPU_ARM64, LC_BUILD_VERSION, PLATFORM_IOS = 0xFEEDFACF, 0x0100000C, 0x32, 2
GUIDE = "https://github.com/cwuom/NeriPlayer#iphone-和-ipad预览版"
FEEDBACK = "https://github.com/cwuom/NeriPlayer/issues/new?template=ios-bug-report.yml"


def bundle_version(timestamp_millis):
    """CFBundleVersion only takes three integers, so 24 Dec 2026 08:05 becomes 2026.1224.805."""
    moment = datetime.fromtimestamp(timestamp_millis / 1000, TAIPEI)
    return f"{moment.year}.{moment.month * 100 + moment.day}.{moment.hour * 100 + moment.minute}"


def macho_target(header):
    """Return (cpu type, platform) of a thin 64-bit Mach-O executable; a simulator build has another platform."""
    if len(header) < 32 or struct.unpack_from("<I", header)[0] != MACHO_64:
        raise ValueError("The app executable is not a thin 64-bit Mach-O file")
    cpu, commands = struct.unpack_from("<I", header, 4)[0], struct.unpack_from("<I", header, 16)[0]
    offset = 32
    for _ in range(commands):
        if offset + 12 > len(header):
            break
        command, size = struct.unpack_from("<II", header, offset)
        if command == LC_BUILD_VERSION:
            return cpu, struct.unpack_from("<I", header, offset + 8)[0]
        if size < 8:
            break
        offset += size
    raise ValueError("The app executable does not name its platform")


def check_bundle(archive, root, identifier, version):
    names = set(archive.namelist())
    try:
        info = plistlib.loads(archive.read(f"{root}Info.plist"))
    except KeyError as error:
        raise ValueError(f"{root} has no Info.plist") from error
    if info.get("CFBundleIdentifier") != identifier:
        raise ValueError(f"{root} has bundle identifier {info.get('CFBundleIdentifier')}, expected {identifier}")
    if version and info.get("NeriBuildVersion") != version:
        raise ValueError(f"{root} was built as {info.get('NeriBuildVersion')}, expected {version}")
    executable = f"{root}{info.get('CFBundleExecutable')}"
    if executable not in names:
        raise ValueError(f"{root} has no executable")
    if not archive.getinfo(executable).external_attr >> 16 & 0o100:
        raise ValueError(f"{executable} lost its execute permission")
    with archive.open(executable) as stream:
        if macho_target(stream.read(32_768)) != (CPU_ARM64, PLATFORM_IOS):
            raise ValueError(f"{executable} was not built for arm64 iOS devices")
    if f"{root}_CodeSignature/CodeResources" not in names:
        raise ValueError(f"{root} has no ad-hoc signature, so signing tools cannot see its entitlements")
    if f"{root}embedded.mobileprovision" in names:
        raise ValueError(f"{root} contains a personal provisioning profile")
    return info


def verify(path):
    with zipfile.ZipFile(path) as archive:
        if damaged := archive.testzip():
            raise ValueError(f"{path.name} is damaged at {damaged}")
        if any(not name.startswith(APP) for name in archive.namelist()):
            raise ValueError(f"{path.name} contains files outside {APP}")
        app = check_bundle(archive, APP, BUNDLE_ID, None)
        version = app.get("NeriBuildVersion", "")
        if not VERSION_PATTERN.fullmatch(version):
            raise ValueError(f"{path.name} has no build version")
        widgets = check_bundle(archive, f"{APP}PlugIns/NeriPlayerWidgets.appex/", f"{BUNDLE_ID}.widgets", None)
        if widgets.get("CFBundleVersion") != app.get("CFBundleVersion"):
            raise ValueError("The app and its widgets have different versions")
    if path.name != ipa_name(version):
        raise ValueError(f"{path.name} does not match its build version {version}")
    with path.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    return {"name": path.name, "version": version, "minimum_os": app["MinimumOSVersion"],
            "size": path.stat().st_size, "sha256": digest}


def ipa_name(version):
    return f"NeriPlayer-iOS-preview-{version}.ipa"


def package(app, destination):
    """Zip the app the way iOS expects it, keeping execute bits and symbolic links."""
    with zipfile.ZipFile(destination, "w", zipfile.ZIP_DEFLATED, compresslevel=9) as archive:
        for path in sorted(app.rglob("*")):
            name = APP + path.relative_to(app).as_posix()
            if path.is_symlink():
                link = zipfile.ZipInfo(name)
                link.create_system = 3
                link.external_attr = 0o120755 << 16
                archive.writestr(link, os.readlink(path))
            elif path.is_file():
                archive.write(path, name)


def sign_ad_hoc(app, entitlements):
    """An unsigned app hides its entitlements. AltStore and similar tools read them from this signature."""
    for item in sorted(app.glob("Frameworks/*")):
        subprocess.run(["codesign", "--force", "--sign", "-", item], check=True)
    for item in [*sorted(app.glob("PlugIns/*.appex")), app]:
        subprocess.run(["codesign", "--force", "--sign", "-", "--generate-entitlement-der",
                        "--entitlements", entitlements, item], check=True)
    subprocess.run(["codesign", "--verify", "--deep", "--strict", app], check=True)


def build(arguments):
    if not VERSION_PATTERN.fullmatch(arguments.version):
        raise ValueError("The version must look like 2a65d90ba.12240820")
    project = arguments.source / "ios/app"
    output = arguments.output_dir.resolve()
    if output.exists() and any(output.iterdir()):
        raise ValueError(f"Refusing to mix a new package with existing files in {output}")
    output.mkdir(parents=True, exist_ok=True)
    archive = output / "NeriPlayer.xcarchive"
    subprocess.run([
        "xcodebuild", "archive", "-project", project / "NeriPlayer.xcodeproj", "-scheme", "NeriPlayer",
        "-configuration", "Release", "-destination", "generic/platform=iOS", "-archivePath", archive,
        *arguments.xcodebuild, "CODE_SIGNING_ALLOWED=NO", f"NERI_BUILD_VERSION={arguments.version}",
        f"CURRENT_PROJECT_VERSION={bundle_version(arguments.timestamp)}",
    ], check=True)
    app = archive / "Products/Applications/NeriPlayer.app"
    sign_ad_hoc(app, project / "Config/NeriPlayer.entitlements")
    ipa = output / ipa_name(arguments.version)
    package(app, ipa)
    details = verify(ipa)
    shutil.make_archive(str(output / f"NeriPlayer-iOS-symbols-{arguments.version}"), "zip", archive / "dSYMs")
    shutil.rmtree(archive)
    print(f"Packaged {details['name']}: {details['size'] / 1e6:.1f} MB, iOS {details['minimum_os']} or later, "
          f"SHA-256 {details['sha256']}")


def release(arguments):
    packages = sorted(arguments.ipa_dir.glob("*.ipa"))
    if len(packages) != 1:
        raise ValueError(f"Expected one IPA in {arguments.ipa_dir}, found {len(packages)}")
    details = verify(packages[0])
    commit, timestamp = VERSION_PATTERN.fullmatch(details["version"]).groups()
    if not arguments.expected_sha.startswith(commit) or timestamp != arguments.expected_timestamp:
        raise ValueError(f"{details['name']} does not belong to {arguments.expected_sha} at {arguments.expected_timestamp}")
    destination = arguments.assets_dir / details["name"]
    if destination.exists():
        raise ValueError(f"{destination} already exists")
    shutil.copyfile(packages[0], destination)
    with arguments.notes_file.open("a", encoding="utf-8") as stream:
        stream.write("\n".join([
            "", "", "## iPhone / iPad（预览版 / Preview）", "",
            f"`{details['name']}`，iOS / iPadOS {details['minimum_os']}+",
            "",
            f"iOS 版还没有经过充分测试。它没有苹果的签名，要先用自己的 Apple ID 签名才能安装，[安装方法]({GUIDE})。"
            f"遇到问题请[及时反馈]({FEEDBACK})。",
            "",
            f"The iOS version has not been tested thoroughly. It is not signed by Apple, so you sign it with your own "
            f"Apple ID before installing. Please [report problems]({FEEDBACK}).",
            "", f"SHA-256: `{details['sha256']}`", "",
        ]))
    print(f"Added {details['name']}")


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    build_parser = commands.add_parser("build")
    build_parser.add_argument("--version", required=True, help="commit and MMDDHHMM, e.g. 2a65d90ba.12240820")
    build_parser.add_argument("--timestamp", type=int, required=True, help="build time in epoch milliseconds")
    build_parser.add_argument("--source", type=Path, default=Path("."))
    build_parser.add_argument("--output-dir", type=Path, default=Path("ipa-output"))
    build_parser.add_argument("xcodebuild", nargs="*", help="more xcodebuild options, after --")
    build_parser.set_defaults(handler=build)
    release_parser = commands.add_parser("release")
    release_parser.add_argument("--ipa-dir", type=Path, required=True)
    release_parser.add_argument("--assets-dir", type=Path, required=True)
    release_parser.add_argument("--notes-file", type=Path, required=True)
    release_parser.add_argument("--expected-sha", required=True)
    release_parser.add_argument("--expected-timestamp", required=True)
    release_parser.set_defaults(handler=release)
    arguments = parser.parse_args(argv)
    try:
        arguments.handler(arguments)
    except (ValueError, OSError, KeyError, zipfile.BadZipFile, subprocess.CalledProcessError) as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
