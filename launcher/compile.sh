#!/usr/bin/env bash
# Compiles build/aligned.apk, unsigned, with Car Probe's build script and tools.
set -euo pipefail
ROOT="$(cd "$(dirname "$0")" && pwd)"
exec "$ROOT/../probe/compile.sh" "$ROOT"
