# Binnacle

The dashboard: one screen with the time, the speed, what is playing, the connected phones and the way into the other apps.

The pictures show example data on a simulated unit.
The app icons in them are placeholders; on the unit, apps show their own.

## Dashboard

![The dashboard with the radio playing and two phones connected](screenshots/radio.png)

| Area                   | Shows                                                                                                  | A tap                                                                         |
| ---------------------- | ------------------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------- |
| Compass card           | The time and date. The lit ticks are the minutes, the needle is the hour. Below them the speed.        | Does nothing.                                                                 |
| Now playing            | The app's name or the radio's band in amber, then the station or track, then the artist or radio text. | Opens the app that plays, or the radio when nothing does.                     |
| Favourites             | While the radio plays: the stations saved for its band, with the one playing in amber.                 | Does nothing.                                                                 |
| Previous, next         | Only if the app offers them.                                                                           | Changes the station or track.                                                 |
| Radio                  |                                                                                                        | Opens the radio app.                                                          |
| Android Auto / CarPlay |                                                                                                        | Opens the phone link app.                                                     |
| Phone                  | Each phone connected for calls: its name, its signal in five bars and its battery in five blocks.      | Opens the phone app.                                                          |
| Apps                   |                                                                                                        | Opens the list of all apps.                                                   |
| Wi-Fi                  | At the top right.                                                                                      | Opens Android's Wi-Fi panel, or its settings screen if the unit has no panel. |

Whatever plays comes first, and the radio wins when both do.
The radio never gets a pause button; other apps do, if they offer it:

![Music playing, with previous, pause and next](screenshots/music.png)

The speed, the station with its band and the favourites come from the settings in which the Dynavin keeps them.
Without them, or if Binnacle can't read one, that part is left out:

- **Speed:** it appears with the first change after the unit wakes, so it can be missing until the car moves.
  The unit announces only changes, so the speed disappears after 15 seconds without one: at a longer stop, and sometimes at a very steady speed.
- **Station:** what the unit wrote before it slept counts only if the radio is running, on the same band, and names the same station.
- **Favourites:** next and previous step through these, for FM and DAB each.
  A saved FM station without a name shows its frequency.
  Three lines fit; a longer list starts further on, so that the station playing stays visible.

Anything else the unit doesn't send is left out too: a phone without a known signal or battery shows only its name.
"Finish setup" appears at the top right until both permissions are allowed:

![The dashboard before setup, with nothing playing](screenshots/first-start.png)

"Update" appears there too when the server has a newer Binnacle; [Updates](#updates) says what happens then:

![The dashboard with an update available](screenshots/update.png)

## Apps

Every app on the unit by name.
A tap opens it, and "Setup" is at the top right.

![The list of all apps](screenshots/apps.png)

If more than one app could be the radio, the phone link or the phone app, Binnacle doesn't guess.
The first tap on that button asks which one, with the technical name below because the unit has two called ZLINK5.
Binnacle remembers the choice and opens the app.

![Choosing the Android Auto / CarPlay app](screenshots/choose.png)

## Setup

The two permissions with their reasons, and the three chosen apps.
A tap on a row changes it.

![Setup: permissions and chosen apps](screenshots/setup.png)

Further down, Binnacle can be offered as the home screen, which is off after installing.
Below that are the way to Android's Wi-Fi screen and a check for updates.

![Setup: the home screen options, Wi-Fi and updates](screenshots/setup-home-screen.png)

## Privacy

Binnacle doesn't read notifications, and stores only the chosen apps, the car's credential for the server and a report of a crash until Car Probe has it.
Everything but updates works without internet, and Binnacle never changes the Wi-Fi or its network.

## Crash reports

If Binnacle crashes, it writes down where in its code, with its version and the time.
The next time it starts, it gives that to Car Probe, which uploads it as soon as there is internet.
You don't have to open Car Probe for that, but it has to be installed and [connected](../probe/README.md#connecting-the-car), in version 2.12 or later.
[Crash reports](../probe/README.md#crash-reports) in Car Probe's page says what is in one and how to turn them off, for both apps at once.

## Updates

While the dashboard is on the screen and the unit is on Wi-Fi, Binnacle asks `https://probe.services.lipkau.net` for a newer version, at most once an hour.
Any Wi-Fi with internet counts, unless Android considers it metered, as it does with many phone hotspots.
"Updates" in Setup checks at once, on any network, and shows what the last check found.

Binnacle downloads and installs nothing by itself.
Tap "Update" and then "I'm parked: install".
Binnacle checks the file's checksum, version and signing certificate, and Android asks for confirmation.
The first time, Android also has to allow Binnacle to install apps.
Binnacle closes for the update, so open it again afterwards.

The server answers only a car it knows.
Binnacle uses the connection made in step 1 of Car Probe: it gets the credential from Car Probe 2.3 or later and keeps a copy.
Car Probe gives it only to apps signed with its own key.
When the server refuses the copy, for example after connecting the car again, Binnacle takes the current one from Car Probe.

## Not tested on the unit yet

Binnacle uses only what Android offers every app, and leaves out what the unit doesn't send.
These depend on what the Dynavin does:

- **Speed, station and favourites:** the formats are known from Car Probe's reports, but not how the speed looks right after the unit wakes or when the car stops sending it.
- **The station without Dynavin's home screen:** that app writes down what plays, so the station may be missing or old once Binnacle is the home screen.
- **Signal and battery:** the unit has to pass on what the phone sends over Bluetooth hands-free.
  The phone sends changes, so after a start the levels can take a while to appear.
- **As the home screen:** with another home app than Dynavin's, the display behind the steering wheel (MFA) lost the station and the directions.
  Binnacle is therefore an ordinary app until "Offer Binnacle as home screen" is turned on in Setup.
- **Wi-Fi:** Dynavin may have changed or removed Android's Wi-Fi screens.
- **Installing from Car Probe:** Android's installer adding Binnacle for the first time.
- **Crash reports:** handing one to Car Probe.
- **Updates:** getting the credential from Car Probe, and Android's installer replacing the running app.
  As the home screen, Binnacle should come back by itself.

It doesn't open Android Auto or CarPlay by itself when a phone connects.
That waits for Car Probe's reports.

## Installing

Car Probe installs Binnacle over the internet; it takes no USB stick.

1. In step 1 of Car Probe, connect the car and tap "Check for updates", so that you have the newest version.
2. Further down in step 1, tap "Look for the launcher" and then "Download launcher".
   Car Probe checks the file's checksum, version and signing certificate.
   The first time, Android also has to allow Car Probe to install apps.
3. While parked, tap "I'm parked: install launcher" and confirm.
4. Tap "Open the launcher", then "Finish setup" and allow notification access and nearby devices.
   If Android calls notification access a restricted setting, Setup says what to do.
5. Choose the radio, Android Auto / CarPlay and phone apps.

Installing changes nothing else on the unit: Binnacle opens like any other app until you offer it as the home screen in Setup.
Later versions come through Binnacle's own [Updates](#updates), or through step 1 of Car Probe in the same way.

To go back to the Dynavin screen after making Binnacle the home screen, choose it under "Default home app" in Setup, or turn "Offer Binnacle as home screen" off.
