import importlib.util
import io
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch


SCRIPT = Path(__file__).with_name("retry_on_network_failure.py")
spec = importlib.util.spec_from_file_location("retry_on_network_failure", SCRIPT)
retry = importlib.util.module_from_spec(spec)
spec.loader.exec_module(retry)

DOWNLOAD_FAILURE = [
    "FAILURE: Build failed with an exception.\n",
    "* What went wrong:\n",
    "A problem occurred configuring project ':build-logic:convention'.\n",
    "   > Could not download kotlin-stdlib-2.3.21.jar (org.jetbrains.kotlin:kotlin-stdlib:2.3.21)\n",
]
COMPILE_FAILURE = [
    "e: file:///app/src/main/Foo.kt:3:5 Unresolved reference 'bar'.\n",
    "* What went wrong:\n",
    "Execution failed for task ':app:compileDebugKotlin'.\n",
]


class NetworkClassificationTest(unittest.TestCase):
    def test_download_and_transport_failures_in_the_failure_report_are_network(self):
        for line in ["> Could not GET 'https://dl.google.com/x.pom'. Received status code 502 from server\n",
                     "> Could not HEAD 'https://repo/x.jar'.\n",
                     "Caused by: java.net.SocketTimeoutException: Read timed out\n",
                     "Caused by: javax.net.ssl.SSLHandshakeException: Remote host terminated the handshake\n",
                     "Caused by: java.net.SocketException: Connection reset\n",
                     "Caused by: org.apache.http.conn.HttpHostConnectException: Connect to repo failed\n",
                     "> Received status code 429 from server: Too Many Requests\n"]:
            with self.subTest(line=line):
                self.assertTrue(retry.failed_on_network(["* What went wrong:\n", line]))
        self.assertTrue(retry.failed_on_network(DOWNLOAD_FAILURE))

    def test_real_build_failures_and_missing_artifacts_are_not_network(self):
        self.assertFalse(retry.failed_on_network(COMPILE_FAILURE))
        self.assertFalse(retry.failed_on_network([
            "* What went wrong:\n", "Could not resolve all files for configuration ':app:debugRuntimeClasspath'.\n",
            "   > Could not find com.example:missing:1.0.\n", "     Received status code 404 from server\n"]))
        self.assertFalse(retry.failed_on_network([
            "* What went wrong:\n", "> There were failing tests. See the report at: file:///index.html\n"]))

    def test_a_failed_test_next_to_a_failed_download_is_not_rerun(self):
        both = ["FAILURE: Build completed with 2 failures.\n", *DOWNLOAD_FAILURE,
                "* What went wrong:\n", "Execution failed for task ':app:testDebugUnitTest'.\n", "> There were failing tests.\n"]
        self.assertFalse(retry.failed_on_network(both))
        self.assertTrue(retry.failed_on_network([*DOWNLOAD_FAILURE, *DOWNLOAD_FAILURE]))

    def test_test_output_before_the_failure_report_cannot_trigger_a_rerun(self):
        self.assertFalse(retry.failed_on_network([
            "FakeServerTest > reconnects after Connection reset PASSED\n",
            "java.net.SocketTimeoutException: Read timed out\n",
            *COMPILE_FAILURE[1:],
        ]))


class OutputTest(unittest.TestCase):
    def test_every_line_is_passed_on_as_soon_as_it_arrives(self):
        calls = []
        stdout = type("Recorder", (), {"write": lambda _, text: calls.append(text), "flush": lambda _: calls.append("flush")})()
        with patch("sys.stdout", stdout):
            result = retry.run_once([sys.executable, "-c", "print('first'); print('second')"])
        self.assertEqual((0, False), result)
        self.assertEqual(["first\n", "flush", "second\n", "flush"], calls)


class RetryLoopTest(unittest.TestCase):
    def setUp(self):
        self.sleeps = []
        self.stdout = io.StringIO()

    def run_main(self, outcomes, argv=("--", "./gradlew", "assembleDebug")):
        calls = []

        def fake_run(command):
            calls.append(command)
            return outcomes[len(calls) - 1]

        with patch("sys.stdout", new=self.stdout):
            result = retry.main(list(argv), run=fake_run, sleep=self.sleeps.append)
        return result, calls

    def test_success_and_non_network_failures_run_once(self):
        for outcome in [(0, False), (1, False), (0, True)]:
            with self.subTest(outcome=outcome):
                result, calls = self.run_main([outcome])
                self.assertEqual(result, outcome[0])
                self.assertEqual(calls, [["./gradlew", "assembleDebug"]])

    def test_network_failures_rerun_with_backoff_until_success(self):
        result, calls = self.run_main([(1, True), (1, True), (0, False)])
        self.assertEqual(result, 0)
        self.assertEqual(len(calls), 3)
        self.assertEqual(self.sleeps, [30, 60])
        self.assertIn("attempt 2/3", self.stdout.getvalue())

    def test_network_rerun_that_fails_for_another_reason_stops(self):
        result, calls = self.run_main([(1, True), (2, False), (0, False)])
        self.assertEqual((result, len(calls)), (2, 2))

    def test_persistent_network_failure_returns_the_last_exit_code(self):
        result, calls = self.run_main([(1, True)] * 3)
        self.assertEqual((result, len(calls)), (1, 3))
        self.assertIn("still failed to download after 3 attempts", self.stdout.getvalue())

    def test_command_is_required(self):
        with patch("sys.stderr", new=io.StringIO()), self.assertRaises(SystemExit):
            retry.main(["--"], run=lambda command: (0, False), sleep=self.sleeps.append)

    def test_real_process_output_is_streamed_and_classified(self):
        script = "import sys; print('* What went wrong:'); print('Could not download x.jar '); sys.exit(3)"
        with patch("sys.stdout", new=self.stdout):
            self.assertEqual(retry.run_once([sys.executable, "-c", script]), (3, True))
        self.assertIn("Could not download x.jar", self.stdout.getvalue())

    def test_the_saved_log_holds_the_last_attempt_only(self):
        with tempfile.TemporaryDirectory() as directory, patch("sys.stdout", new=self.stdout):
            marker, log = Path(directory) / "ran", Path(directory) / "logs/gradle.log"
            script = ("import pathlib, sys; m = pathlib.Path(sys.argv[1]); again = m.exists(); m.touch(); "
                      "print('e: broken' if again else '* What went wrong:\\nCould not download x.jar '); sys.exit(1)")
            result = retry.main(["--log", str(log), "--", sys.executable, "-c", script, str(marker)], sleep=self.sleeps.append)
            self.assertEqual((1, "e: broken\n", [30]), (result, log.read_text(encoding="utf-8"), self.sleeps))


if __name__ == "__main__":
    unittest.main()
