# 2. Small reports upload by themselves

Status: accepted, 2026-12-29; [ADR 4](0004-crash-reports.md) adds crash reports

## Context

Car Probe used the internet only after a tap, and asked before every upload and update check whether the car was parked.
That question protected nothing: the app believed any answer.
The car has no Wi-Fi at home.
It is online only while the owner's phone shares its connection, which the unit reports as metered.
So an upload needed the owner to think of it while the phone shared its connection, and to stay until it was done.
Reports are about 3 MB, or over 100 MB with the app files of other apps.

## Decision

- **Reports of up to 25 MB upload without asking**, only to the owner's probe server, over any connection with internet.
  Larger ones wait for a tap, because the phone's plan pays for them.
  The limit is per report.
  A checkbox turns this off, which also takes back earlier taps.
- **Upload, update check and update download don't ask whether the car is parked.**
  Installing still does: it closes the app and stops a recording, and Android needs a confirmation on the screen.
  Connecting the car does too, because it takes both hands and a phone.
- **Nothing is uploaded during a drive recording**, not even the rest of a running upload, so that it can't affect the Android Auto connection that is being measured.
- **`JobScheduler` starts the uploads**, with a connection that has working internet as the condition.
  Android then starts Car Probe when the hotspot comes on, even if nothing of it is running, and stops the job when the connection goes.
  The app doesn't poll, and never requests or changes a network.
- **A power cut at any moment loses nothing.**
  The report, the tap that allowed it and the reason it was stopped are in files.
  After a restart, the boot broadcast plans the job again.
  The server keeps the first part of a report for a week.
- **A report is not sent from its beginning over and over:** at most four times for a small one and once for a large one.
  After that it waits for a tap.
- **A refused credential ends all uploads** until the car is connected again, because the server blocks an address after ten refused attempts in an hour, and the launcher uses the same address.
  A server that limits requests is left alone for an hour; other failures wait two minutes, then twice as long each time.

## Alternatives

- **Only on unmetered Wi-Fi**, like the launcher's update check: that would be never.
- **The recorder's foreground service:** it runs only while the owner records.
  Its type, `specialUse`, is declared for recording.
- **A foreground service of its own (`dataSync`):** Android 12 and later don't let an app start one from the background, and a connection that comes back is not among the exceptions.
  It would have to run all the time to notice the hotspot.
- **A user-initiated data transfer job** (Android 14): it may run longer, but can be scheduled only while the app is on the screen, and has to show a notification.
  A normal job can be stopped by Android when it runs long; as uploads continue where they stopped, that costs little.
