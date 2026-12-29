# Bloody Vacuum

**Your robot vacuum, without the 229 MB app.** A small Android app for the Xiaomi Robot Vacuum H50 Pro: tap the rooms, press clean, close it. No ads, no analytics, no account inside the phone.

[Download 0.1.0](https://github.com/Pakvothe/bloody-vacuum/releases/tag/v0.1.0) · Android 10 or newer · 474 / 962 KB (64 / 32-bit) · English and Spanish · [Set it up](docs/setup.md)

![Two rooms chosen, a cleaning on the map and the schedules. The house is invented](docs/images/hero.webp)

> **Before you go on:** it works with **one model**, `xiaomi.vacuum.ov42gl` (H50 Pro), and needs a **Linux computer that is always on** at home. We made it for our own house and publish it as it is, without support.

## Why it exists

We have one Xiaomi device: the vacuum. To press "clean" we carried an app made for thousands of products, with 86 permissions and 220 MB of memory in use while closed. We use perhaps ten of its buttons.

So this does those ten things and nothing else. What we wanted:

- **Light.** Half a megabyte, and nothing left running when you close it.
- **Private on the phone.** The app talks only to your own computer. The Xiaomi account is never on the phone.
- **For the whole house.** Each phone is paired with a QR code. Nobody shares a password.
- **Clear.** One order at a time, and it says what really happened: when it could not confirm an order, it tells you so.

What it does **not** do is take Xiaomi out of the picture: this robot accepts orders only through Xiaomi's servers, so your computer sends them there. See [how it works](#how-it-works).

### Next to Xiaomi Home

| Same Galaxy S24 Ultra, December 29, 2026 | Xiaomi Home 11.10.702 | Bloody Vacuum 0.1.0 |
|---|---|---|
| App package | 229 MB | **0.5 MB** |
| Permissions it asks for | 86 | **5** |
| Memory while closed | 220 MB, 2 processes | **0**, awake for a moment every 15 minutes |
| Processor, per minute on screen | 0.49 mAh | **0.03 mAh** |

It is not a laboratory test, and Xiaomi Home does far more: [how it was measured](docs/comparison.md).

## How to use it

### Clean

![Choosing rooms, the cleaning options and a cleaning in progress](docs/images/clean.webp)

1. **Everything:** press **Clean all**.
2. **Some rooms:** tap them on the map, or on the names below it, and press **Clean selected**.
3. **How:** *Cleaning options* has vacuum, mop, both or one after the other, plus suction, water, path and passes. The robot remembers them.

While it works you see where it is, the percentage, the area and the time. **Pause**, **Stop** and **To the base** are at the bottom. The other buttons are off until it finishes or you stop it: one thing at a time.

**Can't find it?** The speaker button makes it talk.

### Saved plans and schedules

![Saved plans, editing a plan and editing a schedule](docs/images/plans.webp)

- **A plan** is a cleaning with a name, such as "After dinner": which rooms, in which order and how. It can have up to 5 steps, for example vacuum everything first and then mop the kitchen. **Run** starts it.
- **A schedule** runs a plan on the days and at the time you choose. The switch turns it off without deleting it.
- Both live **in the robot**, not in the app. You will find the ones you already made in Xiaomi Home, and they run even if your computer is off. The robot keeps up to 5 plans and 10 schedules.

### The base, the supplies and the settings

![The base, what is left of each part and the settings](docs/images/care.webp)

- **Base:** empty the dust, wash or dry the mop, and see if the water tanks need you.
- **Supplies:** what is left of each brush, filter, mop, detergent and dust bag.
- **Settings** (the button at the top right): the robot's voice volume, do not disturb, child lock, carpets and automatic tasks; and the app's theme, language and notices.

### Notices

<img src="docs/images/notice.webp" width="420" alt="A notification: cleaning finished, 33 m² in 39 min">

It tells you when the robot **needs help**, when it **finished**, when the **base** wants water or a new bag, and when a **schedule started**. In *Settings → Notices* you choose which ones and their sound.

They do not go through Google: the phone asks your computer about every 15 minutes, and about every 3 while the robot cleans. So they can arrive late, and only while the phone can reach your computer.

## How it works

```
 phone  ── HTTPS, home network ──▶  your computer (relay)  ── reads, home network ──▶  robot
                                          └── orders and map ──▶  Xiaomi's servers ──▶  robot
```

- **The relay** is a small program on your computer. It uses about 10 MB of memory with its HTTPS door included, and keeps the Xiaomi session so that phones don't have to.
- **The app** only knows the relay: it checks its exact certificate, and its key is kept by Android's own key store.
- **An order is never sent twice by itself.** If the answer is lost, the app says that it could not confirm it.

The logic of both is written in [Blood](https://github.com/anomalyco/blood); the screens are plain Java, with no libraries.

## Good to know

- **Tried on** one H50 Pro, one Galaxy S24 Ultra and an Android 10 emulator. Nothing else.
- **The API is not official.** Xiaomi can change it or refuse it at any time, and their terms may not allow this use. That is your decision.
- **Look after the relay's `private` folder.** The session inside gives access to your whole Xiaomi account, not only to the vacuum.
- **Keep your Xiaomi account and get to know this app before you remove Xiaomi Home.** You need Xiaomi Home for what is missing here: the first set-up of the robot, dividing or renaming rooms, no-go zones, drawing an area to clean, driving by hand and updates. What you already set there stays in the robot.
- **Never open the relay's port to the internet.** To use it away from home, use a VPN to your house.

## Set it up

About half an hour if you are at ease with a terminal: **[step by step guide](docs/setup.md)**.

Only curious? The [demo](docs/setup.md#try-it-without-a-robot) has an invented robot and house, and needs no account.

## For developers

```
app/       the Android app: core/ in Blood, screens in Java
relay/     the program for your computer, in Blood
tools/     sign-in and read-only probe (Python, no packages), build
tests/     relay tests against a fake robot and a fake cloud
docs/      set-up, protocol and comparison
```

- [The relay](relay/README.md): build, options, API and its limits.
- [The app](app/README.md): build and tests.
- [The robot's protocol](docs/protocol.md): what we learned about this model and where each fact comes from. It may help with another one.

## Thanks

To the projects that had already worked out parts of this, listed with their licences in [the protocol notes](docs/protocol.md#sources-and-licences).

Same look and same idea as [Bloody Fran Suite](https://github.com/Pakvothe/bloody-fran-suite), small apps for the phone. Made by Fran ([Pakvothe](https://github.com/Pakvothe)). [MIT](LICENSE).

Not made, endorsed or supported by Xiaomi. Xiaomi and Xiaomi Home are trademarks of their owner.
