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

The unit authenticates with one device key, sent as `Authorization: Bearer <key>`.
The server stores only the key's SHA-256.
The key can upload reports, continue an interrupted upload and fetch updates.
Nothing on the server lists, reads or deletes reports over HTTP, and the server can't send the unit anything except an update that the user installs.

| Request                                                         | Does                                                                                                                                                                                                                                                                                                      |
| --------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `GET /v1/reports/<sha256>`                                      | How many bytes of this report the server has (`received`) and whether that is all of it (`complete`), so an interrupted upload can continue.                                                                                                                                                              |
| `PUT /v1/reports/<sha256>`                                      | Stores a report ZIP as `reports/<sha256>.zip` if its length and SHA-256 match. Answers `201`, or `200` with `"duplicate": true` if it is already stored. With `Content-Range: bytes <offset>-<last>/<total>` the body is the rest of an interrupted upload; `409` if the server has less than `<offset>`. |
| `GET /v1/update`                                                | The released version: package, version code and name, SHA-256, size, signing certificate and notes. `404` when there is none.                                                                                                                                                                             |
| `GET /v1/apk/<versionCode>`                                     | The released APK.                                                                                                                                                                                                                                                                                         |
| `GET /v1/launcher/update`, `GET /v1/launcher/apk/<versionCode>` | The same for the launcher; the two above are Car Probe's.                                                                                                                                                                                                                                                 |
| `GET /healthz`                                                  | `ok`, without a key, for the container health check.                                                                                                                                                                                                                                                      |

Reports are opaque files: the server never unpacks or opens them. It deletes them after `RETENTION_DAYS`.

### Configuration

| Variable              | Default     | Meaning                                                                                                                                                                                                                                    |
| --------------------- | ----------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `DEVICE_KEY_SHA256`   | (required)  | SHA-256 of the device key as hex. Several, separated by commas, while a key is being replaced.                                                                                                                                             |
| `ALLOWED_PEERS`       | (anyone)    | IP addresses that may connect, separated by commas: the reverse proxy. Loopback is always allowed. When set, the proxy's `X-Real-IP` is used as the client address.                                                                        |
| `MAX_REPORT_MB`       | `256`       | Largest report accepted.                                                                                                                                                                                                                   |
| `MAX_UPLOADS_PER_DAY` | `20`        | New reports accepted in any 24 hours.                                                                                                                                                                                                      |
| `MAX_STORAGE_MB`      | `5120`      | Total size of stored reports. When it is reached, uploads fail until old reports expire.                                                                                                                                                   |
| `RETENTION_DAYS`      | `90`        | Age at which a report is deleted.                                                                                                                                                                                                          |
| `ADDR`                | `:8080`     | Listen address.                                                                                                                                                                                                                            |
| `DATA_DIR`            | `/data`     | Holds `reports/` and `incoming/` (uploads in progress, and interrupted ones for a week). Must be writable by UID 65532.                                                                                                                    |
| `RELEASES_DIR`        | `/releases` | Holds `update.json` and the APK it names, written by `probe/release.sh`, and the same for the launcher in `launcher/`, written by `launcher/release.sh`. Re-read when `update.json` changes; a build that fails its checks is not offered. |

Make a device key and its hash with:

```sh
key=$(openssl rand -base64 24 | tr -d '/+=' | cut -c1-24); echo "key: $key"
printf %s "$key" | sha256sum | cut -d' ' -f1
```

To revoke a key, replace `DEVICE_KEY_SHA256` and restart the container.

### Image

`ghcr.io/lipkau/binnacle` (up to 0.1.1 `ghcr.io/lipkau/dynavin`, the repository's former name):

- `v1.2.3`: an immutable release
- `latest`, `main`: the newest successful build of `main`
- `sha-<commit>`: a build by commit
- `pr-<number>`: a pull request build, eligible for cleanup seven days after publication
