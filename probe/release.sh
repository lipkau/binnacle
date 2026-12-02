#!/usr/bin/env bash
# Makes dist/car-probe.apk the update the server offers: replaces the APK in releases/ and writes releases/update.json.
#   probe/release.sh "What changed, in a sentence or two for the unit's screen"
# Commit the result in a pull request. The unit is offered it once the image with it is deployed.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
source "$ROOT/tools.sh"
[ $# -eq 1 ] && [ -n "$1" ] || { sed -n '3s/^# //p' "$0" >&2; exit 2; }
APK="$ROOT/dist/car-probe.apk"
OUT="$ROOT/../releases"
[ -f "$APK" ] || { echo "No $APK. Run build.sh first." >&2; exit 1; }

cert=$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
[ "$cert" = "$PROBE_CERT" ] || { echo "$APK is signed with $cert, not $PROBE_CERT." >&2; exit 1; }
badging=$("$BT/aapt2" dump badging "$APK" | head -1)
package=$(sed -n "s/.*package: name='\([^']*\)'.*/\1/p" <<<"$badging")
code=$(sed -n "s/.*versionCode='\([0-9]*\)'.*/\1/p" <<<"$badging")
name=$(sed -n "s/.*versionName='\([^']*\)'.*/\1/p" <<<"$badging")
[ "$package" = app.carprobe.dynavin ] || { echo "Unexpected package $package." >&2; exit 1; }

python3 -I - "$OUT" "$APK" "$code" "$name" "$cert" "$1" <<'PY'
import hashlib, json, os, shutil, sys
out, apk, code, name, cert, notes = sys.argv[1:]
code = int(code)
current = os.path.join(out, "update.json")
if os.path.exists(current):
    with open(current) as f:
        previous = json.load(f)["versionCode"]
    if code <= previous:
        sys.exit(f"versionCode {code} is not higher than the released {previous}; the unit would not install it.")
for old in os.listdir(out):
    if old.startswith("car-probe-") and old.endswith(".apk"):
        os.remove(os.path.join(out, old))
target = os.path.join(out, f"car-probe-{code}.apk")
shutil.copyfile(apk, target)
data = open(target, "rb").read()
update = {"package": "app.carprobe.dynavin", "versionCode": code, "versionName": name,
          "sha256": hashlib.sha256(data).hexdigest(), "size": len(data), "certSha256": cert, "notes": notes}
with open(current, "w") as f:
    json.dump(update, f, indent=2)
    f.write("\n")
print(f"Released {name} ({code}) to {out}")
PY
