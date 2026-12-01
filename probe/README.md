# Car Probe

A diagnostic app for the Dynavin D10 Premium. It finds out how far a custom home screen can control the radio, Z-Link
and the phone connection. It guides you through the tests in the car and saves a report to a USB stick.
[`usb-stick/INSTALL.txt`](usb-stick/INSTALL.txt) is the installation guide that goes on the stick next to the APK.

The app has no internet permission. The report contains installed app names, system settings, connection events,
station names and the phones' Bluetooth names. The optional drive test needs precise location. It adds `drives/*.tsv`
with GPS speed, distance, the start time and the numbers the unit exposes. Positions are never written. During a drive,
`DriveFilter` drops text and rounds decimals to one place, and the timeline keeps only a few event types until the user
taps "I'm parked", even after a restart. Bluetooth addresses are shortened, and serial numbers, notification texts and
messages are left out.

[CONTRIBUTING.md](../CONTRIBUTING.md#car-probe) covers building and testing.
