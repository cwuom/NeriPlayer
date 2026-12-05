from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest


RUNNER = Path(__file__).resolve().parents[2] / "tools_pub/usb-async-lab"


class UsbResourceSnapshotTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix="neri-usb-process-audit-")
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.runner = self.root / "tools_pub/usb-async-lab"
        self.runner.parent.mkdir()
        shutil.copyfile(RUNNER, self.runner)

    def run_shell(self, body):
        return subprocess.run(
            ["bash", "-c", 'source "$1" --help >/dev/null\n' + body, "snapshot-test", str(self.runner), str(self.root)],
            capture_output=True, text=True, timeout=30,
        )

    def test_repeated_idle_snapshots_do_not_include_their_own_helpers(self):
        result = self.run_shell('''
            for ((sample = 0; sample < 40; ++sample)); do
                snapshot_repo_processes > "$2/snapshot.txt"
                if [[ -s "$2/snapshot.txt" ]]; then
                    printf 'idle snapshot included an audit helper:\\n' >&2
                    cat "$2/snapshot.txt" >&2
                    exit 1
                fi
            done
        ''')
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_persistent_bash_child_remains_visible_as_a_real_owned_process(self):
        result = self.run_shell('''
            mkfifo "$2/hold"
            bash -c 'read -r line < "$1"' owned-shell "$2/hold" &
            owned_pid=$!
            trap 'kill "$owned_pid" 2>/dev/null || true; wait "$owned_pid" 2>/dev/null || true' EXIT
            snapshot_repo_processes > "$2/snapshot.txt"
            awk -v owned="$owned_pid" '
                $1 == owned && $3 == "bash" { found = 1 }
                END { exit !found }
            ' "$2/snapshot.txt"
        ''')
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_process_sampling_failure_is_not_reported_as_an_empty_snapshot(self):
        tools = self.root / "bin"
        tools.mkdir()
        ps = tools / "ps"
        ps.write_text('#!/bin/bash\nif [[ "$1" == -axo ]]; then exit 7; fi\nexec /bin/ps "$@"\n')
        ps.chmod(0o755)
        result = self.run_shell('''
            export PATH="$2/bin:$PATH"
            if snapshot_repo_processes > "$2/snapshot.txt"; then
                printf 'failed ps sampling was accepted\\n' >&2
                exit 1
            fi
        ''')
        self.assertEqual(result.returncode, 0, result.stderr)


if __name__ == "__main__":
    unittest.main()
