#!/usr/bin/env bash
# Compiles build/aligned.apk, unsigned, without Gradle. build.sh signs it; tests and CI use it as it is.
# Tools: JDK 17 and Android build-tools 34.0.0 with platform android-34. Point JAVA_HOME and ANDROID_HOME at them,
# or set CAR_TOOLS to a folder holding jdk/ and sdk/ (default: ../.tools next to the repository).
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
source "$ROOT/tools.sh"
OUT="$ROOT/build"
rm -rf "$OUT"
mkdir -p "$OUT/gen" "$OUT/classes" "$OUT/dex"

"$BT/aapt2" compile --dir "$ROOT/res" -o "$OUT/res.zip"
# release.sh numbers each build: VERSION_CODE and VERSION_NAME replace the manifest's values when set.
version=()
[ -z "${VERSION_CODE:-}" ] || version=(--version-code "$VERSION_CODE" --version-name "$VERSION_NAME" --replace-version)
"$BT/aapt2" link -I "$JAR" --manifest "$ROOT/AndroidManifest.xml" --java "$OUT/gen" \
  --min-sdk-version 29 --target-sdk-version 34 "${version[@]}" -o "$OUT/unsigned.apk" "$OUT/res.zip"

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
