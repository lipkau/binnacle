# Binnacle

The dashboard: one screen with the time, what is playing, the connected phones and the way into the other apps.

The pictures show example data on a simulated unit.

## Dashboard

![The dashboard with the radio playing and two phones connected](screenshots/radio.png)

| Area                   | Shows                                                                                             | A tap                                                     |
| ---------------------- | ------------------------------------------------------------------------------------------------- | --------------------------------------------------------- |
| Compass card           | The time and date. The lit ticks are the minutes, the needle is the hour.                         | Does nothing.                                             |
| Now playing            | The app's name in amber, then the station or track, then the artist or radio text.                | Opens the app that plays, or the radio when nothing does. |
| Previous, next         | Only if the app offers them.                                                                      | Changes the station or track.                             |
| Radio                  |                                                                                                   | Opens the radio app.                                      |
| Android Auto / CarPlay |                                                                                                   | Opens the phone link app.                                 |
| Phone                  | Each phone connected for calls: its name, its signal in five bars and its battery in five blocks. | Opens the phone app.                                      |
| Apps                   |                                                                                                   | Opens the list of all apps.                               |

Whatever plays comes first, and the radio wins when both do.
The radio never gets a pause button; other apps do, if they offer it:

![Music playing, with previous, pause and next](screenshots/music.png)

Anything the unit doesn't send is left out: a phone without a known signal or battery shows only its name.
"Finish setup" appears at the top right until both permissions are allowed:

![The dashboard before setup, with nothing playing](screenshots/first-start.png)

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

![Setup: the home screen options](screenshots/setup-home-screen.png)

## Privacy

Binnacle has no internet permission, doesn't read notifications and stores nothing but the chosen apps.

## Not tested on the unit yet

Binnacle uses only what Android offers every app, and leaves out what the unit doesn't send.
These depend on what the Dynavin does:

- **The station:** the radio app has to offer Android a media session.
- **Signal and battery:** the unit has to pass on what the phone sends over Bluetooth hands-free.
  The phone sends changes, so after a start the levels can take a while to appear.
- **As the home screen:** with another home app than Dynavin's, the display behind the steering wheel (MFA) lost the station and the directions.
  Binnacle is therefore an ordinary app until "Offer Binnacle as home screen" is turned on in Setup.

It doesn't open Android Auto or CarPlay by itself when a phone connects, and shows no drive data.
Both wait for Car Probe's reports.

## Installing

1. Build and sign it with `launcher/build.sh` (see [CONTRIBUTING.md](../CONTRIBUTING.md#the-android-apps)), and copy `launcher/dist/binnacle.apk` to a USB stick.
2. While parked, open it in the unit's file manager and install it.
3. Open Binnacle, tap "Finish setup" and allow notification access and nearby devices.
   If Android calls notification access a restricted setting, Setup says what to do.
4. Choose the radio, Android Auto / CarPlay and phone apps.

To go back to the Dynavin screen after making Binnacle the home screen, choose it under "Default home app" in Setup, or turn "Offer Binnacle as home screen" off.
