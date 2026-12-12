# On-Demand Debugging Implementation Plan

> **Status (2026-11-30): executed.** Tasks 1–7 are done and Task 8 is partly done. Several instructions below were overruled during execution — notably the loopback-only listener (denied by Android 17), the fail-closed exposure check that followed from it, "the helper is unchanged", `ownedByApp = false` on a failed session, and the order of steps in set-up. The design doc is the accurate record: see its sections "Changes made during implementation", "Verification 0 result", "Owner decision on the listener", "Changes after the final review" and "Verification results". Read this plan as history, not as a description of the code.

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace the long-lived shell helper with short privileged sessions that switch USB debugging on for the seconds of a hotspot switch and off again, and make the app set itself up again after a reboot.

**Architecture:** Pure decision logic lives in `core/` and is JVM-tested. `PrivilegedSession` wraps every hotspot action (USB debugging on → adb to `127.0.0.1:5555` → launch the existing helper → act → USB debugging off). `SetupCoordinator` does the one step that needs Wireless debugging (grant permission, put adbd in TCP mode) at first pairing and after each reboot. WorkManager drives set-up and key keep-fresh; triggers call sessions directly.

**Tech Stack:** Kotlin, Jetpack Compose, DataStore Preferences, WorkManager, libadb-android 3.1.1, JUnit4 + kotlinx-coroutines-test. Helper (`daemon/`) is unchanged.

**Spec:** `docs/superpowers/specs/2026-11-28-on-demand-debugging-design.md` — read it first; the Evidence section lists what is already proven on the phone.

**Reference:** the throwaway test that proved the loop is in `git stash` (`git stash show -p stash@{0}`, file `spike/SpikeActivity.kt`). Read it for the working call sequence; do not apply the stash.

**Branch:** `feat/on-demand-debugging` from `main`. First commit adds the spec and this plan.

## Global Constraints

- USB debugging and Wireless debugging are never left on by the app, in any outcome, including an exception, a cancelled coroutine, or a crash.
- The app never turns off debugging it did not turn on, except crash recovery (stale "session in progress" record) and the unprimed case in Task 3.
- The app cannot read `adb_enabled` or `development_settings_enabled` (Android 17 returns 0). Never branch on them. `adb_wifi_enabled` reads correctly.
- Android's `adb_allowed_connection_time` is never written.
- adb TCP port: `5555`. Helper port stays `47837` (`DaemonLauncher.PORT`).
- Unattended set-up only on a known network. With the owner present (app open, or just paired) any network.
- Key keep-fresh threshold: 3 days. Periodic check: 30 minutes. Refusal back-off: next check, then 2 hours, then 24 hours.
- No new dependencies. No location permission. minSdk 30 unchanged.
- **Stop condition:** if Task 1 shows the loopback-only listener does not work, stop and ask the owner before continuing. Do not build the plain `tcpip:5555` fallback on your own.
- Tasks 1 and 8 need the owner's phone attached with USB debugging on. Tell the owner, and switch USB debugging off again when the task ends.
- Unit tests: `./gradlew :app:testDebugUnitTest`. Build: `./gradlew :app:assembleDebug`.

## Review Focus

1. **Session body throws or is cancelled** (broadcast window ends, worker stopped) → USB debugging is still switched off and the in-progress record cleared. Pinned in Task 3.
2. **Two triggers back to back** (Bluetooth connect and wireless charger within a second) → the second session must not mistake the first one's still-closing adbd for the owner's debugging. Pinned in Task 3 (wait for the port to close before releasing the lock).
3. **Reboot since set-up** → a trigger writes no settings at all and reports "not primed". Pinned in Task 3.
4. **Owner answers Android's network dialog late**, after set-up gave up → next check finishes set-up and switches Wireless debugging off. Pinned in Tasks 2 and 4.
5. **Network with no usable fingerprint** (no IPv4 gateway) → treated as unknown, never attempted unattended. Pinned in Task 2.

---

### Task 1: On-phone check — loopback-only adb listener

No product code. Decides which listener recipe Task 4 uses.

**Needs:** phone on USB, USB debugging on, on home Wi-Fi. Serial is whatever `adb devices` shows; use `adb -s <serial>` throughout because Wireless debugging adds a second entry.

- [ ] **Step 1: Record the baseline**

Run: `adb shell 'getprop service.adb.listen_addrs; getprop service.adb.tcp.port; ip -4 -br addr show wlan0'`
Expected: empty, `0` or empty, and the phone's Wi-Fi address (call it `PHONE_IP`).

- [ ] **Step 2: Try the loopback-only listener**

Run: `adb shell 'setprop service.adb.listen_addrs tcp:localhost:5555; echo rc=$?; getprop service.adb.listen_addrs'`
Then restart adbd so it re-reads the property: `adb tcpip 5555`, wait for the device to return.
Run on the phone: `adb shell 'nc -z -w 2 127.0.0.1 5555 && echo loop=open || echo loop=closed'`
Run on the computer: `nc -z -w 2 PHONE_IP 5555 && echo wifi=open || echo wifi=closed`

Pass = `rc=0`, property reads back, `loop=open`, `wifi=closed`.

- [ ] **Step 3: If Step 2 did not pass, try one variant, then stop**

Variant: `tcp:127.0.0.1:5555` in place of `tcp:localhost:5555`, same checks. If neither passes: clean up (Step 5) and **stop — report to the owner** (Global Constraints).

- [ ] **Step 4: Confirm it survives USB debugging off/on**

Ask the owner to switch USB debugging off and on in Developer options, then repeat the two `nc` checks. Pass = same result as Step 2.

- [ ] **Step 5: Clean up and record**

Run: `adb shell 'setprop service.adb.listen_addrs ""'; adb usb`, then ask the owner to switch USB debugging off.
Append a section `## Verification 0 result` to the spec with: the exact property value that passed, the exact restart request used, and the `nc` outputs. Task 4 copies its commands from that section.

- [ ] **Step 6: Commit**

```bash
git switch -c feat/on-demand-debugging
git add docs/superpowers/specs/2026-11-28-on-demand-debugging-design.md docs/superpowers/plans/2026-11-28-on-demand-debugging.md
git commit -m "docs: on-demand debugging design, plan and listener check result"
```

---

### Task 2: Pure policies

**Files:**
- Create: `app/src/main/java/com/stieneee/autohotspot/core/PrivilegeState.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/core/ReadinessPolicy.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/core/SetupPolicy.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/core/ReadinessPolicyTest.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/core/SetupPolicyTest.kt`

