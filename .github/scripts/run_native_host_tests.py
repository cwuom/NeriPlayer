"""run the same Native host checks before CI packaging and releases"""

import argparse
from pathlib import Path
import subprocess
import sys


def run_host_tests(root: Path, usb_profiles: list[str], dsp_sanitizers: list[str], command=subprocess.run):
    root = root.resolve()

    def run(arguments, report: Path):
        report.parent.mkdir(parents=True, exist_ok=True)
        result = command(arguments, cwd=root, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True)
        print(result.stdout or "", end="", flush=True)
        with report.open("a", encoding="utf-8") as output:
            output.write(result.stdout or "")
        result.check_returncode()

    if usb_profiles:
        tool = root / "tools_pub/usb-async-lab"
        manifests = [root / path for path in (
            "modules/native/src/main/cpp/tests/usb/config/run-manifest.example.yaml",
            "app/src/main/cpp/tests/usb/config/run-manifest.example.yaml",
        )]
        manifest = next((path for path in manifests if path.is_file()), None)
        if (manifest is not None) != tool.is_file():
            raise ValueError("Native USB host runner or manifest is missing")
        if manifest is not None:
            for profile in usb_profiles:
                run([str(tool), "host-test", "--manifest", str(manifest), "--profile", profile],
                    root / f"build/reports/native-usb/{profile}/host-test.log")
        else:
            print("::notice::This target ref predates the Native USB host tests")

    if dsp_sanitizers:
        cpp_roots = [root / path for path in ("modules/native/src/main/cpp", "app/src/main/cpp")]
        cpp = next((path for path in cpp_roots if (path / "dsp").is_dir()), None)
        if cpp is None:
            print("::notice::This target ref predates the Native DSP engine")
            return
        source = cpp / "tests/dsp"
        if not (source / "CMakeLists.txt").is_file():
            raise ValueError("Native DSP host test configuration is missing")
        for sanitizer in dsp_sanitizers:
            build = root / "build/native-dsp" / sanitizer
            report = root / "build/reports/native-dsp" / sanitizer
            log = report / "host-test.log"
            log.unlink(missing_ok=True)
            run(["cmake", "-S", str(source), "-B", str(build), "-G", "Ninja",
                 "-DCMAKE_BUILD_TYPE=Release", f"-DDSP_TEST_SANITIZER={sanitizer}"], log)
            run(["cmake", "--build", str(build), "--parallel", "2"], log)
            run(["ctest", "--test-dir", str(build), "--output-on-failure", "--no-tests=error",
                 "--output-junit", str(report / "ctest.xml")], log)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path("."))
    parser.add_argument("--usb-profile", action="append", default=[],
                        choices=("release-werror-asserts", "asan-ubsan", "tsan"))
    parser.add_argument("--dsp-sanitizer", action="append", default=[], choices=("none", "asan-ubsan"))
    args = parser.parse_args()
    if not args.usb_profile and not args.dsp_sanitizer:
        parser.error("at least one USB profile or DSP sanitizer is required")
    try:
        run_host_tests(args.root, args.usb_profile, args.dsp_sanitizer)
    except (OSError, ValueError, subprocess.CalledProcessError) as failure:
        print(f"Native host gate failed: {failure}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
