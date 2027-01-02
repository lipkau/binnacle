# Binnacle

Binnacle is a home-made dashboard for a car: an Android app for a Dynavin head unit, the touchscreen radio in the dashboard.
On one dark, simple screen it shows the time, the speed, what is playing and the connected phones, and it opens the unit's other apps.
It has the information of Dynavin's home screen, but not its layout or look.
A second app finds out what the unit can do, and a small server brings both apps onto it and keeps them up to date.

**It is built for one car**, a VW Sharan 7N with a Dynavin D10 Premium running Android 14, and for its owner's server.
There is no app to download: for another car you [run your own server and build the apps yourself](docs/setup.md).

![The dashboard with the time, the speed, the radio station and two connected phones](launcher/screenshots/radio.png)

A binnacle is the stand in front of a ship's helm that holds the compass.
The pictures show example data on a simulated unit.

## Where to start

| You want to                                             | Go to                           |
| ------------------------------------------------------- | ------------------------------- |
| see what the dashboard shows and what a tap does        | [Launcher](launcher/README.md)  |
| try it on your own Dynavin unit                         | [Setup guide](docs/setup.md)    |
| know what Car Probe tests, and what its reports contain | [Car Probe](probe/README.md)    |
| configure the server, or fix a car that doesn't connect | [Probe server](docs/server.md)  |
| change the code                                         | [Contributing](CONTRIBUTING.md) |
| know why something works as it does                     | [Decisions](docs/adr)           |

## Is it for you?

Binnacle has been made for this one unit, a D10-DF56, and nobody has tried it on another.
Before you try it on yours:

- **The server's address is built into both apps**, and that server lets in only cars that its owner has connected.
  You need your own server and your own build, signed with your own key.
  The [setup guide](docs/setup.md) takes you through it; you should be at home on a Linux command line and with Docker.
- **The speed, the station and the favourites** come from settings that Dynavin's software writes.
  On a unit without them, the dashboard leaves those parts out.
- **Much of it is new.**
  These lists say what hasn't been tested on the unit yet: [launcher](launcher/README.md#not-tested-on-the-unit-yet), [Car Probe](probe/README.md#not-tested-on-the-unit-yet).
- **Dynavin's software stays as it is.**
  The launcher is an ordinary app until you make it the home screen yourself.

## How the parts fit together

### Launcher

The dashboard itself.
Everything but its updates works without internet, and it leaves out whatever the unit doesn't send.
[`launcher/`](launcher/README.md) has a picture of every screen.

### Car Probe

A diagnostic app that finds out what a home screen of our own can and can't do on this unit: control the radio, read the station, react to the steering wheel buttons, see the phones.
It walks you through 13 steps in the car and saves a report, and what the launcher does is based on those reports.
It also connects the car to the server and installs the launcher.
[`probe/`](probe/README.md) shows the steps.

![Car Probe shows a QR code to connect the car with a phone](probe/screenshots/connect.png)

### Probe server

A small Go program that the unit talks to over the internet.
It takes the reports Car Probe uploads, and offers new builds of both apps.
[`docs/server.md`](docs/server.md) has its settings and requests.

Together they work like this:

1. You connect the car to the server once, in step 1 of Car Probe, with a passphrase or by approving it on your phone.
2. Car Probe installs the launcher from the server.
   The launcher takes over the connection, so you don't connect it again.
3. Car Probe uploads its reports, which show what the launcher can do next.
   If either app crashes, Car Probe also sends a short crash report, unless you turn that off.
4. New builds of both apps reach the unit through the server.
   Nothing is installed until you tap it and Android asks you to confirm.

The server can't start anything on the unit: it only answers what the apps ask, and nobody can list, read or delete reports through it.

## License

[MIT](LICENSE).
This project isn't affiliated with Dynavin.
