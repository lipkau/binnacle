# Car Probe

A diagnostic app for the Dynavin D10 Premium. It finds out how far a custom home screen can control the radio, Z-Link
and the phone connection. It guides you through the tests in the car and saves a report to a USB stick and to the probe
server. [`usb-stick/INSTALL.txt`](usb-stick/INSTALL.txt) is the installation guide that goes on the stick next to the
APK.

The report contains installed app names, system settings, connection events, station names, the phones' Bluetooth
names, the state of the unit's Wi-Fi (without network names), and the connected phone's signal level, battery level and
mobile network name as the unit receives them. Bluetooth addresses are shortened, and serial numbers, subscriber numbers,
notification texts and messages are left out.

While recording, the timeline also notes when the unit changes one of its own settings, such as the station name, the speed or the setup of the buttons.
Each entry says whether Android announced the change or Car Probe found it by looking, because that decides how a launcher can follow the station.
A setting that keeps changing, such as the speed, gets an entry about every five seconds, which says how many changes before it were left out.
Changes to a value that the report hides anyway, such as the direction the car points in, are not noted.
Text in settings about phones or calls is left out, in the scan, in the timeline and in a drive recording.
For the caller's name and number, the report has only whether the unit filled them in, and beside that the state of the call.
Step 6 asks for one button press at a time and shows what reached Car Probe, and step 11 repeats that for the extra button with each home app.
For a Bluetooth call the timeline has its direction, when it was answered and ended, and the last button seen before that, but never the number.

The unit ends Car Probe when it goes to sleep.
A recording then goes on by itself, if notification access is allowed in step 1, because Android brings Car Probe back for that.
Otherwise it goes on when you open Car Probe.
The timeline says how many seconds are missing and how Android says it ended Car Probe, and the app shows a gap of a minute or more at the top right.
If Android refuses to let the recording go on, Car Probe says so in a notification.
A recording that you stopped stays stopped, until you open one of the steps 3 to 12 yourself.
A drive recording doesn't go on by itself, because Android allows GPS only to an app that was started on the screen.

`answers.txt` has the time and the Car Probe version of each answer.
Answers from version 2.8 or earlier have neither, and are marked as such.
On the screen, a question that you answered with another version says which one.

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

Car Probe uses the internet only for the probe server, `https://probe.services.lipkau.net`.
It uploads saved reports of up to 25 MB by itself, over any connection with internet, including a phone's hotspot.
A checkbox in step 13 turns that off.
Everything else starts with a tap: connecting the car, uploading a larger report, and checking for, downloading and installing updates or the launcher.
It uses the connection that the unit has, and never changes the Wi-Fi.

The car is connected once, in step 1, in one of two ways:

- **With your phone:** Car Probe shows a QR code, and the same as a page and a code.
  Open it on your phone, sign in to Authentik and approve.
  Car Probe notices by itself, as long as step 1 is on the screen.
- **With the passphrase** of the server: type the same text that `PASSPHRASE` holds there, not a hash of it.
  Car Probe sends it once and doesn't keep it.

[Probe server](../README.md#probe-server) has the steps for both, on the server and in the car.

Either way Car Probe keeps a random credential that it made itself, and that nobody has to know.
It never goes into a report, and Car Probe gives it only to the launcher, not to any app that isn't signed with the same key.
Step 1 says whether the car is connected, and if not, why.
Until it is, uploads and updates are off, and Car Probe asks the server again before it sends a report.
A device key that was typed into an earlier version goes on working.

The outbox keeps the newest five saved reports, each until the server confirms it has exactly that file.
If a saved report can't be copied into the outbox, for example because the storage is full, step 13 says so and what to do.
Step 13 shows what is being uploaded, what waits and why.
An upload that was cut off continues by itself where it stopped, as soon as there is a connection again and within a week.
If the server didn't keep the first part, a report above 25 MB waits for another tap instead of being sent again from the start.
During a drive recording nothing is uploaded; it goes on after you finish the drive in step 12.
When the server refuses the car, uploads stop until the car is connected again.
A report that the server refuses, for example because it is too large, stays there and doesn't hold up the others.
A newer report also contains the earlier recordings.
Step 1 also installs the [launcher](../launcher/README.md#installing), offers newer versions of it, and opens it.
Updates and the launcher are checked against their checksum, package name, version and signing certificate before Android asks you to install them.
The server can't send the unit anything else.

[CONTRIBUTING.md](../CONTRIBUTING.md#the-android-apps) covers building and testing.