**Interfaces — Produces** (no Android imports in any of these):

```kotlin
data class Refusal(val fingerprint: String, val count: Int, val lastAtMs: Long)

data class PrivilegeState(
    val primedBootCount: Int? = null,
    val knownNetworks: Set<String> = emptySet(),
    val refusal: Refusal? = null,
    val sessionInProgress: Boolean = false,
    val lastSessionAtMs: Long? = null,
    val lastSeenBootCount: Int? = null,
)

object ReadinessPolicy {
    const val KEY_REFRESH_AFTER_MS = 3L * 24 * 60 * 60 * 1000
    fun isPrimed(state: PrivilegeState, bootCount: Int): Boolean
    fun isRealBoot(state: PrivilegeState, bootCount: Int): Boolean
    fun keyNeedsRefresh(state: PrivilegeState, nowMs: Long): Boolean
    fun fingerprint(gateway: String?, prefixLength: Int?, dnsServers: List<String>): String?
}

data class SetupInputs(
    val primed: Boolean, val hasPermission: Boolean, val wirelessDebuggingOn: Boolean,
    val onWifi: Boolean, val fingerprint: String?, val knownNetworks: Set<String>,
    val refusal: Refusal?, val ownerPresent: Boolean, val nowMs: Long,
)

sealed interface SetupDecision {
    data object AlreadyPrimed : SetupDecision
    data object NeedsPairing : SetupDecision
    data object WaitForKnownWifi : SetupDecision
    data object BackingOff : SetupDecision
    data class Attempt(val switchWirelessOn: Boolean, val switchWirelessOffAfter: Boolean) : SetupDecision
}

object SetupPolicy {
    fun decide(i: SetupInputs): SetupDecision
    fun backoffMs(refusalCount: Int): Long
    fun afterRefusal(previous: Refusal?, fingerprint: String, nowMs: Long): Refusal
}
```

`SetupPolicy.decide` rules, first match wins:

1. `primed` → `AlreadyPrimed`
2. `wirelessDebuggingOn` → `Attempt(switchWirelessOn = false, switchWirelessOffAfter = refusal?.fingerprint == fingerprint && fingerprint != null)` (someone already turned it on; a pending refusal for this network means that someone answered our dialog late)
3. `!hasPermission` → `NeedsPairing`
4. `!onWifi || fingerprint == null` → `WaitForKnownWifi`
5. `ownerPresent` → `Attempt(true, true)`
6. `fingerprint !in knownNetworks` → `WaitForKnownWifi`
7. refusal for this fingerprint and `nowMs < refusal.lastAtMs + backoffMs(refusal.count)` → `BackingOff`
8. otherwise `Attempt(true, true)`

- [ ] **Step 1: Write the failing tests**

`ReadinessPolicyTest`:

```kotlin
@Test fun primedOnlyWhenBootCountMatches() {
    assertTrue(ReadinessPolicy.isPrimed(PrivilegeState(primedBootCount = 7), 7))
    assertFalse(ReadinessPolicy.isPrimed(PrivilegeState(primedBootCount = 7), 8))
    assertFalse(ReadinessPolicy.isPrimed(PrivilegeState(), 7))
}
@Test fun realBootOnlyWhenBootCountChanged() {
    assertTrue(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = null), 3))
    assertTrue(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = 2), 3))
    assertFalse(ReadinessPolicy.isRealBoot(PrivilegeState(lastSeenBootCount = 3), 3)) // re-delivered broadcast
}
@Test fun keyRefreshAfterThreeDays() {
    val day = 24L * 60 * 60 * 1000
    assertFalse(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = null), 10 * day))
    assertFalse(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = 0), 3 * day - 1))
    assertTrue(ReadinessPolicy.keyNeedsRefresh(PrivilegeState(lastSessionAtMs = 0), 3 * day))
}
@Test fun fingerprintIsStableOrderIndependentAndNullWithoutGateway() {
    val a = ReadinessPolicy.fingerprint("192.168.0.1", 24, listOf("1.1.1.1", "8.8.8.8"))
    assertEquals(a, ReadinessPolicy.fingerprint("192.168.0.1", 24, listOf("8.8.8.8", "1.1.1.1")))
    assertNotEquals(a, ReadinessPolicy.fingerprint("192.168.1.1", 24, listOf("1.1.1.1", "8.8.8.8")))
    assertNull(ReadinessPolicy.fingerprint(null, 24, listOf("1.1.1.1")))
    assertEquals(64, a!!.length) // SHA-256 hex; never the raw addresses
}
```

`SetupPolicyTest` — one test per rule above plus these, using a `base` input (`primed=false, hasPermission=true, wirelessDebuggingOn=false, onWifi=true, fingerprint="home", knownNetworks=setOf("home"), refusal=null, ownerPresent=false, nowMs=0`) and `copy`:

