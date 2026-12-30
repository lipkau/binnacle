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

Set up one of them or both.
This is what you enter, and where:

| Way                                                                  | On the server                                                                                    | In the car                                         |
| -------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------ | -------------------------------------------------- |
| Phone                                                                | `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET`, `OIDC_ISSUER` and `OIDC_GROUP`, as they are in Authentik | Nothing. You scan a code and approve on the phone. |
| Passphrase                                                           | `PASSPHRASE`: the passphrase itself, as plain text                                               | The same passphrase, typed in step 1               |
| [Old device key](#the-old-device-key), only for Car Probe before 2.5 | `DEVICE_KEY_SHA256`: the SHA-256 of the key                                                      | The key itself                                     |

For the phone and the passphrase you never make a hash.
The server makes the ones it needs itself, and of the car's credential it stores only the SHA-256.
A connected car can upload reports, continue an interrupted upload and fetch updates.
Nothing on the server lists, reads or deletes reports over HTTP, and the server sends the unit nothing except answers to its requests and an update that the user installs.
[ADR 1](docs/adr/0001-connecting-the-car.md) has the reasons for this design.

### Starting the server

Connecting as described here needs the image `v1.3.0` or later and Car Probe 2.5 or later.
This `compose.yaml` runs the server with its settings in a file next to it:

```yaml
services:
  probe-server:
    image: ghcr.io/lipkau/binnacle:latest
    restart: unless-stopped
    env_file: probe-server.env
    ports:
      - "127.0.0.1:8080:8080"
    volumes:
      - data:/data
volumes:
  data:
```

1. Create `probe-server.env`, readable only by you, with the settings for the [phone](#connecting-with-authentik), the [passphrase](#connecting-with-the-passphrase) or both.
2. Run `docker compose up -d`, also after every change to that file: `docker compose restart` keeps the old settings.
3. Run `docker compose logs probe-server`.
   It says `listening` when the server runs.
   If it says `configuration` instead, its `error` names the setting to fix.
4. Put a reverse proxy with a valid certificate in front, because the server itself speaks only HTTP and Car Probe only HTTPS.
   Let it pass request bodies of `MAX_REPORT_MB` without buffering them, and send the visitor's address as `X-Real-IP`.
5. Set `ALLOWED_PEERS` to the address the proxy connects from.
   Without it, everyone behind the proxy counts as one visitor, and a stranger's failed attempts can lock out your car for an hour.
   If the address is wrong, the log says `refused peer` with the right one.

Car Probe has the server's address built in: `https://probe.services.lipkau.net`.
For a server of your own, change `BASE` in [`Server.java`](shared/src/net/lipkau/binnacle/shared/Server.java) and build the app with your own signing key:

1. Create a key with the alias `probe`, and put its certificate's SHA-256 in `probe/tools.sh`.
   `probe/build.sh` accepts no other key.
2. Build `probe/dist/car-probe.apk` as [CONTRIBUTING.md](CONTRIBUTING.md#the-android-apps) says, and install it from a USB stick as [`INSTALL.txt`](probe/usb-stick/INSTALL.txt) says.

The published image works with that app for connecting and for reports.
Only to offer updates of it from your server, put the certificate's SHA-256 in `server/releases.go` too and build your own image.

### Configuration

| Variable                               | Default     | Meaning                                                                                                                                                                                                                                    |
| -------------------------------------- | ----------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `PASSPHRASE`                           | (off)       | Lets a car connect with this passphrase. The passphrase itself, not a hash of it. At least 8 characters, of any kind.                                                                                                                      |
| `OIDC_CLIENT_ID`, `OIDC_CLIENT_SECRET` | (off)       | The credentials of the Authentik provider. With them, a car can connect with a phone.                                                                                                                                                      |
| `OIDC_ISSUER`                          |             | The provider's **OpenID Configuration Issuer**. Required with a client ID.                                                                                                                                                                 |
| `OIDC_GROUP`                           |             | Only members of this Authentik group can connect a car and keep it connected. Required with a client ID.                                                                                                                                   |
| `OIDC_MAX_OUTAGE_DAYS`                 | `7`         | How long a car stays connected while Authentik can't be reached.                                                                                                                                                                           |
| `DEVICE_KEY_SHA256`                    | (off)       | [Old method](#the-old-device-key), leave it out of a new setup. SHA-256 of a device key typed into Car Probe before 2.5, as 64 hex digits. Several are separated by commas.                                                                |
| `ALLOWED_PEERS`                        | (anyone)    | IP addresses that may connect, separated by commas: the reverse proxy. Loopback is always allowed. When set, the proxy's `X-Real-IP` is used as the client address.                                                                        |
| `MAX_REPORT_MB`                        | `256`       | Largest report accepted.                                                                                                                                                                                                                   |
| `MAX_UPLOADS_PER_DAY`                  | `20`        | New reports accepted in any 24 hours.                                                                                                                                                                                                      |
| `MAX_STORAGE_MB`                       | `5120`      | Total size of stored reports. When it is reached, uploads fail until old reports expire.                                                                                                                                                   |
| `RETENTION_DAYS`                       | `90`        | Age at which a report is deleted.                                                                                                                                                                                                          |
| `ADDR`                                 | `:8080`     | Listen address.                                                                                                                                                                                                                            |
| `DATA_DIR`                             | `/data`     | Holds `credentials.json` (readable only by the server), `reports/` and `incoming/` (uploads in progress, and interrupted ones for a week). Must be writable by UID 65532.                                                                  |
| `RELEASES_DIR`                         | `/releases` | Holds `update.json` and the APK it names, written by `probe/release.sh`, and the same for the launcher in `launcher/`, written by `launcher/release.sh`. Re-read when `update.json` changes; a build that fails its checks is not offered. |

At least one of `PASSPHRASE`, the `OIDC_` settings and `DEVICE_KEY_SHA256` has to be set, or the server doesn't start.

### Connecting with Authentik

In Authentik:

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
   - **Scopes**: `openid`, `profile`, which carries the groups, and `authentik default OAuth Mapping: OpenID 'offline_access'`.
     Leave **Include claims in id_token** on.
3. Create the application with that provider and bind the group to it.
4. The brand needs a **Default code flow** (**System → Brands**), or the link on the car answers 404.
   Create a flow with the designation **Stage Configuration** and **Require authentication**, without stages, and choose it there.

On the server, set these in `probe-server.env` and run `docker compose up -d`:

```ini
OIDC_CLIENT_ID=<the provider's Client ID>
OIDC_CLIENT_SECRET=<the provider's Client Secret>
OIDC_ISSUER=<the provider's OpenID Configuration Issuer>
OIDC_GROUP=<the name of the group>
```

In the car, parked and with internet:

1. In step 1 of Car Probe, tap **I'm parked: connect with your phone**, then **Yes, parked**.
2. Scan the QR code with your phone, or open the page shown next to it and enter the code.
3. Sign in to Authentik with an account in the group, and approve.
4. Keep step 1 on the screen until it says "Connected." and "The server knows this car now."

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

1. Choose a passphrase.
   It can be guessed over the internet, so take several random words rather than the minimum of 8 characters.
   Use only letters, digits and spaces: Compose gives some other characters, such as `'` and `\`, a meaning of their own.
2. On the server, set it in `probe-server.env` as plain text, in single quotes:

   ```ini
   PASSPHRASE='<your passphrase>'
   ```

   The quotes aren't part of the passphrase.
   With `docker run --env-file` they would be, so leave them out there.
3. Run `docker compose up -d`.
4. In the car, parked and with internet, tap **I'm parked: use the passphrase** in step 1 of Car Probe, then **Yes, parked**.
5. Type the same passphrase, without the quotes and not a hash of it, and tap **Connect**.
   Capital letters and spaces count.
6. Step 1 says "Connected." and "The server knows this car now."

If step 1 says something else:

- "That isn't the passphrase.": the text differs from the one on the server.
- "This server has no passphrase.": the running container has no `PASSPHRASE`.
  Check the file and run `docker compose up -d` again.
- "Too many wrong passphrases.": wait a day, or connect with your phone.
  All addresses together get 30 wrong attempts a day, and one address 10 (with IPv6, one /64 network).
- "The server is too old for this.": update the image to `v1.3.0` or later.

The passphrase is a second way in, independent of Authentik: whoever knows it can connect a car, whatever their account may do.
Leave `PASSPHRASE` empty to have only Authentik.

Guessing it never locks out a car that is connected.

### The old device key

Skip this unless your car was set up with Car Probe before 2.5.
There, the owner made a random key, typed the key itself in the car, and put its SHA-256 on the server in `DEVICE_KEY_SHA256`.
That key goes on working after an update, but since 2.5 there is no place in the car to type one.

To replace it, update Car Probe, connect the car with a phone or the passphrase, and then remove `DEVICE_KEY_SHA256`.
Keep it until then, because the car needs the key to download the update.
Without a working key, install the newer Car Probe from a USB stick, as [`INSTALL.txt`](probe/usb-stick/INSTALL.txt) says.

### Ending a connection

- In the car: **Disconnect** in step 1 of Car Probe.
- Connected with a phone: take the account out of the group.
  It takes up to an hour.
- Connected with the passphrase: change `PASSPHRASE` and run `docker compose up -d`.
- All of them at once, for example when the unit is stolen: stop the container, delete `credentials.json` from `DATA_DIR`, remove `DEVICE_KEY_SHA256` if it is still set, and run `docker compose up -d`.
  An old device key isn't in that file, so deleting it alone would leave the key working.
- A device key: remove its hash from `DEVICE_KEY_SHA256` and run `docker compose up -d`.

### Requests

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

### Image

`ghcr.io/lipkau/binnacle` (up to 0.1.1 `ghcr.io/lipkau/dynavin`, the repository's former name):

- `v1.2.3`: an immutable release
- `latest`, `main`: the newest successful build of `main`
- `sha-<commit>`: a build by commit
- `pr-<number>`: a pull request build, eligible for cleanup seven days after publication
