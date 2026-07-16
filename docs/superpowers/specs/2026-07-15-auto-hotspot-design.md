# Auto-Hotspot — Design

**Date:** 2026-07-15
**Status:** Approved (design), pending spec review

## Summary

An Android app for a Google Pixel that automatically enables the Wi-Fi
hotspot (tethering) when a trigger becomes active and disables it, after a
grace delay, when all triggers clear.

Triggers:
- Connecting to a chosen car Bluetooth device.
- Placing the phone on a wireless charger.

The app grants itself the shell-level privileges needed to toggle tethering
silently, using the same mechanism as Shizuku (ADB-over-wireless-debugging),
but **without** depending on the Shizuku app. When those privileges are
temporarily unavailable (e.g. first drive after a reboot before the phone has
seen Wi-Fi), it falls back to a one-tap notification.

## Goals

- Fully automatic hotspot on/off in the common case.
- No second app to install (self-contained privilege bootstrap).
- Never disturb a hotspot the user turned on manually.
- No persistent battery-draining foreground service for the triggers.

## Non-goals

- Rooting the device.
- Supporting non-Pixel / pre-Android-11 devices in v1.
- Cloud, accounts, analytics, or any network use beyond localhost ADB.

## Platform / stack

- Language: Kotlin.
- UI: Jetpack Compose, single screen.
- minSdk: 30 (Android 11) — required for the wireless-debugging pairing API.
  targetSdk: current (36).
- ADB client: `dadb` (embeddable Kotlin ADB library) for pairing and for
  launching the daemon.
- Persistence: Jetpack DataStore (Preferences).
- No backend. No internet permission. ADB traffic is localhost only.

## Architecture

Four units, each independently understandable and testable.

### 1. Privilege layer (`privilege/`)

Responsible for obtaining shell privileges and exposing a simple
`Hotspot` interface: `on()`, `off()`, `status()`.

- **Pairing (one-time):** The user enables *Wireless debugging* in Developer
  Options, taps *Pair device with pairing code*, and enters the shown 6-digit
  code plus host:port into the app. `dadb` completes the TLS pairing and the
  app stores the resulting key material in app-private storage. This is the
  same trust step Shizuku uses.
- **Daemon launch:** Using the paired ADB connection to `localhost` (the
  device debugging itself over loopback), the app runs a shell command that
  starts a small privileged process via `app_process`/`app_process64`. That
  process runs under the shell UID (`uid 2000`), which holds the permissions
  required to control tethering. The daemon:
  - opens an **abstract local socket** with a fixed name,
  - on request, calls the framework tethering API
    (`TetheringManager.startTethering` / `stopTethering`, or the
    `ConnectivityManager` equivalent reachable from shell UID) to toggle the
    Wi-Fi hotspot and to report current state,
  - keeps running after the ADB connection closes, until the device reboots.
- **Client:** The app connects to the daemon's abstract socket to issue
  `on`/`off`/`status`. If the socket is absent (daemon not running), the app
  attempts a re-launch via ADB; if that also fails (no Wi-Fi for loopback
  pairing yet), it reports `UNAVAILABLE` so the caller can use the fallback.

Interface:
```
sealed interface HotspotResult { object Ok; object Unavailable; data class Error(msg) }
interface Hotspot {
    suspend fun on(): HotspotResult
    suspend fun off(): HotspotResult
    suspend fun status(): HotspotState   // On | Off | Unknown
}
```

### 2. Triggers (`triggers/`)

Manifest-registered `BroadcastReceiver`s — no long-lived service.

- **BluetoothTriggerReceiver:** listens for
  `BluetoothDevice.ACTION_ACL_CONNECTED` and `ACTION_ACL_DISCONNECTED`.
  Filters the device MAC against the user's selected car device set. Requires
  the `BLUETOOTH_CONNECT` runtime permission (requested in-app).
- **ChargerTriggerReceiver:** listens for `ACTION_POWER_CONNECTED` /
  `ACTION_POWER_DISCONNECTED`, then reads `BatteryManager` extras and only
  treats it as a trigger when `BATTERY_PLUGGED_WIRELESS` is set. Cable
  charging does not fire.

