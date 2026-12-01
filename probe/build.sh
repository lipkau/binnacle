#!/usr/bin/env bash
# Builds and signs dist/car-probe.apk without Gradle.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
TOOLS="${CAR_TOOLS:-$ROOT/../.tools}"
export JAVA_HOME="$TOOLS/jdk"
export PATH="$JAVA_HOME/bin:$PATH"
BT="$TOOLS/sdk/build-tools/34.0.0"
JAR="$TOOLS/sdk/platforms/android-34/android.jar"
OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex" "$ROOT/dist" "$ROOT/signing"

"$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res.zip"
"$BT/aapt2" link -I "$JAR" --manifest "$ROOT/AndroidManifest.xml" --java "$OUT/gen" \
  --min-sdk-version 29 --target-sdk-version 34 -o "$OUT/unsigned.apk" "$OUT/res.zip"

find "$ROOT/src" "$OUT/gen" -name '*.java' > "$OUT/sources.txt"
javac -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -bootclasspath "$JAR:$BT/core-lambda-stubs.jar" -d "$OUT/classes" @"$OUT/sources.txt"
find "$OUT/classes" -name '*.class' > "$OUT/classes.txt"
"$BT/d8" --release --min-api 29 --lib "$JAR" --output "$OUT/dex" @"$OUT/classes.txt"

python3 -I - "$OUT/unsigned.apk" "$OUT/dex/classes.dex" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(sys.argv[2], 'classes.dex')
PY
"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="$ROOT/signing/probe.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass carprobe -keypass carprobe -alias probe \
    -keyalg RSA -keysize 2048 -validity 10000 -dname "CN=Car Probe" >/dev/null 2>&1
fi
"$BT/apksigner" sign --ks "$KS" --ks-pass pass:carprobe --key-pass pass:carprobe \
  --out "$ROOT/dist/car-probe.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify "$ROOT/dist/car-probe.apk"
ls -la "$ROOT/dist/car-probe.apk"
