# Binnacle

The dashboard: one screen with the time, what is playing, the connected phones and the way into the other apps.

- **Time:** a compass card. The lit ticks are the minutes, the needle is the hour.
- **Radio and music:** the station or the track, with previous and next if the app offers them.
  Whatever plays comes first, and the radio wins when both do.
  The radio never gets a pause button.
- **Phones:** the name, signal and battery of each phone connected for calls.
  Tapping it opens the phone app.
- **Radio, Android Auto / CarPlay, Phone:** open the apps chosen in Setup.
  Binnacle chooses one itself if only one app fits.
- **Apps:** every app on the unit, and Setup.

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
