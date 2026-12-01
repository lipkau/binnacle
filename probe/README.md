# Car Probe

A diagnostic app for the Dynavin D10 Premium. It finds out how far a custom home screen can control the radio, Z-Link and the phone connection. It guides you through the tests in the car and saves a report to a USB stick.

- `dist/car-probe.apk` is the app to install.
- `./build.sh` rebuilds it with the JDK and Android SDK in `../.tools`.
- `test/run-tests.sh` runs the automated checks (`test/LogicTest.java` and the Robolectric `test/SmokeTest.java`) against the last build. On first run it downloads Maven, Robolectric 4.13 and JUnit into `../.tools/robolectric`.

The app has no internet permission. The report contains installed app names, system settings, connection events, station names and the phones' Bluetooth names. The optional drive test needs precise location. It adds `drives/*.tsv` with GPS speed, distance, the start time and the numbers the unit exposes. Positions are never written. During a drive, `DriveFilter` drops text and rounds decimals to one place, and the timeline keeps only a few event types until the user taps "I'm parked", even after a restart. Bluetooth addresses are shortened, and serial numbers, notification texts and messages are left out.
