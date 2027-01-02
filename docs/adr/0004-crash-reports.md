# 4. Crash reports go out by themselves, through Car Probe

Status: accepted, 2027-01-02

## Context

Car Probe crashed three times in the car on 2027-01-02, and only a saved report showed why.
It wrote the stack trace into `errors.txt`, which leaves the unit only in a report that the owner saves.
The launcher wrote nothing at all.
The owner wants the crash reports of both apps collected and uploaded without doing anything, and a setting to turn that off.

[ADR 2](0002-uploads-by-themselves.md) already lets small saved reports upload by themselves, with conditions: not during a drive recording, and not with a credential that the server refused.
Only Car Probe knows both.

## Decision

- **Car Probe uploads the crash reports of both apps**, with the job, the pauses and the conditions it has for saved reports.
  The launcher hands its own over through the provider that gives it the credential, which checks the signature of the caller.
  Android starts Car Probe for that, so the owner doesn't have to open it.
- **One setting, in step 13 of Car Probe, on by default.**
  Off deletes what waits in Car Probe, and drops what the launcher hands over later.
  It is separate from the setting for saved reports, which say far more about the owner.
- **The app that crashes writes one small file** and calls Android's own handler in any case.
  Car Probe also plans its job then, a minute ahead, so that Android starts a new process to send the report; otherwise it could wait for days.
  The launcher hands over when it starts again.
  If it crashes at every start, the crash waits up to two seconds for that, or its report would never get out.
- **Of an exception's message, only names from code and the numbers of an index stay.**
  `Redact` finds numbers, addresses and positions by their form, but a contact's name has none.
  What is kept is a list of what is safe instead of a list of what isn't.
  The stack trace has no such text.
- **A crash loop ends on the unit.**
  The same crash, by its exception, the top of its stack and the version, is taken once.
  At most five wait, and at most five are taken in a day, which leaves the larger part of the server's 20 uploads to saved reports.
  The first ones stay, because a crash can cause the later ones.
- **The server stays as it is.**
  A crash report is a ZIP like every other, with `crash.txt` as its only file.

## Alternatives

- **The launcher uploads its own.**
  It would need a second uploader with its own job, and would have to ask Car Probe about the drive recording, the refused credential and the setting anyway.
  The launcher also keeps its rule that it uses the internet only for updates.
  The price: without Car Probe on the unit, the launcher's crash reports stay there.
- **Crash reports in the outbox of the saved reports:** a few crashes would push out the five reports that wait there.
- **Saving a whole report after a crash:** it has far more in it than a crash needs, and it takes long.
- **The same crash again, with a count:** the count would show how often it happens, but each change needs another upload.
  The timeline of a saved report has the restarts.
- **Uploading from the crash itself:** the app is in an unknown state, and Android ends it within seconds.
- **Android's own record (`ApplicationExitInfo`):** it has no stack trace for a Java crash.
- **A service such as Sentry or Crashlytics:** it would send data from the car to someone else, and add a library to apps that have none.
- **A path of its own on the server:** it would sort crash reports apart, but needs a new server before the apps can use it, for something that a look into the ZIP tells as well.
