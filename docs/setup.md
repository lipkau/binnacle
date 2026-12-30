# Setup guide

This guide goes from nothing to a connected car with the launcher installed: your own server, your own build of both apps, and everything you tap on the unit.

You build the apps yourself because the owner's server is built into them, and that server lets in only the owner's car.
Android also installs an update only if it is signed with the same key as the installed app, and the owner's key is private.

## Before you start

You need:

- **A Dynavin head unit.**
  Binnacle is built for the D10 Premium (D10-DF56) with Android 14 in a VW Sharan 7N, and no other unit has been tried.
  The apps install on Android 10 or later, but the speed, the station and the favourites come from settings that Dynavin's software writes.
  A unit that doesn't have them leaves those parts of the dashboard empty.
- **A Linux computer** that is on whenever the car should reach it, with Git, Python 3 and Docker with Compose.
  Builds and server run on the same computer here.
- **JDK 17**, from [Adoptium](https://adoptium.net/) for example.
- **The Android command-line tools**, from [Android Studio's download page](https://developer.android.com/studio#command-line-tools-only).
- **A host name with a valid certificate**, such as `probe.example.com`, on a reverse proxy that the car can reach over the internet.
- **A USB stick**, and internet for the unit: Wi-Fi or a phone's hotspot.

Read first what hasn't been tested on the unit yet, in [the launcher](../launcher/README.md#not-tested-on-the-unit-yet) and in [Car Probe](../probe/README.md#not-tested-on-the-unit-yet).
Neither app changes Dynavin's software, and installing the launcher leaves the home screen as it is.

## 1. Get the source and make it yours

1. Clone the repository.
   Every command in this guide runs in its folder.

   ```sh
   git clone https://github.com/lipkau/binnacle
   cd binnacle
   ```

2. Make a folder for the Android SDK, such as `android-sdk` in your home folder.
   The download of the command-line tools contains one folder, `cmdline-tools`.
   Move what is in it to `cmdline-tools/latest` in the SDK folder, so that `cmdline-tools/latest/bin/sdkmanager` exists there.
   [Google's page about `sdkmanager`](https://developer.android.com/tools/sdkmanager) has the same steps.

3. Say where the JDK and the SDK are, and install the two SDK packages that the apps are built with.
   Replace both paths with yours first:

   ```sh
   export JAVA_HOME="$HOME/jdk-17"
   export ANDROID_HOME="$HOME/android-sdk"
   "$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "build-tools;34.0.0" "platforms;android-34"
   ```

   `sdkmanager` shows Google's license the first time; type `y` to accept it.

4. Make your signing key and a random password for it:

   ```sh
   mkdir -p -m 700 probe/signing
   openssl rand -hex 24 > probe/signing/probe.keystore.pass
   "$JAVA_HOME/bin/keytool" -genkeypair -alias probe -keyalg RSA -keysize 4096 -validity 10000 -dname "CN=Binnacle" \
     -storetype PKCS12 -keystore probe/signing/probe.keystore -storepass:file probe/signing/probe.keystore.pass
   chmod 600 probe/signing/*
   ```

   Git ignores that folder.
   Keep a copy of both files in a safe place: without them you can't update the apps, only uninstall them and start again.

5. Put your key's certificate and your server's address into the source, and commit that.
   Replace `probe.example.com` with your host name first:

   ```sh
   cert=$("$JAVA_HOME/bin/keytool" -list -v -alias probe -keystore probe/signing/probe.keystore \
     -storepass:file probe/signing/probe.keystore.pass |
     sed -n 's/^[[:space:]]*SHA256: //p' | tr -d ':' | tr 'A-F' 'a-f')
   sed -i "s/^PROBE_CERT=.*/PROBE_CERT=$cert/" probe/tools.sh
   sed -i "s/^const probeCertSHA256 = .*/const probeCertSHA256 = \"$cert\"/" server/releases.go
   sed -i 's#https://probe.services.lipkau.net#https://probe.example.com#' shared/src/net/lipkau/binnacle/shared/Server.java
   git commit -am "Use my own server and signing key"
   ```

   The certificate's checksum isn't a secret.

Leave the package names as they are: the apps, the scripts and the server all check them.

## 2. Build the apps

```sh
probe/release.sh "The first build"
launcher/release.sh "The first build"
```

Each script builds an app from the last commit, signs it and puts it into `~/car-probe-releases`, where the server will find it.
The text is what the unit shows about the build.
Keep that folder, because the next build's version number counts on from it.

## 3. Start the server

1. Write `compose.yaml` in the repository's folder:

   ```yaml
   services:
     probe-server:
       build: .
       restart: unless-stopped
       env_file: probe-server.env
       ports:
         - "127.0.0.1:8080:8080"
       volumes:
         - data:/data
         - ~/car-probe-releases:/releases:ro
   volumes:
     data:
   ```

   If you run Docker with `sudo`, write the path of `car-probe-releases` in full, or `~` becomes root's home.

2. Write `probe-server.env` next to it, which Git ignores, with a passphrase of several random words:

   ```ini
   PASSPHRASE='<your passphrase>'
   ```

   Use only letters, digits and spaces, and put the passphrase itself there, not a hash of it.
   You will type the same text in the car.

   With Authentik, you can approve the car on your phone instead: see [Connecting with Authentik](server.md#connecting-with-authentik).

3. Start the server and look at its log:

   ```sh
   chmod 600 probe-server.env
   docker compose up -d --build
   docker compose logs probe-server
   ```

   The log says `listening`, with the version of both apps after `probe` and `launcher`.
   If it says `configuration`, its `error` names the setting to fix.
   If it says `release refused`, the certificate in `server/releases.go` isn't the one that signed the app.

4. Put the reverse proxy in front, and tell the server its address with `ALLOWED_PEERS`.
   [Behind a reverse proxy](server.md#behind-a-reverse-proxy) has the lines for nginx, and says how to find that address.

5. Check it from outside your network, for example with a phone on mobile data.
   `https://probe.example.com/healthz` answers `ok`, and `https://probe.example.com/v1/update` answers `unauthorized`, because no car is connected yet.

[Probe server](server.md) lists every other setting.

## 4. Install Car Probe

1. Copy Car Probe and its installation guide to the USB stick.
   Replace the path in the first line with the folder where your computer shows the stick:

   ```sh
   USB_STICK="/media/$USER/STICK"
   cp ~/car-probe-releases/car-probe-*.apk "$USB_STICK/car-probe.apk"
   cp probe/usb-stick/INSTALL.txt "$USB_STICK/"
   ```

2. In the parked car, plug the stick into the unit, open the file manager and tap `car-probe.apk`.
   If Android asks, allow installing unknown apps for the file manager, then tap **Install**.
3. Open Car Probe.
   It starts with step 1 of 13.

   ![Step 1 of Car Probe](../probe/screenshots/ready.png)

You need only step 1 for the launcher.
The other steps test what the unit can do and make a report about it; [Car Probe's page](../probe/README.md) walks through them.
Connecting and installing work without the permissions under "Allow access".

## 5. Connect the car

1. Park, and give the unit internet.
2. Under "Connect to the server" in step 1, tap **I'm parked: use the passphrase**, then **Yes, parked**.
3. Type the passphrase exactly as it is on the server, without the quotes, and tap **Connect**.

Step 1 then says "Connected." and "The server knows this car now."

![Step 1 after connecting the car](../probe/screenshots/connected.png)

If it says something else, [Connecting with the passphrase](server.md#connecting-with-the-passphrase) explains the message.

## 6. Install the launcher

1. Scroll down in step 1 to "Binnacle, the launcher" and tap **Look for the launcher**.
2. The first time, tap **Allow installing apps**, allow it for Car Probe and come back.
3. Tap **Download launcher**, then **I'm parked: install launcher**, and confirm when Android asks.
4. Tap **Open the launcher**, then **Finish setup**, and allow notification access and nearby devices.
   If Android calls notification access a restricted setting, Setup says what to do.
5. In Setup, check the radio, Android Auto / CarPlay and phone apps.

![Car Probe offers the launcher](../probe/screenshots/launcher.png)

The launcher now opens like any other app.
[The launcher's page](../launcher/README.md) says what every part of the dashboard shows.

You can make it the home screen in its Setup, but read [what that can cost](../launcher/README.md#not-tested-on-the-unit-yet): with another home app than Dynavin's, the display behind the steering wheel lost the station and the directions.

## 7. Offer updates

To get a newer version of Binnacle, bring your commit onto it, then build both apps and the server again:

```sh
git pull --rebase
probe/release.sh "<what is new>"
launcher/release.sh "<what is new>"
docker compose up -d --build
```

In a new terminal, set `JAVA_HOME` and `ANDROID_HOME` first, as in part 1.
The server offers the new builds at the next check, without a restart.

On the unit:

- **Car Probe** looks for an update only when you tap **Check for updates** in its step 1.
- **The launcher** looks by itself while it is on the screen and the unit is on unmetered Wi-Fi, and then shows "Update" on the dashboard.
  "Updates" in its Setup looks at once, on any network.

Neither installs anything until you tap "I'm parked: install" and confirm Android's question.

## If you stop using it

Uninstall both apps on the unit.
If the launcher is the home screen, choose the Dynavin screen under "Default home app" in its Setup first.
To end only the connection to the server, see [Ending a connection](server.md#ending-a-connection).