```kotlin
@Test fun unattendedOnKnownNetworkAttempts() =
    assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base))
@Test fun unattendedOnUnknownNetworkWaits() =
    assertEquals(SetupDecision.WaitForKnownWifi, SetupPolicy.decide(base.copy(fingerprint = "cafe")))
@Test fun ownerPresentAttemptsOnUnknownNetwork() =
    assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(fingerprint = "cafe", ownerPresent = true)))
@Test fun noFingerprintNeverAttemptsUnattended() =
    assertEquals(SetupDecision.WaitForKnownWifi, SetupPolicy.decide(base.copy(fingerprint = null)))
@Test fun noPermissionAndWirelessOffNeedsPairing() =
    assertEquals(SetupDecision.NeedsPairing, SetupPolicy.decide(base.copy(hasPermission = false)))
@Test fun wirelessAlreadyOnAttemptsWithoutSwitchingAndLeavesItOn() =
    assertEquals(SetupDecision.Attempt(false, false), SetupPolicy.decide(base.copy(wirelessDebuggingOn = true, hasPermission = false)))
@Test fun lateDialogApprovalFinishesAndSwitchesWirelessOff() =
    assertEquals(SetupDecision.Attempt(false, true),
        SetupPolicy.decide(base.copy(wirelessDebuggingOn = true, refusal = Refusal("home", 2, 0))))
@Test fun backoffGrowsNextCheckThenTwoHoursThenADay() {
    assertEquals(0L, SetupPolicy.backoffMs(1))
    assertEquals(2L * 60 * 60 * 1000, SetupPolicy.backoffMs(2))
    assertEquals(24L * 60 * 60 * 1000, SetupPolicy.backoffMs(3))
    assertEquals(24L * 60 * 60 * 1000, SetupPolicy.backoffMs(9))
}
@Test fun backingOffUntilGapElapsesThenAttempts() {
    val r = Refusal("home", 2, lastAtMs = 1_000)
    val gap = SetupPolicy.backoffMs(2)
    assertEquals(SetupDecision.BackingOff, SetupPolicy.decide(base.copy(refusal = r, nowMs = 1_000 + gap - 1)))
    assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(refusal = r, nowMs = 1_000 + gap)))
}
@Test fun refusalOnAnotherNetworkDoesNotBlockThisOne() =
    assertEquals(SetupDecision.Attempt(true, true), SetupPolicy.decide(base.copy(refusal = Refusal("cafe", 3, 0))))
@Test fun afterRefusalCountsPerFingerprint() {
    assertEquals(Refusal("home", 1, 5), SetupPolicy.afterRefusal(null, "home", 5))
    assertEquals(Refusal("home", 3, 9), SetupPolicy.afterRefusal(Refusal("home", 2, 5), "home", 9))
    assertEquals(Refusal("home", 1, 9), SetupPolicy.afterRefusal(Refusal("cafe", 4, 5), "home", 9))
}
@Test fun primedShortCircuitsEverything() =
    assertEquals(SetupDecision.AlreadyPrimed, SetupPolicy.decide(base.copy(primed = true, hasPermission = false, onWifi = false)))
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*ReadinessPolicyTest" --tests "*SetupPolicyTest"`
Expected: compilation failure, unresolved references.

- [ ] **Step 3: Implement the three files** to the signatures and rules above. `fingerprint` = lowercase hex SHA-256 of `"$gateway/$prefixLength|" + dnsServers.sorted().joinToString(",")`; null when `gateway` is null.

- [ ] **Step 4: Run to verify they pass** (same command). Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/core/PrivilegeState.kt app/src/main/java/com/stieneee/autohotspot/core/ReadinessPolicy.kt app/src/main/java/com/stieneee/autohotspot/core/SetupPolicy.kt app/src/test/java/com/stieneee/autohotspot/core/ReadinessPolicyTest.kt app/src/test/java/com/stieneee/autohotspot/core/SetupPolicyTest.kt
git commit -m "feat: readiness and set-up decision policies"
```

---

### Task 3: Privileged session

**Files:**
- Modify: `app/src/main/AndroidManifest.xml` (add `xmlns:tools`, `<uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS" tools:ignore="ProtectedPermissions" />`, `<uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />`)
- Create: `app/src/main/java/com/stieneee/autohotspot/data/PrivilegeStateRepository.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/DebugSwitches.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/LocalAdb.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/PrivilegedSession.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/privilege/PrivilegedSessionTest.kt`

**Interfaces — Consumes:** `PrivilegeState`, `ReadinessPolicy` (Task 2); existing `Hotspot`, `HotspotDaemonClient`, `DaemonLauncher.arm(host, port)`, `AutoHotspotAdbManager`.

**Interfaces — Produces:**

```kotlin
// data/PrivilegeStateRepository.kt
interface PrivilegeStateStore {
    suspend fun current(): PrivilegeState
    suspend fun update(transform: (PrivilegeState) -> PrivilegeState)
}
class DataStorePrivilegeStateStore(context: Context) : PrivilegeStateStore   // preferencesDataStore("privilege_state")

// privilege/DebugSwitches.kt
interface DebugSwitches {
    fun hasPermission(): Boolean                    // checkSelfPermission(WRITE_SECURE_SETTINGS)
    fun setUsbDebugging(on: Boolean): Boolean       // Settings.Global "adb_enabled"; false if the write threw
    fun setWirelessDebugging(on: Boolean): Boolean  // Settings.Global "adb_wifi_enabled"
    fun wirelessDebuggingOn(): Boolean
    fun bootCount(): Int                            // Settings.Global.BOOT_COUNT
}
class SystemDebugSwitches(context: Context) : DebugSwitches

// privilege/LocalAdb.kt
sealed interface LaunchResult {
    data object Ok : LaunchResult
    data object Unauthorised : LaunchResult
    data class Failed(val msg: String) : LaunchResult
}
interface LocalAdb {
    suspend fun portOpen(): Boolean                                   // 127.0.0.1:5555, 300 ms connect
    suspend fun awaitPort(open: Boolean, budgetMs: Long): Boolean     // poll every 100 ms
    suspend fun connectAndLaunchHelper(): LaunchResult
    suspend fun disconnect()
    companion object { const val ADB_PORT = 5555 }
}
class LibadbLocalAdb(context: Context) : LocalAdb

// privilege/PrivilegedSession.kt
sealed interface SessionResult<out T> {
    data class Done<T>(val value: T) : SessionResult<T>
    data object NotPrimed : SessionResult<Nothing>
    data object NeedsPairing : SessionResult<Nothing>
    data class Failed(val msg: String) : SessionResult<Nothing>
}
interface HotspotSessions {   // not a `fun interface`: its method is generic
    suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T>
}
object PrivilegeLock { val mutex = Mutex() }   // shared by sessions and set-up (Task 4)

class PrivilegedSession(
    private val switches: DebugSwitches,
    private val adb: LocalAdb,
    private val store: PrivilegeStateStore,
    private val hotspot: Hotspot,
    private val now: () -> Long = System::currentTimeMillis,
) : HotspotSessions {
    override suspend fun <T> run(block: suspend (Hotspot) -> T): SessionResult<T>
    /** Crash recovery. Returns true when it had to switch USB debugging off. */
    suspend fun recoverIfInterrupted(): Boolean
    companion object {
        const val PORT_UP_BUDGET_MS = 3_000L
        const val PORT_DOWN_BUDGET_MS = 2_000L
        fun create(context: Context): PrivilegedSession
    }
}
```

`run`, all under `PrivilegeLock.mutex`:

