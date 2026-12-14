# On-demand debugging — Design

**Date:** 2026-11-28
**Status:** Approved by the owner 2026-11-28. On the open-port fallback the owner answered a bare "yes"; treated conservatively — if the loopback-only listener fails, check back with the owner before building the fallback.

## Intent

The app feels like more work than it saves. Its background helper (the
shell-UID daemon that flips the hotspot) is dead most of the time, and
bringing it back is a manual chore that ends in re-pairing. The owner went
back to switching the hotspot on by hand.

The helper can only stay alive while USB debugging is on, and the owner
does not accept USB debugging being left on. So this change removes the
long-lived helper altogether: the app turns USB debugging on for the two or
three seconds a hotspot switch takes, and off again.

## Evidence (Pixel 7a, Android 17, measured 2026-11-28)

What is wrong today:

- **Every recent trip failed.** The activity log for Nov 17–28 shows 40
  Bluetooth connects and 40 "Hotspot on failed — Wireless debugging is
  off". The helper was last launched successfully on Sep 24.
- **Why the helper dies.** It runs inside adbd's cgroup. Android stops adbd
  when USB debugging and Wireless debugging are both off, and the helper is
  killed in the same instant. Wireless debugging switches itself off when
  the phone leaves Wi-Fi. The shell user is denied write access to the
  cgroup files, so the helper cannot be detached.
- **Pairing expired.** `adb_allowed_connection_time` is 7 days; a key that
  does not connect for a week is forgotten, and the app then reports "Needs
  pairing".

What a throwaway test app proved (branch `spike/usb-blip`, not for merge):

- **The app can switch USB debugging.** With `WRITE_SECURE_SETTINGS`
  granted over adb, it wrote `adb_enabled` 0 and 1 and adbd stopped and
  started accordingly.
- **The whole loop works from USB debugging off.** USB debugging on →
  connect to `127.0.0.1:5555` → launch helper → hotspot on → USB debugging
  off took 2.1 s. The same loop for hotspot off took 3.5 s. Most of that is
  the helper's cold start.
- **The hotspot stays on** after USB debugging goes off and the helper dies.
- **No Wi-Fi needed.** The switch-off run happened with the phone's Wi-Fi
  client down (the hotspot had taken the radio).
- **TCP mode survives USB debugging off/on.** After `tcpip:5555`, adbd
  listens on 5555 every time it starts, until `adb usb` or (not tested, but
  standard for `service.*` properties) a reboot.
- **The app can set TCP mode itself.** With Wireless debugging on, the app
  connected over TLS in 0.2 s and its `tcpip:5555` request left the port
  open.
- **Wireless debugging can be flipped silently** on a network Android
  already trusts (shown from the shell; no dialog, no adbd restart).
  Android's source shows the write is reverted, with a confirmation dialog,
  when Wi-Fi is not connected or the access point is not trusted.
- **Android 17 hides two settings from apps.** The app reads `adb_enabled`
  and `development_settings_enabled` as 0 when they are 1. It reads
  `adb_wifi_enabled` correctly.
- **A key accepted through the "Allow USB debugging?" dialog** also works
  for the Wireless debugging (TLS) connection.
- **The adb library sometimes throws "Stream closed"** when reading the
  output of a command that exits quickly.

Not yet shown: the app (rather than the shell) writing `adb_wifi_enabled`;
the loop running from a background broadcast with the phone locked or
dozing (the test ran from a visible screen); the state after a real reboot.

## Goals

- USB debugging is off except for the seconds of a hotspot switch or a
  set-up step, and is never left on by the app.
- A car connect anywhere, with or without Wi-Fi, switches the hotspot on
  without the owner touching the phone.
- After a reboot the app sets itself up again on a known Wi-Fi network with
  no action from the owner.
- Pairing does not lapse in normal use.
- When the app cannot act, it says exactly why and recovers by itself.

## Non-goals

