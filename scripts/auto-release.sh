#!/usr/bin/env bash
# Offers the unit the apps on main: builds each app whose shipped source changed, once CI passed, with its release.sh.
# The coding host runs this every few minutes; CONTRIBUTING.md says how, and docs/adr/0003 why there.
#   CAR_PROBE_KEYSTORE=<key> CAR_TOOLS=<tools> scripts/auto-release.sh
# It builds in a checkout of its own, `checkout` in CAR_RELEASE_HOME (default ~/.local/share/binnacle-releases), and
# throws away everything in there that isn't on main. Beside it are last-run.log and what it has handled per app.
set -euo pipefail
# A failure inside $(...) ends the script too, instead of leaving an empty value.
shopt -s inherit_errexit

STATE="${CAR_RELEASE_HOME:-$HOME/.local/share/binnacle-releases}"
REPO="$STATE/checkout"
SLUG=lipkau/binnacle
BASE="${CAR_PROBE_RELEASES:-$HOME/car-probe-releases}"
# scripts/check-offered.sh looks for this commit status and makes GitHub tell the owner.
CONTEXT="Offered to the car"

die() { echo "$*" >&2; exit 1; }

field() { jq -r --arg name "$2" '.[$name] // empty' "$1"; }

# The titles of the merged pull requests that changed the app after $base, as sentences.
notes() {
  local app=$1 base=$2 head=$3 shipped commit commits title all=""
  shipped_paths "$app"
  if [ -n "$base" ]; then
    commits=$(git -C "$REPO" log --reverse --format=%H "$base..$head" -- "${shipped[@]}")
  else
    commits=$(git -C "$REPO" log --reverse -n 10 --format=%H "$head" -- "$app/src")
  fi
  for commit in $commits; do
    title=$(gh api "repos/$SLUG/commits/$commit/pulls" --jq '.[0].title // empty')
    [ -n "$title" ] || title=$(git -C "$REPO" log -1 --format=%s "$commit")
    # "feat(probe)!: enter the key (#38)" becomes "Enter the key."
    title=$(sed -E 's/^[a-z]+(\([^)]*\))?!?: *//; s/ \(#[0-9]+\)$//; s/\.$//' <<<"$title")
    all+="${all:+ }${title^}."
  done
  printf '%s\n' "$all"
}

# offer <app folder> <releases folder> <commit>
offer() {
  local app=$1 out=$2 head=$3 last="" last_code=0 handled="" code=0 offered="" commit="" source text
  source=$(source_id "$REPO" "$head" "$app")

  if [ -f "$STATE/$app.last" ]; then
    read -r last last_code <"$STATE/$app.last"
    git -C "$REPO" merge-base --is-ancestor "$last" "$head" ||
      die "main was rewritten: $head doesn't contain $last, which was handled before. Check main, then delete $STATE/$app.last to continue from it."
    handled=$(source_id "$REPO" "$last" "$app")
  fi
  if [ -f "$out/update.json" ]; then
    code=$(field "$out/update.json" versionCode)
    offered=$(field "$out/update.json" source)
    commit=$(field "$out/update.json" versionName | sed -n 's/.*(\([0-9a-f]*\))$/\1/p')
    # A build made by hand from a branch names a commit that isn't on main.
    git -C "$REPO" merge-base --is-ancestor "${commit:-none}" "$head" 2>/dev/null || commit=""
    # Builds from before update.json had a source.
    [ -n "$offered" ] || [ -z "$commit" ] || offered=$(source_id "$REPO" "$commit" "$app")
  fi
  # The next code counts on from update.json. Without it, a build could get a code the unit already has.
  [ "$code" -ge "$last_code" ] ||
    die "$out/update.json offers build $code, but build $last_code was offered before. Restore the newer update.json."

  if [ "$source" = "$offered" ]; then
    echo "$app: already offered."
  elif [ "$source" = "$handled" ]; then
    # Someone offered another build by hand, to try it in the car. It stays until main changes the app.
    echo "$app: unchanged on main; leaving the build that was offered by hand."
  else
    text=$(notes "$app" "${commit:-$last}" "$head")
    CAR_RELEASE_LOCKED=1 "$REPO/$app/release.sh" "$text"
    code=$(field "$out/update.json" versionCode)
    touch "$STATE/published"
  fi
  echo "$head $code" >"$STATE/$app.last.tmp"
  mv "$STATE/$app.last.tmp" "$STATE/$app.last"
}

# report <commit> <state> <description>: sets the commit status, unless it says so already.
report() {
  local now
  now=$(gh api "repos/$SLUG/commits/$1/status" |
    jq -r --arg context "$CONTEXT" '.statuses[] | select(.context == $context) | "\(.state) \(.description)"')
  [ "$now" = "$2 $3" ] ||
    gh api --silent "repos/$SLUG/statuses/$1" -f state="$2" -f context="$CONTEXT" -f description="$3"
}

run() {
  local head ci app out status failed="" offered=""
  date -u +'Started %Y-%m-%dT%H:%M:%SZ'
  [ -d "$REPO/.git" ] || die "No checkout at $REPO. Clone https://github.com/$SLUG there."
  git -C "$REPO" fetch --quiet --no-tags origin +main:refs/remotes/origin/main
  head=$(git -C "$REPO" rev-parse refs/remotes/origin/main)

  # Only the run for the push to main: other runs can carry the same commit.
  ci=$(gh api "repos/$SLUG/actions/workflows/ci.yml/runs?branch=main&event=push&head_sha=$head" \
    --jq '.workflow_runs[0] // {} | "\(.status) \(.conclusion)"')
  if [ "$ci" != "completed success" ]; then
    echo "CI hasn't passed for $head ($ci); offering nothing."
    return 0
  fi

  git -C "$REPO" checkout --quiet --force --detach "$head"
  git -C "$REPO" clean -ffdxq
  source "$REPO/scripts/shipped.sh"

  for app in probe launcher; do
    out=$BASE
    [ "$app" = probe ] || out=$BASE/$app
    # In a subshell, so that one app's failure doesn't keep the other from the car. Not in an `if`, which would turn
    # off set -e inside.
    set +e
    (set -e; offer "$app" "$out" "$head")
    status=$?
    set -e
    [ "$status" -eq 0 ] || failed+="${failed:+ and }$app"
    [ ! -f "$out/update.json" ] || offered+="${offered:+, }$app $(field "$out/update.json" versionName)"
  done
  if [ -n "$failed" ]; then
    # Anyone can read a commit status, so the reason stays in the log.
    report "$head" failure "Failed for $failed; last-run.log on the coding host says why"
    return 1
  fi
  report "$head" success "$offered"
}

# A function, so bash has read the whole file before the checkout replaces it.
main() {
  local status
  mkdir -p "$STATE" "$BASE"
  # Held to the end, so nobody else offers a build between the decision here and release.sh.
  exec 9>"$BASE/.lock"
  flock -n 9 || { echo "Another release is running; leaving this one to the next run."; return 0; }
  rm -f "$STATE/published"
  set +e
  (set -e; run) >"$STATE/last-run.log" 2>&1
  status=$?
  set -e
  # Most runs have nothing to do, and shouldn't fill the caller's log.
  if [ "$status" -ne 0 ] || [ -f "$STATE/published" ]; then cat "$STATE/last-run.log"; fi
  return "$status"
}

main
exit
