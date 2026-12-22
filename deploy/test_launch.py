import hashlib
import os
import pty
import re
import subprocess
import tempfile
import time
import unittest
from pathlib import Path
from textwrap import dedent

ROOT = Path(__file__).resolve().parent


class LaunchTest(unittest.TestCase):
    def test_image_gate_and_independent_main_runs(self):
        ci = (ROOT.parent / ".github/workflows/ci.yml").read_text()
        self.assertIn("github.run_id", ci)
        self.assertIn("github.event_name == 'pull_request'", ci)
        self.assertIn("deploy/ Dockerfile build.gradle", ci)
        check = dedent(ci.split("- id: changes", 1)[1].split("run: |", 1)[1].split("\n\n", 1)[0])
        for event, change, expected in [
            ("push", "", "image=true"),
            ("pull_request", "src/other", ""),
            ("pull_request", "Dockerfile", "image=true"),
            ("pull_request", "build.gradle", "image=true"),
            ("pull_request", ".github/admin.cjs", "image=true"),
            ("pull_request", "deploy/stack.yaml", "image=true"),
        ]:
            run = subprocess.run(
                ["bash", "-ec", """
GITHUB_EVENT_NAME=$1
GITHUB_OUTPUT=/dev/stdout
BASE=base
change=$2
git() {
  test "$*" = "diff --name-only --no-renames base...HEAD -- deploy/ Dockerfile build.gradle .github/smoke.sh .github/admin.cjs .github/workflows/ci.yml" || return 1
  case "$change" in deploy/*|Dockerfile|build.gradle|.github/smoke.sh|.github/admin.cjs|.github/workflows/ci.yml) echo "$change";; esac
}
""" + check, "ci", event, change], capture_output=True, check=True, text=True,
            )
            self.assertEqual(run.stdout.strip(), expected)
        self.assertIn("ubuntu-24.04-arm", ci)
        self.assertIn("bash .github/smoke.sh", ci)
        smoke = (ROOT.parent / ".github/smoke.sh").read_text()
        self.assertIn("--platform linux/arm64", smoke)
        self.assertIn("--wait", smoke)
        self.assertIn("/actuator/health", smoke)
        self.assertIn("node .github/admin.cjs", smoke)
        self.assertNotIn("push", smoke)

    def test_slow_upload_has_a_finite_body_deadline(self):
        config = (ROOT / "Caddyfile").read_text()
        self.assertRegex(config, r"(?s)servers\s*\{[^}]*timeouts\s*\{[^}]*read_body 10m")
        self.assertLess(19_565_536 * 8 / 500_000, 600)

    def test_logs_drop_even_nested_addresses_and_messages(self):
        self.assertIn("./proxy.sh:", (ROOT / "compose.yaml").read_text())
        config = (ROOT / "Caddyfile").read_text()
        self.assertNotIn("output discard", config)
        self.assertNotRegex(config, r"(?m)^\s+log\s*\{")
        lines = [
            ("info", "http.log.access", "handled request"),
            ("info", "tls.obtain", "acquiring lock"),
            ("info", "tls.obtain", "obtaining certificate"),
            ("info", "tls.obtain", "certificate obtained successfully"),
            ("info", "tls.renew", "certificate renewed successfully"),
            ("error", "http.log.error", "dial tcp"),
            ("error", "tls.obtain", "challenge failed: DNS problem"),
            ("error", "tls.renew", "rateLimited"),
            ("info", "tls.cache.maintenance", "started"),
        ]
        raw = ''.join(
            '{"level":"%s","logger":"%s","msg":"%s 192.0.2.1","request":{"remote_ip":"2001:db8::1"},"error":"secret"}\n' % row
            for row in lines
        )
        result = subprocess.run(["sh", ROOT / "proxy.sh", "filter"], input=raw,
                                capture_output=True, text=True, check=True)
        self.assertEqual(result.stderr, "")
        self.assertEqual(result.stdout.splitlines(), [
            "info tls.obtain started", "info tls.obtain success", "info tls.renew success",
            "error proxy",
            "error tls.obtain dns", "error tls.renew rate_limit",
        ])

    def test_terminal_approval_uses_existing_writer(self):
        stack = (ROOT / "stack.yaml").read_text()
        body = dedent(stack.rsplit("            current_release\n", 1)[1]
                      .split("            CONTROL", 1)[0])
        script = 'set -euo pipefail\numask 077\nSTATE=$PWD\nchown() { test "$2" = 10001:10001; }\n' + body
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as directory:
            approvals = Path(directory, "approvals")
            approvals.mkdir()
            for args in [["admin", "INVALID"], ["admin", "INITIAL"], ["approve", "../x", "INITIAL", "0", "x"]]:
                result = subprocess.run(["bash", "-c", script, "control", *args], cwd=directory, capture_output=True)
                self.assertNotEqual(result.returncode, 0)
                self.assertFalse(result.stdout)
            self.assertFalse(list(approvals.iterdir()))
            for purpose in ("INITIAL", "RECOVER"):
                master, slave = pty.openpty()
                try:
                    result = subprocess.run(["bash", "-c", script, "control", "admin", purpose],
                                            cwd=directory, stdout=slave, stderr=subprocess.PIPE)
                    self.assertEqual(result.returncode, 0, result.stderr)
                    self.assertEqual(result.stderr, b"")
                    line = os.read(master, 1024).decode().strip()
                finally:
                    os.close(master)
                    os.close(slave)
                match = re.fullmatch(purpose + r" +([a-f0-9-]{36})\.([a-zA-Z0-9_-]{32,64})", line)
                self.assertIsNotNone(match)
                file = approvals / match[1]
                mode, issued, digest = file.read_text().split()
                self.assertEqual(mode, purpose)
                self.assertLess(abs(time.time() - int(issued)), 5)
                self.assertEqual(digest, hashlib.sha256(match[2].encode()).hexdigest())
                self.assertEqual(file.stat().st_mode & 0o777, 0o600)
                retry = subprocess.run(["bash", "-c", script, "control", "approve", match[1], mode, issued, digest],
                                       cwd=directory, capture_output=True)
                self.assertNotEqual(retry.returncode, 0)
