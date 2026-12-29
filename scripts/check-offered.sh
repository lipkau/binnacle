#!/usr/bin/env bash
# Fails when scripts/auto-release.sh failed, or stopped running: then main's newest commits lack its commit status.
# The "Car releases" workflow runs this, and GitHub emails the owner about a failed run.
set -euo pipefail

SLUG=lipkau/binnacle
CONTEXT="Offered to the car"
# Leaves time for CI and the next run of auto-release.sh.
overdue=$(date -u -d '3 hours ago' +%s)

commits=$(gh api "repos/$SLUG/commits?sha=main&per_page=50" --jq '.[] | "\(.sha) \(.commit.committer.date)"')
while read -r sha date; do
  status=$(gh api "repos/$SLUG/commits/$sha/status" |
    jq -r --arg context "$CONTEXT" '.statuses[] | select(.context == $context) | "\(.state) \(.description)"')
  case $status in
    success*) echo "${sha:0:7}: $status"; exit 0 ;;
    ?*) echo "::error::${sha:0:7}: $status"; exit 1 ;;
  esac
  # Commits merged in quick succession are offered together, and only the newest gets a status.
  if [ "$(date -u -d "$date" +%s)" -lt "$overdue" ]; then
    echo "::error::${sha:0:7}, merged $date, was never offered to the car. Either CI failed on main, or" \
      "scripts/auto-release.sh doesn't run on the coding host (see CONTRIBUTING.md)."
    exit 1
  fi
done <<<"$commits"
echo "Everything on main is newer than three hours."
