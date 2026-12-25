#!/usr/bin/env bash
# Runs the JVM logic checks and the Robolectric smoke test against the last ./compile.sh output.
# Downloads Maven, and the Robolectric and JUnit in the POM below, once into $CAR_TOOLS/robolectric
# (default ../.tools/robolectric).
set -euo pipefail
P=$(cd "$(dirname "$0")/.." && pwd)
ROOT=$P
source "$P/tools.sh"
R=$TOOLS/robolectric

if [ ! -f "$R/ready" ]; then
  rm -rf "$R"; mkdir -p "$R/mvn" "$R/deps"
  V=3.9.9; U=https://repo1.maven.org/maven2/org/apache/maven/apache-maven/$V/apache-maven-$V-bin.tar.gz
  # Maven Central answers 429 when a shared address, such as a CI runner's, has asked too often. curl retries that.
  curl -sSfL --retry 5 -o "$R/maven.tgz" "$U"
  echo "$(curl -sSfL --retry 5 "$U.sha512")  $R/maven.tgz" | sha512sum -c - >/dev/null
  tar -xzf "$R/maven.tgz" -C "$R/mvn" --strip-components=1
  cat > "$R/pom.xml" <<'POM'
<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>x</groupId><artifactId>smoke</artifactId><version>1</version>
<repositories><repository><id>google</id><url>https://dl.google.com/android/maven2</url></repository></repositories>
<dependencies>
<dependency><groupId>org.robolectric</groupId><artifactId>robolectric</artifactId><version>4.13</version></dependency>
<dependency><groupId>junit</groupId><artifactId>junit</artifactId><version>4.13.2</version></dependency>
</dependencies></project>
POM
  "$R/mvn/bin/mvn" -q -B -f "$R/pom.xml" -Dmaven.repo.local="$R/m2" dependency:copy-dependencies \
      -DoutputDirectory="$R/deps" -DincludeScope=runtime
  for a in "$R"/deps/*.aar; do [ -f "$a" ] || continue; unzip -q -o -p "$a" classes.jar > "${a%.aar}-aar.jar"; rm "$a"; done
  touch "$R/ready"
fi

W=$(mktemp -d); trap 'rm -rf "$W"' EXIT
mkdir -p "$W/logic" "$W/classes/com/android/tools"
javac -encoding UTF-8 -nowarn -d "$W/logic" "$P"/src/net/lipkau/binnacle/probe/{Redact,DexStrings,DriveFilter,Checks,Levels}.java "$P/test/LogicTest.java"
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
java -Xmx1500m -Duser.home="$R/home" -cp "$W/classes:$CP" org.junit.runner.JUnitCore net.lipkau.binnacle.probe.SmokeTest > "$W/smoke.log" 2>&1 \
  && { tail -2 "$W/smoke.log"; } \
  || { grep -v -E '^\s+at (org\.junit|java\.base|jdk\.|sun\.|org\.robolectric\.internal)' "$W/smoke.log" | tail -40; exit 1; }