1. `!switches.hasPermission()` → `NeedsPairing`. Not primed for `switches.bootCount()` → `NotPrimed`. Neither writes anything.
2. `owned = !adb.portOpen()`. If owned: persist `sessionInProgress = true` **before** `setUsbDebugging(true)`.
3. If owned and the port is not open within `PORT_UP_BUDGET_MS`: persist `primedBootCount = null`, result `NotPrimed`.
4. `connectAndLaunchHelper()`: `Unauthorised` → `NeedsPairing`; `Failed` → `Failed`.
5. Run `block(hotspot)`; persist `lastSessionAtMs = now()`; result `Done`. An exception from `block` becomes `Failed(message)`; `CancellationException` is rethrown after cleanup.
6. Cleanup in `finally` under `NonCancellable`, for every path from step 2 on: `adb.disconnect()`; if owned: `setUsbDebugging(false)`, `adb.awaitPort(open = false, PORT_DOWN_BUDGET_MS)`, persist `sessionInProgress = false`.

`recoverIfInterrupted`, under the same lock: if `sessionInProgress` → `setUsbDebugging(false)`, clear it, return true.

`LibadbLocalAdb.connectAndLaunchHelper`: on the shared `AutoHotspotAdbManager` — `disconnect()` (ignore errors), `setThrowOnUnauthorised(true)`, `setTimeout(5, SECONDS)`, `connect("127.0.0.1", 5555)`; `AdbPairingRequiredException` / `AdbAuthenticationFailedException` → `Unauthorised`; then `DaemonLauncher(context).arm("127.0.0.1", 5555)`. `create` wires `SystemDebugSwitches`, `LibadbLocalAdb`, `DataStorePrivilegeStateStore`, `HotspotDaemonClient`.

- [ ] **Step 1: Write the failing tests**

`PrivilegedSessionTest` with in-file fakes: `FakeSwitches` (records `usbWrites: MutableList<Boolean>`, settable `permission`, `boot`), `FakeAdb` (settable `open`, `opensAfterEnable`, `launch: LaunchResult`, records `disconnects`; `awaitPort(false, …)` records the call and sets `open = false`), `FakeStore` (in-memory `PrivilegeState`, records each state written), `FakeHotspot`. `primed = PrivilegeState(primedBootCount = 1)` with `boot = 1`.

```kotlin
@Test fun foundOffTurnsOnThenOffAndReturnsValue() = runTest {
    val r = session().run { 42 }
    assertEquals(SessionResult.Done(42), r)
    assertEquals(listOf(true, false), switches.usbWrites)
    assertFalse(store.state.sessionInProgress)
    assertEquals(NOW, store.state.lastSessionAtMs)
}
@Test fun inProgressRecordIsWrittenBeforeUsbDebuggingGoesOn() = runTest {
    switches.onUsbWrite = { on -> if (on) assertTrue(store.state.sessionInProgress) }
    session().run { }
}
@Test fun foundOnUsesItAndNeverWritesUsbDebugging() = runTest {
    adb.open = true
    assertEquals(SessionResult.Done(1), session().run { 1 })
    assertTrue(switches.usbWrites.isEmpty())
    assertTrue(store.history.none { it.sessionInProgress })
}
@Test fun blockThrowingStillSwitchesOff() = runTest {
    val r = session().run<Int> { error("boom") }
    assertTrue(r is SessionResult.Failed)
    assertEquals(listOf(true, false), switches.usbWrites)
    assertFalse(store.state.sessionInProgress)
}
@Test fun cancellationStillSwitchesOff() = runTest {
    val job = launch { session().run { awaitCancellation() } }
    runCurrent(); job.cancelAndJoin()
    assertEquals(listOf(true, false), switches.usbWrites)
    assertFalse(store.state.sessionInProgress)
}
@Test fun waitsForPortToCloseBeforeReleasingTheLock() = runTest {
    session().run { }
    assertEquals(listOf(false to PrivilegedSession.PORT_DOWN_BUDGET_MS), adb.awaitClosedCalls)
    // a second session right after must own the switch again, not treat adbd as the owner's
    session().run { }
    assertEquals(listOf(true, false, true, false), switches.usbWrites)
}
@Test fun notPrimedAfterRebootWritesNothing() = runTest {
    switches.boot = 2
    assertEquals(SessionResult.NotPrimed, session().run { 1 })
    assertTrue(switches.usbWrites.isEmpty()); assertTrue(store.history.isEmpty())
}
@Test fun portNeverOpeningUnprimesAndSwitchesOff() = runTest {
    adb.opensAfterEnable = false
    assertEquals(SessionResult.NotPrimed, session().run { 1 })
    assertNull(store.state.primedBootCount)
    assertEquals(listOf(true, false), switches.usbWrites)
}
@Test fun unauthorisedKeyNeedsPairingStaysPrimedAndSwitchesOff() = runTest {
    adb.launch = LaunchResult.Unauthorised
    assertEquals(SessionResult.NeedsPairing, session().run { 1 })
    assertEquals(1, store.state.primedBootCount)
    assertEquals(listOf(true, false), switches.usbWrites)
}
@Test fun missingPermissionNeedsPairingWithoutWrites() = runTest {
    switches.permission = false
    assertEquals(SessionResult.NeedsPairing, session().run { 1 })
    assertTrue(switches.usbWrites.isEmpty())
}
@Test fun recoverSwitchesOffOnlyWhenRecordIsStale() = runTest {
    assertFalse(session().recoverIfInterrupted()); assertTrue(switches.usbWrites.isEmpty())
    store.state = primed.copy(sessionInProgress = true)
    assertTrue(session().recoverIfInterrupted())
    assertEquals(listOf(false), switches.usbWrites); assertFalse(store.state.sessionInProgress)
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*PrivilegedSessionTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement** the manifest change and the four files to the interfaces and numbered behaviour above.

- [ ] **Step 4: Run to verify they pass**, then `./gradlew :app:assembleDebug`. Expected: PASS, BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/AndroidManifest.xml app/src/main/java/com/stieneee/autohotspot/data/PrivilegeStateRepository.kt app/src/main/java/com/stieneee/autohotspot/privilege/DebugSwitches.kt app/src/main/java/com/stieneee/autohotspot/privilege/LocalAdb.kt app/src/main/java/com/stieneee/autohotspot/privilege/PrivilegedSession.kt app/src/test/java/com/stieneee/autohotspot/privilege/PrivilegedSessionTest.kt
git commit -m "feat: privileged session that switches USB debugging on only while acting"
```

---

### Task 4: Set-up coordinator

