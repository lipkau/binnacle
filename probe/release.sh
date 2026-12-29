#!/usr/bin/env bash
# Builds an app from the committed source and offers it to the unit. The probe server mounts the releases folder
# read-only, so the unit sees the build at its next update check; no image or deployment is involved.
#   probe/release.sh "What changed, in a sentence or two for the unit's screen"
# launcher/release.sh appends its own [app folder] [APK name] [package] [releases folder]; Car Probe is the default.
# CAR_PROBE_RELEASES names the folder (default ~/car-probe-releases, which docker.config mounts into the server).
set -euo pipefail
# Without this, a failing command that prints nothing would end the script without a word.
trap 'echo "release.sh: line $LINENO failed, nothing is offered: $BASH_COMMAND" >&2' ERR
ROOT="$(cd "$(dirname "$0")" && pwd)"
source "$ROOT/tools.sh"
source "$ROOT/../scripts/shipped.sh"
{ [ $# -eq 1 ] || [ $# -eq 5 ]; } && [ -n "$1" ] || { sed -n '4s/^# //p' "$0" >&2; exit 2; }
APP="${2:-$ROOT}"
APK_NAME="${3:-car-probe}"
PACKAGE="${4:-net.lipkau.binnacle.probe}"
BASE="${CAR_PROBE_RELEASES:-$HOME/car-probe-releases}"
OUT="${5:-$BASE}"

# One release at a time, or two could take the same version code. auto-release.sh holds the lock already.
mkdir -p "$BASE"
if [ -z "${CAR_RELEASE_LOCKED:-}" ]; then
  exec 9>"$BASE/.lock"
  flock -w 600 9 || { echo "Another release has been running for ten minutes; see who holds $BASE/.lock." >&2; exit 1; }
fi

# Every APK on the unit must match a commit, so a report can always be traced to its source. Both apps build through
# the scripts in probe/ and contain shared/.
sources=("$APP" "$ROOT" "$ROOT/../shared")
if [ -n "$(git -C "$ROOT" status --porcelain --untracked-files=all -- "${sources[@]}")" ]; then
  echo "Commit the changes in these folders first: ${sources[*]}" >&2
  exit 1
fi
commit=$(git -C "$ROOT" rev-parse --short HEAD)
shipped_id=$(source_id "$ROOT/.." HEAD "$(basename "$APP")")
base_code=$(sed -n 's/.*android:versionCode="\([0-9]*\)".*/\1/p' "$APP/AndroidManifest.xml")
base_name=$(sed -n 's/.*android:versionName="\([^"]*\)".*/\1/p' "$APP/AndroidManifest.xml")
current=$(python3 -I -c 'import json,sys
try: print(json.load(open(sys.argv[1]))["versionCode"])
except FileNotFoundError: print(0)' "$OUT/update.json")
# Android installs only a higher version code, so each build gets the next one. The manifest's own code belongs to what
# build.sh makes, which may be on the unit already.
code=$(( (current > base_code ? current : base_code) + 1 ))
name="$base_name build $code ($commit)"

VERSION_CODE=$code VERSION_NAME=$name "$ROOT/build.sh" "$APP" "$APK_NAME" >/dev/null
APK="$APP/dist/$APK_NAME.apk"
cert=$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[ "$cert" = "$PROBE_CERT" ] || { echo "$APK is signed with $cert, not $PROBE_CERT." >&2; exit 1; }
# Not through `head`: it closes the pipe early, and aapt2 then fails.
badging=$("$BT/aapt2" dump badging "$APK")
badging=${badging%%$'\n'*}
[[ $badging == *"name='$PACKAGE'"*"versionCode='$code'"* ]] || { echo "Unexpected APK: $badging" >&2; exit 1; }

mkdir -p "$OUT"
chmod 755 "$OUT"
python3 -I - "$OUT" "$APK" "$code" "$name" "$cert" "$1" "$APK_NAME" "$PACKAGE" "$shipped_id" <<'PY'
import hashlib, json, os, shutil, sys
out, apk, code, name, cert, notes, apk_name, package, source = sys.argv[1:]
code = int(code)
target = os.path.join(out, f"{apk_name}-{code}.apk")
# The APK first and update.json last, each renamed into place: the server never sees one without the other.
shutil.copyfile(apk, target + ".tmp")
os.chmod(target + ".tmp", 0o644)
os.replace(target + ".tmp", target)
data = open(target, "rb").read()
update = {"package": package, "versionCode": code, "versionName": name,
          "sha256": hashlib.sha256(data).hexdigest(), "size": len(data), "certSha256": cert, "notes": notes,
          # For auto-release.sh; the server passes on only the fields it knows.
          "source": source}
with open(os.path.join(out, "update.json.tmp"), "w") as f:
    json.dump(update, f, indent=2)
    f.write("\n")
os.chmod(os.path.join(out, "update.json.tmp"), 0o644)
os.replace(os.path.join(out, "update.json.tmp"), os.path.join(out, "update.json"))
for old in os.listdir(out):
    if old.startswith(apk_name + "-") and old.endswith(".apk") and old != os.path.basename(target):
        os.remove(os.path.join(out, old))
print(f"Offering {name} ({len(data) // 1024} KB) from {out}")
PY
