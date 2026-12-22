import os
from pathlib import Path
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(dir=ROOT.parent)
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.docker = self.base / "docker"
        self.docker.write_text("""#!/bin/sh
echo "$IMAGE $*" >>calls
case "$*" in
    *"up "*) test "$IMAGE" != bad ;;
esac
""")
        self.docker.chmod(0o700)

    def release(self, image):
        return subprocess.run(
            ["bash", ROOT / "release.sh", image], cwd=self.base,
            env=dict(os.environ, PATH=f"{self.base}:{os.environ['PATH']}"),
            check=False,
        ).returncode

    def test_first_failure_never_promoted(self):
        self.assertNotEqual(self.release("bad"), 0)
        self.assertFalse((self.base / "current").exists())
        self.assertTrue((self.base / "calls").exists())

    def test_failed_health_restores_running_image(self):
        self.assertEqual(self.release("good"), 0)
        self.assertNotEqual(self.release("bad"), 0)
        self.assertEqual((self.base / "current").read_text().strip(), "good")
        calls = (self.base / "calls").read_text().splitlines()
        self.assertIn("bad", " ".join(calls))
        self.assertTrue(calls[-1].startswith("good "))
        self.assertIn("--wait", calls[-1])

    def test_previous_survives_retry(self):
        for image in ("first", "second", "second"):
            self.assertEqual(self.release(image), 0)
        self.assertEqual((self.base / "previous").read_text().strip(), "first")
        self.assertEqual((self.base / "current").read_text().strip(), "second")


if __name__ == "__main__":
    unittest.main()