**Files:**
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/NetworkProbe.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/SetupAdb.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/privilege/SetupCoordinator.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/privilege/SetupCoordinatorTest.kt`

**Interfaces — Consumes:** `SetupPolicy`, `ReadinessPolicy`, `PrivilegeState` (Task 2); `DebugSwitches`, `LocalAdb`, `PrivilegeStateStore`, `PrivilegeLock` (Task 3); existing `AdbManager.autoConnect`, `AdbManager.autoShell`, `AdbManager.PAIRING_REQUIRED`.

**Interfaces — Produces:**

```kotlin
// NetworkProbe.kt
interface NetworkProbe { fun onWifi(): Boolean; fun fingerprint(): String? }
class SystemNetworkProbe(context: Context) : NetworkProbe
// active network has TRANSPORT_WIFI; fingerprint from its LinkProperties: default-route gateway
// (IPv4), the IPv4 link address prefix length, dnsServers -> ReadinessPolicy.fingerprint

// SetupAdb.kt
sealed interface TlsResult {
    data object Ok : TlsResult
    data object PairingRequired : TlsResult
    data class Unreachable(val msg: String) : TlsResult
}
interface SetupAdb {
    suspend fun connectTls(timeoutMs: Long): TlsResult   // AdbManager.autoConnect; PAIRING_REQUIRED sentinel -> PairingRequired
    suspend fun grantPermission(): Boolean               // shell: pm grant <context.packageName> android.permission.WRITE_SECURE_SETTINGS
    suspend fun enableListener(): Boolean                // the exact commands from the spec's "Verification 0 result"
    suspend fun disconnect()
}
class LibadbSetupAdb(context: Context) : SetupAdb

