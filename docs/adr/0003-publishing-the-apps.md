# 3. The coding host signs and publishes the apps

Status: accepted, 2026-12-29

## Context

Merging a pull request updated the server but not the apps: someone had to run `release.sh` on the coding host.
Nobody did between 2 and 29 December 2026, so the car said "up to date" after many merged changes.
The owner wants every change to an app offered to the car once it is merged.

Whoever holds the signing key can make an app that the unit accepts as an update.
The key can't be replaced: with another one, the unit takes no update until the apps are uninstalled.

## Decision

- **The key stays on the coding host, and a script there publishes.**
  `scripts/auto-release.sh` looks for a new commit on `main`, checks that CI passed for it, and runs the existing `release.sh` for each app whose shipped source changed.
- **agent-host's sync hook runs it every ten minutes.**
  The hook lives in the home and the image starts it with the container, so it survives a restart and a rebuilt container.
  The container has no cron, and its `systemctl` has no systemd to talk to.
- **GitHub tells the owner when it fails or stops running.**
  The script sets a commit status, and the `Car releases` workflow fails when the status is bad or missing, which GitHub reports by email.
  A script can't report that it no longer runs, so something outside the host has to notice.

The host already held the key and wrote to the releases folder, so nothing gained access to either.
What changes is that a merge to `main` now reaches the car without another look.
The ruleset on `main`, CI, and the owner's tap before every install remain in between.

## Alternatives

- **Signing in CI**, with the key as a GitHub secret, and the server or the host fetching the signed build.
  It is simpler to run: no job on the host, and GitHub reports failures itself.
  But anyone who can change a workflow on a branch of this repository, or who controls an action it uses, could take the key, and a copied key can't be revoked.
  A GitHub environment limited to `main` narrows that down, but the key would still leave the host.
- **The server builds or signs.**
  It is reachable from the internet, so a flaw in it would give away the key.
- **A cron job on the NAS**, next to docker.config's `bin/auto-update`, that runs the script in the container.
  It works, but it is set up by hand as the NAS's administrator, outside any repository.
- **A scheduled task in T3 Code.**
  It would start an agent every time, for a job that needs no judgment.
- **The Home Assistant alert that `bin/auto-update` uses.**
  Its notification says that the NAS update failed, and a recovery here would clear a real alert from there.
  It also stays silent when the script doesn't run at all.
