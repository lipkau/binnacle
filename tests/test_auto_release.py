"""Runs scripts/auto-release.sh and both release.sh against a small copy of the repository.

Compiling, signing, the Android tools and GitHub are stand-ins; choosing, numbering and offering a build are the real
scripts. Run with: python3 -m unittest discover -s tests
"""

import json
import os
import re
import shutil
import subprocess
import tempfile
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
CERT = re.search(r"^PROBE_CERT=(\w+)", (ROOT / "probe/tools.sh").read_text(), re.M).group(1)

# Writes what the real one would sign, or fails.
BUILD = """#!/usr/bin/env bash
set -eu
if [ -f "$FAKE/break-$2" ]; then echo "javac: broken" >&2; exit 1; fi
mkdir -p "$1/dist"
package=net.lipkau.binnacle.probe
[ "$2" = car-probe ] || package=net.lipkau.binnacle.launcher
echo "package: name='$package' versionCode='$VERSION_CODE'" >"$1/dist/$2.apk"
"""
# Prints far more than a pipe holds after the line release.sh wants, as aapt2 does for a real app.
AAPT2 = """#!/usr/bin/env bash
set -e
cat "$3"
[ ! -f "$FAKE/break-aapt2" ] || exit 1
seq 100000
"""
GH = """#!/usr/bin/env python3
import json, os, pathlib, subprocess, sys
fake = pathlib.Path(os.environ["FAKE"])
state = json.loads((fake / "github.json").read_text())
args = sys.argv[2:]
path = next(a for a in args if a.startswith("repos/"))
parts = path.split("?")[0].split("/")
if "statuses" in parts:
    status = dict(args[i + 1].split("=", 1) for i, a in enumerate(args) if a == "-f")
    state["statuses"].setdefault(parts[-1], []).insert(0, status)
    state["posted"] += 1
    (fake / "github.json").write_text(json.dumps(state))
    sys.exit()
if "runs" in parts:
    assert "event=push" in path and "branch=main" in path
    sha = path.split("head_sha=")[1]
    status, conclusion = state["ci"].get(sha, state["ci"]["default"])
    answer = {"workflow_runs": [{"status": status, "conclusion": conclusion}]}
elif parts[-1] == "pulls":
    if state["down"]: sys.exit("gh: HTTP 502")
    title = state["titles"].get(parts[-2])
    answer = [{"title": title}] if title else []
elif parts[-1] == "status":
    newest = {s["context"]: s for s in reversed(state["statuses"].get(parts[-2], []))}
    answer = {"statuses": list(newest.values())}
else:
    answer = [{"sha": s, "commit": {"committer": {"date": d}}} for s, d in state["commits"]]
if "--jq" in args:
    sys.exit(subprocess.run(["jq", "-r", args[args.index("--jq") + 1]], input=json.dumps(answer), text=True).returncode)
print(json.dumps(answer))
"""