- Working after a reboot before the phone has been on a known Wi-Fi network
  (falls back to the existing one-tap notification).
- Changes to triggers, the off-delay, or how the helper talks to Android's
  tethering service.
- Root, Shizuku, or a foreground service.

## Anti-goals

- USB debugging or Wireless debugging left on after the app is done,
  including after a crash mid-switch.
- Turning off USB debugging that the owner switched on for their own use.
- System dialogs appearing on networks where set-up has never succeeded.
- Changing Android's authorisation expiry for other computers.

## Approaches

| | Idea | Outcome |
|---|---|---|
| A | Keep the helper alive by leaving USB debugging on | Rejected by the owner. |
| B | Self-revive the long-lived helper over Wireless debugging | Not enough alone: the helper still dies on leaving Wi-Fi. Its revive routine is reused below for set-up after a reboot. |
| C | A permanently open debugging port | Rejected: weaker security. |
| D | Accessibility service taps the Hotspot tile | Not pursued: unknown whether it works on a locked phone; fragile across OS updates. |
| E | **USB debugging on only for the seconds of each switch** | **Chosen by the owner**, proven by the test above. |

## Design

### 1. The switch ("blip")

Every hotspot action runs inside one short privileged session:

1. Note whether adbd is already reachable on `127.0.0.1:5555`. If it is,
   someone else has debugging on: use it and leave it alone afterwards.
2. Otherwise record "session in progress", then write `adb_enabled=1`.
3. Connect to `127.0.0.1:5555`, launch the helper as today, and send it
   the commands for this action over its existing loopback socket (for a
   car connect: status, then on if it is off).
4. Disconnect and, if step 2 ran, write `adb_enabled=0` and clear the
   record. This happens in every outcome.

Only one session runs at a time. Because the app cannot read `adb_enabled`,
step 1's port check is how it tells its own debugging from the owner's.

If the app starts and finds a "session in progress" record with no session
running, it writes `adb_enabled=0` first. That covers a crash between
steps 2 and 4.

The helper, its token and its socket protocol stay as they are; it now
simply lives for one session. A one-shot helper that skips the socket would
be faster, but is not part of this change.

### 2. Being ready ("primed")

A session needs three things in place:

- the app holds `WRITE_SECURE_SETTINGS`;
- the app's key is authorised;
- adbd has been put in TCP mode on port 5555 since the last boot.

The app remembers the boot count (`Settings.Global.BOOT_COUNT`) at which it
last set TCP mode; it is primed when that matches the current one. If a
session finds the port does not open, it marks itself unprimed.

**Scope of the open port.** TCP mode applies whenever adbd runs, not only
during the app's sessions. With plain `tcpip:5555`, the key-protected port
is therefore also open on every network interface for as long as the owner
has USB or Wireless debugging on for their own use, until the next reboot.

The preferred form is a loopback-only listener
(`service.adb.listen_addrs=tcp:localhost:5555`, set from the shell during
set-up), which would close that exposure and the per-session one too. It is
**unverified** that the shell user may set this on Android 17, so it is the
first check on the phone. If it does not work, the fallback is plain
`tcpip:5555` with the exposure above stated in the README, **pending the
owner's decision** that this is acceptable.

### 3. Set-up

Set-up is the only step that needs Wireless debugging and therefore Wi-Fi.

- **First time:** the existing pairing-code flow. Once paired, and while
  Wireless debugging is still on, the app runs
  `pm grant <applicationId> android.permission.WRITE_SECURE_SETTINGS` over
  adb, requests `tcpip:5555`, then switches Wireless debugging off itself.
- **After a reboot:** the app switches Wireless debugging on, connects,
  requests `tcpip:5555`, and puts Wireless debugging back as it found it.

Set-up after a reboot runs as background work that waits for an unmetered
network, enqueued at boot and re-checked about every 30 minutes, and also
whenever the owner opens the app. Unattended, it only runs on a known
network.

