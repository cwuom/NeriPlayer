#!/usr/bin/env python3
"""Build the mod script engine for this machine so JVM unit tests can load it.

A missing compiler is not an error: the tests that need the library skip themselves.
Source that does not compile is one, otherwise the tests would run against an old library.
"""

import argparse
import pathlib
import shutil
import subprocess
import sys


def run(command: list[str]) -> bool:
    result = subprocess.run(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
    if result.returncode != 0:
        print(result.stdout, file=sys.stderr)
    return result.returncode == 0


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=pathlib.Path, required=True)
    parser.add_argument("--output", type=pathlib.Path, required=True)
    arguments = parser.parse_args()

    if shutil.which("cmake") is None or not any(shutil.which(name) for name in ("c++", "clang++", "g++", "cl")):
        print("cmake or a compiler was not found, tests that need the script engine will be skipped", file=sys.stderr)
        return 0
    build = arguments.output / "cmake"
    configure = ["cmake", "-S", str(arguments.source), "-B", str(build), "-DCMAKE_BUILD_TYPE=Release"]
    if shutil.which("ninja") is not None and not (build / "CMakeCache.txt").exists():
        configure += ["-G", "Ninja"]
    if not run(configure) or not run(["cmake", "--build", str(build), "--parallel", "4"]):
        return 1
    # 多配置生成器会把产物放进子目录，统一复制到固定位置
    for pattern in ("libneri_mod.*", "neri_mod.dll"):
        for library in build.rglob(pattern):
            if library.suffix in {".so", ".dylib", ".dll"}:
                shutil.copy2(library, arguments.output / library.name)
    return 0


if __name__ == "__main__":
    sys.exit(main())
