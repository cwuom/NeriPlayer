"""Verify the emulator payload before handing the SDK to the emulator runner."""

import os
from pathlib import Path
import re
import shutil
import subprocess
import sys
import time


PROBE_TIMEOUT_SECONDS = 30
SDK_OPERATION_TIMEOUT_SECONDS = 600
# sdkmanager 遇到不认识的非空目标目录时会改装到 emulator-2、emulator-3……
PAYLOAD_DIRECTORY = re.compile(r"emulator(-[0-9]+)?")
PROC_ROOT = Path("/proc")
GRADLE_DAEMON_MAIN = b"org.gradle.launcher.daemon.bootstrap.GradleDaemon"
GRADLE_EXIT_TIMEOUT_SECONDS = 180
GRADLE_EXIT_POLL_SECONDS = 0.5


def gradle_daemons(proc: Path) -> list[int]:
    if not proc.is_dir():
        return []
    found = []
    for entry in proc.iterdir():
        if not entry.name.isdigit():
            continue
        try:
            arguments = (entry / "cmdline").read_bytes().split(b"\0")
        except OSError:
            continue
        if os.path.basename(arguments[0]) == b"java" and GRADLE_DAEMON_MAIN in arguments:
            found.append(int(entry.name))
    return sorted(found)


def wait_for_gradle_daemons(proc: Path, timeout: float, poll: float):
    # --no-daemon 构建的一次性 daemon 在客户端返回后还要几秒才退出，CI 上这段时间里刚装进 SDK 的文件被删掉过；
    # 只等不杀，避免打断它对 Gradle 缓存的收尾写入
    daemons = gradle_daemons(proc)
    if not daemons:
        return
    print(f"Waiting up to {timeout:g}s for Gradle daemon {daemons} to exit before changing the SDK", flush=True)
    started = time.monotonic()
    while daemons and time.monotonic() - started < timeout:
        time.sleep(poll)
        daemons = gradle_daemons(proc)
    waited = time.monotonic() - started
    if daemons:
        print(f"::warning::Gradle daemon {daemons} is still running after {waited:.0f}s; continuing", flush=True)
    else:
        print(f"Gradle daemon exited after {waited:.1f}s", flush=True)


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
    # 放在检查之前：后续 emulator runner 也会用 sdkmanager 安装系统镜像
    wait_for_gradle_daemons(PROC_ROOT, GRADLE_EXIT_TIMEOUT_SECONDS, GRADLE_EXIT_POLL_SECONDS)
    try:
        prepare_emulator(Path(value).resolve())
    except (OSError, subprocess.SubprocessError) as error:
        print(f"::error::Emulator SDK preparation failed: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
