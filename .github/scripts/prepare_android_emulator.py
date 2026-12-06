"""Verify the emulator payload before handing the SDK to the emulator runner."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys


PROBE_TIMEOUT_SECONDS = 30
SDK_OPERATION_TIMEOUT_SECONDS = 600
# sdkmanager 遇到不认识的非空目标目录时会改装到 emulator-2、emulator-3……
PAYLOAD_DIRECTORY = re.compile(r"emulator(-[0-9]+)?")


def emulator_ready(sdk: Path) -> bool:
    binary = sdk / "emulator/emulator"
    hardware = sdk / "emulator/lib/hardware-properties.ini"
    if not binary.is_file() or not os.access(binary, os.X_OK):
        print(f"Emulator executable is missing or not executable: {binary}", flush=True)
        return False
    try:
        if not hardware.read_bytes():
            print(f"Emulator hardware properties are empty: {hardware}", flush=True)
            return False
        # 与 CI 的无窗口启动一致，避免探测 GUI 程序才需要的宿主库
        probe = subprocess.run([str(binary), "-no-window", "-version"], capture_output=True, text=True,
                               timeout=PROBE_TIMEOUT_SECONDS)
    except (OSError, subprocess.TimeoutExpired) as error:
        print(f"Emulator payload probe failed: {error}", flush=True)
        return False
    if probe.returncode:
        print(f"Emulator version probe exited {probe.returncode}:\n{probe.stdout}{probe.stderr}", flush=True)
        return False
    print(probe.stdout.strip() or "Emulator version probe passed", flush=True)
    return True


def payload_directories(sdk: Path) -> list[Path]:
    return sorted(path for path in sdk.iterdir() if PAYLOAD_DIRECTORY.fullmatch(path.name))


def describe(path: Path) -> str:
    if path.is_symlink():
        return f"{path} -> {os.readlink(path)}"
    if not path.is_dir():
        return f"{path} (file)"
    entries = sorted(entry.name for entry in path.iterdir())
    more = f", +{len(entries) - 12} more" if len(entries) > 12 else ""
    return f"{path}/ [{', '.join(entries[:12]) or 'empty'}{more}]"


def prepare_emulator(sdk: Path):
    if emulator_ready(sdk):
        return
    installer = sdk / "cmdline-tools/latest/bin/sdkmanager"
    if not installer.is_file():
        raise OSError(f"SDK manager is unavailable: {installer}")
    print("::warning::Emulator SDK payload is incomplete; repairing it once", flush=True)
    # 残留元数据会让 sdkmanager 当成已安装而跳过下载，没有元数据的残留目录又会让它装到 emulator-2，
    # 两种情况下 emulator/emulator 都还是缺的，所以先删掉全部残留再原地安装
    for path in payload_directories(sdk):
        print(f"Removing stale emulator payload {describe(path)}", flush=True)
        if path.is_symlink() or not path.is_dir():
            path.unlink()
        else:
            shutil.rmtree(path)
    env = dict(os.environ, ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
    subprocess.run([str(installer), f"--sdk_root={sdk}", "--install", "emulator"],
                   env=env, input="y\n" * 64, text=True, check=True,
                   timeout=SDK_OPERATION_TIMEOUT_SECONDS)
    if not emulator_ready(sdk):
        found = "; ".join(describe(path) for path in payload_directories(sdk)) or "none"
        raise OSError(f"Emulator package is still unusable after reinstalling it; emulator directories: {found}")


def main() -> int:
    # runner 从 ANDROID_HOME 启动 emulator，不能修复另一套 SDK
    value = os.environ.get("ANDROID_HOME") or os.environ.get("ANDROID_SDK_ROOT")
    if not value:
        print("::error::ANDROID_HOME or ANDROID_SDK_ROOT must select an Android SDK", file=sys.stderr)
        return 1
    try:
        prepare_emulator(Path(value).resolve())
    except (OSError, subprocess.SubprocessError) as error:
        print(f"::error::Emulator SDK preparation failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
