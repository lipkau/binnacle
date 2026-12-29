# 1. The car makes its credential, and the owner approves it

Status: accepted, 2026-12-29

## Context

The probe server is on the internet, so the head unit has to prove who it is.
It did so with a 24-character device key, typed on the unit's touchscreen.
That failed: a typo looked like any other problem, and showed only when an upload had reached 100%.

The owner wants to connect the car with a passphrase of their choice, or by approving it on a phone with their Authentik account.
Who may connect is then managed in Authentik.
The server had the rule to send the unit nothing but updates, so a flaw in it couldn't do much to the car.

## Decision

- **Car Probe makes 32 random bytes and keeps them as its credential.**
  It sends them when it starts to connect, and the server accepts them for nothing else until the owner approves.
  The server stores only their SHA-256.
  Nobody sees or types the credential.
- **On the phone:** the server is the OAuth client and uses the device authorization grant (RFC 8628) with Authentik.
  The unit shows the code and a QR code, which it draws itself, and asks the server how it stands.
  The client secret, the device code and the refresh token stay on the server.
- **One Authentik group is the permission.**
  The server checks it in the ID token when the car connects and then every hour, also while the car is parked.
  Authentik doesn't check the application's bindings when a token is refreshed, so removing a binding alone wouldn't end anything.
- **A refusal by Authentik ends access at once; silence doesn't.**
  While Authentik can't be reached, a car stays connected for `OIDC_MAX_OUTAGE_DAYS`.
  If Authentik refuses the server itself, for example after its secret was changed, cars are refused until that is fixed, but nobody has to connect again.
  A refused token is tried for another day, because Authentik gives the same answer while the provider lacks the **Refresh token** grant type.
  Not for longer, because Authentik logs every use of an ended token as suspicious.
- **With the passphrase:** the unit sends it once, together with the credential.
  It is independent of Authentik: whoever knows it can connect a car.
  Changing it ends the connections made with it.
- **`DEVICE_KEY_SHA256` still works.**
  The unit in the car uses such a key, and needs it to download the version that can connect in the new ways.

The server still sends the unit nothing but updates and answers to its own requests.

## Alternatives

- **Typing a key**, as before: what this replaces.
- **A key file on a USB stick** (pull request 36): no typing, but it needs a computer and a stick for every new key, and the key lies in plain text on the stick.
- **A one-time code from the server**, typed into the car: short, but the owner needs a page to get it from, which needs its own sign-in.
  The device grant is that page.
- **The car as the OAuth client:** the client secret would be in the APK.
  Car Probe and the launcher would both refresh one token, and with rotation, two refreshes at once end the session.
  A car parked for a month would lose its connection.
- **The server makes the credential and sends it after the approval:** an answer that gets lost loses the credential, because Authentik's device code works only once.
  The server would have to keep it readable for a while, and the unit would need a second secret to collect it.
- **Allowing any outage length:** whoever lost the permission would keep access for as long as Authentik is down.
  Allowing none would lock the car out of the update that may be needed most.
