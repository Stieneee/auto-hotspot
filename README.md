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

- **Phone:** Google Pixel 7a, Android 16
- **Car:** Tesla
- **Result:** Get in → hotspot on → Tesla online. Get out → hotspot off. Verified end-to-end on real hardware.

Other phones/Android versions *should* work but haven't been tested — see [Contributing](#contributing).

## 🛑 Wait — does your phone already do this? (then just use that!)

Before you build anything, check whether your phone already handles it. If it does, **use it — it's way less hassle than this app.**

- **📱 Samsung Galaxy — YES, and it's perfect for this. Just use it.** Samsung's **Modes and Routines** (Settings ▸ Modes and Routines) does *exactly* what this app does, natively: add a routine with an **IF** trigger of **Bluetooth device → [your car] → Connected**, and a **THEN** action of **turn on Mobile Hotspot** (it turns back off on disconnect). Samsung's own privileged API is allowed to flip the hotspot, so there's **no root and no extra apps**. If you own a Samsung, stop reading and go set that up — you don't need this project.
- **Google — "Instant Hotspot" / "Instant Tethering."** Auto-enables your hotspot for your *own* signed-in devices (a Chromebook or Android tablet on the same Google account). Handy, but it only triggers for your gadgets — not a car.

**The catch — and the reason this project exists:** stock Android (Pixel and friends) has **no built-in way to turn on the hotspot from a plain Bluetooth connection.** Google did a "hotspot API lockdown" a few versions back, so even automation apps like **Tasker or MacroDroid can't flip it anymore** without borrowing shell/root privileges — the usual no-root recipe is *Shizuku + a plugin like Delta + Tasker*, i.e. three apps and a paid automation tool. This project bundles that whole privilege dance into **one self-contained app — no Shizuku, no Tasker, no root** — triggered by your **car's Bluetooth** or a **wireless charger**. A Tesla can't sign into your Google account, and a Pixel can't toggle its hotspot from Bluetooth on its own... so, here we are. 😄

## How the sausage is made (the no-root magic)

Toggling the hotspot needs a privilege normal apps aren't allowed to have. On a **rooted** phone this is easy; this app is for the other 99% of us. Instead it borrows the Android **shell** user's privileges the same way [Shizuku](https://shizuku.rikka.app/) does — but self-contained, with no second app to install:

1. **One-time pairing** — you turn on Wireless debugging and type a 6-digit code **into a notification** (a deliberate trick: the pairing dialog dies the instant you leave it, and the notification shade doesn't count as leaving). After this, your key is stored and you never pair again.
2. **Arming** — the app launches a tiny background helper (a "daemon") running as the shell user. It survives on its own and talks to the app over a local, token-authenticated loopback connection.
3. **Toggling** — the helper flips your saved hotspot via Android's tethering framework. This part works even with Wi-Fi and Wireless debugging **off** — perfect for when you're out driving.

The only recurring chore: after a **reboot**, flip Wireless debugging on for a few seconds so the app can re-launch its helper (it re-arms automatically — no re-pairing). The app nudges you with a notification and a one-tap shortcut. Between reboots, leave it off and forget it exists.

## Setup

1. Configure your phone's hotspot normally (SSID + password) in Android Settings, and pair your Tesla to it once.
2. Install the app (build it yourself for now — see below).
3. Open it, follow the on-screen steps to turn on **Wireless debugging** and **Pair device with pairing code** — type the code into the Auto-Hotspot **notification**, keeping the pairing dialog open.
4. It arms itself and says **"Ready."** Turn Wireless debugging back off.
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