### 4. Known networks and refusals

A network is *known* when set-up has succeeded on it before. The app
identifies it by a fingerprint of what `ConnectivityManager` exposes
without location permission (gateway, prefix, DNS servers). This is the
designer's call, preferred over asking for location permission.

Android's own trust is per access point (BSSID), which the app cannot
read. A home with two bands or a mesh has several access points behind one
fingerprint, and each needs approving once. When the Wireless debugging
switch bounces back off, Android has raised its confirmation dialog:

- Set-up waits about a minute for the owner to answer. If Wireless
  debugging comes on, it carries on.
- If not, it records a pending refusal for that fingerprint and backs off
  with growing gaps (next check, a couple of hours, a day). The back-off
  resets on success and whenever the owner opens the app.
- If a later check finds Wireless debugging on, the app unprimed and a
  pending refusal recorded, the owner answered late: the app finishes
  set-up and switches Wireless debugging off.

With the owner present (app open), set-up may be attempted on any network.

### 5. Keeping the pairing

Every session refreshes the key's last-used time. If no session has run for
three days, the periodic check runs a connect-only session (well under a
second). The expiry setting itself is not changed. The pairing can still
lapse if the phone reboots and then stays away from known Wi-Fi for a week;
the app then asks for pairing as it does today.

### 6. When the app cannot act

- **Unprimed, trigger fires:** notification that the phone restarted and
  the app will be ready again on known Wi-Fi, with the manual hotspot
  switch as the tap target.
- **Pairing lost or permission missing:** notification and status card ask
  for pairing.
- **Session failed for another reason:** logged with the reason; the
  existing retry for a failed switch-off stays.

The post-reboot "tap to re-enable" notification is removed.

### 7. What the owner sees

- Status card: Ready / Setting up after restart… / Waiting for known Wi-Fi
  (will fix itself) / Pair needed.
- Activity log: each session with its duration and result, each set-up
  attempt and outcome. A reboot is logged only for a real boot (Android
  re-delivers the boot broadcast when the app leaves the force-stopped
  state).
- README: replace the "recurring chore" and "arming" sections with this
  model, state that USB debugging is switched on for a few seconds per
  switch and that a debugging port is open on the phone during those
  seconds, update the tested Android version.

### 8. What goes away

The expectation that the helper is running between events, and with it the
re-arm-and-retry wrapper around hotspot calls and the "Needs Wireless
debugging" state in day-to-day use.

### 9. Migration

Install the new build and pair once (the current pairing has expired).

## Changes made during implementation

These refine the design above; where they differ, this section wins.

- **Helper token is per launch.** A fresh token is generated immediately
  before each helper launch, so a token read by anything pretending to be
  adbd on `127.0.0.1:5555` is worthless. A helper that still answers with
  the current token is reused rather than relaunched.
- **The helper exits at the end of each session.** It gained an
  authenticated `EXIT` command; session clean-up sends it first. This
  changes the helper module, which section 1 said would stay as it was.
- **A stale "session in progress" record means the session owns the
  switch**, whatever the port check says, so a crash mid-session cannot
  leave USB debugging on for the next session to inherit.
- **Deadlines.** adb calls are blocking and cannot be interrupted, so the
  adb work of a session (30 s) and of set-up (120 s, plus 15 s rollback and
  5 s disconnect) runs detached and is abandoned at its deadline; clean-up
  runs regardless.
- **The listener fails closed.** Set-up reads the loopback-only property
  back and sends nothing unless it matches. After the restart it requires
  that port 5555 is refused on every non-loopback address of the phone;
  anything else counts as exposed. On exposure, or on any failure after TCP
  mode was requested, it drops TCP mode again (`usb:`) before switching
  Wireless debugging off, and it never removes the loopback restriction.
  A one-way gate ensures an abandoned set-up cannot request TCP mode later.
