# 🚗📶 Auto-Hotspot

**Your Tesla wants $9.99/month for Premium Connectivity. Your phone already has internet. Let's introduce them.**

Auto-Hotspot turns your Android phone's Wi-Fi hotspot **on automatically** the moment you get in the car — so your Tesla streams music, pulls live traffic, and updates maps over *your existing phone plan* instead of a monthly subscription. When you leave, it turns itself back **off** so your battery and data aren't quietly bleeding out in a parking lot.

No root. No second app. No password fiddling. You set your hotspot up once, and this quietly flips it on and off for you forever.

> 🔐 **It does this by borrowing Android's debugging privileges**, which has security costs you should understand first: [what this app does to your phone](#-security-what-this-app-does-to-your-phone).

> 💸 **The pitch:** Tesla Premium Connectivity is ~$9.99/month (~$120/year). Your phone's hotspot is $0/month. This app is the little robot that connects the two so you stop paying for something you already own.

## What it actually does

It watches for two things and enables your phone's **existing** hotspot when either happens:

- 🔵 **Your car's Bluetooth connects** — you sat down, the car paired, hotspot's on before you've buckled up.
- 🔌 **You drop the phone on a wireless charger** — because that's usually the cupholder/dash mount anyway.

When *both* triggers clear (you've left the car, phone's off the charger), it waits a few minutes — in case you're just grabbing groceries — and then shuts the hotspot back off, on time to the second.

Crucially, it toggles the hotspot **you already configured in Settings** — same SSID, same password your Tesla already knows. No re-typing, no duplicate network.

## Tested and working ✅

- **Phone:** Google Pixel 7a, Android 17
- **Car:** Tesla
- **Result:** Get in → hotspot on → Tesla online. Get out → hotspot off. Verified end-to-end on real hardware.
- **On-demand debugging model (below):** pairing, set-up, a reboot at home and real drives have been verified on this phone — hotspot on in 2–3 seconds at car connect, off after the delay, USB debugging off in between. A week of daily use exposed a 16-hour outage caused by Android's background network restrictions; with that fixed (see "Battery optimisation" below) the following working week ran clean: 12 car connects, 12 switch-ons, 12 switch-offs, no failures, and a reboot recovered by itself in six seconds. A reboot with Wi-Fi off was handled correctly (the app waited, then set itself up when Wi-Fi returned), and a simulated kill mid-switch was recovered within four seconds. Full results are in [the design doc](docs/superpowers/specs/2026-11-28-on-demand-debugging-design.md#verification-results).

Other phones/Android versions *should* work but haven't been tested — see [Contributing](#contributing).

## 🛑 Wait — does your phone already do this? (then just use that!)

Before you build anything, check whether your phone already handles it. If it does, **use it — it's way less hassle than this app.**

- **📱 Samsung Galaxy — YES, and it's perfect for this. Just use it.** Samsung's **Modes and Routines** (Settings ▸ Modes and Routines) does *exactly* what this app does, natively: add a routine with an **IF** trigger of **Bluetooth device → [your car] → Connected**, and a **THEN** action of **turn on Mobile Hotspot** (it turns back off on disconnect). Samsung's own privileged API is allowed to flip the hotspot, so there's **no root and no extra apps**. If you own a Samsung, stop reading and go set that up — you don't need this project.
- **Google — "Instant Hotspot" / "Instant Tethering."** Auto-enables your hotspot for your *own* signed-in devices (a Chromebook or Android tablet on the same Google account). Handy, but it only triggers for your gadgets — not a car.

**The catch — and the reason this project exists:** stock Android (Pixel and friends) has **no built-in way to turn on the hotspot from a plain Bluetooth connection.** Google did a "hotspot API lockdown" a few versions back, so even automation apps like **Tasker or MacroDroid can't flip it anymore** without borrowing shell/root privileges — the usual no-root recipe is *Shizuku + a plugin like Delta + Tasker*, i.e. three apps and a paid automation tool. This project bundles that whole privilege dance into **one self-contained app — no Shizuku, no Tasker, no root** — triggered by your **car's Bluetooth** or a **wireless charger**. A Tesla can't sign into your Google account, and a Pixel can't toggle its hotspot from Bluetooth on its own... so, here we are. 😄

## How the sausage is made (the no-root magic)

