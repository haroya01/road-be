import os
from pathlib import Path
import secrets
import subprocess
import tarfile
import tempfile
import unittest

ROOT = Path(__file__).resolve().parent


class BackupTest(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(dir=ROOT.parent)
        self.addCleanup(directory.cleanup)
        self.base = Path(directory.name)
        self.pepper = self.base / "secrets/pepper"
        self.pepper.parent.mkdir()
        self.pepper.write_text(secrets.token_hex(32))
        docker = self.base / "docker"
        docker.write_text("""#!/bin/sh
case "$*" in
    *mysqldump*) echo 'CREATE TABLE example(id INT);'; exit "$DUMP_STATUS" ;;
    *"ps -q app"*) echo "$RUNNING" ;;
    *"exec mysql"*)
        read -r statement
        case "$statement" in
            SELECT*) echo "$TABLES" ;;
            *) echo "$statement" > imported ;;
        esac ;;
    *) exit 2 ;;
esac
""")
        docker.chmod(0o700)

    def invoke(self, command, **options):
        env = dict(os.environ, PATH=f"{self.base}:{os.environ['PATH']}",
                   STATE=str(self.base), TABLES="0", DUMP_STATUS="0", RUNNING="")
        return subprocess.run(
            ["bash", ROOT / command, "backup.tar"], cwd=self.base,
            env={**env, **options}, check=False,
        ).returncode

    def test_failed_dump_never_published(self):
        self.assertNotEqual(self.invoke("backup.sh", DUMP_STATUS="1"), 0)
        self.assertFalse((self.base / "backup.tar").exists())

    def test_requires_stopped_app_and_empty_database(self):
        self.assertEqual(self.invoke("backup.sh"), 0)
        for state in (dict(RUNNING="active"), dict(TABLES="1"), dict(TABLES="")):
            self.assertNotEqual(self.invoke("restore.sh", **state), 0)
            self.assertFalse((self.base / "imported").exists())

    def test_round_trip_restores_identity(self):
        original = self.pepper.read_text()
        self.assertEqual(self.invoke("backup.sh"), 0)
        with tarfile.open(self.base / "backup.tar") as archive:
            self.assertCountEqual(archive.getnames(), ["road.sql.gz", "pepper"])
        self.pepper.write_text(secrets.token_hex(32))
        self.assertEqual(self.invoke("restore.sh"), 0)
        self.assertEqual(self.pepper.read_text(), original)
        self.assertEqual((self.base / "imported").read_text(), "CREATE TABLE example(id INT);\n")
