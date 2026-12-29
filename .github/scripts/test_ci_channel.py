"""Run the step that replaces the rolling ci-build release against a fake `gh` that can lose its connection."""

import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import textwrap
import unittest


WORKFLOW = Path(__file__).parents[1] / "workflows/android_ci.yml"
STEP = "      - name: Publish to the rolling CI release\n"
# $STATE/assets 是发布页上的文件，空文件表示只传了一半；命令匹配 $LOSE 之后一直断网
FAKE_GH = r'''#!/bin/bash
[[ -n "$LOSE" && "$*" == *$LOSE* ]] && touch "$STATE/lost"
number() { echo "${1//[^0-9]/}"; }
case "$1 $2" in
  "release upload")
    for file in "${@:4}"; do
      [[ "$file" == --repo ]] && break
      name="$(basename "$file")"
      rm -f "$STATE/assets/$name"
      if [[ ! -e "$STATE/lost" ]]; then cp "$file" "$STATE/assets/$name"
      elif [[ -n "$HALF" ]]; then : > "$STATE/assets/$name"; fi
    done;;
esac
[[ -e "$STATE/lost" ]] && exit 1
case "$*" in
  "release view"*"--json assets"*)
    for file in "$STATE"/assets/*; do
      [[ -s "$file" ]] && echo "uploaded ${file##*/}" || echo "starter ${file##*/}"
    done;;
  "release download"*)
    [[ -s "$STATE/assets/build-metadata.json" ]] || exit 1
    cp "$STATE/assets/build-metadata.json" "$RUNNER_TEMP/ci-channel-current/";;
  "release delete-asset"*) rm "$STATE/assets/$4";;
  *"/commits/ci-build"*) cat "$STATE/tag";;
  *"/compare/"*)
    range="${2##*/}"; from="$(number "${range%%...*}")"; to="$(number "${range##*...}")"
    (( to < from )) && echo behind || { (( to == from )) && echo identical || echo ahead; };;
  *"/git/refs/tags/ci-build"*) [[ "$*" =~ sha=([a-z0-9]+) ]] && echo "${BASH_REMATCH[1]}" > "$STATE/tag";;
esac
exit 0
'''


def publish_script():
    lines = WORKFLOW.read_text(encoding="utf-8").split(STEP, 1)[1].split("        run: |\n", 1)[1].splitlines(True)
    end = next((index for index, line in enumerate(lines) if line.strip() and not line.startswith(" " * 10)), len(lines))
    return textwrap.dedent("".join(lines[:end]))


class CiChannelTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.clock = 0
        self.state = self.root / "state"
        self.tools = self.root / "tools"
        self.tools.mkdir()
        for name, text in {"gh": FAKE_GH, "sleep": "#!/bin/bash\n"}.items():
            (self.tools / name).write_text(text)
            (self.tools / name).chmod(0o755)
        self.script = publish_script()
        self.reset()

    def reset(self):
        shutil.rmtree(self.state, ignore_errors=True)
        (self.state / "assets").mkdir(parents=True)
        (self.state / "tag").write_text("c0\n")
        self.write(self.state / "assets", 0)

    def write(self, directory, commit):
        self.clock += 1
        metadata = {"build_version": f"v{commit}", "build_timestamp": self.clock, "target_sha": f"c{commit}"}
        (directory / "build-metadata.json").write_text(json.dumps(metadata))
        for name in ("SHA256SUMS.txt", "build-metadata.txt", f"NeriPlayer-v{commit}.apk"):
            (directory / name).write_text(str(commit))

    def publish(self, commit, lose="", half=False):
        """Run the step for one commit; the connection breaks at the first command that contains `lose`."""
        with tempfile.TemporaryDirectory(dir=self.root) as run:
            output = Path(run) / "build/ci-channel"
            output.mkdir(parents=True)
            self.write(output, commit)
            (self.state / "lost").unlink(missing_ok=True)
            result = subprocess.run(["bash", "-c", self.script], cwd=run, capture_output=True, text=True, env={
                **os.environ, "PATH": f"{self.tools}{os.pathsep}{os.environ['PATH']}", "STATE": str(self.state),
                "LOSE": lose, "HALF": "1" if half else "", "RUNNER_TEMP": run, "GITHUB_STEP_SUMMARY": os.devnull,
                "CHANNEL_TAG": "ci-build", "REPO": "a/b", "TARGET_SHA": f"c{commit}"})
        return result.returncode, result.stdout + result.stderr

    def served(self):
        """Return the commit the app would read, or None when it cannot read the metadata."""
        path = self.state / "assets/build-metadata.json"
        text = path.read_text() if path.exists() else ""
        return int(json.loads(text)["target_sha"][1:]) if text else None

    def test_a_newer_commit_replaces_the_whole_release(self):
        self.assertEqual(0, self.publish(1)[0])
        self.assertEqual({"build-metadata.json", "build-metadata.txt", "SHA256SUMS.txt", "NeriPlayer-v1.apk"},
                         {path.name for path in (self.state / "assets").iterdir()})
        self.assertEqual((1, "c1\n"), (self.served(), (self.state / "tag").read_text()))

    def test_a_rerun_of_an_older_commit_changes_nothing(self):
        self.publish(3)
        code, output = self.publish(2)
        self.assertEqual((0, 3), (code, self.served()))
        self.assertIn("::notice::ci-build already serves a newer commit (c3)", output)

    def test_an_unknown_order_stops_and_says_how_to_go_on(self):
        code, output = self.publish(1, lose="/compare/")
        self.assertEqual((1, 0), (code, self.served()))
        self.assertIn("rerun this job", output)

    def test_interrupted_runs_never_take_the_channel_back(self):
        # 3 号在各处断开，4 号又在换元数据时断开，这时重跑更早的 2 号
        for lose in ("NeriPlayer-v3.apk", "/git/refs/tags/", "build-metadata.json --repo", "release edit", "delete-asset"):
            for half in (False, True):
                with self.subTest(lose=lose, half=half):
                    self.reset()
                    self.assertEqual(1, self.publish(3, lose, half)[0])
                    newest = self.served() or 0
                    self.assertEqual(1, self.publish(4, "build-metadata.json --repo", half)[0])
                    self.assertIsNone(self.served())
                    code, output = self.publish(2)
                    self.assertEqual((1, None), (code, self.served()), f"served {newest} before")
                    self.assertRegex(output, "::error::ci-build has no usable build metadata.*Rerun the publish job of c4")
                    self.assertEqual((0, 4), (self.publish(4)[0], self.served()))


if __name__ == "__main__":
    unittest.main()
