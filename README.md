# binnacle

A dashboard for the car: a futuristic, minimalist cockpit on the head unit of a VW Sharan 7N, a Dynavin D10 Premium
running Android 14. It shows the information Dynavin's home screen does, not its layout or look. (A binnacle is the
stand in front of a ship's helm that holds the compass.)

- [`launcher/`](launcher/README.md): the dashboard itself, in its first version.
- [`probe/`](probe/README.md): Car Probe, the Android app that finds out what a custom home screen on the unit can
  and can't do.
- `server/`: the probe server at `https://probe.services.lipkau.net`.
  It collects the reports the unit uploads and offers updates of both apps.

This project isn't affiliated with Dynavin.

## Probe server

A car has to be connected once before the server takes anything from it.
Car Probe makes a random credential, and one of these makes the server accept it, as `Authorization: Bearer <credential>`:

- [approving it on a phone](#connecting-with-authentik) with an Authentik account
- [the passphrase](#connecting-with-the-passphrase)

The server stores only the credential's SHA-256.
A connected car can upload reports, continue an interrupted upload and fetch updates.
Nothing on the server lists, reads or deletes reports over HTTP, and the server sends the unit nothing except answers to its requests and an update that the user installs.
[ADR 1](docs/adr/0001-connecting-the-car.md) has the reasons for this design.

| Request                                                         | Does                                                                                                                                                                                                                                                                                                      |
| --------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GET /v1/reports/<sha256>`                                      | How many bytes of this report the server has (`received`) and whether that is all of it (`complete`), so an interrupted upload can continue.                                                                                                                                                              |
| `PUT /v1/reports/<sha256>`                                      | Stores a report ZIP as `reports/<sha256>.zip` if its length and SHA-256 match. Answers `201`, or `200` with `"duplicate": true` if it is already stored. With `Content-Range: bytes <offset>-<last>/<total>` the body is the rest of an interrupted upload; `409` if the server has less than `<offset>`. |
| `GET /v1/update`                                                | The released version: package, version code and name, SHA-256, size, signing certificate and notes. `404` when there is none.                                                                                                                                                                             |
| `GET /v1/apk/<versionCode>`                                     | The released APK.                                                                                                                                                                                                                                                                                         |
| `GET /v1/launcher/update`, `GET /v1/launcher/apk/<versionCode>` | The same for the launcher; the two above are Car Probe's.                                                                                                                                                                                                                                                 |
| `POST /v1/pairing`                                              | Asks Authentik for a code to approve the credential in the header with. Answers `code`, `page` and `link` for the owner, and `expiresIn` and `interval` in seconds.                                                                                                                                       |
| `GET /v1/pairing`                                               | How that stands: `state` is `pending`, `connected`, `refused` or `expired`, and `message` says why.                                                                                                                                                                                                       |
| `POST /v1/passphrase`                                           | Accepts the credential in the header from now on if the JSON body has the right `passphrase`. `403` if not.                                                                                                                                                                                               |
| `DELETE /v1/credential`                                         | Ends the credential in the header.                                                                                                                                                                                                                                                                        |
| `GET /healthz`                                                  | `ok`, without a credential, for the container health check.                                                                                                                                                                                                                                               |

Reports are opaque files: the server never unpacks or opens them. It deletes them after `RETENTION_DAYS`.

### Configuration

| Variable                               | Default     | Meaning                                                                                                                                                                                                                                    |
| -------------------------------------- | ----------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `PASSPHRASE`                           | (off)       | Lets a car connect with this passphrase. At least 8 characters, of any kind.                                                                                                                                                               |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | (off)       | The credentials of the Authentik provider. With them, a car can connect with a phone.                                                                                                                                                      |
| `OIDC_ISSUER`                          |             | The provider's **OpenID Configuration Issuer**. Required with a client ID.                                                                                                                                                                 |
| `OIDC_GROUP`                           |             | Only members of this Authentik group can connect a car and keep it connected. Required with a client ID.                                                                                                                                   |
| `OIDC_MAX_OUTAGE_DAYS`                 | `7`         | How long a car stays connected while Authentik can't be reached.                                                                                                                                                                           |
| `DEVICE_KEY_SHA256`                    | (off)       | SHA-256 of a device key typed into Car Probe before 2.5, as hex. Several are separated by commas.                                                                                                                                          |
| `ALLOWED_PEERS`                        | (anyone)    | IP addresses that may connect, separated by commas: the reverse proxy. Loopback is always allowed. When set, the proxy's `X-Real-IP` is used as the client address.                                                                        |
| `MAX_REPORT_MB`                        | `256`       | Largest report accepted.                                                                                                                                                                                                                   |
| `MAX_UPLOADS_PER_DAY`                  | `20`        | New reports accepted in any 24 hours.                                                                                                                                                                                                      |
| `MAX_STORAGE_MB`                       | `5120`      | Total size of stored reports. When it is reached, uploads fail until old reports expire.                                                                                                                                                   |
| `RETENTION_DAYS`                       | `90`        | Age at which a report is deleted.                                                                                                                                                                                                          |
| `ADDR`                                 | `:8080`     | Listen address.                                                                                                                                                                                                                            |
| `DATA_DIR`                             | `/data`     | Holds `credentials.json` (readable only by the server), `reports/` and `incoming/` (uploads in progress, and interrupted ones for a week). Must be writable by UID 65532.                                                                  |
| `RELEASES_DIR`                         | `/releases` | Holds `update.json` and the APK it names, written by `probe/release.sh`, and the same for the launcher in `launcher/`, written by `launcher/release.sh`. Re-read when `update.json` changes; a build that fails its checks is not offered. |

At least one of the ways to connect has to be on, or the server doesn't start.

### Connecting with Authentik

1. Create a group, such as `Car Probe`, and add the accounts that may connect a car.
2. Under **Applications → Providers → Create**, choose **OAuth2/OpenID Provider**:
   - **Authorization flow**: `default-provider-authorization-explicit-consent`.
     With implicit consent, opening someone else's link would connect their car without a question.
   - **Client type**: Confidential
   - **Grant types**: only **Device code** and **Refresh token**
   - **Signing key**: `authentik Self-signed Certificate`
   - **Access code validity**: `minutes=10`. This is how long the code on the car works; the default of 1 minute is too short.
   - **Refresh token threshold**: `days=15`.
     Authentik then replaces the token only every other week instead of every hour, so fewer moments remain in which a crash could lose the new one.
   - **Scopes**: `openid`, `profile`, which carries the groups, and `offline_access`.
     Leave **Include claims in id_token** on.
3. Create the application with that provider and bind the group to it.
4. The brand needs a **Default code flow** (**System → Brands**), or the link on the car answers 404.
   Create a flow with the designation **Stage Configuration** and **Require authentication**, without stages, and choose it there.

The container talks to Authentik itself, so it must be able to reach `OIDC_ISSUER`.
If something is missing, Car Probe says that the provider isn't set up completely, and the server's log says what.

The group is the permission.
The server checks it every hour, also while the car is parked, and refuses the car once its account isn't in the group, is deactivated or its token was revoked.
A refused car connects again by itself once Authentik confirms it, except when its token was refused for a day: then it needs a new approval.
After you change `OIDC_GROUP`, a car is refused until Authentik confirms that its account is in the new group.
Removing only the application's binding stops new connections, but doesn't end the ones that exist.
While Authentik can't be reached, a car stays connected for `OIDC_MAX_OUTAGE_DAYS`.

Approve only a code that your car is showing right now.
Anyone can ask the server for a code and send you the link.
To connect a car takes your approval, so all they can do without it is use up the attempts: 15 an hour for everyone together, because Authentik allows the server 20.

### Connecting with the passphrase

The passphrase is a second way in, independent of Authentik: whoever knows it can connect a car, whatever their account may do.
Leave `PASSPHRASE` empty to have only Authentik.

It can be guessed over the internet, so take several random words rather than the minimum of 8 characters.
All addresses together get 30 wrong attempts a day, and one address 10.
Guessing never locks out a car that is connected.

### Ending a connection

- In the car: **Disconnect** in step 1 of Car Probe.
- Connected with a phone: take the account out of the group.
  It takes up to an hour.
- Connected with the passphrase: change `PASSPHRASE` and restart the container.
- All of them at once, for example when the unit is stolen: stop the container, delete `credentials.json` from `DATA_DIR` and start it again.
- A device key: remove its hash from `DEVICE_KEY_SHA256` and restart the container.

### Image

`ghcr.io/lipkau/binnacle` (up to 0.1.1 `ghcr.io/lipkau/dynavin`, the repository's former name):

- `v1.2.3`: an immutable release
- `latest`, `main`: the newest successful build of `main`
- `sha-<commit>`: a build by commit
- `pr-<number>`: a pull request build, eligible for cleanup seven days after publication