// SetupCoordinator.kt
sealed interface SetupOutcome {
    data object Ready : SetupOutcome
    data object NeedsPairing : SetupOutcome
    data object WaitingForKnownWifi : SetupOutcome   // also returned for BackingOff
    data object Refused : SetupOutcome
    data class Failed(val msg: String) : SetupOutcome
}
class SetupCoordinator(
    private val switches: DebugSwitches,
    private val probe: NetworkProbe,
    private val adb: SetupAdb,
    private val localAdb: LocalAdb,
    private val store: PrivilegeStateStore,
    private val log: (String) -> Unit = {},
    private val now: () -> Long = System::currentTimeMillis,
) {
    suspend fun ensureReady(ownerPresent: Boolean, afterPairing: Boolean = false): SetupOutcome
    companion object {
        const val HOLD_CHECK_MS = 1_500L        // how long after the write to check it held
        const val DIALOG_WAIT_MS = 60_000L      // wait for the owner to answer Android's dialog
        const val TLS_TIMEOUT_MS = 15_000L
        const val LISTENER_BUDGET_MS = 5_000L
        fun create(context: Context): SetupCoordinator   // log -> ActivityLog.log(context, ActivityEventType.ARM, it)
    }
}
```

`ensureReady`, under `PrivilegeLock.mutex`:

1. If `ownerPresent`, clear `refusal` in the store.
2. Build `SetupInputs` and `decide`. `AlreadyPrimed` → `Ready`; `NeedsPairing` → `NeedsPairing`; `WaitForKnownWifi`/`BackingOff` → `WaitingForKnownWifi`.
3. `Attempt`: if `switchWirelessOn`, write Wireless debugging on, `delay(HOLD_CHECK_MS)`. If it reads off, poll it every second for up to `DIALOG_WAIT_MS`; still off → store `SetupPolicy.afterRefusal(...)`, return `Refused`.
4. `connectTls(TLS_TIMEOUT_MS)`: `PairingRequired` → `NeedsPairing`; `Unreachable` → `Failed`.
5. If `!switches.hasPermission()`: `grantPermission()`; still not held → `Failed("permission not granted")`.
6. `enableListener()`, then `localAdb.awaitPort(open = true, LISTENER_BUDGET_MS)`; not open → `Failed("listener did not open")`.
7. Success: store `primedBootCount = bootCount()`, add the fingerprint (if non-null) to `knownNetworks`, `refusal = null`, `lastSessionAtMs = now()`; return `Ready`.
8. `finally` under `NonCancellable`, for every path from step 3 on: `adb.disconnect()`; if `switchWirelessOffAfter || afterPairing` → write Wireless debugging off.

Log one line per attempt and outcome (wording is yours; one line each, no network details).

- [ ] **Step 1: Write the failing tests**

`SetupCoordinatorTest` with fakes (`FakeSwitches` extended with `wirelessWrites`, `wireless`, `wirelessHolds`, `wirelessComesOnAfterMs`; `FakeProbe`; `FakeSetupAdb` with `tls`, `grantWorks`, `listenerWorks`, call counters; `FakeAdb`, `FakeStore` from Task 3 — move the shared fakes to `app/src/test/java/com/stieneee/autohotspot/privilege/Fakes.kt`). Default: permission held, on Wi-Fi `"home"`, `knownNetworks = {"home"}`, boot 4, not primed.

```kotlin
@Test fun unattendedKnownNetworkPrimesAndRestoresWirelessOff() = runTest {
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = false))
    assertEquals(listOf(true, false), switches.wirelessWrites)
    assertEquals(4, store.state.primedBootCount)
    assertEquals(NOW, store.state.lastSessionAtMs)
}
@Test fun unknownNetworkUnattendedTouchesNothing() = runTest {
    probe.fp = "cafe"
    assertEquals(SetupOutcome.WaitingForKnownWifi, coordinator().ensureReady(false))
    assertTrue(switches.wirelessWrites.isEmpty()); assertEquals(0, adb.tlsCalls)
}
@Test fun ownerPresentLearnsANewNetwork() = runTest {
    probe.fp = "cafe"
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(true))
    assertTrue("cafe" in store.state.knownNetworks)
}
@Test fun bounceWithNoAnswerRecordsRefusal() = runTest {
    switches.wirelessHolds = false
    assertEquals(SetupOutcome.Refused, coordinator().ensureReady(false))
    assertEquals(Refusal("home", 1, NOW), store.state.refusal)
    assertEquals(0, adb.tlsCalls)
}
@Test fun bounceThenOwnerAllowsWithinAMinuteCarriesOn() = runTest {
    switches.wirelessHolds = false; switches.wirelessComesOnAfterMs = 20_000
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
    assertNull(store.state.refusal)
    assertEquals(false, switches.wirelessWrites.last())
}
@Test fun lateApprovalFinishesAndSwitchesWirelessOff() = runTest {
    switches.wireless = true; store.state = store.state.copy(refusal = Refusal("home", 1, 0))
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
    assertEquals(listOf(false), switches.wirelessWrites)
}
@Test fun wirelessFoundOnByOwnerIsLeftOn() = runTest {
    switches.wireless = true
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
    assertTrue(switches.wirelessWrites.isEmpty())
}
@Test fun afterPairingGrantsPermissionAndSwitchesWirelessOff() = runTest {
    switches.permission = false; switches.wireless = true; adb.grantSetsPermissionOn = switches
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(ownerPresent = true, afterPairing = true))
    assertEquals(1, adb.grantCalls)
    assertEquals(listOf(false), switches.wirelessWrites)
}
@Test fun lostPairingReportsNeedsPairingAndRestoresWireless() = runTest {
    adb.tls = TlsResult.PairingRequired
    assertEquals(SetupOutcome.NeedsPairing, coordinator().ensureReady(false))
    assertEquals(listOf(true, false), switches.wirelessWrites)
    assertNull(store.state.primedBootCount)
}
@Test fun listenerNotOpeningFailsAndRestoresWireless() = runTest {
    localAdb.opensAfterEnable = false
    assertTrue(coordinator().ensureReady(false) is SetupOutcome.Failed)
    assertEquals(listOf(true, false), switches.wirelessWrites)
}
@Test fun ownerPresentClearsBackoff() = runTest {
    store.state = store.state.copy(refusal = Refusal("home", 3, NOW))
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(true))
}
@Test fun alreadyPrimedDoesNothing() = runTest {
    store.state = store.state.copy(primedBootCount = 4)
    assertEquals(SetupOutcome.Ready, coordinator().ensureReady(false))
    assertTrue(switches.wirelessWrites.isEmpty()); assertEquals(0, adb.tlsCalls)
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*SetupCoordinatorTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement** the three files. `LibadbSetupAdb.enableListener` uses exactly the property value and restart request recorded in the spec's `## Verification 0 result`; the restart request ends the adb stream ("Stream closed") by design — treat that as success and let step 6's port check be the judge.

- [ ] **Step 4: Run to verify they pass**; then the whole suite `./gradlew :app:testDebugUnitTest`. Expected: PASS.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/privilege/NetworkProbe.kt app/src/main/java/com/stieneee/autohotspot/privilege/SetupAdb.kt app/src/main/java/com/stieneee/autohotspot/privilege/SetupCoordinator.kt app/src/test/java/com/stieneee/autohotspot/privilege/
git commit -m "feat: set-up coordinator for first pairing and after reboot"
```

---

### Task 5: Triggers use sessions

**Files:**
- Create: `app/src/main/java/com/stieneee/autohotspot/trigger/TriggerFlow.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/trigger/TriggerDispatcher.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/privilege/FallbackPrompt.kt`, `NotificationFallback.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/trigger/BluetoothTriggerReceiver.kt`, `ChargerTriggerReceiver.kt`, `OffTimerWorker.kt`
- Delete: `app/src/main/java/com/stieneee/autohotspot/privilege/SelfHeal.kt`, `app/src/test/java/com/stieneee/autohotspot/privilege/SelfHealTest.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/privilege/FallbackPromptTest.kt` (rewrite), `app/src/test/java/com/stieneee/autohotspot/trigger/TriggerFlowTest.kt` (new)

**Interfaces — Consumes:** `HotspotSessions`, `SessionResult`, `PrivilegedSession.create` (Task 3); existing `StateMachine`.

**Interfaces — Produces:**

```kotlin
// FallbackPrompt.kt — WIRELESS_DEBUGGING is replaced by RESTARTED; forArmState is removed
enum class FallbackPrompt(val title: String, val text: String) {
    ENABLE_HOTSPOT("Tap to enable hotspot", "Auto-Hotspot could not toggle automatically"),
    RESTARTED("Auto-Hotspot is waiting for home Wi-Fi",
        "Your phone restarted. Auto-Hotspot will be ready again on your home Wi-Fi. Tap to switch the hotspot on yourself for now."),
    PAIRING("Re-pair Auto-Hotspot", "Auto-Hotspot needs pairing again before the hotspot can be switched");
    companion object { fun forResult(r: SessionResult<*>): FallbackPrompt? }   // Done -> null
}

// trigger/TriggerFlow.kt (new, pure — no Android imports)
data class OnOutcome(val state: AutoHotspotState, val actions: List<HotspotAction>, val session: SessionResult<HotspotResult?>?)
object TriggerFlow {
    /** Decide and act for one trigger event. Opens a session only when the event is activating. */
    suspend fun onEvent(
        state: AutoHotspotState, event: TriggerEvent, offDelayMinutes: Int,
        cfg: SoftApConfig, sessions: HotspotSessions,
    ): OnOutcome
    /** Returns the state to persist and whether the off must be retried. */
    suspend fun onOffTimer(state: AutoHotspotState, sessions: HotspotSessions): Pair<AutoHotspotState, Boolean>
}

// TriggerDispatcher
class TriggerDispatcher(context: Context, repo: SettingsRepository, sessions: HotspotSessions)
```

`TriggerFlow.onEvent`: for an activating event, one session whose block reads `status()`, calls `StateMachine.reduce` with it, and calls `on(cfg)` only if `TurnOn` is among the actions. `ownedByApp` is true only when `on` returned `HotspotResult.Ok`. If the session did not reach `Done`, fall back to `reduce(..., HotspotState.UNKNOWN, ...)` for the trigger set and timer actions, with `ownedByApp = false`. A clearing event opens no session. `onOffTimer` keeps today's rule: on any failure keep `ownedByApp = true` and ask for a retry.

`TriggerDispatcher` keeps the logging, timer scheduling and persistence it has now and delegates the decisions to `TriggerFlow`. On a non-`Done` session it logs the reason, posts `FallbackPrompt.forResult`, and on `NotPrimed` also calls `SetupScheduler.runSoon(context)` (Task 6 — add the call there). Log each session's duration and result in the HOTSPOT entry. `NotificationFallback.postEnablePrompt(context, prompt: FallbackPrompt)`; `RESTARTED` and `ENABLE_HOTSPOT` open tether settings, `PAIRING` opens `MainActivity`.

- [ ] **Step 1: Write the failing tests**

`FallbackPromptTest`:

```kotlin
@Test fun mapsEachFailureToItsPrompt() {
    assertNull(FallbackPrompt.forResult(SessionResult.Done(Unit)))
    assertEquals(FallbackPrompt.RESTARTED, FallbackPrompt.forResult(SessionResult.NotPrimed))
    assertEquals(FallbackPrompt.PAIRING, FallbackPrompt.forResult(SessionResult.NeedsPairing))
    assertEquals(FallbackPrompt.ENABLE_HOTSPOT, FallbackPrompt.forResult(SessionResult.Failed("x")))
}
```

`TriggerFlowTest` with a `FakeSessions(result)` that either runs the block against a `FakeHotspot(status, onResult, offResult)` and counts sessions, or returns a fixed failure:

```kotlin
@Test fun connectTurnsOnInOneSessionAndOwns() = runTest {
    val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions)
    assertEquals(1, sessions.count); assertEquals(listOf("status", "on"), hotspot.calls)
    assertTrue(out.state.ownedByApp); assertEquals(setOf(TriggerSource.BLUETOOTH), out.state.activeTriggers)
}
@Test fun hotspotAlreadyOnIsNotTakenOver() = runTest {
    hotspot.status = HotspotState.ON
    val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions)
    assertEquals(listOf("status"), hotspot.calls); assertFalse(out.state.ownedByApp)
}
@Test fun notPrimedStillRecordsTheTriggerAndDoesNotOwn() = runTest {
    val out = TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, FakeSessions(SessionResult.NotPrimed))
    assertEquals(setOf(TriggerSource.BLUETOOTH), out.state.activeTriggers)
    assertFalse(out.state.ownedByApp); assertEquals(SessionResult.NotPrimed, out.session)
}
@Test fun onErrorDoesNotOwn() = runTest {
    hotspot.onResult = HotspotResult.Error("nope")
    assertFalse(TriggerFlow.onEvent(AutoHotspotState(), bt(true), 5, cfg, sessions).state.ownedByApp)
}
@Test fun disconnectOpensNoSessionAndStartsTimer() = runTest {
    val out = TriggerFlow.onEvent(AutoHotspotState(setOf(TriggerSource.BLUETOOTH), true), bt(false), 5, cfg, sessions)
    assertEquals(0, sessions.count); assertTrue(HotspotAction.StartOffTimer(5) in out.actions)
}
@Test fun offTimerSuccessClearsOwnership() = runTest {
    val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(emptySet(), true), sessions)
    assertFalse(s.ownedByApp); assertFalse(retry); assertEquals(listOf("off"), hotspot.calls)
}
@Test fun offTimerFailureKeepsOwnershipAndRetries() = runTest {
    val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(emptySet(), true), FakeSessions(SessionResult.NotPrimed))
    assertTrue(s.ownedByApp); assertTrue(retry)
}
@Test fun offTimerWithActiveTriggerDoesNothing() = runTest {
    val (s, retry) = TriggerFlow.onOffTimer(AutoHotspotState(setOf(TriggerSource.CHARGER), true), sessions)
    assertEquals(0, sessions.count); assertTrue(s.ownedByApp); assertFalse(retry)
}
```

- [ ] **Step 2: Run to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*FallbackPromptTest" --tests "*TriggerFlowTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement.** Receivers and `OffTimerWorker` pass `PrivilegedSession.create(applicationContext)`. Delete `SelfHeal.kt` and its test.

- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`. Expected: PASS, BUILD SUCCESSFUL (UI still references `ArmCoordinator`; it is untouched until Task 7).

