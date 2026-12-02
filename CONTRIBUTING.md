# Contributing

`npm ci && npm run lint` checks the Markdown, as CI does.

## Car Probe

The app is plain Java built without Gradle. It needs JDK 17 and the Android SDK with build-tools 34.0.0 and platform
android-34. Point `JAVA_HOME` and `ANDROID_HOME` at them, or set `CAR_TOOLS` to a folder holding `jdk/` and `sdk/`
(default: `.tools` next to the repository folder).

- `probe/compile.sh` compiles the unsigned `probe/build/aligned.apk`. It needs no key.
- `probe/test/run-tests.sh` runs `test/LogicTest.java` and the Robolectric `test/SmokeTest.java` against the last
  compile. The first run downloads Maven, Robolectric 4.13 and JUnit into `$CAR_TOOLS/robolectric`.
- `probe/build.sh` compiles and signs `probe/dist/car-probe.apk`.
- `probe/release.sh "<notes>"` makes that APK the update the server offers (see [Releasing an update](#releasing-an-update)).

### The signing key

Android installs an update over Car Probe only if it carries the same signing certificate as the installed app. That
certificate's SHA-256 starts with `7fbcacec`, and `build.sh` refuses any key with a different one. It never creates a
key: with a new one, every later update would fail on the unit until Car Probe is uninstalled, which loses its
settings and permissions.

The key is never in git. The master copy is in 1Password. `build.sh` reads `probe/signing/probe.keystore`, or the
file that `CAR_PROBE_KEYSTORE` names. Keep the working copy readable only by you (`chmod 600`).

### Releasing an update

1. Raise `versionCode` and `versionName` in `probe/AndroidManifest.xml`.
2. Run `probe/build.sh`, then `probe/release.sh "<what changed>"`. It refuses an APK with another certificate or a
   version code that isn't higher than the released one, and replaces the APK and `update.json` in `releases/`.
3. Open a pull request with the changes and the `release:minor` or `release:patch` label. After the merge, CI
   publishes a new image, Renovate proposes it in `docker.config`, and the unit is offered the update once that
   deploys.

## Server

The server is Go with only the standard library, in `server/`.

```sh
cd server
gofmt -l . && go vet ./... && go test ./...
```

`go test` also checks the APK in `releases/` against `update.json` and the pinned certificate. Set `CAR_PROBE_APK` to
a signed APK to check the certificate parser against it.

## Image releases

Pull requests that change the image (`Dockerfile`, `.dockerignore`, `server/` or `releases/`) need exactly one label:
`release:patch` for a compatible fix, `release:minor` for a compatible feature such as a new Car Probe release, or
`release:major` for a change that breaks the unit's copy of Car Probe, such as a changed API. CI releases the image
when the pull request merges.
