#!/usr/bin/env bash
# Runs the JVM logic checks and the Robolectric smoke test against the last ./compile.sh output.
set -euo pipefail
P=$(cd "$(dirname "$0")/.." && pwd)
ROOT=$P
source "$P/tools.sh"
source "$P/test/robolectric.sh"

mkdir -p "$W/logic"
javac -encoding UTF-8 -nowarn -d "$W/logic" "$P"/src/net/lipkau/binnacle/probe/{Redact,DexStrings,DriveFilter,Pace,Levels,Hardware}.java "$P/../shared/src/net/lipkau/binnacle/shared/Checks.java" "$P/test/LogicTest.java"
java -cp "$W/logic" net.lipkau.binnacle.probe.LogicTest "$P/build/dex/classes.dex"

robolectric "$P" net.lipkau.binnacle.probe SmokeTest QrCodeTest
