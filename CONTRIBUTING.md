# Contributing

`npm ci && npm run lint` checks the Markdown, as CI does.

## The Android apps

Car Probe and the launcher are plain Java built without Gradle.
Both contain the source in `shared/`.
They need the JDK and the Android SDK packages that the `Launcher and Car Probe` job in `.github/workflows/ci.yml` installs; `probe/tools.sh` names the build-tools and platform they use.
Point `JAVA_HOME` and `ANDROID_HOME` at them, or set `CAR_TOOLS` to a folder holding `jdk/` and `sdk/` (default: `.tools` in the repository folder, which git ignores).

- `probe/compile.sh` compiles the unsigned `probe/build/aligned.apk`. It needs no key.
- `probe/test/run-tests.sh` runs `test/LogicTest.java` and the Robolectric `test/SmokeTest.java` against the last
  compile.
  The first run downloads Maven, and the Robolectric and JUnit versions that `test/pom.xml` names, into `$CAR_TOOLS/robolectric`.
  Renovate proposes their updates.
  The smoke test also needs a newer Android platform than the app does; `test/robolectric.sh` names it.
- `probe/build.sh` compiles and signs `probe/dist/car-probe.apk`.
- `launcher/compile.sh`, `launcher/test/run-tests.sh` and `launcher/build.sh` do the same for the launcher, through Car Probe's scripts and with its key.
  The signed APK is `launcher/dist/binnacle.apk`; `launcher/README.md` says how to install it.
  With `SCREENSHOTS=<folder>`, the launcher's tests also save its screens there as PNG files.
  Car Probe's tests save the screen with the QR code as `connect.png` in the same way.
  After changing a screen of the launcher, run them with `SCREENSHOTS=$PWD/launcher/screenshots` and commit the pictures that `launcher/README.md` shows.
- `probe/release.sh "<notes>"` and `launcher/release.sh "<notes>"` build the committed source and offer it to the unit (see
  [Offering a build to the unit](#offering-a-build-to-the-unit)).

### The signing key

Both apps are signed with one key.
Android installs an update over one of them only if it carries the same signing certificate as the installed app. That
certificate's SHA-256 starts with `7fbcacec`, and `build.sh` refuses any key with a different one. It never creates a
key: with a new one, every later update would fail on the unit until Car Probe is uninstalled, which loses its
settings and permissions.

The key is never in git. The master copy is in 1Password. `build.sh` reads `probe/signing/probe.keystore`, or the
file that `CAR_PROBE_KEYSTORE` names. Its password is in 1Password too: `build.sh` takes it from
`CAR_PROBE_KEYSTORE_PASS`, or from a file named like the keystore plus `.pass` (`probe/signing/probe.keystore.pass`).
Keep both working copies readable only by you (`chmod 600`). A keystore that `CAR_PROBE_KEYSTORE` names, and its
`.pass` file, belong outside the checkout: `release.sh` refuses to build with untracked files in it.

To change the password, copy the key into a new keystore with the new password. The certificate stays the same, so
updates still install. This works for PKCS12, where `keytool -keypasswd` doesn't:

`keytool` is in the JDK's `bin` folder (`$JAVA_HOME/bin`, or `$CAR_TOOLS/jdk/bin`); put it on your `PATH` first.

```sh
cd probe/signing
keytool -importkeystore -srckeystore probe.keystore -destkeystore probe.keystore.new \
  -deststoretype PKCS12 -srcalias probe -destalias probe
# keytool asks for the new password, then the old one.
mv probe.keystore probe.keystore.old && mv probe.keystore.new probe.keystore
# Put the new password in probe.keystore.pass (chmod 600) and in 1Password, then check the certificate:
../build.sh   # fails before compiling if the key or password is wrong
```

Replace the copy in 1Password with the new keystore, then delete `probe.keystore.old`.

### Offering a build to the unit

The probe server mounts `~/car-probe-releases` on the coding host read-only and re-reads it on each update check, so
a build reaches the unit without an image or a deployment. This is for working in the car: change, build, install,
test, within a minute or two.

1. Commit the change.
   `release.sh` refuses uncommitted changes in the app's folder, `probe/` and `shared/`, so every APK maps to a commit; its version name ends in that commit.
2. Run `probe/release.sh "<what changed>"`, or `launcher/release.sh "<what changed>"` for the launcher.
   It signs with the original key (via `build.sh`), gives the build the next version code, and writes the APK and `update.json` into the folder, each renamed into place.
   The launcher's files go into `launcher/` inside that folder.
3. On the unit, in Car Probe's step 1: "Check for updates", then download and install.
   In the launcher: "Update" on the dashboard, or "Updates" in Setup to check at once.
   Android asks for confirmation every time.

The server checks every build against its `update.json` and the pinned certificate, and offers nothing if one fails.
Raise `versionName` in the manifest for a new feature release; the build numbers count on from there.

### Moving the unit to 2.0

Car Probe 2.0 is `net.lipkau.binnacle.probe`; earlier versions were `app.carprobe.dynavin`. Android treats them as two
apps, so the old one can't update to 2.0, and the move happens once, by hand:

1. Deploy a probe server from `ghcr.io/lipkau/binnacle`. Servers from `ghcr.io/lipkau/dynavin` offer updates only for
   `app.carprobe.dynavin`.
2. In the old Car Probe, upload every report that is still waiting. They stay with the old app.
3. Run `probe/build.sh` and copy `probe/dist/car-probe.apk` and `probe/usb-stick/INSTALL.txt` to a USB stick. Install
   it on the unit as INSTALL.txt says. Both apps are installed side by side now, both called Car Probe; step 1 shows
   the version.
4. In Car Probe 2.0, set everything up again: restricted settings and notification access, "install unknown apps",
   and connect it in step 1. Upload a report.
5. Uninstall the old Car Probe from its own step 1: "Open Car Probe app info", then Uninstall.
6. Run `probe/release.sh` for the next 2.x build. Until then the releases folder still describes the old app, and the
   server offers no update.

## Server

The server is Go with only the standard library, in `server/`.

```sh
cd server
gofmt -l . && go vet ./... && go test ./...
```

The tests run against a fake Authentik in `authentik_test.go`, which follows the source of authentik 2026.11: rotation of refresh tokens, the grace period for reusing one, and the errors.
[`docs/adr`](docs/adr) records the choices that a later change shouldn't undo without knowing the reasons.

Set `CAR_PROBE_APK` to a signed APK to check the certificate parser against it.

## Image releases

Pull requests that change the image (the paths that the `release-check` job in `.github/workflows/ci.yml` lists)
need exactly one label: `release:patch` for a compatible fix, `release:minor` for a compatible feature, or
`release:major` for a change that breaks the unit's copy of Car Probe, such as a changed API. Car Probe builds don't go
through the image. CI releases the image when the pull request merges.
