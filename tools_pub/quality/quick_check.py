"""Run every check that can answer within minutes and list all problems at once.

The same command runs before a push and as the first CI job. Without --tests it needs no Android SDK and takes
seconds: structure, budgets and what Change guard looks at. With --tests it also compiles and runs the unit tests of the
changed library modules (with their CRAP gate) and the app tests that mention changed code. It does not replace the
full test, lint and emulator jobs.
"""

import argparse
from concurrent.futures import ThreadPoolExecutor
import os
from pathlib import Path
import re
import subprocess
import sys
import time

import guard_tool
from change_scope import COMPILED, TEST_SOURCE, changed_files, merge_base, module_of, modules, related_tests


STRUCTURE = ("module_boundaries.py", "function_length.py", "domain_dependency_budget.py", "god_objects.py",
             "reflection_budget.py", "maintainability_score.py", "module_graph.py")
APP_TEST_LIMIT = 80
CRAP_TASK = re.compile(r'"verifyCrap"|android\.module-quality')


def run_script(root, script, *arguments):
    result = subprocess.run([sys.executable, "-B", str(root / "tools_pub/quality" / script), *arguments], cwd=root,
                            capture_output=True, text=True, encoding="utf-8", errors="replace")
    return script, result.returncode, (result.stdout + result.stderr).strip()


def guard(root, base, title):
    """Compare the commits like the job Change guard does; return [(name, exit code, output)]."""
    try:
        command = guard_tool.command(root, ["check", "--root", str(root), "--base", base, "--title", title])
        done = subprocess.run(command, cwd=root, capture_output=True, text=True, encoding="utf-8", errors="replace")
        general = "NeriGuard", done.returncode, (done.stdout + done.stderr).strip()
    except (OSError, RuntimeError) as error:
        # 没跑成不等于没问题
        general = "NeriGuard", 2, str(error)
    return [general, run_script(root, "project_guard.py", "--root", str(root), "--base", base)]


def structure(root):
    with ThreadPoolExecutor(len(STRUCTURE)) as pool:
        return list(pool.map(lambda script: run_script(root, script, "--root", str(root)), STRUCTURE))


def module_tasks(root, module, directory):
    """Return the unit test tasks of a library: with its CRAP gate where it has one."""
    if not (root / directory / "src/test").is_dir():
        return []
    script = root / directory / "build.gradle.kts"
    text = script.read_text(encoding="utf-8") if script.is_file() else ""
    tasks = [f"{module}:verifyCrap" if CRAP_TASK.search(text) else f"{module}:testDebugUnitTest"]
    if "android.sync-integration-quality" in text:
        tasks.append(f"{module}:verifySyncIntegrationCrap")
    return tasks


def gradle_tasks(root, changes):
    """Return (tasks, notes) for the modules a change touches."""
    known = modules(root)
    touched = {}
    for change in changes:
        # 挪走文件时，原来的模块也可能编译不过
        for path in filter(None, change):
            module = module_of(path, known)
            if module and (COMPILED.search(path) or TEST_SOURCE.search(path)):
                touched.setdefault(module, set()).add(path)
    if not touched:
        return [], ["No module sources changed; there are no unit tests to run early."]
    # 测试夹具供别的模块使用，它们的测试也要跑
    for module in [module for module, paths in touched.items() if any("/src/testFixtures/" in path for path in paths)]:
        for other, directory in known.items():
            script = root / directory / "build.gradle.kts"
            if script.is_file() and f'testFixtures(project("{module}"))' in script.read_text(encoding="utf-8"):
                touched.setdefault(other, set())
    tasks, notes = [], []
    for module in sorted(set(touched) - {":app"}):
        tasks += module_tasks(root, module, known[module])
    classes = related_tests(root, changes, ":app", "app")
    if len(classes) > APP_TEST_LIMIT:
        notes.append(f"{len(classes)} app test classes mention the changed code; running the first {APP_TEST_LIMIT}. "
                     "The full test job runs the rest.")
        changed = {Path(new).stem for _, new in changes if new and TEST_SOURCE.search(new)}
        classes = sorted(classes, key=lambda name: name.rsplit(".", 1)[-1] not in changed)[:APP_TEST_LIMIT]
    if classes:
        tasks.append(":app:testDebugUnitTest")
        for name in sorted(classes):
            tasks += ["--tests", name]
    elif any(TEST_SOURCE.search(path) or not (root / path).is_file() for path in touched.get(":app", ())):
        notes.append("No app test mentions what changed, but tests or code left or changed; only checking that all tests still compile.")
        tasks.append(":app:compileDebugUnitTestKotlin")
    else:
        # 库的接口变了，应用可能编译不过
        tasks.append(":app:compileDebugKotlin")
    return tasks, notes


