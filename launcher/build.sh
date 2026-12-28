#!/usr/bin/env bash
# Builds and signs dist/binnacle.apk with Car Probe's key: both apps have one owner, and one key to keep safe.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
exec "$ROOT/../probe/build.sh" "$ROOT" binnacle
