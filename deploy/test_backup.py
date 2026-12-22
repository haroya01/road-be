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
            *"FROM devices") echo "$ACCOUNTS" ;;
            SELECT*) echo "$TABLES" ;;
            DROP*) echo clear >> actions ;;
            *) echo "$statement" > imported; echo import >> actions; exit "$IMPORT_STATUS" ;;
        esac ;;
    *"stop proxy app"*) echo stop >> actions ;;
    *"up -d --wait"*) echo start >> actions ;;
    *) exit 2 ;;
esac
""")
        docker.chmod(0o700)

    def invoke(self, command, **options):
        env = dict(os.environ, PATH=f"{self.base}:{os.environ['PATH']}",
                   STATE=str(self.base), TABLES="0", ACCOUNTS="0",
                   DUMP_STATUS="0", IMPORT_STATUS="0", RUNNING="")
        return subprocess.run(
            ["bash", ROOT / command, "backup.tar"], cwd=self.base,
            env={**env, **options}, check=False,
        ).returncode

    def test_failed_dump_never_published(self):
        self.assertNotEqual(self.invoke("backup.sh", DUMP_STATUS="1"), 0)
        self.assertFalse((self.base / "backup.tar").exists())

    def actions(self):
        file = self.base / "actions"
        return file.read_text().split() if file.exists() else []

    def test_never_touches_a_server_with_accounts(self):
        self.assertEqual(self.invoke("backup.sh"), 0)
        for state in (dict(TABLES="40", ACCOUNTS="1"), dict(TABLES="40", ACCOUNTS=""), dict(TABLES="")):
            self.assertNotEqual(self.invoke("restore.sh", **state), 0)
            self.assertEqual(self.actions(), [])

    def test_stops_when_the_app_keeps_running(self):
        self.assertEqual(self.invoke("backup.sh"), 0)
        self.assertNotEqual(self.invoke("restore.sh", RUNNING="active"), 0)
        self.assertEqual(self.actions(), ["stop"])

    def test_new_server_with_migrated_but_unused_tables(self):
        self.assertEqual(self.invoke("backup.sh"), 0)
        self.assertEqual(self.invoke("restore.sh", TABLES="40"), 0)
        self.assertEqual(self.actions(), ["stop", "clear", "import", "start"])

    def test_failed_import_can_be_tried_again(self):
        original = self.pepper.read_text()
        self.assertEqual(self.invoke("backup.sh"), 0)
        self.pepper.write_text(secrets.token_hex(32))
        self.assertNotEqual(self.invoke("restore.sh", IMPORT_STATUS="1"), 0)
        self.assertEqual(self.actions(), ["stop", "clear", "import", "clear"])
        self.assertNotEqual(self.pepper.read_text(), original)
        self.assertEqual(self.invoke("restore.sh"), 0)
        self.assertEqual(self.pepper.read_text(), original)

    def test_round_trip_restores_identity(self):
        original = self.pepper.read_text()
        self.assertEqual(self.invoke("backup.sh"), 0)
        with tarfile.open(self.base / "backup.tar") as archive:
            self.assertCountEqual(archive.getnames(), ["road.sql.gz", "pepper"])
        self.pepper.write_text(secrets.token_hex(32))
        self.assertEqual(self.invoke("restore.sh"), 0)
        self.assertEqual(self.pepper.read_text(), original)
        self.assertEqual((self.base / "imported").read_text(), "CREATE TABLE example(id INT);\n")
