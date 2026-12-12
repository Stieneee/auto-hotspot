# 🚗📶 Auto-Hotspot

**Your Tesla wants $9.99/month for Premium Connectivity. Your phone already has internet. Let's introduce them.**

Auto-Hotspot turns your Android phone's Wi-Fi hotspot **on automatically** the moment you get in the car — so your Tesla streams music, pulls live traffic, and updates maps over *your existing phone plan* instead of a monthly subscription. When you leave, it turns itself back **off** so your battery and data aren't quietly bleeding out in a parking lot.

No root. No second app. No password fiddling. You set your hotspot up once, and this quietly flips it on and off for you forever.

> 💸 **The pitch:** Tesla Premium Connectivity is ~$9.99/month (~$120/year). Your phone's hotspot is $0/month. This app is the little robot that connects the two so you stop paying for something you already own.

## What it actually does

It watches for two things and enables your phone's **existing** hotspot when either happens:

- 🔵 **Your car's Bluetooth connects** — you sat down, the car paired, hotspot's on before you've buckled up.
- 🔌 **You drop the phone on a wireless charger** — because that's usually the cupholder/dash mount anyway.

When *both* triggers clear (you've left the car, phone's off the charger), it waits a few minutes — in case you're just grabbing groceries — and then shuts the hotspot back off.

Crucially, it toggles the hotspot **you already configured in Settings** — same SSID, same password your Tesla already knows. No re-typing, no duplicate network.

## Tested and working ✅

- **Phone:** Google Pixel 7a, Android 17
- **Car:** Tesla
- **Result:** Get in → hotspot on → Tesla online. Get out → hotspot off. Verified end-to-end on real hardware.
- **On-demand debugging model (below):** pairing, set-up, a reboot at home and real drives have been verified on this phone — hotspot on in 2–3 seconds at car connect, off after the delay, USB debugging off in between. A week of daily use exposed a 16-hour outage caused by Android's background network restrictions; with that fixed (see "Battery optimisation" below) the following working week ran clean: 12 car connects, 12 switch-ons, 12 switch-offs, no failures, and a reboot recovered by itself in six seconds. Still to be run: a reboot away from home, and killing the app mid-switch. Full results are in [the design doc](docs/superpowers/specs/2026-11-28-on-demand-debugging-design.md#verification-results).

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

**Battery optimisation.** Android blocks a background app's network connections — including connections to the phone itself, which is how this app reaches the debugging service. So the app exempts itself from battery optimisation during set-up. Without that exemption only the first few seconds after a Bluetooth connect work, and the off-delay and self-recovery fail. If the exemption is ever missing, the status card says so and offers an **Allow background use** button; you can also check it under Settings ▸ Apps ▸ Auto-Hotspot ▸ Battery.

**About the debugging port.** Android does not let the app restrict the debugging port to the phone itself. So while USB or Wireless debugging is on — for a few seconds at each hotspot switch, and whenever you switch debugging on yourself — adb listens on port 5555 on the phone's networks. It only accepts keys you have authorised on the phone. Other apps on the phone can reach that port during a switch too, and the same key check applies to them. Avoid leaving debugging on while you are connected to networks you do not control.

If the phone reboots while you are away from home, the app can't set itself up (in the background it only tries on a known home Wi-Fi; opening the app tries on whatever Wi-Fi the phone is on, and may raise Android's "Allow wireless debugging on this network?" dialog there). Until the phone is back on home Wi-Fi, a trigger shows a notification with a manual hotspot switch instead. Once you are home, the app sets itself up again on its own — no re-pairing, unless the phone stayed away from known Wi-Fi for several days (up to about a week).

## Known issues

- **The wireless-charger trigger does not work yet.** Android no longer delivers charger events to an app that is not running, so only the Bluetooth trigger fires. Use the car's Bluetooth for now.
- **The off-delay can run a few minutes long** on an idle phone, because Android defers background timers.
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
