#!/usr/bin/env bash
# Runs the JVM logic checks and the Robolectric smoke test against the last ./compile.sh output.
# Downloads Maven, and the Robolectric and JUnit that pom.xml names, into $CAR_TOOLS/robolectric (default
# ../.tools/robolectric), and again when one of their versions changes.
set -euo pipefail
P=$(cd "$(dirname "$0")/.." && pwd)
ROOT=$P
source "$P/tools.sh"
R=$TOOLS/robolectric

# Robolectric's own classes name Android classes that are newer than the Android 14 the tests simulate, so its newest
# supported platform has to be on the class path. When an update fails with a missing android.* class, raise this.
TEST_JAR="$SDK/platforms/android-37.0/android.jar"
[ -e "$TEST_JAR" ] || { echo "Missing $TEST_JAR. Install it with: sdkmanager 'platforms;android-37.0'" >&2; exit 1; }

# renovate: datasource=maven depName=org.apache.maven:apache-maven
MAVEN_VERSION=3.10.3

want="$MAVEN_VERSION $(sha256sum < "$P/test/pom.xml")"
if [ "$(cat "$R/ready" 2>/dev/null)" != "$want" ]; then
  rm -rf "$R"; mkdir -p "$R/mvn" "$R/deps"
  U=https://repo1.maven.org/maven2/org/apache/maven/apache-maven/$MAVEN_VERSION/apache-maven-$MAVEN_VERSION-bin.tar.gz
  # Maven Central answers 429 when a shared address, such as a CI runner's, has asked too often. curl retries that.
  curl -sSfL --retry 5 -o "$R/maven.tgz" "$U"
  echo "$(curl -sSfL --retry 5 "$U.sha512")  $R/maven.tgz" | sha512sum -c - >/dev/null
  tar -xzf "$R/maven.tgz" -C "$R/mvn" --strip-components=1
  "$R/mvn/bin/mvn" -q -B -f "$P/test/pom.xml" -Dmaven.repo.local="$R/m2" dependency:copy-dependencies \
      -DoutputDirectory="$R/deps" -DincludeScope=runtime
  for a in "$R"/deps/*.aar; do [ -f "$a" ] || continue; unzip -q -o -p "$a" classes.jar > "${a%.aar}-aar.jar"; rm "$a"; done
  echo "$want" > "$R/ready"
fi

W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/logic" "$W/classes/com/android/tools"
javac -encoding UTF-8 -nowarn -d "$W/logic" "$P"/src/net/lipkau/binnacle/probe/{Redact,DexStrings,DriveFilter,Checks,Levels,DeviceKey}.java "$P/test/LogicTest.java"
java -cp "$W/logic" net.lipkau.binnacle.probe.LogicTest "$P/build/dex/classes.dex"

cat > "$W/classes/com/android/tools/test_config.properties" <<CFG
android_merged_manifest=$P/AndroidManifest.xml
android_resource_apk=$P/build/aligned.apk
android_custom_package=net.lipkau.binnacle.probe
CFG
CP="$P/build/classes:$(ls "$R"/deps/*.jar | tr '\n' ':')$JAR"
javac -encoding UTF-8 -nowarn -Xlint:-options -source 8 -target 8 -cp "$CP" -d "$W/classes" "$P/test/SmokeTest.java" 2>&1 | grep -v '^Note' || true
# Robolectric downloads its Android jar into ~/.m2. A home inside the tools folder keeps that download (and the CI
# cache) between runs; a fresh home each time fetched it again and ran into Maven Central's rate limit.
mkdir -p "$R/home"
# TEST_JAR comes last and only here, so the tests still compile against, and first look in, the platform the app uses.
# Robolectric opens files for the simulated Android through a private field of java.io, which Java 17 blocks by default.
java -Xmx1500m --add-opens=java.base/java.io=ALL-UNNAMED -Duser.home="$R/home" -cp "$W/classes:$CP:$TEST_JAR" org.junit.runner.JUnitCore net.lipkau.binnacle.probe.SmokeTest > "$W/smoke.log" 2>&1 \
  && { tail -2 "$W/smoke.log"; } \
  || { grep -v -E '^\s+at (org\.junit|java\.base|jdk\.|sun\.|org\.robolectric\.internal)' "$W/smoke.log" | tail -40; exit 1; }
