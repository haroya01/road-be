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
blockdev() { echo 21474836480; }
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

    def test_optional_tokens(self):
        parse = section("write_tokens() {\n", "\n            }")
        with tempfile.TemporaryDirectory(dir=ROOT.parent) as directory:
            target = Path(directory)
            for rows, valid in [
                ("", True),
                ("/road/odpt/challenge-token SecureString " + "a" * 16, True),
                ("/road/odpt/token SecureString " + "b" * 128, True),
                (
                    "/road/odpt/token\tSecureString\t"
                    + "c" * 16
                    + "\n/road/odpt/challenge-token\tSecureString\t"
                    + "d" * 32,
                    True,
                ),
                ("/road/odpt/token String " + "c" * 16, False),
                ("/road/odpt/token SecureString " + "d" * 15, False),
                ("/road/odpt/challenge-token SecureString " + "e" * 129, False),
            ]:
                script = (
                    "set -euo pipefail\nchown() { :; }\nwrite_tokens() {\n"
                    + parse
                    + "\n}\nwrite_tokens"
                )
                run = subprocess.run(
                    ["bash", "-c", script],
                    cwd=target,
                    input=rows + "\n",
                    capture_output=True,
                    check=False,
                    text=True,
                )
                self.assertEqual(run.returncode == 0, valid, run.stderr)
                self.assertEqual(run.stdout + run.stderr, "")
                if valid:
                    for name, path in (
                        ("token", "ODPT_TOKEN"),
                        ("challenge-token", "challenge"),
                    ):
                        values = {
                            row.split()[0]: row.split()[-1] for row in rows.splitlines()
                        }
                        value = values.get("/road/odpt/" + name, "")
                        self.assertEqual((target / path).read_text(), value)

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