- **Ownership is kept on failure.** A failed or skipped session never
  clears "the app owns the hotspot"; only a successful switch-on sets it.
  A second trigger while one is already active opens no session at all.
- **Late dialog answer with the app open.** The decision uses the stored
  refusal before clearing it, so Wireless debugging is still switched off.
- **Pairing hands set-up to background work**, which updates the pairing
  notification with the result, because set-up can outlast the pairing
  broadcast window.
- **Log text is fixed wording**; failure detail from the adb library is
  never written to the activity log.

## Verification

Pure logic is unit-tested on the JVM, as elsewhere in the project: the
session decision (found on / found off / crash recovery), primed-state
tracking, the set-up decision table, fingerprinting and back-off, key
keep-fresh timing, real-boot detection.

On the phone, in this order:

0. Loopback-only listener: set `service.adb.listen_addrs` from the shell,
   restart adbd, and confirm the port answers on `127.0.0.1` and not on the
   Wi-Fi address. The result decides which form set-up uses.
1. The app writes `adb_wifi_enabled` and set-up completes with no shell
   involvement after pairing.
2. A session runs from the Bluetooth broadcast with the phone locked and
   idle for a while, on mobile data only.
3. USB debugging is off before and after; switched on by hand beforehand,
   it is still on afterwards.
4. Kill the app mid-session → USB debugging is off after the next start.
5. Reboot on home Wi-Fi → Ready with no interaction; Wireless debugging
   ends off.
6. Reboot away from known Wi-Fi → no dialog; the trigger notification
   explains; Ready after returning home.
7. A real drive: connect turns the hotspot on, the off-delay turns it off.

## Risks

- A future Android may block on-device adb connections or tighten who may
  write these settings; either would break the app's whole mechanism.
- Unless the loopback-only listener works, a key-protected debugging port
  is open on all of the phone's network interfaces during each session, and
  for as long as the owner has debugging on for their own use.
- A compliance tool that samples the USB debugging setting could catch it
  on during a session.
- Another app on the phone can listen on the app's loopback ports while
  adbd or the helper is down. It cannot gain control of the hotspot that
  way (tokens are per launch), but it can stop a switch from working.
- The known-network fingerprint is not a security boundary. Another network
  can hand out the same gateway, prefix and DNS servers. It only decides
  whether the app tries unattended; what protects the phone is Android's own
  per-access-point trust for Wireless debugging and the adb key check. A
  lookalike network that also clones a trusted access point could cause
  Wireless debugging to be on for the seconds of a set-up attempt, still
  behind the key check.

## Left to the builder

Class and file names, exact intervals and time budgets, the fingerprint
recipe, wording, how the session abstraction replaces the current
`Hotspot` interface, and how to tolerate the adb library's "Stream closed"
on short commands.

## Verification 0 result

Run on the Pixel 7a (Android 17) on 2026-11-29, over USB adb.

**The loopback-only listener is not available.** The shell user may not set
the property:

```
$ adb shell setprop service.adb.listen_addrs tcp:localhost:5555
Failed to set property 'service.adb.listen_addrs' to 'tcp:localhost:5555'.   (rc=1)
libc: Unable to set property "service.adb.listen_addrs": PROP_ERROR_PERMISSION_DENIED (0x18)
avc: denied { set } for property=service.adb.listen_addrs scontext=u:r:shell:s0
     tcontext=u:object_r:system_prop:s0 tclass=property_service
```

The variant `tcp:127.0.0.1:5555` is denied the same way. With the property
unset, `adb tcpip 5555` puts adbd in plain TCP mode: port 5555 answered on
`127.0.0.1`, on `::1`, on the phone's Wi-Fi address from the phone, and on
the Wi-Fi address from another computer on the network.

Consequence for the code as built: `enableListener()` reads the property
back, sees it was not applied, sends nothing, and set-up reports failure.
The app as built can therefore never become ready on this phone. That is
the fail-closed behaviour the design asks for. Whether to use plain
`tcpip:5555` instead is the owner's decision (section 2, "Scope of the open
port"); nothing has been built for it.

