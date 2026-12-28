#!/usr/bin/env bash
# Builds dist/car-probe.apk and signs it with the one key the unit accepts.
#   probe/build.sh [app folder] [APK name]     Car Probe by default; launcher/build.sh passes its own
# The key is never in git. It lives at signing/probe.keystore, or wherever CAR_PROBE_KEYSTORE points.
# Its password is never in git either: CAR_PROBE_KEYSTORE_PASS, or the file <keystore>.pass beside it.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
source "$ROOT/tools.sh"
APP="${1:-$ROOT}"
APK="$APP/dist/${2:-car-probe}.apk"

KS="${CAR_PROBE_KEYSTORE:-$ROOT/signing/probe.keystore}"

# Check the key before compiling: a missing key used to be replaced by a new one without a word.
if [ ! -f "$KS" ]; then
  echo "No signing key at $KS. Copy the original key there (see README.md); never create a new one." >&2
  exit 1
fi
# The password reaches keytool and apksigner through the environment, never on a command line that
# `ps` shows.
if [ -z "${CAR_PROBE_KEYSTORE_PASS:-}" ] && [ -f "$KS.pass" ]; then
  CAR_PROBE_KEYSTORE_PASS=$(cat "$KS.pass")
fi
if [ -z "${CAR_PROBE_KEYSTORE_PASS:-}" ]; then
  echo "No password for $KS. Set CAR_PROBE_KEYSTORE_PASS or put it in $KS.pass (see CONTRIBUTING.md)." >&2
  exit 1
fi
export CAR_PROBE_KEYSTORE_PASS
if ! listing=$(keytool -list -v -keystore "$KS" -storepass:env CAR_PROBE_KEYSTORE_PASS -alias probe 2>&1); then
  echo "keytool can't read the key 'probe' in $KS; is the password right?" >&2
  printf '%s\n' "$listing" | tail -n 3 >&2
  exit 1
fi
found=$(printf '%s\n' "$listing" | sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f')
if [ "$found" != "$PROBE_CERT" ]; then
  echo "The key at $KS has certificate ${found:-unreadable}, not $PROBE_CERT. The unit would refuse this update." >&2
  exit 1
fi

"$ROOT/compile.sh" "$APP"
mkdir -p "$APP/dist"
"$BT/apksigner" sign --ks "$KS" --ks-pass env:CAR_PROBE_KEYSTORE_PASS --key-pass env:CAR_PROBE_KEYSTORE_PASS \
  --ks-key-alias probe \
  --out "$APK" "$APP/build/aligned.apk"
signed=$("$BT/apksigner" verify --print-certs "$APK" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
if [ "$signed" != "$PROBE_CERT" ]; then
  rm -f "$APK"
  echo "The signed APK has certificate $signed, not $PROBE_CERT." >&2
  exit 1
fi
sha256sum "$APK"
