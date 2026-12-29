#!/usr/bin/env bash
# Starts the image and checks that it answers and stops cleanly: tests/smoke.sh <image>
set -euo pipefail

image=${1:?usage: tests/smoke.sh <image>}
work=$(mktemp -d)
passphrase='smoke "test" passphrase'
key=$(printf %043d 1)
container=$(docker run --detach --publish 127.0.0.1::8080 --health-interval 1s --env PASSPHRASE="$passphrase" "$image")
trap 'docker rm --force --volumes "$container" >/dev/null; rm -r "$work"' EXIT

fail() {
  echo "FAILED: $1" >&2
  docker logs "$container" >&2
  exit 1
}

for _ in {1..30}; do
  health=$(docker inspect --format '{{.State.Health.Status}}' "$container")
  [[ $health == healthy ]] && break
  sleep 1
done
[[ $health == healthy ]] || fail "the image's health check does not pass"

# Connecting and a report are stored in /data, which the non-root user must be able to write.
server=http://$(docker port "$container" 8080/tcp)
curl -fsS -o /dev/null -H "Authorization: Bearer $key" --data '{"passphrase":"smoke \"test\" passphrase"}' "$server/v1/passphrase" ||
  fail "it does not take the passphrase"
printf 'PK\003\004smoke test' >"$work/report.zip"
report=$(sha256sum "$work/report.zip" | cut -d" " -f1)
url=$server/v1/reports/$report
curl -fsS -o /dev/null --upload-file "$work/report.zip" -H "Authorization: Bearer $key" "$url" || fail "it does not take a report"
status=$(curl -sS -o /dev/null -w '%{http_code}' --upload-file "$work/report.zip" "$url")
[[ $status == 401 ]] || fail "it answers a report without a credential with $status instead of 401"

# Docker kills a container that ignores the stop signal for 10 seconds; it then exits with 137.
docker stop "$container" >/dev/null
code=$(docker inspect --format '{{.State.ExitCode}}' "$container")
[[ $code == 0 ]] || fail "it exits with $code when Docker stops it"
echo "smoke test passed"
