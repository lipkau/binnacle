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

### The signing key

Android installs an update over Car Probe only if it carries the same signing certificate as the installed app. That
certificate's SHA-256 starts with `7fbcacec`, and `build.sh` refuses any key with a different one. It never creates a
key: with a new one, every later update would fail on the unit until Car Probe is uninstalled, which loses its
settings and permissions.

The key is never in git. The master copy is in 1Password. `build.sh` reads `probe/signing/probe.keystore`, or the
file that `CAR_PROBE_KEYSTORE` names. Keep the working copy readable only by you (`chmod 600`).
