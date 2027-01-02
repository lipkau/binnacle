# binnacle

A dashboard for one Dynavin D10 Premium head unit (D10-DF56, Android 14) in the owner's car.
`launcher/` is the dashboard, an Android app (Java, no Gradle).
`probe/` is Car Probe, a diagnostic app built the same way, whose reports decide what the launcher can do.
`shared/` is the Java source both apps contain: asking the probe server for a build, checking it and handing it to Android.
Car Probe installs the launcher for the first time this way.
`server/` is the probe server (Go, standard library only) that collects the unit's reports and offers updates of both apps.

## Validate

Run `npm ci && npm run lint`, `python3 -m unittest discover -s tests`, `probe/compile.sh && probe/test/run-tests.sh`, `launcher/compile.sh && launcher/test/run-tests.sh` and, in `server/`, `gofmt -l . && go vet ./... && go test ./...` before committing; CI runs the same.
[CONTRIBUTING.md](CONTRIBUTING.md) covers the tools, the signing key and releases.
Never run `probe/build.sh` or `launcher/build.sh` without the original key in place.

## Rules

- Never commit the signing key (`probe/signing/probe.keystore`) or a signed APK. An APK signed with any other key
  can't update the app on the unit.
- Sign every app in this repository with the one existing key, until the owner decides otherwise. Never create another.
- Car Probe's package name is `net.lipkau.binnacle.probe`, and the launcher's is `net.lipkau.binnacle.launcher`.
  Never change one: the unit treats another package name as another app, so it would stop taking updates.
- A merge to `main` offers the changed apps to the unit without anyone running a script: `scripts/auto-release.sh` runs on the coding host, once CI passed.
  The pull request's title becomes the notes the owner reads in the car, so write it for them.
- Run `probe/release.sh` or `launcher/release.sh` yourself only when the owner asks to try a build before it is merged, after `compile.sh` and the logic checks pass and the change is committed and pushed.
  It offers the build within a minute: the server reads `~/car-probe-releases` on this host directly.
  Never edit that folder, or `~/.local/share/binnacle-releases`, by hand.
- The signing key stays on the coding host: never in GitHub, not even as a secret, and never on the server.
  [ADR 3](docs/adr/0003-publishing-the-apps.md) says why.
- Installing the launcher must change nothing on the unit: it becomes a home app only when the owner turns that on.
  With another home app than Dynavin's, the display behind the steering wheel lost the station and the directions.
- The launcher leaves out a value the unit doesn't send. Never show a guess or a placeholder number.
- Reports can contain routes, phone names and other personal details. Never commit one, and never paste one into an
  issue or pull request.
- Nothing here may change the unit's own software. Don't install Dynavin's updates as part of a test.
- The server is reachable from the internet. Keep it unable to list, read or delete reports over HTTP, never unpack
  or open an upload, and never let it send the unit anything but a build of the two apps that the user installs and the answers to the
  unit's own requests. The unit makes its credential itself; the server never sends one.
- Car Probe uses the internet only when the owner taps a button for it, with two exceptions: it uploads saved reports of up to 25 MB and the crash reports of both apps by itself, only to the owner's probe server, until the owner turns either off.
  It never does so during a drive recording or with a credential the server refused.
  Uploading, checking for an update or the launcher and downloading it don't ask whether the car is parked; installing it does.
  [ADR 2](docs/adr/0002-uploads-by-themselves.md) says why.
- A crash report has the stack trace, the app, its version, the time and the thread, and of an exception's message only names from code.
  The launcher hands its crash reports to Car Probe and never uploads one itself.
  An app that crashes only writes the report down; a later process sends it.
  [ADR 4](docs/adr/0004-crash-reports.md) says why.
- The launcher may look for an update by itself on unmetered Wi-Fi, but downloads and installs one only after the owner taps "I'm parked", and Android asks again.
  It must work fully offline, and must never change the Wi-Fi or switch networks: wireless Android Auto and CarPlay use it too.
- The car's credential, the passphrase and Authentik's tokens must never be in git, in the APK, in a log or in a report.
  Car Probe gives the credential only to apps signed with its own key, which is how the launcher gets it.
  [ADR 1](docs/adr/0001-connecting-the-car.md) says why connecting works as it does.

## Images

CI publishes `ghcr.io/lipkau/binnacle`; `.github/workflows/ci.yml` defines the tags. For pull requests that change the
image, explain the effect on the unit and apply exactly one of `release:patch`, `release:minor` or `release:major`
when opening the pull request. If the level is unclear, ask and leave it unlabeled. This repository only publishes
images. The deployment lives in `lipkau/docker.config`.
