# Car Probe

Car Probe is a diagnostic app for the Dynavin D10 Premium.
It finds out how far a home screen of our own can control the radio, Z-Link (the unit's app for Android Auto and CarPlay) and the phone connection.
It guides you through the tests in the car and saves a report to a USB stick and to the [probe server](../docs/server.md).
The launcher is built on what these reports say.

It also connects the car to the server and installs the [launcher](../launcher/README.md).
If that is all you want, you need only step 1.

The [setup guide](../docs/setup.md) covers the way onto the unit.
[`usb-stick/INSTALL.txt`](usb-stick/INSTALL.txt) is the short version that goes on the stick next to the APK.

The pictures show example data on a simulated unit.

## The steps

Car Probe has 13 steps, and you can skip any of them.
Steps 1 to 11 take about 40 minutes, with the car parked and two phones at hand.
The questions name the owner's phones: a Pixel, and an iPhone that calls it.
Your answers are saved as you tap them, and Car Probe opens again where you left it.

![Step 1 of Car Probe](screenshots/ready.png)

| Step                      | What you do                                                                                                               |
| ------------------------- | ------------------------------------------------------------------------------------------------------------------------- |
| 1. Get ready              | Allow access, [connect the car](#connecting-the-car), and get updates and the launcher.                                   |
| 2. Pick the apps          | Check which apps are the radio, Z-Link and the Dynavin home screen.                                                       |
| 3. Scan the system        | Wait a few minutes while Car Probe reads the unit's settings, hardware and apps. A test of the cameras is optional.       |
| 4. Watch the radio        | Check station changes and what DAB+ song text and pictures Android shares.                                                |
| 5. Test radio control     | Let Car Probe change the station in five ways, and say which ones worked.                                                 |
| 6. Test the buttons       | Press the steering wheel buttons, the extra button and Home one at a time. Car Probe shows what reached it.               |
| 7. Test the phones        | Connect the Android phone, the iPhone and then both, and say what opened by itself. An internet test is optional.         |
| 8. Test a call            | Answer and end a call with the steering wheel, and find out which microphone calls use. A test of the levels is optional. |
| 9. Test opening by itself | See whether an app in the background may open Z-Link.                                                                     |
| 10. Test a fresh start    | Turn the ignition off for two minutes and on again, and say what came back.                                               |
| 11. Test the info display | See with which home app the display behind the steering wheel keeps showing the station, directions and caller.           |
| 12. Record a drive        | Optional: record about 15 minutes of driving with GPS.                                                                    |
| 13. Save the report       | Save the report to the stick, and see what is being uploaded.                                                             |

Car Probe starts recording in step 3 and goes on until you tap "Stop recording" in step 13.
The top right says whether it is recording.

To test DAB+ in step 4, allow notification access in step 1 and select the radio in step 2.
While parked, wait for the radio’s Now Playing screen to show song text and artwork, return to Car Probe with the radio playing and tap **Check DAB+ text and picture**.
Close the preview, tap what matched and repeat after the song or picture changes.
The report records the selected radio session’s text and picture dimensions, never the picture itself.
A picture link is reported separately and stays unopened.

It only observes: it sends a radio command or opens another app only when you tap a button for it.

In step 6 you tap a test and press the button within 10 seconds:

![Step 6 shows that a short press of the extra button arrived and a long one didn't](screenshots/buttons.png)

In step 13 you save the report.
The app files of the radio, Z-Link, home, phone and vehicle apps make it much larger, so they are left out unless you tick the box:

![Step 13, where you save the report](screenshots/save.png)

## Connecting the car

The car is connected once, in step 1, in one of two ways:

- **With your phone:** Car Probe shows a QR code, and the same as a page and a code.
  Open it on your phone, sign in to Authentik and approve.
  Car Probe notices by itself, as long as step 1 is on the screen.
- **With the passphrase** of the server: type the same text that `PASSPHRASE` holds there, not a hash of it.
  Car Probe sends it once and doesn't keep it.

![Step 1 with a QR code, and the page and code for a phone that can't scan it](screenshots/connect.png)

[Probe server](../docs/server.md) has the steps for both, on the server and in the car.

Either way Car Probe keeps a random credential that it made itself, and that nobody has to know.
It never goes into a report, and Car Probe gives it only to the launcher, not to any app that isn't signed with the same key.
Step 1 says whether the car is connected, and if not, why.
Until it is, uploads and updates are off, and Car Probe asks the server again before it sends a report.
A device key that was typed into an earlier version goes on working.

## Updates and the launcher

Step 1 looks for a newer Car Probe when you tap "Check for updates".
It also installs the [launcher](../launcher/README.md#installing), offers newer versions of it, and opens it.
Updates and the launcher are checked against their checksum, package name, version and signing certificate before Android asks you to install them.
The server can't send the unit anything else.

![Step 1 offers the launcher for download](screenshots/launcher.png)

## Uploads

Car Probe uses the internet only for the probe server, `https://probe.services.lipkau.net`.
It uploads saved reports of up to 25 MB by itself, over any connection with internet, including a phone's hotspot.
A checkbox in step 13 turns that off.
[Crash reports](#crash-reports) go out by themselves too.
Everything else starts with a tap: connecting the car, uploading a larger report, checking for, downloading and installing updates or the launcher, and the internet test in step 7.
It uses the connection that the unit has, and never changes the Wi-Fi.

![Step 13 with a report that waits to be uploaded](screenshots/upload.png)

The outbox keeps the newest five saved reports, each until the server confirms it has exactly that file.
If a saved report can't be copied into the outbox, for example because the storage is full, step 13 says so and what to do.
Step 13 shows what is being uploaded, what waits and why.
An upload that was cut off continues by itself where it stopped, as soon as there is a connection again and within a week.
If the server didn't keep the first part, a report above 25 MB waits for another tap instead of being sent again from the start.
During a drive recording nothing is uploaded; it goes on after you finish the drive in step 12.
When the server refuses the car, uploads stop until the car is connected again.
A report that the server refuses, for example because it is too large, stays there and doesn't hold up the others.
A newer report also contains the earlier recordings.

### Crash reports

If Car Probe or the launcher crashes, Car Probe uploads a crash report by itself, as soon as there is a connection with internet.
It has the app, its version, the time, the thread and the stack trace, which says where in the code it happened.
Of the error messages in it, only names from code and the numbers of an index stay; everything else is replaced by "…", because it could be a name or a number.

"Send crash reports by itself" in step 13 turns this off for both apps, and deletes the crash reports that wait.
It is separate from the checkbox for saved reports.

- **Each crash is sent once per version**, and at most five different ones a day.
- **At most five wait**, apart from the saved reports.
- **The same rules apply as for other uploads:** nothing during a drive recording or after the server refused the car.
- **A crash right at the start of Car Probe** can't be sent, because Car Probe has to run to send it.
  The launcher can crash at every start, and Car Probe still gets its report.

## What the report contains

The report contains installed app names, system settings, connection events, station names, the phones' Bluetooth names, the state of the unit's Wi-Fi (without network names), and the connected phone's signal level, battery level and mobile network name as the unit receives them.
Bluetooth addresses are shortened, and serial numbers, subscriber numbers, notification texts and messages are left out.
A report can still say a lot about you, above all with a recorded drive, so keep it private.

`answers.txt` has the time and the Car Probe version of each answer.
Answers from version 2.8 or earlier have neither, and are marked as such.
On the screen, a question that you answered with another version says which one.

### The timeline

While recording, the timeline also notes when the unit changes one of its own settings, such as the station name, the speed or the setup of the buttons.
Each entry says whether Android announced the change or Car Probe found it by looking, because that decides how a launcher can follow the station.
A setting that keeps changing, such as the speed, gets an entry about every five seconds, which says how many changes before it were left out.
Changes to a value that the report hides anyway, such as the direction the car points in, are not noted.
Text in settings about phones or calls is left out, in the scan, in the timeline and in a drive recording.
For the caller's name and number, the report has only whether the unit filled them in, and beside that the state of the call.
Step 6 asks for one button press at a time and shows what reached Car Probe, and step 11 repeats that for the extra button with each home app.
For a Bluetooth call the timeline has each moment it changed, such as when it was answered or ended, with the last button seen before that.
It has neither the direction nor the number: the unit sends them in a form that only its own Bluetooth app can read.

### After the unit slept

The unit ends Car Probe when it goes to sleep.
From 2.9 on, a recording is meant to go on by itself then, which [hasn't been tested on the unit yet](#not-tested-on-the-unit-yet).
It does so if notification access is allowed in step 1, because Android brings Car Probe back for that.
Otherwise it goes on when you open Car Probe.
The timeline says how many seconds are missing and how Android says it ended Car Probe, and the app shows a gap of a minute or more at the top right.
If Android refuses to let the recording go on, Car Probe says so in a notification.
A recording that you stopped stays stopped, until you open one of the steps 3 to 12 yourself.
A drive recording doesn't go on by itself, because Android allows GPS only to an app that was started on the screen.

### Calls and microphones

For call quality, the report lists the unit's microphones and its audio configuration files, and records which input calls and voice control use and whether a call uses wideband speech.
The optional microphone level test in step 8 needs the microphone permission.
It keeps only numbers per microphone: levels, clipping and how the sound spreads over pitch bands.
No sound is saved.

### Internet during Android Auto

For wireless Android Auto the unit turns its Wi-Fi into a hotspot for the phone, which ends the connection it had.
The test in step 7 finds out whether it still reaches the internet in some other way.
It asks the probe server for a page of three bytes every 15 seconds for 5 minutes, without the car's credential, and goes on behind Z-Link.
Step 7 then shows how many checks got through before, during and after the connection, as Z-Link reports it.
The timeline has every check, with the kind of error but no address.
The test can't run during a drive recording, and ends with the recording.

### Hardware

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

### The drive

The optional drive test needs precise location.
It adds `drives/*.tsv` with the GPS position, speed and distance next to every number the unit exposes, with their units and as precise as the unit sends them.
Text from the unit, such as street names or messages, is left out, and so are values under keys that name contacts, accounts or phone numbers.
Raw data can still contain some, so keep reports private.
Until the user taps "I'm parked", even after a restart, the timeline keeps only a few event types.
Outside the drive file, positions and places are removed.

## Not tested on the unit yet

The unit last ran Car Probe 2.7.
What came after that has run only on a simulated unit, in the tests:

- **From 2.8:** installing the launcher from step 1.
- **From 2.9:** going on with a recording by itself [after the unit slept](#after-the-unit-slept), and noting how much is missing.
  Also the time and version of each answer, the entries for settings that keep changing, and leaving callers' names and numbers out of the settings in a report.
- **From 2.10:** the internet test in step 7.
- **From 2.12:** [crash reports](#crash-reports), above all whether Android starts Car Probe again to send its own.

The pictures above come from those tests too.

## Building it

[CONTRIBUTING.md](../CONTRIBUTING.md#the-android-apps) covers building and testing.