- [ ] **Step 5: Commit**

```bash
git add -A app/src
git commit -m "feat: triggers switch the hotspot through privileged sessions"
```

---

### Task 6: Scheduling, boot and crash recovery

**Files:**
- Create: `app/src/main/java/com/stieneee/autohotspot/trigger/SetupWorker.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/trigger/SetupScheduler.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/trigger/BootReceiver.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/App.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/trigger/TriggerDispatcher.kt` (the `runSoon` call from Task 5)
- Test: `app/src/test/java/com/stieneee/autohotspot/trigger/SetupWorkTest.kt`

**Interfaces — Consumes:** `PrivilegedSession`, `SetupCoordinator`, `ReadinessPolicy`, `PrivilegeStateStore`, `DebugSwitches`.

**Interfaces — Produces:**

```kotlin
object SetupScheduler {
    fun schedulePeriodic(context: Context)   // unique "setup_periodic", 30 min, KEEP, no constraints
    fun runWhenOnWifi(context: Context)      // unique "setup_boot", one-time, NetworkType.UNMETERED, REPLACE
    fun runSoon(context: Context)            // unique "setup_soon", one-time, no constraints, KEEP
}
class SetupWorker(context: Context, params: WorkerParameters) : CoroutineWorker   // always Result.success()

// pure, in SetupWorker.kt or beside it
object SetupWork {
    /** One background check: crash recovery, then set-up, then key keep-fresh if due. */
    suspend fun run(
        recover: suspend () -> Boolean,
        ensureReady: suspend () -> SetupOutcome,
        keyNeedsRefresh: suspend () -> Boolean,
        refreshKey: suspend () -> Unit,
    )
}
```

`SetupWork.run`: `recover()` first, always; then `ensureReady()`; only if that is `Ready` and `keyNeedsRefresh()`, call `refreshKey()` (an empty `session.run { }`). `App.onCreate` calls `schedulePeriodic` and launches `PrivilegedSession.create(this).recoverIfInterrupted()` on an IO scope. `BootReceiver` (inside `goAsync`): if `ReadinessPolicy.isRealBoot(state, bootCount)` log SYSTEM "Device restarted — setting up again on known Wi-Fi" and store `lastSeenBootCount`; in every case call `runWhenOnWifi`. It posts no notification.

- [ ] **Step 1: Write the failing test**

```kotlin
@Test fun recoversThenSetsUpThenRefreshesWhenDue() = runTest {
    val calls = mutableListOf<String>()
    SetupWork.run({ calls += "recover"; false }, { calls += "setup"; SetupOutcome.Ready }, { true }, { calls += "refresh" })
    assertEquals(listOf("recover", "setup", "refresh"), calls)
}
@Test fun noRefreshWhenNotReadyOrNotDue() = runTest {
    var refreshed = 0
    SetupWork.run({ false }, { SetupOutcome.WaitingForKnownWifi }, { true }, { refreshed++ })
    SetupWork.run({ false }, { SetupOutcome.Ready }, { false }, { refreshed++ })
    assertEquals(0, refreshed)
}
@Test fun setUpFailureDoesNotThrow() = runTest {
    SetupWork.run({ true }, { SetupOutcome.Failed("x") }, { true }, { error("must not run") })
}
```

