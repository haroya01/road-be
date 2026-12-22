import json
import re
import subprocess
import tempfile
import unittest
from pathlib import Path
from textwrap import dedent

ROOT = Path(__file__).resolve().parent
STACK = (ROOT / "stack.yaml").read_text()


def section(start, end):
    return dedent(STACK.split(start, 1)[1].split(end, 1)[0])


class StackTest(unittest.TestCase):
    def test_only_launch_resolves_image_and_bootstrap(self):
        launch = section("      LaunchTemplateData:\n", "  Server:\n")
        server = section("  Server:\n", "  Address:\n")
        self.assertIn(
            "ImageId: resolve:ssm:/aws/service/ami-amazon-linux-latest/", launch
        )
        self.assertIn("UserData:", launch)
        self.assertNotIn("ImageId:", server)
        self.assertNotIn("UserData:", server)
        self.assertIn("Version: '1'", server)
        self.assertNotIn("LatestVersionNumber", STACK)
        data = section("  Data:\n", "  Launch:\n")
        self.assertNotIn("Condition:", data)
        self.assertIn("DeletionPolicy: Retain", data)
        self.assertIn("UpdateReplacePolicy: Retain", data)

    def test_only_approved_production_deploys_assume_the_release_role(self):
        role = section("  ReleaseRole:\n", "Outputs:")
        self.assertIn(
            "token.actions.githubusercontent.com:sub: "
            "repo:haroya01@128161745/road-be@1505653633:environment:production\n",
            role,
        )
        self.assertNotIn("StringLike", role)
        workflow = (ROOT.parent / ".github/workflows/release.yml").read_text()
        self.assertEqual(workflow.count("id-token: write"), 1)
        self.assertIn("name: production", workflow.split("  deploy:\n", 1)[1])

    def test_buckets_refuse_plain_http(self):
        for bucket in ("Photos", "Backups"):
            policy = section(f"  {bucket}Policy:\n", "aws:SecureTransport: 'false'")
            self.assertIn("Effect: Deny", policy)
            self.assertIn(f"Bucket: !Ref {bucket}", policy)

    def test_station_data_refreshes_weekly_outside_service_hours(self):
        service = section("road-stations.service <<'UNIT'\n", "UNIT\n")
        timer = section("road-stations.timer <<'UNIT'\n", "UNIT\n")
        self.assertIn("ExecStart=/opt/road/control stations\n", service)
        self.assertIn("ConditionPathExists=/srv/road/runtime/current\n", service)
        self.assertIn("OnCalendar=Mon *-*-* 19:00:00 UTC\n", timer)
        self.assertIn("road-stations.timer\n", STACK.split("systemctl enable --now road.service", 1)[1])

    def test_runaway_traffic_stops_the_server(self):
        for name, following, threshold in (
            ("HourlyTrafficStop", "DailyTrafficStop", 10_000_000_000),
            ("DailyTrafficStop", "Deployment", 40_000_000_000),
        ):
            alarm = section(f"  {name}:\n", f"  {following}:\n")
            self.assertIn("MetricName: NetworkOut", alarm)
            self.assertIn(f"Threshold: {threshold}\n", alarm)
            self.assertIn(":ec2:stop'", alarm)
            self.assertIn("TreatMissingData: notBreaching", alarm)
            self.assertIn("- !Ref Alerts", alarm)
        self.assertNotIn(
            "ec2:stop", section("  TrafficAlarm:\n", "  HourlyTrafficStop:\n")
        )

    def test_spending_is_watched_from_the_first_day(self):
        budget = section("  Spending:\n", "  Alerts:\n")
        self.assertNotIn("Condition:", budget)
        self.assertIn("ACTUAL", budget)
        self.assertIn("FORECASTED", budget)
        self.assertEqual(budget.count("Address: !Ref Contact"), 2)

    def test_provider_choice_and_attest(self):
        self.assertIn(
            "Condition: CreateProvider", section("  GitHub:\n", "  ReleaseRole:\n")
        )
        self.assertIn("oidc-provider/token.actions.githubusercontent.com", STACK)
        self.assertIn(
            "Default: production", section("  AppAttestEnvironment:\n", "Conditions:")
        )
        pattern = re.search(
            r"AllowedPattern: '([^']+)'",
            section("  AppAttestAppId:\n", "  AppAttestEnvironment:"),
        )[1]
        for length in (9, 10, 11):
            self.assertEqual(
                bool(re.fullmatch(pattern, "A" * length + ".com.example.app")),
                length == 10,
            )
        self.assertIsNone(re.fullmatch(pattern, "A" * 10 + ".com..example"))

    def test_new_encrypted_volume_reads_noise_past_the_first_block(self):
        check = section('test -b "$device"\n', "mkdir -p /srv/road")
        with tempfile.TemporaryDirectory() as directory:
            for first, accepted in ((bytes(4096), True), (b"\1" + bytes(4095), False)):
                device = Path(directory) / "device"
                device.write_bytes(first + bytes(range(1, 256)) * 64)
                script = (
                    "set -euo pipefail\ndevice=$1\nmode=initial\nformatted=\n"
                    "wipefs() { echo \"$formatted\"; }\n"
                    "mkfs.xfs() { formatted=xfs; }\n"
                    "blkid() { if [[ $3 == TYPE ]]; then echo xfs; else echo id; fi; }\n"
                    + check
                )
                run = subprocess.run(
                    ["bash", "-c", script, "check", str(device)], capture_output=True
                )
                self.assertEqual(run.returncode == 0, accepted)

    def test_volume_probes_fail_closed(self):
        check = section('test -b "$device"\n', "mkdir -p /srv/road")
        for mode, signature, read, expected in [
            ("initial", "", 0, "format"),
            ("initial", "xfs", 0, ""),
            ("resume", "xfs", 0, ""),
            ("resume", "", 0, "stop"),
            ("initial", "ext4", 0, "stop"),
            ("initial", "failure", 0, "stop"),
            ("initial", "", 1, "stop"),
            ("initial", "", 2, "stop"),
            ("initial", "xfs", 3, "stop"),
            ("resume", "xfs", 4, "stop"),
            ("resume", "xfs", 5, "stop"),
        ]:
            with self.subTest(mode=mode, signature=signature, read=read):
                script = (
                    """
set -euo pipefail
device=fixture
mode=$1
signature=$2
result=$3
wipefs() { test "$signature" != failure || return 1; echo "$signature"; }
cmp() { return "$result"; }
mkfs.xfs() { echo format; signature=xfs; }
blkid() {
    test "$signature" = xfs || return 2
    if [[ $3 == TYPE ]]; then
        echo xfs
        test "$result" != 3
    else
        test "$result" != 4 || return 2
        if [[ $result != 5 ]]; then echo existing; fi
    fi
}
"""
                    + check
                )
                run = subprocess.run(
                    ["bash", "-c", script, "check", mode, signature, str(read)],
                    capture_output=True,
                    check=False,
                    text=True,
                )
                self.assertEqual(
                    run.stdout.strip(), "" if expected == "stop" else expected
                )
                self.assertEqual(run.returncode != 0, expected == "stop")

    def test_optional_credentials_are_read_from_the_mounted_directory(self):
        compose = (ROOT / "compose.yaml").read_text()
        for name in ("APPLE_TEAM_ID", "APPLE_BUNDLE_ID", "APPLE_PRIVATE_KEY_FILE",
                     "ODPT_TOKEN_FILE", "ODPT_CHALLENGE_TOKEN_FILE"):
            self.assertIn(name + ":", compose)
        self.assertNotIn("APPLE_KEY_ID: ${APPLE_KEY_ID:?}", compose)
        self.assertIn("/keys:/run/keys:ro", compose)
        self.assertIn("ExecStart=/opt/road/control keys", STACK)
        self.assertIn("OnCalendar=hourly", STACK)
        self.assertIn("systemctl enable --now road.service road-backup.timer road-keys.timer", STACK)

    def test_control_keys_replaces_a_snapshot_only_after_a_successful_read(self):
        script = section("            sync_keys() {\n", "\n            }\n            send_archive")
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as directory:
            keys = Path(directory, "keys")
            keys.mkdir()
            active = keys / "current"

            def sync(rows, status=0, success=True, missing=(), expected=None):
                data = {"InvalidParameters": missing, "Parameters": [
                    {"Name": "/road/" + name, "Type": kind, "Value": value}
                    for name, kind, value in rows
                ]}
                run = subprocess.run(
                    ["bash", "-c", """
set -euo pipefail
STATE=$PWD
status=$1
aws() { cat; echo hidden >&2; return "$status"; }
sync_keys() {
""" + script + "\n}\nsync_keys", "keys", str(status)],
                    input=json.dumps(data), text=True, capture_output=True, cwd=directory,
                )
                self.assertEqual(run.returncode == 0, success)
                self.assertEqual(run.stdout, "")
                if expected is not None:
                    self.assertEqual(run.stderr, expected)
                elif success:
                    self.assertEqual(run.stderr, "")
                elif status:
                    self.assertEqual(run.stderr, "keys fetch_failed\n")
                else:
                    name, kind, value = rows[-1]
                    reason = "wrong_type" if kind == "String" else "invalid_format"
                    self.assertEqual(run.stderr, f"keys /road/{name} {reason}\n")

            secure = "SecureString"
            sync([], missing=["hidden", "/road/apple/key"], expected="keys /road/apple/key missing\n")
            sync([("apple/team-id", "String", "bad"), ("apple/key", "String", "bad")],
                 success=False, expected="keys /road/apple/team-id invalid_format\nkeys /road/apple/key wrong_type\n")
            sync([("hidden", secure, "hidden")], success=False, expected="keys snapshot_failed\n")
            sync([])
            self.assertFalse((active / "signing.p8").exists())
            for bad in [("odpt/token", "String", "a"*16), ("odpt/token", secure, "b"*15),
                        ("odpt/challenge-token", secure, "c"*129), ("apple/key", "String", "x")]:
                sync([bad], success=False)
            sync([("odpt/token", secure, "d"*16), ("odpt/challenge-token", secure, "e"*128),
                  ("apple/key", secure, "first\nsecond"), ("apple/key-id", "String", "B"*10)])
            self.assertEqual((active / "signing.p8").read_text(), "first\nsecond")
            self.assertEqual((active / "APPLE_KEY_ID").read_text(), "B"*10)
            self.assertEqual((active / "standard").read_text(), "d"*16)
            self.assertEqual((active / "challenge").read_text(), "e"*128)
            original = active.resolve()
            sync([("odpt/token", secure, "x"*16)], 1, False)
            sync([("apple/key", secure, "changed"), ("odpt/token", secure, "?")], success=False)
            self.assertEqual(active.resolve(), original)
            sync([])
            self.assertEqual((active / "signing.p8").read_text(), "first\nsecond")
            sync([("odpt/token", secure, "x"*16), ("apple/key", secure, "DISABLED")])
            self.assertFalse((active / "signing.p8").exists())
            self.assertEqual((active / "standard").read_text(), "x"*16)
            self.assertEqual((active / "challenge").read_text(), "e"*128)

    def test_privacy_describes_apple_registration_and_revocation(self):
        page = (ROOT / "site/privacy.html").read_text()
        registration = page.split("登録と認証</dt>")[1].split("</dd>")[0]
        for term in ("Appleでサインイン", "メールアドレスと氏名", "元に戻せない", "暗号化", "ログアウト"):
            self.assertIn(term, registration)
        deletion = page.split('id="deletion"')[1].split("<h2>")[0]
        for term in ("Appleとの連携", "最長7日間", "トークンを削除"):
            self.assertIn(term, deletion)

    def test_site_is_in_image_and_mounted_by_release(self):
        for page in ("index", "privacy", "terms", "contact"):
            self.assertTrue((ROOT / "site" / (page + ".html")).is_file())
        self.assertIn("COPY deploy/site/", (ROOT.parent / "Dockerfile").read_text())
        self.assertIn("./site:/srv/site:ro", (ROOT / "compose.yaml").read_text())
        self.assertIn("www.{$DOMAIN}", (ROOT / "Caddyfile").read_text())

    def test_public_pages_use_only_the_shared_stylesheet(self):
        site = ROOT / "site"
        self.assertEqual(list(site.glob("*.css")), [site / "site.css"])
        for page in ("index", "privacy", "terms", "contact"):
            with self.subTest(page=page):
                html = (site / (page + ".html")).read_text()
                self.assertIn('<html lang="ja">', html)
                self.assertIn('name="viewport"', html)
                self.assertIn('<link rel="stylesheet" href="/site.css">', html)
                self.assertNotRegex(html, r"<(?:style|script)\b|\sstyle=")
                self.assertNotIn("@", html)

    def test_site_csp_allows_local_styles_only(self):
        caddy = (ROOT / "Caddyfile").read_text()
        policy = re.search(r'Content-Security-Policy "([^"]+)"', caddy)[1]
        self.assertCountEqual(
            policy.split("; "),
            [
                "default-src 'none'",
                "style-src 'self'",
                "frame-ancestors 'none'",
                "base-uri 'none'",
                "form-action 'none'",
            ],
        )

    def test_support_email_is_separate_and_required(self):
        self.assertIn("SUPPORT_EMAIL=${SupportEmail}", STACK)
        parameter = section("  SupportEmail:\n", "  InitialTag:")
        self.assertNotIn("Default:", parameter)
        pattern = re.search(r"AllowedPattern: '([^']+)'", parameter)[1]
        self.assertIn("MaxLength: 254", parameter)
        address = "help+app" + "@" + "example.org"
        self.assertIsNotNone(re.fullmatch(pattern, address))
        for invalid in ("", "help", address + "?cc=x", address + "\nextra", "<" + address):
            self.assertIsNone(re.fullmatch(pattern, invalid))
        proxy = (ROOT / "compose.yaml").read_text().split("  proxy:", 1)[1]
        self.assertIn("SUPPORT_EMAIL: ${SUPPORT_EMAIL:?}", proxy)
        self.assertIn("templates /contact.html", (ROOT / "Caddyfile").read_text())
        contact = (ROOT / "site/contact.html").read_text()
        self.assertEqual(contact.count("mailto:"), 1)
        self.assertIn('env "SUPPORT_EMAIL"', contact)
        self.assertNotIn("CONTACT", contact)

    def test_deploy_requires_uploaded_backup(self):
        gate = section("save_backup() (\n", "if [[ $1 == boot ]]; then")
        self.assertNotIn("aws ", gate)
        for current, dump, upload, expected in [
            (False, 1, 1, ["deploy"]),
            (True, 1, 0, ["dump"]),
            (True, 0, 1, ["dump", "upload"]),
            (True, 0, 0, ["dump", "upload", "deploy"]),
        ]:
            with tempfile.TemporaryDirectory(dir=ROOT.parent) as directory:
                if current:
                    Path(directory, "current").write_text("version")
                script = (
                    """
set -euo pipefail
current_release() { bundle=fixture; }
dump=$2
upload=$3
bash() { echo dump; return "$dump"; }
send_archive() { echo upload; return "$upload"; }
save_backup() (
"""
                    + gate
                    + "\necho deploy"
                )
                run = subprocess.run(
                    ["bash", "-c", script, "check", "deploy", str(dump), str(upload)],
                    cwd=directory,
                    capture_output=True,
                    check=False,
                    text=True,
                )
                self.assertEqual(run.stdout.splitlines(), expected, run.stderr)
                self.assertEqual(run.returncode == 0, expected[-1] == "deploy")
