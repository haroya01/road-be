import http.client
import json
import os
import re
import runpy
import ssl
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import Mock, patch

if __package__:
    from .test_stack import ROOT, STACK, section
else:
    from test_stack import ROOT, STACK, section


def load_script(start, end, run_name=None):
    with tempfile.TemporaryDirectory(dir=ROOT.parent) as directory:
        path = Path(directory, "script.py")
        path.write_text(section(start, end))
        return runpy.run_path(str(path), run_name=run_name)


class AlarmTest(unittest.TestCase):
    def test_actions_and_missing_samples(self):
        self.assertIn("Endpoint: !Ref Contact", STACK)
        self.assertIn("Protocol: email", STACK)
        alarms = STACK.split("Type: AWS::CloudWatch::Alarm")[1:]
        alarms = [a for a in alarms if "MetricName: NetworkOut\n" not in re.split(r"\n  \w+:", a)[0]]
        self.assertEqual(len(alarms), 5)
        for entry in alarms:
            alarm = re.split(r"\n  \w+:", entry)[0]
            for field in (
                "TreatMissingData: breaching",
                "AlarmActions: [!Ref Alerts]",
                "OKActions: [!Ref Alerts]",
                "EvaluationPeriods: 4",
                "Period: 120",
            ):
                self.assertIn(field, alarm)
            self.assertNotIn("Contact", alarm)
        for metric, threshold in [
            ("DiskUsedPercent", 80),
            ("RuntimePressure", 1),
            ("DailyBackupAge", 93600),
            ("StatusCheckFailed", 1),
            ("Errors", 1),
        ]:
            (alarm,) = [a for a in alarms if "MetricName: " + metric + "\n" in a]
            self.assertIn(f"Threshold: {threshold}\n", alarm)
            self.assertIn("GreaterThanOrEqualToThreshold", alarm)
        self.assertIn("MaximumRetryAttempts: 0", STACK)
        self.assertIn("ScheduleExpression: rate(1 minute)", STACK)
        self.assertIn("cloudwatch:namespace: Road/Host", STACK)

    def test_user_data_limit_with_largest_substitutions(self):
        data = section("Fn::Base64: !Sub |\n", "\n  Server:\n")
        limits = {
            "AWS::Region": 32,
            "AWS::StackId": 256,
            "Data": 24,
            "Photos": 63,
            "Backups": 63,
            "ServerMode": 11,
            "AppAttestEnvironment": 11,
            "InitialTag": 128,
            "AppleTeamId": 10,
        }
        for name in ["Domain", "Contact", "SupportEmail", "AppleBundleId", "AppAttestAppId"]:
            parameter = re.search(r"^  " + name + r":\n((?:    .*\n)+)", STACK, re.MULTILINE)[1]
            limits[name] = int(re.search(r"MaxLength: (\d+)", parameter)[1])
        expanded = re.sub(r"\$\{([^}]+)\}", lambda m: "x" * limits[m[1]], data)
        self.assertLessEqual(len(expanded.encode()), 16384)

    def test_probe_checks_verified_tls_expiry_and_health(self):
        module = load_script("        ZipFile: |\n", "\n  ProbeSchedule")
        with (
            patch.dict(os.environ, HOST="api.example.org"),
            patch.object(http.client, "HTTPSConnection") as connect,
        ):
            endpoint = connect.return_value
            endpoint.sock.getpeercert.return_value = {"notAfter": "Jan  1 00:00:00 2040 GMT"}
            reply = endpoint.getresponse.return_value
            reply.status = 200
            reply.read.return_value = b'{"status":"UP"}'
            module["handler"](None, None)
            self.assertEqual(connect.call_args.args[0], "api.example.org")
            context = connect.call_args.kwargs["context"]
            self.assertTrue(context.check_hostname)
            self.assertEqual(context.verify_mode, ssl.CERT_REQUIRED)
            endpoint.request.assert_called_with("GET", "/actuator/health")
            expiry = ssl.cert_time_to_seconds(endpoint.sock.getpeercert()["notAfter"])
            with patch("time.time", return_value=expiry - 7 * 86400), self.assertRaises(RuntimeError):
                module["handler"](None, None)
            endpoint.connect.side_effect = ssl.SSLCertVerificationError()
            with self.assertRaises(ssl.SSLCertVerificationError):
                module["handler"](None, None)
            endpoint.connect.side_effect = None
            for status, body, expiry in [
                (302, b'{"status":"UP"}', 2040),
                (503, b'{"status":"UP"}', 2040),
                (200, b'{"status":"DOWN"}', 2040),
                (200, b'{"status":"UP"}', 2020),
            ]:
                reply.status = status
                reply.read.return_value = body
                endpoint.sock.getpeercert.return_value = {"notAfter": f"Jan  1 00:00:00 {expiry} GMT"}
                with self.assertRaises(RuntimeError):
                    module["handler"](None, None)

    def test_storage_limits(self):
        for setting in ("SystemMaxUse=256M", "RuntimeMaxUse=64M", "LimitFSIZE=2G", "TimeoutStartSec=2h"):
            self.assertIn(setting, STACK)
        compose = (ROOT / "compose.yaml").read_text()
        for setting in (
            "max-size: 10m",
            'max-file: "3"',
            "--binlog-expire-logs-seconds=172800",
            "--max-binlog-size=64M",
        ):
            self.assertIn(setting, compose)


class MetricsTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(dir=ROOT.parent)
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.data = self.base / "data"
        self.data.mkdir()
        self.marker = self.data / "daily"
        self.marker.touch()
        self.now = int(self.marker.stat().st_mtime) + 120
        self.memory = self.base / "meminfo"
        self.resources(200, 0, 0)
        self.count = 0
        self.identity = "a"
        self.script = ("<<'METRICS'\n", "\n            METRICS")
        self.module = load_script(*self.script)

    def resources(self, available, free, total):
        self.memory.write_text(
            f"MemTotal: 1000 kB\nMemAvailable: {available} kB\n"
            f"SwapTotal: {total} kB\nSwapFree: {free} kB\n"
        )

    def collect(self, root=79, data=25, failure=False, services=("db", "app", "proxy")):
        disks = [Mock(f_blocks=100, f_bavail=100 - used) for used in (root, data)]
        rows = "".join(f"{self.identity}{name} {self.count} true\n" for name in services)
        with (
            patch("os.statvfs", side_effect=disks),
            patch("os.path.ismount", return_value=True),
            patch("subprocess.check_output", return_value=rows) as inspect,
            patch("subprocess.run") as send,
        ):
            if failure:
                inspect.side_effect = subprocess.CalledProcessError(1, "docker")
            self.module["publish"](self.now, self.data, self.memory, self.base / "history")
            self.assertIn("--format", inspect.call_args.args[0])
            send.assert_called_once()
            args = send.call_args.args[0]
            self.assertEqual(args[1:5], ["cloudwatch", "put-metric-data", "--namespace", "Road/Host"])
            self.assertTrue(send.call_args.kwargs["check"])
            payload = json.loads(args[args.index("--metric-data") + 1])
            for point in payload:
                self.assertEqual(point["Dimensions"], [{"Name": "VolumeId", "Value": "${Data}"}])
                self.assertEqual(set(point), {"MetricName", "Value", "Dimensions"})
            return {item["MetricName"]: item["Value"] for item in payload}

    def test_lost_mount_never_sends_root_as_data(self):
        with patch("os.path.ismount", return_value=False) as mount, patch("subprocess.run") as send:
            with self.assertRaises(RuntimeError):
                load_script(*self.script, run_name="__main__")
            mount.assert_called_once_with(Path("/srv/road"))
            send.assert_not_called()

    def test_publish_failure_reaches_timer(self):
        with (
            patch("os.path.ismount", return_value=True),
            patch("subprocess.check_output", side_effect=subprocess.TimeoutExpired("docker", 10)),
            patch("subprocess.run", side_effect=subprocess.CalledProcessError(1, "publish")),
            self.assertRaises(subprocess.CalledProcessError),
        ):
            self.module["publish"](self.now, self.data, self.memory, self.base / "history")

    def test_normal_and_disk_boundaries(self):
        self.assertEqual(
            self.collect(), {"DiskUsedPercent": 79, "RuntimePressure": 0, "DailyBackupAge": 120}
        )
        self.assertEqual(self.collect(root=80)["DiskUsedPercent"], 80)
        self.assertEqual(self.collect(data=81)["DiskUsedPercent"], 81)

    def test_missing_stale_and_future_backup(self):
        for age in (93599, 93600, 93601):
            os.utime(self.marker, (0, self.now - age))
            self.assertEqual(self.collect()["DailyBackupAge"], age)
        os.utime(self.marker, (0, self.now + 1))
        self.assertGreaterEqual(self.collect()["DailyBackupAge"], 93600)
        self.marker.unlink()
        self.assertGreaterEqual(self.collect()["DailyBackupAge"], 93600)

    def test_low_memory_or_swap(self):
        for available, free, total, expected in [
            (100, 11, 100, 1),
            (101, 11, 100, 0),
            (101, 10, 100, 1),
            (99, 0, 0, 1),
        ]:
            self.resources(available, free, total)
            self.assertEqual(self.collect()["RuntimePressure"], expected)

    def test_restarts_age_out_and_new_containers_reset(self):
        self.collect()
        for delta, count, expected in [(60, 2, 0), (120, 3, 1), (540, 3, 1), (800, 3, 0)]:
            self.now += delta
            self.count = count
            self.assertEqual(self.collect()["RuntimePressure"], expected)
        self.identity = "b"
        self.count = 0
        self.assertEqual(self.collect()["RuntimePressure"], 0)

    def test_partial_inspect_is_a_missing_sample(self):
        self.assertNotIn("RuntimePressure", self.collect(services=("db", "app")))

    def test_failed_inspect_does_not_claim_health_or_hide_disk(self):
        self.assertEqual(
            self.collect(data=95, failure=True), {"DiskUsedPercent": 95, "DailyBackupAge": 120}
        )


class ControlTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(dir=ROOT.parent)
        self.addCleanup(directory.cleanup)
        self.work = Path(directory.name)
        self.repo = "registry/test"
        for file, version in [("current", "c"), ("previous", "b")]:
            (self.work / file).write_text(self.repo + "@sha256:" + version * 64)

    def test_mark_only_scheduled_success_after_upload(self):
        body = section("save_backup() (\n", "\n            )\n            if [[ $1 == deploy")
        for mode, upload, expected in [("deploy", 0, False), ("backup", 1, False), ("backup", 0, True)]:
            run = subprocess.run(
                [
                    "bash",
                    "-c",
                    """
set -euo pipefail
STATE=$PWD
current_release() { bundle=fixture; }
bash() { :; }
upload=$2
send_archive() { return "$upload"; }
"""
                    + body,
                    "test",
                    mode,
                    str(upload),
                ],
                cwd=self.work,
                check=False,
            )
            self.assertEqual(run.returncode, upload)
            self.assertEqual((self.work / "daily").exists(), expected)

    def test_stale_backup_cleanup_leaves_unrelated_files(self):
        body = section("            clean_backups() {\n", "\n            }\n")
        for name in ["backup.12345abc", "backup.hold"]:
            (self.work / name).mkdir()
        for name in ("archive", "road.sql.gz", "pepper"):
            (self.work / "backup.12345abc" / name).touch()
        for name in ["20261010T181500Z.tar", "1exampleTabcdefZ.tar", "restore.tar", "backup.original"]:
            (self.work / name).touch()
        subprocess.run(
            [
                "bash",
                "-c",
                "set -euo pipefail\nSTATE=$PWD\nclean_backups() {\n" + body + "\n}\nclean_backups",
            ],
            cwd=self.work,
            check=True,
        )
        self.assertCountEqual(
            [p.name for p in self.work.iterdir()],
            [
                "current",
                "previous",
                "backup.hold",
                "1exampleTabcdefZ.tar",
                "restore.tar",
                "backup.original",
            ],
        )

    def test_only_old_road_images_removed(self):
        body = section("prune_images() {\n", "\n            }\n")
        for version in "abc":
            (self.work / "releases" / (version * 64)).mkdir(parents=True)
        run = subprocess.run(
            [
                "bash",
                "-c",
                """
set -euo pipefail
repo=$1
docker() {
  case "$*" in
    "image ls "*" $repo") cat ;;
    "image rm "*) echo "$3" ;;
    *) exit 42 ;;
  esac
}
prune_images() {
"""
                + body
                + "\n}\nprune_images",
                "test",
                self.repo,
            ],
            cwd=self.work,
            input="".join(
                f"{tag} sha256:{v * 64}\n"
                for tag, v in [("v1", "a"), ("<none>", "d"), ("v2", "b"), ("<none>", "c")]
            ),
            capture_output=True,
            text=True,
            check=True,
        )
        self.assertCountEqual(
            run.stdout.splitlines(), [self.repo + ":v1", self.repo + "@sha256:" + "d" * 64]
        )
        self.assertEqual(
            sorted(p.name for p in (self.work / "releases").iterdir()), ["b" * 64, "c" * 64]
        )

    def test_space_budget_keeps_room_for_archive_and_database(self):
        body = section("save_backup() (\n", "              archive=$(date")
        for free, limit in [(1048576, None), (1048576 + 2048, 1024), (8388608, 2097152)]:
            run = subprocess.run(
                [
                    "bash",
                    "-c",
                    """
set -euo pipefail
current_release() { :; }
df() { echo "disk 0 0 $available"; }
ulimit() { echo "$2"; }
STATE=$PWD
available=$1
"""
                    + body,
                    "check",
                    str(free),
                ],
                cwd=self.work,
                check=False,
                text=True,
                capture_output=True,
            )
            self.assertEqual(run.returncode == 0, limit is not None)
            self.assertEqual(run.stdout.strip(), "" if limit is None else str(limit))