Clean-up: `adb usb` returned adbd to USB mode; port 5555 refused on loopback
and on Wi-Fi afterwards; `service.adb.tcp.port` reads 0.

## Owner decision on the listener (2026-11-29)

After the result above, the owner chose plain TCP mode ("option 1") over a
different mechanism or a Wi-Fi-only app, with these consequences stated and
accepted:

- adbd listens on port 5555 on all of the phone's network interfaces
  whenever it runs: for the seconds of each hotspot switch, and for as long
  as the owner has USB or Wireless debugging on themselves, until the next
  reboot.
- The adb key check is the protection: only keys authorised on the phone
  are accepted.
- The owner should avoid leaving debugging on while connected to networks
  they do not control.

This supersedes "Scope of the open port" in section 2 and the "listener
fails closed" entry under "Changes made during implementation": set-up no
longer sets or reads back a listen property and no longer checks for
exposure, because the port is expected to be reachable. The one-way request
gate, the loopback port check and the rollback on failure remain.

## Changes after the final review

A whole-branch review ran once every task was built. These came out of it
and out of the first day of real use; they refine the sections above.

- **Wireless debugging has a crash record too.** Before the app switches
  Wireless debugging on, and when a pairing succeeds, it records that it
  owes a switch-off. Every later run honours the record, including after
  process death. A record younger than 90 seconds is left to the set-up that
  is about to run; the recovery job ignores that grace period. If the app
  cannot switch it off (no permission yet), the owner is told once, and the
  notice is withdrawn when the debt clears.
- **Recovery has a deadline.** A background job is scheduled two minutes
  out before either debugging switch is turned on, and cancelled after
  clean-up, so a killed process does not leave debugging on until the next
  periodic check. It is best-effort: Android may defer it on an idle phone,
  and a force-stop cancels it.
- **A trigger waits at most 8 seconds for the lock**, then reports that the
  app was busy, instead of waiting behind a long set-up inside a broadcast
  window.
- **Trigger events are handled one at a time**, so two triggers close
  together cannot overwrite each other's record of who owns the hotspot.
- **A lost pairing is shown as such.** A session that finds its key
  rejected records it; the status card then asks for pairing instead of
  saying Ready, and unattended checks stop switching Wireless debugging on
  for a key that only a new pairing can replace.
- **A failing set-up backs off** (next check, two hours, a day) and logs an
  outcome only when it changes.
- **A missed debugging port un-primes only on the second miss in a row.**
- **The helper is warmed up before it accepts requests**, and the app
  verifies a switch it got no reply for by asking for the hotspot's state
  before calling it a failure. The first switch after an overnight idle had
  been reported as failed although the hotspot came on, which left it on
  with nothing to switch it off.
- **The log names the cause of a failed switch in fixed words**; the
  helper's own text is no longer written to it.

## Verification results

Pixel 7a, Android 17. Automated: 244 unit tests pass at `7154d48`.

