"""Verify the emulator payload before handing the SDK to the emulator runner."""

import os
from pathlib import Path
import subprocess
import sys


PROBE_TIMEOUT_SECONDS = 30
SDK_OPERATION_TIMEOUT_SECONDS = 600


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


def prepare_emulator(sdk: Path):
    if emulator_ready(sdk):
        return
    installer = sdk / "cmdline-tools/latest/bin/sdkmanager"
    if not installer.is_file():
        raise OSError(f"SDK manager is unavailable: {installer}")
    print("::warning::Emulator SDK payload is incomplete; repairing it once", flush=True)
    # sdkmanager 会把残留元数据视为安装成功，必须先卸载才能重新下载实际文件
    env = dict(os.environ, ANDROID_HOME=str(sdk), ANDROID_SDK_ROOT=str(sdk))
    package = sdk / "emulator"
    installed = any((package / name).is_file() for name in ["package.xml", "source.properties"])
    operations = ["--uninstall", "--install"] if installed else ["--install"]
    for operation in operations:
        subprocess.run([str(installer), f"--sdk_root={sdk}", operation, "emulator"],
                       env=env, input="y\n" * 64, text=True, check=True,
                       timeout=SDK_OPERATION_TIMEOUT_SECONDS)
    if not emulator_ready(sdk):
        raise OSError("Emulator package is still unusable after reinstalling it")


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