def run_tests(root, changes, extra):
    """Compile and test what the change touches; return the exit code of Gradle."""
    tasks, notes = gradle_tasks(root, changes)
    for note in notes:
        print(note)
    if not tasks:
        return 0
    print("Running " + " ".join(tasks[:12]) + (" …" if len(tasks) > 12 else ""), flush=True)
    log = root / "build/reports/quick-check/gradle.log"
    log.parent.mkdir(parents=True, exist_ok=True)
    started = time.time()
    command = [str(root / ("gradlew.bat" if os.name == "nt" else "gradlew")), "--continue", *extra, *tasks]
    if os.environ.get("GITHUB_ACTIONS"):
        # CI 上下载偶尔失败，重跑的规则和完整测试用同一份
        command = [sys.executable, "-B", str(root / ".github/scripts/retry_on_network_failure.py"), "--log", str(log), "--", *command]
        code = subprocess.run(command, cwd=root, stdin=subprocess.DEVNULL).returncode
    else:
        with log.open("w", encoding="utf-8") as output:
            code = subprocess.run(command, cwd=root, stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.STDOUT).returncode
    subprocess.run([sys.executable, "-B", str(root / ".github/scripts/ci_failures.py"), "--root", str(root), "--log", str(log),
                    "--since", str(started)])
    if code:
        print(f"Full log: {log}")
    return code


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--root", type=Path, default=Path(__file__).resolve().parents[2])
    parser.add_argument("--base", default="origin/master")
    parser.add_argument("--title", default=os.environ.get("PR_TITLE", ""), help="planned pull request title")
    parser.add_argument("--tests", action="store_true", help="also compile and run the affected unit tests")
    parser.add_argument("--only-tests", action="store_true", help="skip structure and guard, which CI runs in jobs of their own")
    parser.add_argument("--print-tasks", action="store_true", help="only print the Gradle arguments, one per line")
    parser.add_argument("gradle", nargs="*", help="extra Gradle arguments after --")
    arguments = parser.parse_args(argv)
    root = arguments.root.resolve()
    base = merge_base(root, arguments.base, "HEAD")
    changes = changed_files(root, base)
    if arguments.print_tasks:
        tasks, notes = gradle_tasks(root, changes)
        for note in notes:
            print(note, file=sys.stderr)
        print("\n".join(tasks))
        return 0
    if arguments.only_tests:
        return 1 if run_tests(root, changes, arguments.gradle) else 0
    failed = []
    with ThreadPoolExecutor(2) as pool:
        guarding = pool.submit(guard, root, base, arguments.title)
        for script, code, output in structure(root):
            if code:
                failed.append(script)
                print(f"\n✗ {script}\n{output}")
        for script, code, output in guarding.result():
            if code:
                failed.append(script)
            print(f"\n{'✗' if code else '✓'} {script} (committed changes only)\n{output}")
    if not arguments.tests:
        print(f"\n{'✗ ' + ', '.join(failed) if failed else '✓ structure and guard'}; add --tests to run the affected unit tests")
        return 1 if failed else 0
    code = run_tests(root, changes, arguments.gradle)
    print("✗ see above" if code or failed else "✓ structure, guard and affected unit tests")
    return 1 if code or failed else 0


if __name__ == "__main__":
    # 中文 Windows 的控制台不认识 ✓ 和 ✗
    sys.stdout.reconfigure(errors="replace")
    sys.exit(main())