Toggling the hotspot needs a privilege normal apps aren't allowed to have. On a **rooted** phone this is easy; this app is for the other 99% of us. Instead it borrows the Android **shell** user's privileges the same way [Shizuku](https://shizuku.rikka.app/) does — but self-contained, with no second app to install:

1. **One-time pairing** — you turn on Wireless debugging and type a 6-digit code **into a notification** (a deliberate trick: the pairing dialog dies the instant you leave it, and the notification shade doesn't count as leaving). After this, your key is stored, and the app keeps the pairing fresh automatically. You only need to pair again if the phone reboots and then stays away from known Wi-Fi for several days (up to about a week), or if you revoke USB debugging authorisations in Developer options.
2. **Set-up** — right after pairing, and again after each reboot, the app sets itself up while you are on your home Wi-Fi. It briefly switches Wireless debugging on, uses it to get things ready, and switches it off again. Android shows a one-time "Allow wireless debugging on this network?" dialog for each home access point; after you accept it, later set-ups need no interaction.
3. **Toggling** — when your car connects, the app switches **USB debugging** on for a few seconds, uses it to flip your saved hotspot through Android's tethering framework, and switches USB debugging off again. This works with Wi-Fi off and while you are out driving. **Developer options stays enabled** the whole time; the app only changes the USB debugging switch inside it, and only for those few seconds per hotspot switch.

If the phone reboots while you are away from home, the app can't set itself up (in the background it only tries on a known home Wi-Fi; opening the app tries on whatever Wi-Fi the phone is on, and may raise Android's "Allow wireless debugging on this network?" dialog there). Until the phone is back on home Wi-Fi, a trigger shows a notification with a manual hotspot switch instead. Once you are home, the app sets itself up again on its own — no re-pairing, unless the phone stayed away from known Wi-Fi for several days (up to about a week).

## 🔐 Security: what this app does to your phone

Read this before installing. The app works by borrowing the privileges of Android's debugging tools, and that has real costs. Nothing here is hidden behind the scenes — this is the whole list.

**In one paragraph:** the app holds a debugging key for your own phone. A few seconds at a time it switches USB debugging on, uses that key to run a small helper as Android's `shell` user, flips the hotspot, and switches USB debugging off again. While debugging is on, the phone's debugging port is reachable on the networks the phone is connected to, protected by Android's key check. Nothing leaves the phone, and there is no root.

### What changes on your phone

| What | When | Why |
|---|---|---|
| **Developer options enabled** | Always | USB and Wireless debugging live there |
| **A debugging (adb) key authorised for this app** | From pairing until you revoke it | Lets the app talk to the phone's debugging service. The private key is stored in the app's private storage |
| **`WRITE_SECURE_SETTINGS` granted to the app** | From pairing; the app grants it to itself over adb | Lets it switch USB debugging and Wireless debugging on and off. It writes only those two settings |
| **USB debugging on** | 2–5 seconds per hotspot switch | The debugging service only runs while it is on |
| **Wireless debugging on** | A few seconds after pairing and after each reboot, on a Wi-Fi network where set-up has worked before | Needed once per boot to put the debugging service into the mode the app uses |
| **Debugging service in "TCP mode" on port 5555** | From set-up until the next reboot | The only way to reach it without Wi-Fi, e.g. in the car |
| **A helper process running as `shell`** | For the seconds of one switch, then it exits | Android only lets the shell user toggle the hotspot |
| **Exempt from battery optimisation** | From set-up | Android otherwise blocks an idle app's connections, including to the phone itself |
| **Exact alarms** | Whenever an off-delay is running | So the hotspot switches off when the delay ends, not minutes later |

### What you are exposed to

- **The debugging port is open to the network while debugging is on.** Android does not let an app restrict that port to the phone itself (tested on Android 17). So port 5555 is reachable on whatever networks the phone is on — Wi-Fi, mobile data, and devices connected to your hotspot — during the few seconds of each switch, **and for as long as you have USB or Wireless debugging switched on yourself**, until the next reboot. It only accepts keys that have been authorised on the phone. **Do not leave debugging on while connected to networks you do not control.**
- **You are relying on Android's debugging key check.** It is the same protection Wireless debugging has when you use it normally. A flaw in it would be exposed during those windows.
- **The app can do anything `adb shell` can do.** It only ever runs its own helper, a permission grant, the battery-optimisation exemption and the mode switch — but the capability is broad, so only install a build you trust (ideally one you built yourself).
- **Other apps on the phone** can reach the debugging port during a switch (the key check applies to them too). They can also occupy the app's local ports to make a switch fail; that cannot give them control of the hotspot, because the helper's password is new for every launch.
- **The debugging key never leaves the phone in a backup.** Everything the app stores — the key, the helper's password and its set-up state — is excluded from Android's cloud backup and from phone-to-phone transfer. (That also means your trigger settings are not carried to a new phone.)
- **Policy and compliance tools** that watch for USB debugging can see it switch on briefly at each hotspot switch. Do not use this on a phone whose work policy forbids USB debugging.
- **This depends on behaviour Google may change.** A future Android could block on-device debugging connections, which would stop the app working.

### What the app does to limit this

- **Debugging is never left on.** Before switching USB or Wireless debugging on, the app records that it owes a switch-off, and a background job is scheduled as a backstop. If the app crashes or is killed mid-switch, the next run — or that job, about two minutes later — switches it off. (Android can delay that job on an idle phone, and a force-stop cancels it until the app is next opened.)
- **It leaves your own debugging alone.** If debugging is already on when a switch happens, the app uses it and does not switch it off afterwards.
- **Every step has a deadline** (30 seconds for a switch, two minutes for set-up), after which clean-up runs regardless.
- **Unattended set-up only happens on Wi-Fi networks where it has worked before.** That is a convenience filter, not a security boundary: a network can imitate another. What actually protects you there is Android's own per-access-point "Allow wireless debugging on this network?" approval and the key check.
- **Nothing leaves the phone.** The app has the internet permission because the debugging service is reached over the phone's local network stack; it contains no code that contacts any server, and has no analytics or accounts.
- **The helper** listens only on the phone's local address, requires a password that changes at every launch, and exits when the switch is done.

### Battery optimisation

Android blocks an idle app's network connections — including connections to the phone itself, which is how this app reaches the debugging service. So the app exempts itself from battery optimisation during set-up. Without that exemption only the first few seconds after a Bluetooth connect work, and the off-delay and self-recovery fail. If the exemption is ever missing, the status card says so and offers an **Allow background use** button; you can also check it under Settings ▸ Apps ▸ Auto-Hotspot ▸ Battery.

### Undoing it

1. Uninstall the app (this deletes its key, its permission and the battery exemption).
2. Developer options ▸ **Revoke USB debugging authorisations** (removes the app's key from the phone; you will have to re-approve your own computers).
3. Reboot (clears the debugging service's TCP mode).
4. Optionally switch Developer options off.

## Known issues

- **The wireless-charger trigger is slower to switch off than Bluetooth.** Android does not tell a sleeping app when a charger is connected or removed, and this app runs no permanent background service. Instead Android wakes the app when charging starts (the hotspot came on within two seconds in testing), and while the phone sits on a wireless charger the app re-checks every three minutes. So lifting the phone off is noticed up to three minutes later, and the off-delay starts then. This has been tested with a simulated charger, not yet on a real charging pad.
- **Android 17 shows a "16 KB page size" compatibility dialog** for debug builds. It is harmless; tap "Don't Show Again".

## Setup

1. Configure your phone's hotspot normally (SSID + password) in Android Settings, and pair your Tesla to it once.
2. Install the app (build it yourself for now — see below).
3. Open it, follow the on-screen steps to turn on **Wireless debugging** and **Pair device with pairing code** — type the code into the Auto-Hotspot **notification**, keeping the pairing dialog open.
4. The app sets itself up and says **"Ready — hotspot control active."** It switches Wireless debugging off again by itself. If Android asks "Allow wireless debugging on this network?", accept it for your home Wi-Fi.
5. Pick your car's Bluetooth device and/or enable the wireless-charger trigger, set your off-delay, and you're done.

### Building

Standard Android/Gradle project (Kotlin, Jetpack Compose, minSdk 30):

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## 🤖 Full disclosure: this was built by an AI

This app was written by an AI coding assistant with some **light human guidance** — a few "make this work on my Tesla" nudges, a couple of design opinions, and a lot of on-device testing feedback. The human mostly pointed; the robot mostly typed.

Why mention it? Because the AI already spent the tokens figuring out the genuinely annoying parts — the Android 16 Conscrypt breakage, the SELinux socket wall, the pairing-dialog-mDNS timing trap, the daemon-dies-on-disconnect gotcha. **You don't have to pay to rediscover any of that.** It's all here, commented, and working. Go save yourself the tokens *and* the subscription. 🎉

## Contributing

**PRs welcome!** Especially:

- Reports (or fixes) for **other phones and Android versions** — the privilege dance is device- and version-sensitive, and every confirmed device helps.
- Other cars, other trigger ideas, UI polish, packaged releases.

Open an issue with what worked (or didn't) on your setup, or send a PR.

## License

[MIT](LICENSE) — do whatever you want with it. Save money, have fun.

### Third-party libraries

The MIT licence covers this project's own code. The built app also contains:

| Library | Used for | Licence |
|---|---|---|
| [libadb-android](https://github.com/MuntashirAkon/libadb-android) | Talking to the phone's debugging service | Apache-2.0 (dual-licensed with GPL-3.0-or-later) |
| [spake2-android](https://github.com/MuntashirAkon/spake2-java) | Wireless debugging pairing | LGPL-3.0 |
| [Conscrypt](https://github.com/google/conscrypt) | Encrypted connection | Apache-2.0 |
| [Bouncy Castle](https://www.bouncycastle.org/) | Creating the app's certificate | Bouncy Castle Licence (MIT-style) |
| AndroidX, Jetpack Compose, Kotlin, Okio | App framework | Apache-2.0 |
