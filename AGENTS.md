# dynavin

Software for one Dynavin D10 Premium head unit (D10-DF56, Android 14) in the owner's car. `probe/` is Car Probe, a
diagnostic Android app (Java, no Gradle) whose reports decide what the planned launcher can do.

## Validate

`npm ci && npm run lint` checks the Markdown. [CONTRIBUTING.md](CONTRIBUTING.md) covers the app and its signing key.

## Rules

- Never commit the signing key (`probe/signing/probe.keystore`) or a signed APK. An APK signed with any other key
  can't update the app on the unit.
- Reports can contain routes, phone names and other personal details. Never commit one, and never paste one into an
  issue or pull request.
- Nothing here may change the unit's own software. Don't install Dynavin's updates as part of a test.
