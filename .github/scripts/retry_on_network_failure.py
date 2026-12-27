"""Run a Gradle command and rerun it only when the build failed while downloading from the network.

Compilation, test and lint failures are returned as they are; only the failure report Gradle prints after
"What went wrong" is classified, so test output that merely mentions a network error never causes a rerun.
"""

import argparse
from pathlib import Path
import re
import subprocess
import sys
import time

FAILURE_START = re.compile(r"^(?:\* What went wrong:|FAILURE: Build (?:failed|completed))")
ONE_FAILURE = re.compile(r"^\* What went wrong:", re.MULTILINE)
NETWORK_FAILURE = re.compile(
    r"Could not (?:download|GET|HEAD) |"
    r"Received status code (?:429|5\d\d)|"
    r"(?:Connect|Read|connect) timed out|"
    r"(?:SocketTimeout|UnknownHost|NoRouteToHost|SSLHandshake|SSL|Connect|SocketException|HttpHost[A-Za-z]*)Exception|"
    r"Connection reset|Remote host terminated the handshake|Premature end of Content-Length"
)


def failed_on_network(lines) -> bool:
    start = next((index for index, line in enumerate(lines) if FAILURE_START.search(line)), None)
    if start is None:
        return False
    text = "\n".join(line.rstrip("\n") for line in lines[start:])
    # --continue 会一次报出多个失败；只要有一个不是网络问题就不重跑，否则偶发失败的测试会在重跑时消失
    failures = ONE_FAILURE.split(text)[1:] or [text]
    return all(NETWORK_FAILURE.search(failure) for failure in failures)


def run_once(command: list[str], log=None) -> tuple[int, bool]:
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          errors="replace", bufsize=1) as process:
        report = []
        for line in process.stdout:
            sys.stdout.write(line)
            # 不逐行刷新的话，CI 日志会憋到缓冲区写满才出现，时间戳也全部挤在一起
            sys.stdout.flush()
            if log:
                log.write(line)
            if report or FAILURE_START.search(line):
                report.append(line)
        return process.wait(), failed_on_network(report)


def main(argv=None, run=run_once, sleep=time.sleep) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--attempts", type=int, default=3)
    parser.add_argument("--delay", type=int, default=30, help="seconds before the first rerun; doubles each time")
    parser.add_argument("--log", type=Path, help="also save the output, for ci_failures.py")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args(argv)
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command or args.attempts < 1 or args.delay < 0:
        parser.error("a command, at least one attempt and a non-negative delay are required")
    if args.log:
        args.log.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(1, args.attempts + 1):
        if args.log:
            # 重跑时覆盖上一轮，网络失败那一轮的内容不算代码问题
            with args.log.open("w", encoding="utf-8") as log:
                result, network = run(command, log)
        else:
            result, network = run(command)
        if not result or not network:
            return result
        if attempt == args.attempts:
            print(f"::error title=Network failure::Gradle still failed to download after {attempt} attempts",
                  flush=True)
            return result
        delay = args.delay * 2 ** (attempt - 1)
        print(f"::warning title=Network failure::Gradle failed while downloading; rerunning in {delay}s "
              f"(attempt {attempt + 1}/{args.attempts})", flush=True)
        sleep(delay)
    return 1


if __name__ == "__main__":
    sys.exit(main())