class ReleaseTest(unittest.TestCase):
    def setUp(self):
        self.tmp = Path(tempfile.mkdtemp())
        self.addCleanup(shutil.rmtree, self.tmp)
        self.origin, self.releases = self.tmp / "origin", self.tmp / "releases"
        self.home = self.tmp / "home"
        self.checkout = self.home / "checkout"
        sdk, jdk = self.tmp / "sdk", self.tmp / "jdk"
        self.env = {
            "PATH": f"{self.tmp / 'bin'}:{os.environ['PATH']}", "HOME": str(self.tmp), "FAKE": str(self.tmp),
            "JAVA_HOME": str(jdk), "ANDROID_HOME": str(sdk),
            "CAR_PROBE_RELEASES": str(self.releases), "CAR_RELEASE_HOME": str(self.home),
            "GIT_AUTHOR_NAME": "t", "GIT_AUTHOR_EMAIL": "t@example.org",
            "GIT_COMMITTER_NAME": "t", "GIT_COMMITTER_EMAIL": "t@example.org",
        }
        self.write(self.tmp / "bin/gh", GH)
        self.write(jdk / "bin/javac", "")
        self.write(sdk / "platforms/android-34/android.jar", "")
        self.write(sdk / "build-tools/34.0.0/aapt2", AAPT2)
        self.write(sdk / "build-tools/34.0.0/apksigner",
                   f"#!/bin/sh\necho 'Signer #1 certificate SHA-256 digest: {CERT}'\n")
        self.github(ci={"default": ["completed", "success"]}, titles={}, statuses={}, commits=[], posted=0, down=False)

        for name in ["probe/release.sh", "probe/tools.sh", "launcher/release.sh", "scripts/shipped.sh"]:
            self.write(self.origin / name, (ROOT / name).read_text())
        self.write(self.origin / "probe/build.sh", BUILD)
        for app, name in [("probe", "2.4"), ("launcher", "1.0")]:
            self.write(self.origin / app / "AndroidManifest.xml",
                       f'<manifest android:versionCode="3" android:versionName="{name}"/>')
            self.write(self.origin / app / "src/A.java", "a")
        self.write(self.origin / "shared/src/S.java", "s")
        self.write(self.origin / ".gitignore", "dist/\n")
        self.git("init", "-q", "-b", "main")
        self.commit("feat: start", "Start")
        subprocess.run(["git", "clone", "-q", self.origin, self.checkout], check=True, env=self.env)

    def write(self, path, text):
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(text)
        path.chmod(0o755)

    def github(self, **changes):
        path = self.tmp / "github.json"
        state = json.loads(path.read_text()) if path.exists() else {}
        path.write_text(json.dumps(state | changes))
        return state | changes

    def git(self, *args, at=None):
        return subprocess.run(["git", "-C", at or self.origin, *args], check=True, env=self.env,
                              capture_output=True, text=True).stdout.strip()

    def commit(self, subject, title=None):
        self.git("add", "-A")
        self.git("commit", "-q", "-m", subject)
        head = self.git("rev-parse", "HEAD")
        if title:
            self.github(titles=self.github()["titles"] | {head: title})
        return head

    def change(self, path, subject="fix: change", title=None):
        self.write(self.origin / path, os.urandom(8).hex())
        return self.commit(subject, title)

    def run_script(self, script, *args, ok=True, **env):
        done = subprocess.run([script, *args], env=self.env | env, capture_output=True, text=True, timeout=60)
        self.assertEqual(done.returncode == 0, ok, done.stdout + done.stderr)
        return done.stdout + done.stderr

    def auto(self, ok=True):
        return self.run_script(ROOT / "scripts/auto-release.sh", ok=ok)

    def offered(self, app="probe"):
        folder = self.releases if app == "probe" else self.releases / app
        path = folder / "update.json"
        return json.loads(path.read_text()) if path.exists() else {"versionCode": None}

    def codes(self):
        return self.offered()["versionCode"], self.offered("launcher")["versionCode"]

    def status(self, commit):
        return self.github()["statuses"].get(commit, [{"state": None}])[0]["state"]

    def test_offers_only_the_app_that_changed(self):
        self.auto()
        self.assertEqual(self.codes(), (4, 4))
        self.assertEqual(self.auto(), "", "a run with nothing to do is silent")
        for path in ["probe/README.md", "probe/test/T.java", "launcher/screenshots/a.png", "server/main.go",
                     "probe/usb-stick/INSTALL.txt"]:
            self.change(path)
        self.auto()
        self.assertEqual(self.codes(), (4, 4))
        head = self.change("launcher/src/A.java")
        self.auto()
        self.assertEqual(self.codes(), (4, 5))
        self.assertIn(head[:7], self.offered("launcher")["versionName"])
        self.assertEqual(self.status(head), "success")
        self.change("shared/src/S.java")
        self.auto()
        self.assertEqual(self.codes(), (5, 6))

    def test_notes_are_the_pull_request_titles_since_the_offered_build(self):
        self.auto()
        self.change("probe/src/A.java", "wip", "feat(probe)!: enter the key first (#38)")
        self.change("server/main.go", "feat(server): not in the app")
        self.change("shared/src/S.java", "fix: retry uploads (#40)")
        self.auto()
        self.assertEqual(self.offered()["notes"], "Enter the key first. Retry uploads.")

    def test_github_failing_while_it_collects_the_notes_offers_nothing(self):
        self.github(down=True)
        self.auto(ok=False)
        self.assertEqual(self.codes(), (None, None))

    def test_offers_nothing_until_ci_passed(self):
        for ci in [("in_progress", None), ("completed", "failure"), ("completed", "cancelled")]:
            self.github(ci={"default": ci})
            self.auto()
            self.assertEqual(self.codes(), (None, None))
        self.github(ci={"default": ["completed", "success"]})
        self.auto()
        self.assertEqual(self.codes(), (4, 4))

    def test_a_failure_is_reported_once_and_does_not_stop_the_other_app(self):
        head = self.git("rev-parse", "HEAD")
        self.write(self.tmp / "break-car-probe", "")
        self.assertIn("javac: broken", self.auto(ok=False))
        self.auto(ok=False)
        self.assertEqual(self.codes(), (None, 4))
        self.assertEqual(self.status(head), "failure")
        self.assertEqual(self.github()["posted"], 1)
        (self.tmp / "break-car-probe").unlink()
        self.auto()
        self.assertEqual(self.codes(), (4, 4))
        self.assertEqual(self.status(head), "success")

    def test_a_crash_after_offering_does_not_offer_the_same_build_again(self):
        self.auto()
        (self.home / "probe.last").unlink()
        self.auto()
        self.assertEqual(self.codes(), (4, 4))

    def test_leftovers_in_its_checkout_do_not_reach_a_build(self):
        self.write(self.checkout / "probe/src/A.java", "leftover")
        self.write(self.checkout / "probe/src/B.java", "leftover")
        self.auto()
        self.assertEqual(self.git("status", "--porcelain", at=self.checkout), "")

    def test_a_build_offered_by_hand_stays_until_main_changes_the_app(self):
        self.auto()
        hand = self.tmp / "hand"
        self.git("clone", "-q", str(self.origin), str(hand))
        self.write(hand / "probe/src/A.java", "try this")
        self.git("commit", "-qam", "try", at=hand)
        self.run_script(hand / "probe/release.sh", "Try this")
        self.change("server/main.go")
        self.auto()
        self.assertEqual(self.offered()["notes"], "Try this")
        self.change("probe/src/A.java", "fix: merged")
        self.auto()
        self.assertEqual((self.offered()["versionCode"], self.offered()["notes"]), (6, "Merged."))

    def test_builds_from_before_update_json_named_the_source_are_recognised(self):
        self.auto()
        old = self.offered()
        del old["source"]
        (self.releases / "update.json").write_text(json.dumps(old))
        (self.home / "probe.last").unlink()
        self.auto()
        self.assertEqual(self.codes(), (4, 4))

    def test_a_rewritten_main_offers_nothing(self):
        self.change("probe/src/A.java")
        self.auto()
        self.git("reset", "-q", "--hard", "HEAD~1")
        self.assertIn("main was rewritten", self.auto(ok=False))
        self.assertEqual(self.codes(), (4, 4))

    def test_a_lost_update_json_does_not_restart_the_numbering(self):
        self.auto()
        (self.releases / "update.json").unlink()
        self.change("probe/src/A.java")
        self.assertIn("build 4 was offered before", self.auto(ok=False))
        self.assertEqual(self.codes(), (None, 4))

    def test_waits_for_another_release(self):
        self.releases.mkdir()
        lock = subprocess.Popen(["flock", self.releases / ".lock", "sh", "-c", "echo held; exec sleep 60"],
                                stdout=subprocess.PIPE)
        self.addCleanup(lambda: (lock.kill(), lock.wait(), lock.stdout.close()))
        lock.stdout.readline()
        self.assertIn("Another release is running", self.auto())
        self.assertEqual(self.codes(), (None, None))

    def test_release_says_which_command_failed(self):
        self.write(self.tmp / "break-aapt2", "")
        self.assertRegex(self.run_script(self.origin / "probe/release.sh", "x", ok=False), r"line \d+ failed.*aapt2")

    def check_offered(self, *commits, ok):
        now = datetime.now(timezone.utc)
        self.github(commits=[(sha, (now - timedelta(hours=age)).strftime("%Y-%m-%dT%H:%M:%SZ")) for sha, age in commits],
                    statuses={sha: [{"context": "Offered to the car", "state": sha, "description": ""}]
                              for sha, _ in commits if sha in ("success", "failure")})
        self.run_script(ROOT / "scripts/check-offered.sh", ok=ok)

    def test_the_check_on_github(self):
        self.check_offered(("success", 100), ok=True)
        self.check_offered(("new", 1), ("success", 100), ok=True)
        self.check_offered(("success", 1), ("skipped", 5), ok=True)
        self.check_offered(("failure", 1), ("success", 100), ok=False)
        self.check_offered(("new", 1), ("missed", 4), ("success", 100), ok=False)


if __name__ == "__main__":
    unittest.main()
