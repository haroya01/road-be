from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent


class StationsTest(unittest.TestCase):
    def test_invocation(self):
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as base:
            for name in ("docker", "install"):
                stub = Path(base, name)
                stub.write_text('#!/bin/sh\nprintf "%s\\n" "$*" >>calls\n')
                stub.chmod(0o700)
            subprocess.run(
                ["/bin/bash", ROOT / "stations.sh"], cwd=base,
                env={"STATE": base, "PATH": base}, check=True,
            )
            calls = Path(base, "calls").read_text().splitlines()
            self.assertEqual(len(calls), 4)
            self.assertEqual(calls[1], "compose stop app")
            self.assertIn("compose run --rm --no-deps", calls[2])
            self.assertIn("app /bundle/stations.sh import", calls[2])
            self.assertIn("compose up -d --wait", calls[3])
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
            for name in ("docker", "install"):
                Path(base, name).chmod(0o700)
            result = subprocess.run(
                ["/bin/bash", ROOT / "stations.sh"], cwd=base,
                env={"STATE": base, "PATH": base}, check=False,
            )
            self.assertNotEqual(result.returncode, 0)
            self.assertIn("compose up -d --wait", Path(base, "calls").read_text().splitlines()[-1])


if __name__ == "__main__":
    unittest.main()
