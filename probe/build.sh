#!/usr/bin/env bash
# Builds dist/car-probe.apk and signs it with the one key the unit accepts.
# The key is never in git. It lives at signing/probe.keystore, or wherever CAR_PROBE_KEYSTORE points.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
source "$ROOT/tools.sh"

# SHA-256 of the certificate that signed every Car Probe on the unit. Android installs an update only if it is signed
# with the same certificate, so a build with any other key is useless and must never be produced.
CERT=7fbcacec103e84ed495a321ae4b6d3e8d1547c6ef4455894bb1b5a406d650481
KS="${CAR_PROBE_KEYSTORE:-$ROOT/signing/probe.keystore}"
PASS=carprobe

# Check the key before compiling: a missing key used to be replaced by a new one without a word.
if [ ! -f "$KS" ]; then
  echo "No signing key at $KS. Copy the original key there (see README.md); never create a new one." >&2
  exit 1
fi
found=$(keytool -list -v -keystore "$KS" -storepass "$PASS" -alias probe 2>/dev/null \
  | sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f')
if [ "$found" != "$CERT" ]; then
  echo "The key at $KS has certificate ${found:-unreadable}, not $CERT. The unit would refuse this update." >&2
  exit 1
fi

"$ROOT/compile.sh"
mkdir -p "$ROOT/dist"
"$BT/apksigner" sign --ks "$KS" --ks-pass "pass:$PASS" --key-pass "pass:$PASS" --ks-key-alias probe \
  --out "$ROOT/dist/car-probe.apk" "$ROOT/build/aligned.apk"
signed=$("$BT/apksigner" verify --print-certs "$ROOT/dist/car-probe.apk" | sed -n 's/^Signer #1 certificate SHA-256 digest: //p')
if [ "$signed" != "$CERT" ]; then
  rm -f "$ROOT/dist/car-probe.apk"
  echo "The signed APK has certificate $signed, not $CERT." >&2
  exit 1
fi
sha256sum "$ROOT/dist/car-probe.apk"
