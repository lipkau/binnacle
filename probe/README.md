# Car Probe

A diagnostic app for the Dynavin D10 Premium. It finds out how far a custom home screen can control the radio, Z-Link
and the phone connection. It guides you through the tests in the car and saves a report to a USB stick and to the probe
server. [`usb-stick/INSTALL.txt`](usb-stick/INSTALL.txt) is the installation guide that goes on the stick next to the
APK.

The report contains installed app names, system settings, connection events, station names, the phones' Bluetooth
names, the state of the unit's Wi-Fi (without network names), and the connected phone's signal level, battery level and
mobile network name as the unit receives them. Bluetooth addresses are shortened, and serial numbers, subscriber numbers,
notification texts and messages are left out.

For call quality, the report lists the unit's microphones and its audio configuration files, and records which input
calls and voice control use and whether a call uses wideband speech. The optional microphone level test in step 8 needs
the microphone permission. It keeps only numbers per microphone: levels, clipping and how the sound spreads over
pitch bands. No sound is saved.

To find out which hardware an app of our own could use without Dynavin's apps, the scan in step 3 writes `hardware/`.
`hardware/summary.txt` answers that question in a few lines; the other files have the details.
They cover the cameras Android lists to apps and what it says about each one, and the video inputs, serial ports and other device files the kernel has.
They also say whether Android Automotive, a vehicle or radio service or a CAN interface exists, what the GPS receiver can do, and which USB devices are connected.
For each device file the scan checks only whether Car Probe may read or write it.
It never opens a device file: the serial port to the car's electronics belongs to Dynavin's own service, and reading it would take that service's data.
Under `/sys` it reads only short names and types, never a hardware address, and writes nothing.
If Car Probe has the location permission, the scan listens to the GPS receiver for 10 seconds and keeps only how many satellites of each system it saw and on which bands, not where the car is.
While recording, the timeline notes when another app opens or releases a camera, such as Dynavin's reverse camera app.
The optional camera test in step 3 needs the camera permission, which it asks for when you start it.
It opens each camera that no other app is using for 4 seconds and keeps only whether pictures arrived, their size and how many per second; no picture is shown or saved.

The optional drive test needs precise location. It adds `drives/*.tsv` with the GPS position, speed and distance next to
every number the unit exposes, with their units and as precise as the unit sends them. Text from the unit, such as
street names or messages, is left out, and so are values under keys that name contacts, accounts or phone numbers. Raw
data can still contain some, so keep reports private. Until the user taps "I'm parked", even after a restart, the
timeline keeps only a few event types. Outside the drive file, positions and places are removed.

Car Probe uses the internet only when you tap a button for it: uploading reports, checking for updates and checking the device key on `https://probe.services.lipkau.net`.
The device key is entered once in step 13 and never goes into a report.
Instead of typing it, you can load it from a file on the USB stick: write only the key, not its SHA-256 hash, into `device-key.txt` on the stick, for example on Linux with `printf %s "$key" > /run/media/$USER/<stick>/device-key.txt`.
Then tap "Load the key from the USB stick" in step 13 and pick the file.
Car Probe accepts a file that holds one key and nothing else, and asks you to delete the file from the stick right away, because anyone with the stick could use the key.
Car Probe gives it to the launcher, and to no app that isn't signed with the same key.
Car Probe asks the server whether the key is right when you save it, and again before it sends a report.
The outbox keeps the newest five saved reports, each until the server confirms it has exactly that file.
If a saved report can't be copied into the outbox, for example because the storage is full, step 13 says so and what to do.
A report that the server refuses, for example because it is too large, stays there and doesn't hold up the others.
A newer report also contains the earlier recordings.
Updates are checked against their checksum, version and signing certificate before Android asks you to install them.
The server can't send the unit anything else.

[CONTRIBUTING.md](../CONTRIBUTING.md#the-android-apps) covers building and testing.
