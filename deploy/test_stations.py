from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent


class StationsTest(unittest.TestCase):
    def test_invocation(self):
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as base:
            for name in ("docker", "install", "systemd-run"):
                stub = Path(base, name)
                stub.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >>calls\n')
                stub.chmod(0o700)
            subprocess.run(
                ["/bin/bash", ROOT / "stations.sh"], cwd=base,
                env={"STATE": base, "PATH": base}, check=True,
            )
            calls = Path(base, "calls").read_text().splitlines()
            self.assertEqual(len(calls), 6)
            self.assertEqual(calls[0], f"-d -m 700 -o 10001 -g 10001 {base}/timetables")
            self.assertIn("--unit=road-timetables", calls[1])
            self.assertEqual(calls[3], "compose stop app")
            self.assertIn("compose run --rm --no-deps", calls[4])
            self.assertIn("app /bundle/stations.sh import", calls[4])
            self.assertIn("compose up -d --wait", calls[5])
            script = (ROOT / "stations.sh").read_text()
            self.assertIn("-Xmx128m", script)
            self.assertIn("--server.port=-1", script)
            self.assertIn("station-import", script)
            self.assertIn("/var/lib/road-stations", (ROOT / "compose.yaml").read_text())

    def test_the_app_comes_back_after_a_failed_import(self):
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as base:
            Path(base, "install").write_text("#!/bin/sh\n")
            Path(base, "docker").write_text(
                '#!/bin/sh\nprintf "%s\\n" "$*" >>calls\ncase "$*" in *" run "*) exit 1 ;; esac\n')
            Path(base, "systemd-run").write_text("#!/bin/sh\n")
            for name in ("docker", "install", "systemd-run"):
                Path(base, name).chmod(0o700)
            result = subprocess.run(
                ["/bin/bash", ROOT / "stations.sh"], cwd=base,
                env={"STATE": base, "PATH": base}, check=False,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("compose up -d --wait", Path(base, "calls").read_text().splitlines()[-1])

    def test_a_failed_timetable_leaves_the_station_import_running(self):
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as base:
            Path(base, "install").write_text("#!/bin/sh\n")
            Path(base, "docker").write_text('#!/bin/sh\nprintf "%s\\n" "$*" >>calls\n')
            Path(base, "systemd-run").write_text('#!/bin/sh\ntest ! -e calls || exit 9\nexit 3\n')
            for name in ("docker", "install", "systemd-run"):
                Path(base, name).chmod(0o700)
            result = subprocess.run(
                ["/bin/bash", ROOT / "stations.sh"], cwd=base,
                env={"STATE": base, "PATH": base}, check=False,
            )
            self.assertEqual(result.returncode, 3)
            calls = Path(base, "calls").read_text().splitlines()
            self.assertEqual([call.split()[1] for call in calls], ["stop", "run", "up"])

    def test_timetables_are_built_without_root_or_the_other_data(self):
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as base:
            Path(base, "install").write_text("#!/bin/sh\n")
            Path(base, "systemd-run").write_text('#!/bin/sh\nfor value; do printf "%s\\n" "$value"; done >calls\n')
            for name in ("install", "systemd-run"):
                Path(base, name).chmod(0o700)
            subprocess.run(["/bin/sh", ROOT / "timetables.sh"], cwd=base,
                           env={"STATE": base, "PATH": base}, check=True)
            calls = Path(base, "calls").read_text().splitlines()
            for value in ("MemoryMax=300M", "MemorySwapMax=0", "RuntimeMaxSec=600", "ProtectSystem=strict",
                          "IPAddressDeny=169.254.169.254", f"TemporaryFileSystem={base}:ro",
                          f"BindReadOnlyPaths={ROOT}/timetables", f"BindPaths={base}/timetables",
                          "--reuid=10001", "--regid=10001", "--clear-groups"):
                self.assertIn(value, calls)
            self.assertEqual(calls[-2:], [f"{ROOT}/timetables/build.py", f"{base}/timetables"])


if __name__ == "__main__":
    unittest.main()
