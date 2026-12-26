"""Run a Gradle command and rerun it only when the build failed while downloading from the network.

Compilation, test and lint failures are returned as they are; only the failure report Gradle prints after
"What went wrong" is classified, so test output that merely mentions a network error never causes a rerun.
"""

import argparse
import re
import subprocess
import sys
import time

FAILURE_START = re.compile(r"^(?:\* What went wrong:|FAILURE: Build failed)")
NETWORK_FAILURE = re.compile(
    r"Could not (?:download|GET|HEAD) |"
    r"Received status code (?:429|5\d\d)|"
    r"(?:Connect|Read|connect) timed out|"
    r"(?:SocketTimeout|UnknownHost|NoRouteToHost|SSLHandshake|SSL|Connect|SocketException|HttpHost[A-Za-z]*)Exception|"
    r"Connection reset|Remote host terminated the handshake|Premature end of Content-Length"
)


def failed_on_network(lines) -> bool:
    in_failure = False
    for line in lines:
        in_failure = in_failure or bool(FAILURE_START.search(line))
        if in_failure and NETWORK_FAILURE.search(line):
            return True
    return False


def run_once(command: list[str]) -> tuple[int, bool]:
    with subprocess.Popen(command, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True,
                          errors="replace", bufsize=1) as process:
        report = []
        for line in process.stdout:
            sys.stdout.write(line)
            # 不逐行刷新的话，CI 日志会憋到缓冲区写满才出现，时间戳也全部挤在一起
            sys.stdout.flush()
            if report or FAILURE_START.search(line):
                report.append(line)
        return process.wait(), failed_on_network(report)


def main(argv=None, run=run_once, sleep=time.sleep) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--attempts", type=int, default=3)
    parser.add_argument("--delay", type=int, default=30, help="seconds before the first rerun; doubles each time")
    parser.add_argument("command", nargs=argparse.REMAINDER)
    args = parser.parse_args(argv)
    command = args.command[1:] if args.command[:1] == ["--"] else args.command
    if not command or args.attempts < 1 or args.delay < 0:
        parser.error("a command, at least one attempt and a non-negative delay are required")
    for attempt in range(1, args.attempts + 1):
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
