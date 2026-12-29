#!/usr/bin/env bash
# Builds the launcher from the committed source and offers it to the unit, as probe/release.sh does for Car Probe.
#   launcher/release.sh "What changed, in a sentence or two for the unit's screen"
# Its files go into launcher/ inside the releases folder, where the server looks for them.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
[ $# -eq 1 ] && [ -n "$1" ] || { sed -n '3s/^# //p' "$0" >&2; exit 2; }
exec "$ROOT/../probe/release.sh" "$1" "$ROOT" binnacle net.lipkau.binnacle.launcher \
  "${CAR_PROBE_RELEASES:-$HOME/car-probe-releases}/launcher"