| # | Check | Result |
|---|---|---|
| 0 | Loopback-only listener | **Not possible** on Android 17; plain TCP mode chosen by the owner (see above) |
| 1 | Pairing, then set-up with no shell involvement | **Pass.** Set-up finished one second after pairing; the app granted itself the permission and switched Wireless debugging off |
| 2 | Session from the Bluetooth trigger, phone locked, no Wi-Fi | **Pass** in a day of real use: three switch-ons in 2.0–2.9 s, three switch-offs in 1.7–2.6 s |
| 3 | USB debugging off before and after a session | **Pass.** It was off for the whole day between sessions; nothing was left in progress or owed. The "switched on by hand beforehand, still on afterwards" half has not been run |
| 4 | App killed mid-session | **Not run** |
| 5 | Reboot on home Wi-Fi | **Pass, with one gap.** Set-up finished four seconds after the first unlock and exactly one restart was logged. Wireless debugging was on by the owner's hand when the result was read, so the unattended on-and-off cycle is not yet shown |
| 6 | Reboot away from known Wi-Fi | **Not run** |
| 7 | Real drive: on at connect, off after the delay | **Pass**, five switches out of six. The sixth is the overnight-idle case below |
| – | Helper `EXIT` | **Pass.** With the token it replies and exits; without it, it refuses and keeps running |
| – | First switch after an overnight idle | **Failed once** on the build before `2860d20`; fixed in `2860d20` and `7154d48`. Not yet re-observed after a real overnight idle |
| – | Late "Allow" on Android's network dialog | **Not run** |
| 4 | App killed mid-session (simulated) | **Pass.** With USB debugging on and a "session in progress" record planted, the app switched USB debugging off within four seconds of starting and cleared the record. A kill during a real session, and the two-minute backstop job, were not exercised |
| 6 | Reboot away from known Wi-Fi (Wi-Fi off) | **Pass on what was exercised.** The app logged that it was waiting and attempted nothing; when Wi-Fi returned it set itself up in six seconds. No car connect happened while it waited, so the trigger notification was not seen |
| – | Wireless-charger trigger (simulated battery state) | **Pass.** Hotspot on two seconds after charging started; removal noticed at the next three-minute check; run twice with the same result |
| – | Exact off-timer | **Pass.** A three-minute delay fired after 3 min 00 s and 2 min 59 s |
| – | Backup exclusion | **Pass.** The installed package no longer carries the allow-backup flag |
| – | Two triggers within a few seconds | **Not run** on the phone (covered by unit tests); the second trigger type does not fire at all, see Known issues |
| – | A week of daily use (build `7154d48`) | **One outage.** Normal on the days the log covers, except 16 hours from a late-evening off-timer to the next afternoon in which three car connects did not switch the hotspot on and the hotspot could not be switched off. Cause and fix: "Background network restrictions" below. The first switch after an overnight idle worked (2.6 s) on the one morning the log shows |
| – | Loopback reachable from the background with the exemption | **Pass** in forced deep idle, unplugged, as the app's uid |
| – | A working week with the fixed build (`5029aa3`, exemption in place) | **Pass.** 12 car connects over five days: 12 switch-ons (2.9–5.4 s), 12 switch-offs, no failures of any kind, no blocked or missed-port lines. The first switch of every morning worked. The off-timer fired 3.0–5.3 minutes after a three-minute delay, once 7.4 |
| 5b | Reboot on home Wi-Fi, unattended cycle | **Pass.** After a reboot the app logged the restart, started set-up one second later and finished in six seconds; Wireless debugging, which Android resets to off at boot, was off again afterwards |

Also observed on the phone: the paired key is accepted on the plain TCP
port with no dialog; the warmed-up helper answers its first request 1.3
seconds after launch.

## Background network restrictions (found 2026-12-06)

A week of real use ended in a 16-hour outage with no reboot. The cause was
measured on the phone, connecting as the app's uid:

| Situation | `127.0.0.1:5555` reachable by the app |
|---|---|
| App in the background, phone awake and charging, no exemption | No (`APP_STANDBY`, `APP_BACKGROUND`) |
| App in the background, phone idle | No (`DOZE` as well) |
| Within about ten seconds of a Bluetooth connect broadcast | Yes (Android's temporary allowlist) |
| App on the battery-optimisation allowlist, forced deep idle, unplugged | Yes |

Android's App Standby and Doze restrictions apply to loopback (the
background restriction on its own, `APP_BACKGROUND`, was measured not to). The app
reaches adb and its helper over loopback, so everything it does from a
background job — the off-timer, the periodic set-up check, crash recovery —
was blocked whenever the app had been idle, while car-triggered switches
worked only because of the Bluetooth exemption. The app read a blocked
connect as "the debugging port did not open", un-primed itself after two of
them, and its background set-up attempts were then blocked the same way
until the next car connect. Earlier unexplained failures fit the same
cause: the off-timer failing at its socket timeout in the July log, and a
slow first switch outlasting the ten-second exemption.

