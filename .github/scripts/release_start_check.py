"""Install the shrunk release APK on the connected emulator and start it twice.

Unit and emulator tests use packages that were not shrunk, so a class or resource that R8 removed by mistake
only shows up here. The APK is signed with a throwaway key first: pull requests build it unsigned.
"""

import argparse
import os
from pathlib import Path
import re
import subprocess
import sys
import tempfile
import time
import zipfile

PACKAGE = "moe.ouom.neriplayer"
ACTIVITY = f"{PACKAGE}/{PACKAGE}.activity.MainActivity"
PASSWORD = "throwaway"
# 每次启动前写进日志：清空日志可能失败，靠它分清哪些行是这次启动的
LOG_MARK = "NeriReleaseCheck"


def run(command, check=True, timeout=60) -> str:
    """Return what the command printed. With check a failure raises; without it a timeout only shows in the text."""
    name = Path(str(command[0])).name
    try:
        result = subprocess.run([str(part) for part in command], stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                text=True, errors="replace", timeout=timeout)
    except subprocess.TimeoutExpired as expired:
        printed = expired.output or ""
        # 超时时拿到的输出是字节，即使要的是文字
        printed = printed.decode(errors="replace") if isinstance(printed, bytes) else printed
        message = f"Error: {name} did not finish within {timeout} s\n{printed}"
        if check:
            raise RuntimeError(message) from expired
        return message
    if check and result.returncode:
        raise RuntimeError(f"{name} failed with {result.returncode}:\n{result.stdout}")
    return result.stdout


def device_abis() -> list[str]:
    """Return the ABIs of the device, best first. An emulator can drop out for a moment between two checks."""
    run(["adb", "wait-for-device"])
    return run(["adb", "shell", "getprop", "ro.product.cpu.abilist"]).strip().split(",")


def apk_abis(apk: Path) -> set[str]:
    with zipfile.ZipFile(apk) as archive:
        return {match.group(1) for name in archive.namelist() if (match := re.match(r"lib/([^/]+)/", name))}


def choose_apk(apks: list[Path], supported: list[str]) -> Path:
    """Return the APK for the ABI the device prefers; an arm64 APK runs on x86_64 images that translate it."""
    for abi in supported:
        for apk in sorted(apks):
            if abi in apk_abis(apk):
                return apk
    raise RuntimeError(f"No APK in {[apk.name for apk in apks]} supports the device ABIs {supported}")


def sign(apk: Path, directory: Path, android_home: Path) -> Path:
    signers = sorted((android_home / "build-tools").glob("*/apksigner"),
                     key=lambda path: [int(part) for part in re.findall(r"\d+", path.parent.name)])
    if not signers:
        raise RuntimeError(f"No apksigner in {android_home}/build-tools")
    # 新旧两个包可能同名，不能签到同一个文件里
    keystore, signed = directory / "throwaway.jks", directory / f"signed-{len(list(directory.glob('signed-*')))}-{apk.name}"
    # 同一个目录里的安装包用同一把钥匙，新版才能覆盖安装旧版
    if not keystore.exists():
        run(["keytool", "-genkeypair", "-keystore", keystore, "-storepass", PASSWORD, "-keypass", PASSWORD,
             "-alias", "start", "-keyalg", "RSA", "-keysize", "2048", "-validity", "2", "-dname", "CN=start check"])
    run([signers[-1], "sign", "--ks", keystore, "--ks-pass", f"pass:{PASSWORD}", "--out", signed, apk])
    return signed


def start_problem(launch: str, pid: str, activities: str, crashes: str) -> str | None:
    """Return why a start counts as failed, or None. A caught crash dialog keeps no process, so all signs are read."""
    if "Error" in launch or "Exception" in launch:
        return f"the launcher reported: {launch.strip()}"
    if PACKAGE in crashes:
        return "the app crashed"
    # adb 出错时返回的是报错文字，不能当成进程号
    if not re.fullmatch(r"\d+( \d+)*", pid.strip()):
        return f"the process is gone: {pid.strip() or 'no process id'}"
    if not re.search(rf"ResumedActivity.*{re.escape(PACKAGE)}/", activities):
        return "no screen of the app is in front"
    return None


def save_evidence(name: str, output: Path, adb=run) -> None:
    """Keep the log and a screenshot; a device that no longer answers must not hide the problem found before."""
    (output / f"{name}-log.txt").write_text(adb(["adb", "logcat", "-d"], False), encoding="utf-8")
    # 每轮用自己的文件名，截图失败时不会拿到上一轮的画面
    adb(["adb", "shell", "screencap", "-p", f"/data/local/tmp/{name}.png"], False)
    adb(["adb", "pull", f"/data/local/tmp/{name}.png", output / f"{name}.png"], False)


def start_once(name: str, output: Path, seconds: int, adb=run, sleep=time.sleep) -> str | None:
    launch = crashes = ""
    try:
        adb(["adb", "shell", "am", "force-stop", PACKAGE])
        adb(["adb", "logcat", "-b", "all", "-c"], False)
        adb(["adb", "shell", "log", "-t", LOG_MARK, name])
        launch = adb(["adb", "shell", "am", "start", "-W", "-n", ACTIVITY], False)
        sleep(seconds)
        # 读不到崩溃记录或界面状态也算失败，不能当成没有崩溃；pidof 找不到进程时本来就返回非零
        crashes = adb(["adb", "logcat", "-b", "crash", "-d"])
        problem = start_problem(launch, adb(["adb", "shell", "pidof", PACKAGE], False),
                                adb(["adb", "shell", "dumpsys", "activity", "activities"]), crashes)
    except RuntimeError as error:
        problem = f"the start could not be checked: {error}"
    save_evidence(name, output, adb)
    if problem:
        report = f"{name}: {problem}\n{launch}\n{crashes}"
        (output / f"{name}-problem.txt").write_text(report, encoding="utf-8")
        print(f"::error title=Release package start::{report}", flush=True)
    return problem


def main(argv=None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--apk-dir", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    parser.add_argument("--seconds", type=int, default=20, help="how long the app has to stay up after a start")
    arguments = parser.parse_args(argv)
    arguments.output.mkdir(parents=True, exist_ok=True)
    supported = device_abis()
    apk = choose_apk(list(arguments.apk_dir.rglob("*.apk")), supported)
    print(f"Starting {apk.name} on a device with {supported}", flush=True)
    with tempfile.TemporaryDirectory() as directory:
        signed = sign(apk, Path(directory), Path(os.environ["ANDROID_HOME"]))
        try:
            run(["adb", "install", "-r", signed], timeout=300)
        except RuntimeError:
            save_evidence("install", arguments.output)
            raise
    # 第一次从空白数据启动，第二次带着第一次写下的数据库和设置启动
    problems = [start_once(name, arguments.output, arguments.seconds) for name in ("first-start", "second-start")]
    if any(problems):
        return 1
    print("The release package started twice and stayed in front", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
