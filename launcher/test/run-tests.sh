#!/usr/bin/env bash
# Runs the Robolectric tests against the last ./compile.sh output.
# SCREENSHOTS=<folder> also saves the screens the tests draw there, as PNG files.
set -euo pipefail
APP=$(cd "$(dirname "$0")/.." && pwd)
ROOT=$APP/../probe
source "$ROOT/tools.sh"
source "$ROOT/test/robolectric.sh"
robolectric "$APP" net.lipkau.binnacle.launcher LauncherTest UpdatesTest CrashTest