- [ ] **Step 2: Run to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "*SetupWorkTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement** the files above.

- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`. Expected: PASS, BUILD SUCCESSFUL.

- [ ] **Step 5: Commit**

```bash
git add -A app/src
git commit -m "feat: background set-up after reboot, key keep-fresh and crash recovery"
```

---

### Task 7: Pairing hand-off, status screen, removal of the old arm path

**Files:**
- Modify: `app/src/main/java/com/stieneee/autohotspot/trigger/PairingReplyReceiver.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/ui/StatusCopy.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/ui/MainViewModel.kt`, `MainScreen.kt`
- Modify: `app/src/main/java/com/stieneee/autohotspot/privilege/DaemonLauncher.kt` (remove `armAuto`)
- Delete: `privilege/ArmCoordinator.kt`, `privilege/ArmState.kt`, `app/src/test/java/com/stieneee/autohotspot/privilege/ArmStateClassifyTest.kt`
- Modify: `README.md`
- Test: `app/src/test/java/com/stieneee/autohotspot/ui/StatusCopyTest.kt`

**Interfaces — Consumes:** `SetupCoordinator.ensureReady`, `SetupOutcome`.

**Interfaces — Produces:**

```kotlin
// ui/StatusCopy.kt (pure)
data class StatusCopy(val title: String, val showTryNow: Boolean, val showPairing: Boolean)
fun statusCopy(outcome: SetupOutcome?, busy: Boolean): StatusCopy
```

| outcome | title | Try now | Pairing section |
|---|---|---|---|
| `null`, busy | `Setting up…` | no | no |
| `Ready` | `✓ Ready — hotspot control active` | no | no |
| `WaitingForKnownWifi`, `Refused` | `Waiting for known Wi-Fi — will fix itself` | yes | no |
| `NeedsPairing` | `Pair this device to continue` | no | yes |
| `Failed(msg)` | `Could not set up` (msg shown below) | yes | no |

`UiState.armState: ArmState?` becomes `setup: SetupOutcome?` plus `busy: Boolean`. `init`, `onResumed` and "Try now" call `ensureReady(ownerPresent = true)`. The "Open Wireless debugging settings" and "Re-arm" buttons are removed. `PairingReplyReceiver` replaces `ArmCoordinator(...).ensureArmed(...)` with `SetupCoordinator.create(appContext).ensureReady(ownerPresent = true, afterPairing = true)`; `Ready` → "Auto-Hotspot ready ✓", anything else → "Paired ✓. Open the app to finish setting up."

README: rewrite "How the sausage is made" steps 2–3 and the "only recurring chore" paragraph, and Setup step 4, to this model. It must state: USB debugging is switched on for a few seconds per hotspot switch and off again; Developer options stays enabled; after a reboot the app sets itself up on home Wi-Fi, with a one-time Android dialog per home access point; a reboot away from home falls back to the notification. Use the listener wording that matches the spec's `## Verification 0 result`. Update "Tested and working" to Android 17.

- [ ] **Step 1: Write the failing test** — `StatusCopyTest`, one assertion per table row comparing the whole `StatusCopy`.

- [ ] **Step 2: Run to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "*StatusCopyTest"`
Expected: compilation failure.

- [ ] **Step 3: Implement** the changes and deletions.

- [ ] **Step 4: Run** `./gradlew :app:testDebugUnitTest` and `./gradlew :app:assembleDebug`, then `grep -rn "ArmCoordinator\|ArmState\|attemptWithSelfHeal\|armAuto" app/src` . Expected: PASS, BUILD SUCCESSFUL, grep prints nothing.

- [ ] **Step 5: Commit**

```bash
git add -A app/src README.md
git commit -m "feat: pairing finishes set-up; status screen and README for on-demand debugging"
```

---

### Task 8: On-phone verification

**Needs:** the owner and the phone. Install with `adb install -r app/build/outputs/apk/debug/app-debug.apk`. Read results from the in-app Activity card, or `adb exec-out run-as dev.stiene.autohotspot cat files/datastore/activity_log.preferences_pb` while USB debugging is on. Record each result in a `## Verification results` section of the spec. A failed step is a finding to fix and re-run, not something to work around.

- [ ] **Step 1 (spec 1): Pair and set up.** Owner turns on Wireless debugging and pairs by the notification. Expected: status "Ready"; Wireless debugging ends off without the owner switching it; the log shows permission granted and set-up succeeded.
- [ ] **Step 2 (spec 3): Before/after state.** With USB debugging off, owner unplugs, toggles the car Bluetooth device (or runs a session via the trigger). Expected: hotspot on; Developer options shows USB debugging off afterwards. Then with USB debugging switched on by hand beforehand, repeat: it is still on afterwards.
- [ ] **Step 3 (spec 2): Locked and idle.** Phone unplugged, Wi-Fi off, locked for 15+ minutes; connect the car Bluetooth. Expected: hotspot comes on; log shows one session with its duration.
- [ ] **Step 4 (spec 4): Crash recovery.** Temporarily add a debug-only 20 s delay inside a session block, trigger it, `adb shell am force-stop dev.stiene.autohotspot` mid-delay (USB debugging is on at that moment), reopen the app. Expected: USB debugging off within a few seconds of opening. Remove the delay.
- [ ] **Step 5 (spec 5): Reboot at home.** Reboot, unlock, leave the phone alone on home Wi-Fi. Expected: "Ready" within a few minutes with no interaction, or after one Android dialog if the phone joined an access point not yet trusted; Wireless debugging ends off.
- [ ] **Step 6 (spec 6): Reboot away from known Wi-Fi.** Reboot with Wi-Fi off, connect the car Bluetooth. Expected: no dialog; the "waiting for home Wi-Fi" notification; "Ready" after rejoining home Wi-Fi.
- [ ] **Step 7 (spec 7): A real drive.** Expected: connect turns the hotspot on; the off-delay turns it off after leaving the car.
- [ ] **Step 8: Leave the phone as the owner wants it** (USB debugging off unless they say otherwise) and commit the recorded results.

```bash
git add docs/superpowers/specs/2026-11-28-on-demand-debugging-design.md
git commit -m "docs: on-phone verification results for on-demand debugging"
```