Each receiver translates the event into a `TriggerEvent(source, active)` and
hands it to the state machine. Because receivers are short-lived, any real
work (talking to the daemon, scheduling the off-timer) is dispatched to a
short-lived `WorkManager` job or `goAsync()` window.

### 3. State machine (`state/`)

Pure Kotlin, no Android dependencies — fully unit-testable.

- Holds a set of currently-active trigger sources (`{BLUETOOTH, CHARGER}`).
- Holds an **ownership flag**: whether the app was the one that turned the
  hotspot on.
- Transitions:
  - A source goes active → add to set. If the set was empty and hotspot is
    off, request `Hotspot.on()`; on success, set ownership = app. Cancel any
    pending off-timer.
  - A source goes inactive → remove from set. If the set is now empty and
    ownership = app, start the **off-timer** (default 5 min).
  - Off-timer fires → if the set is still empty and ownership = app, request
    `Hotspot.off()` and clear ownership.
  - If `status()` ever shows the hotspot was turned on by something other than
    the app while our set is empty, ownership stays "not app" and we never
    turn it off.
- Timer implemented with `WorkManager` (survives process death) keyed so it
  can be canceled/replaced. Active-set and ownership persisted in DataStore.

The delay is configurable; default 5 minutes.

### 4. UI (`ui/`)

Single Compose screen:
- **Privilege status** — Paired / daemon running / not paired, with a
  *Pair* / *Re-arm daemon* button and short inline instructions.
- **Bluetooth devices** — multi-select list of currently paired BT devices;
  chosen ones are the car triggers.
- **Wireless charger** — on/off toggle for that trigger.
- **Off delay** — slider/stepper, default 5 min.
- **Live status** — daemon reachable? hotspot currently on/off? which
  triggers active?

## Data flow

```
Car BT connects / phone on charger
        │  (system broadcast)
        ▼
BroadcastReceiver ──TriggerEvent──▶ StateMachine
                                        │ decides on/off
                                        ▼
                                   Hotspot (client)
                                        │ abstract socket
                                        ▼
                              Privileged daemon (shell uid)
                                        │ framework API
                                        ▼
                               Wi-Fi tethering on/off
```

## Error handling / fallback

- **Daemon unreachable** (post-reboot, no Wi-Fi yet for loopback re-pair):
  `Hotspot` returns `Unavailable`. The trigger path then posts a
  high-priority notification whose tap-action opens the tethering settings
  screen for a one-tap manual enable. The daemon auto-re-arms the next time
  the app has Wi-Fi, restoring full automation for subsequent trips.
- **Pairing lost / key rejected:** UI surfaces a "re-pair needed" state.
- **Permission denied** (Bluetooth): UI prompts to grant; charger trigger and
  manual use still work.
- All daemon calls are best-effort with timeouts; failures degrade to the
  notification fallback rather than crashing.

## Known limitation (accepted)

After a device reboot, full automation requires the app to have re-launched
the daemon, which needs Wi-Fi once (loopback ADB re-pair). In practice the
app re-arms while the user is home on Wi-Fi, so car/charger triggers work on
the next trip. The notification fallback covers the gap. Accepted by user.

## Testing

- **State machine:** JVM unit tests covering: single trigger on/off,
  overlapping triggers (set stays non-empty), off-timer cancel on
  re-activation, off-timer fire, manual-hotspot ownership (never auto-off),
  post-death state restore.
- **Trigger filtering:** unit tests for BT MAC matching and
  wireless-vs-cable charger discrimination (extras parsed via injected
  seam, not a live `Intent`).
- **Privilege/daemon layer:** manual verification against the physical Pixel
  over `adb` — pairing, daemon launch, socket toggle, survival across ADB
  disconnect, behavior after reboot.

## Milestones

1. Project scaffold, Compose shell, DataStore settings.
2. State machine + unit tests (no Android privilege yet; stub Hotspot).
3. Trigger receivers + filtering tests, wired to state machine.
4. Privilege layer: `dadb` pairing UI + daemon + abstract-socket client.
5. Integrate real Hotspot; notification fallback; end-to-end on device.