What changed:

- **The app puts itself on the battery-optimisation allowlist**
  (`dumpsys deviceidle whitelist +<package>`, run over adb) during set-up
  and again at every helper launch. The status card warns, with a button
  that opens Android's own request, if the exemption is missing.
- **A blocked connect is named as such** ("blocked by battery
  optimisation") and never counts towards un-priming. The app tells
  "blocked" from "closed" with a self-test: it connects to a listener of its
  own on `127.0.0.1`. Measured on the phone, a blocked connect times out, a
  closed port refuses at once, and the self-connect is blocked exactly when
  the connect to adb is.
- **A blocked session writes nothing.** When blocked, the app cannot see
  whether the debugging port is open, so it can no longer tell its own
  debugging from the owner's. It therefore stops before switching anything,
  unless a crashed session left a record that it owes a switch-off.
- **The off-timer retry backs off** (off-delay, ten minutes, thirty
  minutes), logs once per cause instead of on every retry, and runs as soon
  as set-up recovers.

This is a requirement of the design that the original did not know about:
without the exemption only the first ten seconds after a Bluetooth event
are usable.

## Edge-case changes (2026-12-13)

Made on a separate branch after the main change was merged.

- **Nothing the app stores is backed up or transferred.** `allowBackup` was
  unset, so the adb key could have been carried by Android's cloud backup or
  a phone-to-phone transfer. All app data is now excluded from both, on
  every supported Android version.
- **The off-timer is an exact alarm** instead of a WorkManager delayed job.
  Measured on the phone: a three-minute delay fired after exactly three
  minutes, where the job had taken 3.0 to 7.4 minutes. A real boot clears
  the trigger state, because alarms do not survive one and the hotspot
  cannot be on after one. A safety net at app start and on the periodic
  check re-schedules the timer if the app owns an idle hotspot and no alarm
  is pending.
- **The wireless-charger trigger works.** The manifest receiver for power
  events never fired (Android has not delivered them to manifest receivers
  since API 26). A WorkManager job constrained on "charging" now wakes the
  app when charging starts; it reads the battery state, fires the trigger
  if the source is wireless, and re-checks every three minutes only while
  on a wireless charger, so that removal is noticed. On a cable it
  re-checks every ten minutes. There is still no foreground service. The
  read, the decision and the hotspot action happen under one hold of the
  trigger lock.

## Known issues

- **The wireless-charger trigger notices removal late.** It polls every
  three minutes while on the charger, so the off-delay starts up to three
  minutes after the phone is lifted off. Verified with a simulated battery
  state only; how promptly Android's charging constraint wakes the app on a
  real pad, in particular at 100 % charge, is not yet known.
- **Off-timer retries can still run late in deep idle.** The timer itself
  is now exact, but Android limits how often an app's alarms may fire while
  the phone is in deep idle, which can delay a retry after a failed
  switch-off.
- **A hotspot the app cannot identify may be treated as its own.** If the
  helper cannot report the hotspot's state at all and a start is confirmed
  only by seeing the hotspot on afterwards, the app takes ownership and
  will switch it off after the car disconnects, even if the owner had
  switched it on by hand.
- **Android 17 shows a "16 KB page size" compatibility dialog** for the
  debuggable build, because some bundled native libraries are not aligned
  for it. It does not affect behaviour on this phone.
- **Deferred from review**, none of which can leave debugging on: no
  back-off for a failing set-up while Wireless debugging is already on;
  set-up holds the lock through its sixty-second dialog wait; the key
  keep-fresh session launches the helper rather than only connecting; a
  helper whose warm-up hangs cannot be stopped over its socket.
