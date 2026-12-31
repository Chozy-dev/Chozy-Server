"""Offline deployment checks. Run with Bash, jq and Python 3.12."""
import datetime as dt
import subprocess
import tempfile
import unittest
from pathlib import Path

from measure import timings


class StagingTest(unittest.TestCase):
    def test_release_requires_both_auth_and_database(self):
        script = Path(__file__).with_name("bootstrap.sh").read_text()
        release = script.split("<<'RELEASE'\n")[1].split("\nRELEASE\n")[0]
        subprocess.run(["bash", "-n"], input=release, text=True, check=True)
        probe = release[release.index("ready() {"):release.index("start() {")]
        # Only run the probe, with local responses in place of HTTPS calls.
        harness = r"""
set -euo pipefail
curl() {
  case "${!#}" in
    */my/dashboard) printf '%s' "$dashboard_status" ;;
    */auth/check-login-id\?loginId=chozyprobe) printf '%s' "$body" ;;
    *) return 1 ;;
  esac
}
dashboard_status=$1
body=$2
ready
"""
        result = '{"status":200,"data":{"loginId":"chozyprobe","available":false}}'
        for status, body, expected in [
            ("401", result, True), ("401", result.replace("false", "true"), True),
            ("200", result, False), ("401", '{"status":500}', False),
            ("401", "", False), ("401", result.replace("false", "null"), False),
        ]:
            with self.subTest(status=status, body=body):
                run = subprocess.run(["bash", "-c", probe + harness, "test", status, body])
                self.assertEqual(run.returncode == 0, expected)

    def report(self, rows):
        start = dt.datetime(2026, 12, 31, tzinfo=dt.UTC)
        end = start + dt.timedelta(minutes=1)
        with tempfile.TemporaryDirectory() as tmp:
            log = Path(tmp) / "timing.log"
            log.write_text("".join(f"{start.isoformat()} {row}\n" for row in rows)
                           + f"{end.isoformat()} 200 5.0\n")
            return timings(log, start, end)

    def test_latency_uses_only_successful_responses(self):
        report = self.report(["200 0.1", "201 0.2", "429 0.001", "503 3.0"])
        self.assertEqual(report["success"], dict(p50_ms=100, p95_ms=200, p99_ms=200))
        self.assertEqual(report["non2xx_rate"], 0.5)
        self.assertEqual((report["http4xx"], report["http429"], report["http5xx"]), (1, 1, 1))

    def test_no_success_has_no_percentile(self):
        self.assertEqual(self.report([]), {"incomplete": True})
        report = self.report(["429 0.001"])
        self.assertTrue(report["incomplete"])
        self.assertEqual(report["http429"], 1)
        self.assertNotIn("success", report)
