# Auto-Hotspot Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** An Android app for a Google Pixel that automatically enables the Wi-Fi hotspot when a chosen car Bluetooth device connects or the phone is placed on a wireless charger, and disables it 5 minutes (configurable) after all such triggers clear — using self-granted ADB-shell privileges (Shizuku-style, no Shizuku app dependency), with a one-tap notification fallback.

**Architecture:** Four decoupled units. A **pure-Kotlin state machine** decides on/off from trigger events and owns the "did *we* turn it on" flag. **Manifest broadcast receivers** turn Bluetooth/charger system broadcasts into trigger events. A **privilege layer** (libadb-android for on-device wireless-debugging pairing) launches a small **shell-UID daemon** that listens on an abstract local socket and toggles the hotspot via `cmd wifi start-softap`/`stop-softap`; because the daemon survives ADB disconnect and is reached over a local socket, triggers work with Wi-Fi off. A **Compose UI** configures devices, delay, hotspot SSID/password, and shows live status.

**Tech Stack:** Kotlin, Jetpack Compose, DataStore (Preferences), WorkManager, `com.github.MuntashirAkon:libadb-android:3.1.1`, JUnit4 for JVM unit tests. minSdk 30, targetSdk 36.

## Global Constraints

- Language: **Kotlin**. Daemon entry point is **Java** (`DaemonMain.java`) so it runs cleanly under `app_process` with no Kotlin runtime on the classpath.
- **minSdk = 30** (Android 11 — required for wireless-debugging pairing). **targetSdk = 36**, **compileSdk = 36**.
- Permissions declared: `INTERNET` (localhost ADB TCP only), `BLUETOOTH_CONNECT`, `POST_NOTIFICATIONS`, `RECEIVE_BOOT_COMPLETED`, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_CONNECTED_DEVICE` (only for the short-lived arm/launch job). **No other network use.**
- No root. No dependency on the Shizuku app.
- The app must **never** turn off a hotspot it did not turn on (ownership flag).
- Off-timer default = **5 minutes**, user-configurable.
- Charger trigger fires **only** for wireless charging (`BatteryManager.BATTERY_PLUGGED_WIRELESS`), never cable.
- Pure logic (state machine, classifiers, command builder, settings reducer) lives in `:core` pure-Kotlin code with **zero Android imports**, so it is JVM-unit-testable without instrumentation.
- Package root: `com.stieneee.autohotspot`.
- TDD throughout: failing test first, minimal impl, commit per task.

---

## File Structure

```
app/
  build.gradle.kts
  src/main/AndroidManifest.xml
  src/main/java/com/stieneee/autohotspot/
    core/                         ← pure Kotlin, no Android imports (JVM-testable)
      TriggerSource.kt            ← enum BLUETOOTH, CHARGER
      TriggerEvent.kt             ← data class TriggerEvent(source, active)
      HotspotAction.kt            ← sealed: TurnOn, TurnOff, StartOffTimer, CancelOffTimer, None
      HotspotState.kt             ← enum On, Off, Unknown
      AutoHotspotState.kt         ← data class: activeTriggers, ownedByApp
      StateMachine.kt             ← pure reduce(state, event, hotspotState, delay) -> Decision
      TriggerClassifiers.kt       ← isWirelessCharge(...), matchesCarDevice(...)
      SoftApCommand.kt            ← builds `cmd wifi start-softap`/`stop-softap` arg lists
      Settings.kt                 ← AppSettings data class + pure SettingsReducer
    data/
      SettingsRepository.kt       ← interface + DataStore impl
    privilege/
      Hotspot.kt                  ← interface Hotspot { on/off/status } + HotspotResult
      AdbManager.kt               ← wraps libadb-android pair/connect/shell
      DaemonLauncher.kt           ← pushes dex + app_process launch over ADB
      HotspotDaemonClient.kt      ← LocalSocket client → daemon (implements Hotspot)
      NotificationFallback.kt     ← posts one-tap "open tethering settings" notification
    trigger/
      BluetoothTriggerReceiver.kt
      ChargerTriggerReceiver.kt
      TriggerDispatcher.kt        ← applies StateMachine decision; schedules WorkManager off-timer
      OffTimerWorker.kt           ← WorkManager worker that fires TurnOff
      ArmWorker.kt                ← short-lived FGS worker: (re)launch daemon over ADB
    ui/
      MainActivity.kt
      MainScreen.kt               ← Compose screen
      MainViewModel.kt
    App.kt                        ← Application; notification channel; DataStore singleton
  src/test/java/com/stieneee/autohotspot/core/    ← JVM unit tests
daemon/
  src/main/java/com/stieneee/autohotspot/daemon/DaemonMain.java  ← LocalServerSocket loop
  build.gradle.kts                ← builds a dex, copied into app assets
```

The `daemon` module compiles a single Java class to a dex embedded in `app/src/main/assets/hotspot-daemon.dex`. The app pushes it to `/data/local/tmp/` (readable by shell UID) and launches it with `app_process`.

---

## Task 1: Project scaffold builds and launches

**Files:**
- Create: `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties`, `app/build.gradle.kts`
- Create: `app/src/main/AndroidManifest.xml`
- Create: `app/src/main/java/com/stieneee/autohotspot/App.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/ui/MainActivity.kt`
- Create: `app/src/main/java/com/stieneee/autohotspot/ui/MainScreen.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: a launchable debug app; `App` class registered; Compose available.

- [ ] **Step 1: Create `settings.gradle.kts`**

```kotlin
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google(); mavenCentral()
        maven { url = uri("https://jitpack.io") } // libadb-android
    }
}
rootProject.name = "AutoHotspot"
include(":app", ":daemon")
```

- [ ] **Step 2: Create root `build.gradle.kts`**

```kotlin
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("com.android.library") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.0.20" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.0.20" apply false
}
```

- [ ] **Step 3: Create `gradle.properties`**

```properties
org.gradle.jvmargs=-Xmx2048m
android.useAndroidX=true
kotlin.code.style=official
```

- [ ] **Step 4: Create `app/build.gradle.kts`**

```kotlin
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}
android {
    namespace = "com.stieneee.autohotspot"
    compileSdk = 36
    defaultConfig {
        applicationId = "com.stieneee.autohotspot"
        minSdk = 30
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }
    buildFeatures { compose = true }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }
    buildTypes { release { isMinifyEnabled = false } }
}
dependencies {
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")
    implementation("androidx.datastore:datastore-preferences:1.1.1")
    implementation("androidx.work:work-runtime-ktx:2.9.1")
    implementation("com.github.MuntashirAkon:libadb-android:3.1.1")
    implementation("org.bouncycastle:bcpkix-jdk15to18:1.78.1") // cert gen for pairing
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.8.1")
}
```

- [ ] **Step 5: Create `AndroidManifest.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <uses-permission android:name="android.permission.INTERNET" />
    <uses-permission android:name="android.permission.BLUETOOTH_CONNECT" />
    <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
    <uses-permission android:name="android.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE" />

    <application
        android:name=".App"
        android:label="Auto-Hotspot"
        android:theme="@android:style/Theme.Material.Light.NoActionBar">
        <activity android:name=".ui.MainActivity" android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
```

- [ ] **Step 6: Create `App.kt`**

```kotlin
package com.stieneee.autohotspot

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        val mgr = getSystemService(NotificationManager::class.java)
        mgr.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "Auto-Hotspot", NotificationManager.IMPORTANCE_HIGH)
        )
    }
    companion object { const val CHANNEL_ID = "auto_hotspot" }
}
```

- [ ] **Step 7: Create `MainActivity.kt` and `MainScreen.kt` (placeholder screen)**

```kotlin
// MainActivity.kt
package com.stieneee.autohotspot.ui

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { MainScreen() }
    }
}
```

```kotlin
// MainScreen.kt
package com.stieneee.autohotspot.ui

import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable
fun MainScreen() { Text("Auto-Hotspot") }
```

- [ ] **Step 8: Build and verify**

Run: `./gradlew :app:assembleDebug`
Expected: `BUILD SUCCESSFUL`. (Create the `daemon` module stub in Task 8; until then, temporarily comment out `include(":daemon")` if the build complains, or create an empty `daemon/build.gradle.kts` library module now.)

- [ ] **Step 9: Commit**

```bash
git add settings.gradle.kts build.gradle.kts gradle.properties app/
git commit -m "chore: scaffold AutoHotspot app"
```

---

## Task 2: Core domain types

**Files:**
- Create: `app/src/main/java/com/stieneee/autohotspot/core/TriggerSource.kt`
- Create: `.../core/TriggerEvent.kt`
- Create: `.../core/HotspotAction.kt`
- Create: `.../core/HotspotState.kt`
- Create: `.../core/AutoHotspotState.kt`

**Interfaces:**
- Consumes: nothing.
- Produces: `TriggerSource`, `TriggerEvent`, `HotspotAction`, `HotspotState`, `AutoHotspotState` used by the state machine (Task 3) and dispatcher (Task 6).

- [ ] **Step 1: Create the types (no tests needed — pure declarations)**

```kotlin
// TriggerSource.kt
package com.stieneee.autohotspot.core
enum class TriggerSource { BLUETOOTH, CHARGER }
```
```kotlin
// TriggerEvent.kt
package com.stieneee.autohotspot.core
data class TriggerEvent(val source: TriggerSource, val active: Boolean)
```
```kotlin
// HotspotState.kt
package com.stieneee.autohotspot.core
enum class HotspotState { ON, OFF, UNKNOWN }
```
```kotlin
// HotspotAction.kt
package com.stieneee.autohotspot.core
sealed interface HotspotAction {
    data object TurnOn : HotspotAction
    data object TurnOff : HotspotAction
    data class StartOffTimer(val delayMinutes: Int) : HotspotAction
    data object CancelOffTimer : HotspotAction
    data object None : HotspotAction
}
```
```kotlin
// AutoHotspotState.kt
package com.stieneee.autohotspot.core
data class AutoHotspotState(
    val activeTriggers: Set<TriggerSource> = emptySet(),
    val ownedByApp: Boolean = false,
)
```

- [ ] **Step 2: Build**

Run: `./gradlew :app:compileDebugKotlin`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/core/
git commit -m "feat: core domain types"
```

---

## Task 3: State machine (pure, TDD)

**Files:**
- Create: `.../core/StateMachine.kt`
- Test: `app/src/test/java/com/stieneee/autohotspot/core/StateMachineTest.kt`

**Interfaces:**
- Consumes: `TriggerEvent`, `AutoHotspotState`, `HotspotState`, `HotspotAction`.
- Produces:
  ```kotlin
  data class Decision(val newState: AutoHotspotState, val actions: List<HotspotAction>)
  object StateMachine {
      fun reduce(
          state: AutoHotspotState,
          event: TriggerEvent,
          hotspotState: HotspotState,
          offDelayMinutes: Int,
      ): Decision
      fun onOffTimerFired(state: AutoHotspotState): Decision
  }
  ```

- [ ] **Step 1: Write the failing tests**

```kotlin
// StateMachineTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StateMachineTest {
    private val off = HotspotState.OFF
    private val on = HotspotState.ON
    private fun s(vararg t: TriggerSource, owned: Boolean = false) =
        AutoHotspotState(t.toSet(), owned)

    @Test fun firstTriggerTurnsOnAndTakesOwnership() {
        val d = StateMachine.reduce(s(), TriggerEvent(TriggerSource.BLUETOOTH, true), off, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH), d.newState.activeTriggers)
        assertTrue(d.newState.ownedByApp)
        assertTrue(d.actions.contains(HotspotAction.TurnOn))
        assertTrue(d.actions.contains(HotspotAction.CancelOffTimer))
    }

    @Test fun secondTriggerDoesNotTurnOnAgain() {
        val d = StateMachine.reduce(
            s(TriggerSource.BLUETOOTH, owned = true),
            TriggerEvent(TriggerSource.CHARGER, true), on, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), d.newState.activeTriggers)
        assertTrue(HotspotAction.TurnOn !in d.actions)
    }

    @Test fun oneOfTwoTriggersClearingDoesNotStartTimer() {
        val d = StateMachine.reduce(
            AutoHotspotState(setOf(TriggerSource.BLUETOOTH, TriggerSource.CHARGER), true),
            TriggerEvent(TriggerSource.CHARGER, false), on, 5)
        assertEquals(setOf(TriggerSource.BLUETOOTH), d.newState.activeTriggers)
        assertTrue(d.actions.none { it is HotspotAction.StartOffTimer })
    }

    @Test fun lastTriggerClearingStartsOffTimerWhenOwned() {
        val d = StateMachine.reduce(
            s(TriggerSource.BLUETOOTH, owned = true),
            TriggerEvent(TriggerSource.BLUETOOTH, false), on, 5)
        assertTrue(d.newState.activeTriggers.isEmpty())
        assertTrue(d.actions.contains(HotspotAction.StartOffTimer(5)))
    }

    @Test fun lastTriggerClearingDoesNothingWhenNotOwned() {
        val d = StateMachine.reduce(
            AutoHotspotState(setOf(TriggerSource.BLUETOOTH), ownedByApp = false),
            TriggerEvent(TriggerSource.BLUETOOTH, false), on, 5)
        assertTrue(d.actions.none { it is HotspotAction.StartOffTimer })
    }

    @Test fun offTimerFiresTurnOffWhenStillEmptyAndOwned() {
        val d = StateMachine.onOffTimerFired(AutoHotspotState(emptySet(), true))
        assertTrue(d.actions.contains(HotspotAction.TurnOff))
        assertTrue(!d.newState.ownedByApp)
    }

    @Test fun offTimerNoopWhenTriggerReAppeared() {
        val d = StateMachine.onOffTimerFired(AutoHotspotState(setOf(TriggerSource.CHARGER), true))
        assertTrue(HotspotAction.TurnOff !in d.actions)
        assertTrue(d.newState.ownedByApp)
    }

    @Test fun triggerOnWhileHotspotAlreadyOnByUserDoesNotTakeOwnership() {
        val d = StateMachine.reduce(s(), TriggerEvent(TriggerSource.BLUETOOTH, true), on, 5)
        assertTrue(!d.newState.ownedByApp)
        assertTrue(HotspotAction.TurnOn !in d.actions)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*StateMachineTest"`
Expected: FAIL (`StateMachine` unresolved).

- [ ] **Step 3: Implement `StateMachine.kt`**

```kotlin
package com.stieneee.autohotspot.core

object StateMachine {
    data class Decision(val newState: AutoHotspotState, val actions: List<HotspotAction>)

    fun reduce(
        state: AutoHotspotState,
        event: TriggerEvent,
        hotspotState: HotspotState,
        offDelayMinutes: Int,
    ): Decision {
        val wasEmpty = state.activeTriggers.isEmpty()
        val triggers =
            if (event.active) state.activeTriggers + event.source
            else state.activeTriggers - event.source
        val actions = mutableListOf<HotspotAction>()
        var owned = state.ownedByApp

        if (event.active && wasEmpty && triggers.isNotEmpty()) {
            actions += HotspotAction.CancelOffTimer
            // Only turn on (and take ownership) if it is not already on by someone else.
            if (hotspotState != HotspotState.ON) {
                actions += HotspotAction.TurnOn
                owned = true
            }
        } else if (event.active) {
            actions += HotspotAction.CancelOffTimer
        }

        if (!event.active && triggers.isEmpty() && owned) {
            actions += HotspotAction.StartOffTimer(offDelayMinutes)
        }

        return Decision(state.copy(activeTriggers = triggers, ownedByApp = owned), actions)
    }

    fun onOffTimerFired(state: AutoHotspotState): Decision {
        return if (state.activeTriggers.isEmpty() && state.ownedByApp) {
            Decision(state.copy(ownedByApp = false), listOf(HotspotAction.TurnOff))
        } else {
            Decision(state, listOf(HotspotAction.None))
        }
    }
}
```

- [ ] **Step 4: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "*StateMachineTest"`
Expected: PASS (8 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/core/StateMachine.kt \
        app/src/test/java/com/stieneee/autohotspot/core/StateMachineTest.kt
git commit -m "feat: pure state machine with ownership + off-timer logic"
```

---

## Task 4: Trigger classifiers (pure, TDD)

**Files:**
- Create: `.../core/TriggerClassifiers.kt`
- Test: `.../core/TriggerClassifiersTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  fun isWirelessCharge(pluggedExtra: Int): Boolean
  fun matchesCarDevice(deviceMac: String?, selectedMacs: Set<String>): Boolean
  ```
  `pluggedExtra` is the raw int from `BatteryManager.EXTRA_PLUGGED`. `BATTERY_PLUGGED_WIRELESS = 4`.

- [ ] **Step 1: Write the failing tests**

```kotlin
// TriggerClassifiersTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TriggerClassifiersTest {
    private val WIRELESS = 4  // BatteryManager.BATTERY_PLUGGED_WIRELESS
    private val AC = 1
    private val USB = 2

    @Test fun wirelessPlugIsWirelessCharge() { assertTrue(isWirelessCharge(WIRELESS)) }
    @Test fun acPlugIsNotWirelessCharge() { assertFalse(isWirelessCharge(AC)) }
    @Test fun usbPlugIsNotWirelessCharge() { assertFalse(isWirelessCharge(USB)) }
    @Test fun unpluggedIsNotWirelessCharge() { assertFalse(isWirelessCharge(0)) }

    @Test fun selectedMacMatchesCaseInsensitively() {
        assertTrue(matchesCarDevice("AA:BB:CC:DD:EE:FF", setOf("aa:bb:cc:dd:ee:ff")))
    }
    @Test fun unselectedMacDoesNotMatch() {
        assertFalse(matchesCarDevice("11:22:33:44:55:66", setOf("aa:bb:cc:dd:ee:ff")))
    }
    @Test fun nullMacDoesNotMatch() {
        assertFalse(matchesCarDevice(null, setOf("aa:bb:cc:dd:ee:ff")))
    }
}
```

- [ ] **Step 2: Run to verify fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*TriggerClassifiersTest"`
Expected: FAIL (unresolved references).

- [ ] **Step 3: Implement `TriggerClassifiers.kt`**

```kotlin
package com.stieneee.autohotspot.core

const val BATTERY_PLUGGED_WIRELESS = 4

fun isWirelessCharge(pluggedExtra: Int): Boolean =
    pluggedExtra and BATTERY_PLUGGED_WIRELESS == BATTERY_PLUGGED_WIRELESS &&
        pluggedExtra != 0

fun matchesCarDevice(deviceMac: String?, selectedMacs: Set<String>): Boolean {
    if (deviceMac == null) return false
    val lower = selectedMacs.map { it.lowercase() }.toSet()
    return deviceMac.lowercase() in lower
}
```

- [ ] **Step 4: Run to verify pass**

Run: `./gradlew :app:testDebugUnitTest --tests "*TriggerClassifiersTest"`
Expected: PASS (7 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/core/TriggerClassifiers.kt \
        app/src/test/java/com/stieneee/autohotspot/core/TriggerClassifiersTest.kt
git commit -m "feat: wireless-charge and car-device classifiers"
```

---

## Task 5: Soft-AP command builder + settings model (pure, TDD)

**Files:**
- Create: `.../core/SoftApCommand.kt`
- Create: `.../core/Settings.kt`
- Test: `.../core/SoftApCommandTest.kt`
- Test: `.../core/SettingsReducerTest.kt`

**Interfaces:**
- Produces:
  ```kotlin
  data class SoftApConfig(val ssid: String, val password: String, val band: String) // band: "2","5","6","any"
  object SoftApCommand {
      fun start(cfg: SoftApConfig): List<String>  // ["cmd","wifi","start-softap", ...]
      fun stop(): List<String>                    // ["cmd","wifi","stop-softap"]
  }
  data class AppSettings(
      val offDelayMinutes: Int = 5,
      val carDeviceMacs: Set<String> = emptySet(),
      val chargerTriggerEnabled: Boolean = true,
      val hotspotSsid: String = "",
      val hotspotPassword: String = "",
      val hotspotBand: String = "2",
      val state: AutoHotspotState = AutoHotspotState(),
  )
  object SettingsReducer {
      fun withActiveTriggers(s: AppSettings, triggers: Set<TriggerSource>): AppSettings
      fun withOwnership(s: AppSettings, owned: Boolean): AppSettings
  }
  ```

- [ ] **Step 1: Write the failing tests**

```kotlin
// SoftApCommandTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SoftApCommandTest {
    @Test fun buildsWpa2StartCommandWithBand() {
        val cmd = SoftApCommand.start(SoftApConfig("MyCar", "secret123", "5"))
        assertEquals(
            listOf("cmd", "wifi", "start-softap", "MyCar", "wpa2", "secret123", "-b", "5"),
            cmd)
    }
    @Test fun buildsOpenStartCommandWhenNoPassword() {
        val cmd = SoftApCommand.start(SoftApConfig("MyCar", "", "2"))
        assertEquals(listOf("cmd", "wifi", "start-softap", "MyCar", "open", "-b", "2"), cmd)
    }
    @Test fun stopCommand() {
        assertEquals(listOf("cmd", "wifi", "stop-softap"), SoftApCommand.stop())
    }
}
```

```kotlin
// SettingsReducerTest.kt
package com.stieneee.autohotspot.core

import org.junit.Assert.assertEquals
import org.junit.Test

class SettingsReducerTest {
    @Test fun updatesActiveTriggersInsideState() {
        val s = AppSettings()
        val out = SettingsReducer.withActiveTriggers(s, setOf(TriggerSource.CHARGER))
        assertEquals(setOf(TriggerSource.CHARGER), out.state.activeTriggers)
    }
    @Test fun updatesOwnership() {
        val out = SettingsReducer.withOwnership(AppSettings(), true)
        assertEquals(true, out.state.ownedByApp)
    }
}
```

- [ ] **Step 2: Run to verify fail**

Run: `./gradlew :app:testDebugUnitTest --tests "*SoftApCommandTest" --tests "*SettingsReducerTest"`
Expected: FAIL.

- [ ] **Step 3: Implement `SoftApCommand.kt` and `Settings.kt`**

```kotlin
// SoftApCommand.kt
package com.stieneee.autohotspot.core

data class SoftApConfig(val ssid: String, val password: String, val band: String)

object SoftApCommand {
    fun start(cfg: SoftApConfig): List<String> {
        val base = mutableListOf("cmd", "wifi", "start-softap", cfg.ssid)
        if (cfg.password.isBlank()) base += "open"
        else { base += "wpa2"; base += cfg.password }
        base += "-b"; base += cfg.band
        return base
    }
    fun stop(): List<String> = listOf("cmd", "wifi", "stop-softap")
}
```

```kotlin
// Settings.kt
package com.stieneee.autohotspot.core

data class AppSettings(
    val offDelayMinutes: Int = 5,
    val carDeviceMacs: Set<String> = emptySet(),
    val chargerTriggerEnabled: Boolean = true,
    val hotspotSsid: String = "",
    val hotspotPassword: String = "",
    val hotspotBand: String = "2",
    val state: AutoHotspotState = AutoHotspotState(),
)

object SettingsReducer {
    fun withActiveTriggers(s: AppSettings, triggers: Set<TriggerSource>) =
        s.copy(state = s.state.copy(activeTriggers = triggers))
    fun withOwnership(s: AppSettings, owned: Boolean) =
        s.copy(state = s.state.copy(ownedByApp = owned))
}
```

- [ ] **Step 4: Run to verify pass**

Run: `./gradlew :app:testDebugUnitTest --tests "*SoftApCommandTest" --tests "*SettingsReducerTest"`
Expected: PASS (5 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/core/SoftApCommand.kt \
        app/src/main/java/com/stieneee/autohotspot/core/Settings.kt \
        app/src/test/java/com/stieneee/autohotspot/core/
git commit -m "feat: soft-ap command builder and settings model"
```

---

## Task 6: Settings persistence (DataStore)

**Files:**
- Create: `.../data/SettingsRepository.kt`
- Modify: `.../App.kt` (expose DataStore singleton)

**Interfaces:**
- Consumes: `AppSettings`, `AutoHotspotState`, `TriggerSource`.
- Produces:
  ```kotlin
  interface SettingsRepository {
      val settings: Flow<AppSettings>
      suspend fun current(): AppSettings
      suspend fun update(transform: (AppSettings) -> AppSettings)
  }
  class DataStoreSettingsRepository(context: Context) : SettingsRepository
  ```
  Persistence keys: `offDelayMinutes:Int`, `carDeviceMacs:StringSet`, `chargerTriggerEnabled:Bool`, `hotspotSsid:String`, `hotspotPassword:String`, `hotspotBand:String`, `activeTriggers:StringSet` (names of `TriggerSource`), `ownedByApp:Bool`.

- [ ] **Step 1: Implement `SettingsRepository.kt`**

```kotlin
package com.stieneee.autohotspot.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.AutoHotspotState
import com.stieneee.autohotspot.core.TriggerSource
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.dataStore: DataStore<Preferences> by preferencesDataStore("settings")

interface SettingsRepository {
    val settings: Flow<AppSettings>
    suspend fun current(): AppSettings
    suspend fun update(transform: (AppSettings) -> AppSettings)
}

class DataStoreSettingsRepository(private val context: Context) : SettingsRepository {
    private object Keys {
        val delay = intPreferencesKey("offDelayMinutes")
        val macs = stringSetPreferencesKey("carDeviceMacs")
        val charger = booleanPreferencesKey("chargerTriggerEnabled")
        val ssid = stringPreferencesKey("hotspotSsid")
        val pass = stringPreferencesKey("hotspotPassword")
        val band = stringPreferencesKey("hotspotBand")
        val active = stringSetPreferencesKey("activeTriggers")
        val owned = booleanPreferencesKey("ownedByApp")
    }

    private fun map(p: Preferences): AppSettings = AppSettings(
        offDelayMinutes = p[Keys.delay] ?: 5,
        carDeviceMacs = p[Keys.macs] ?: emptySet(),
        chargerTriggerEnabled = p[Keys.charger] ?: true,
        hotspotSsid = p[Keys.ssid] ?: "",
        hotspotPassword = p[Keys.pass] ?: "",
        hotspotBand = p[Keys.band] ?: "2",
        state = AutoHotspotState(
            activeTriggers = (p[Keys.active] ?: emptySet())
                .mapNotNull { runCatching { TriggerSource.valueOf(it) }.getOrNull() }.toSet(),
            ownedByApp = p[Keys.owned] ?: false,
        ),
    )

    override val settings: Flow<AppSettings> = context.dataStore.data.map(::map)
    override suspend fun current(): AppSettings = map(context.dataStore.data.first())

    override suspend fun update(transform: (AppSettings) -> AppSettings) {
        context.dataStore.edit { prefs ->
            val next = transform(map(prefs))
            prefs[Keys.delay] = next.offDelayMinutes
            prefs[Keys.macs] = next.carDeviceMacs
            prefs[Keys.charger] = next.chargerTriggerEnabled
            prefs[Keys.ssid] = next.hotspotSsid
            prefs[Keys.pass] = next.hotspotPassword
            prefs[Keys.band] = next.hotspotBand
            prefs[Keys.active] = next.state.activeTriggers.map { it.name }.toSet()
            prefs[Keys.owned] = next.state.ownedByApp
        }
    }
}
```

- [ ] **Step 2: Build**

Run: `./gradlew :app:compileDebugKotlin`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 3: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/data/
git commit -m "feat: DataStore-backed settings repository"
```

---

## Task 7: Hotspot interface, daemon client, and notification fallback

**Files:**
- Create: `.../privilege/Hotspot.kt`
- Create: `.../privilege/HotspotDaemonClient.kt`
- Create: `.../privilege/NotificationFallback.kt`

**Interfaces:**
- Consumes: `SoftApCommand`, `SoftApConfig`, `App.CHANNEL_ID`.
- Produces:
  ```kotlin
  sealed interface HotspotResult { object Ok: HotspotResult; object Unavailable: HotspotResult; data class Error(val msg:String): HotspotResult }
  interface Hotspot {
      suspend fun on(cfg: SoftApConfig): HotspotResult
      suspend fun off(): HotspotResult
      suspend fun status(): HotspotState
  }
  class HotspotDaemonClient : Hotspot   // talks to daemon over abstract LocalSocket "auto_hotspot_daemon"
  object NotificationFallback { fun postEnablePrompt(context: Context) }
  ```
- Protocol (single line, `\n`-terminated, UTF-8) over the abstract socket:
  - App → daemon: `START\t<ssid>\t<sec>\t<pass>\t<band>` | `STOP` | `STATUS`
  - Daemon → app: `OK` | `ON` | `OFF` | `ERR <message>`

- [ ] **Step 1: Implement `Hotspot.kt`**

```kotlin
package com.stieneee.autohotspot.privilege

import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig

sealed interface HotspotResult {
    data object Ok : HotspotResult
    data object Unavailable : HotspotResult
    data class Error(val msg: String) : HotspotResult
}

interface Hotspot {
    suspend fun on(cfg: SoftApConfig): HotspotResult
    suspend fun off(): HotspotResult
    suspend fun status(): HotspotState
}
```

- [ ] **Step 2: Implement `HotspotDaemonClient.kt`**

```kotlin
package com.stieneee.autohotspot.privilege

import android.net.LocalSocket
import android.net.LocalSocketAddress
import com.stieneee.autohotspot.core.HotspotState
import com.stieneee.autohotspot.core.SoftApConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.InputStreamReader

class HotspotDaemonClient(
    private val socketName: String = "auto_hotspot_daemon",
) : Hotspot {

    private suspend fun exchange(request: String): String? = withContext(Dispatchers.IO) {
        runCatching {
            LocalSocket().use { sock ->
                sock.connect(LocalSocketAddress(socketName, LocalSocketAddress.Namespace.ABSTRACT))
                sock.outputStream.write((request + "\n").toByteArray())
                sock.outputStream.flush()
                BufferedReader(InputStreamReader(sock.inputStream)).readLine()
            }
        }.getOrNull()
    }

    override suspend fun on(cfg: SoftApConfig): HotspotResult {
        val sec = if (cfg.password.isBlank()) "open" else "wpa2"
        val resp = exchange("START\t${cfg.ssid}\t$sec\t${cfg.password}\t${cfg.band}")
            ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun off(): HotspotResult {
        val resp = exchange("STOP") ?: return HotspotResult.Unavailable
        return if (resp == "OK") HotspotResult.Ok else HotspotResult.Error(resp)
    }

    override suspend fun status(): HotspotState = when (exchange("STATUS")) {
        "ON" -> HotspotState.ON
        "OFF" -> HotspotState.OFF
        else -> HotspotState.UNKNOWN
    }
}
```

- [ ] **Step 3: Implement `NotificationFallback.kt`**

```kotlin
package com.stieneee.autohotspot.privilege

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.App

object NotificationFallback {
    private const val NOTIF_ID = 42
    fun postEnablePrompt(context: Context) {
        val settings = Intent(Intent.ACTION_MAIN).apply {
            setClassName("com.android.settings",
                "com.android.settings.TetherSettings")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pi = PendingIntent.getActivity(
            context, 0, settings,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(context, App.CHANNEL_ID)
            .setContentTitle("Tap to enable hotspot")
            .setContentText("Auto-Hotspot could not toggle automatically")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        context.getSystemService(NotificationManager::class.java).notify(NOTIF_ID, n)
    }
}
```

- [ ] **Step 4: Build**

Run: `./gradlew :app:compileDebugKotlin`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/privilege/
git commit -m "feat: hotspot interface, daemon socket client, notification fallback"
```

---

## Task 8: Privileged daemon module

**Files:**
- Create: `daemon/build.gradle.kts`
- Create: `daemon/src/main/AndroidManifest.xml`
- Create: `daemon/src/main/java/com/stieneee/autohotspot/daemon/DaemonMain.java`

**Interfaces:**
- Produces: a dex file (`hotspot-daemon.dex`) whose `main()` opens abstract `LocalServerSocket("auto_hotspot_daemon")` and speaks the protocol from Task 7. It executes `cmd wifi ...` via `Runtime.exec` (runs as shell UID when launched via `app_process` from the ADB shell). Status parsed from `cmd wifi is-softap-enabled` output ("enabled" → ON).

- [ ] **Step 1: Create `daemon/build.gradle.kts`**

The daemon must compile to a dex with no AndroidX. Build it as a minimal library and use `d8` on its class output. Simplest reliable approach: a plain Java library module compiled against `android.jar`, then a Gradle task runs `d8`.

```kotlin
plugins { id("com.android.library"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.stieneee.autohotspot.daemon"
    compileSdk = 36
    defaultConfig { minSdk = 30 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Package the compiled daemon class into a dex and copy it into the app assets.
val daemonDex by tasks.registering(Exec::class) {
    dependsOn("compileReleaseJavaWithJavac")
    val buildTools = "${android.sdkDirectory}/build-tools/34.0.0"
    val classes = layout.buildDirectory.dir("intermediates/javac/release/classes")
    val outDir = rootProject.file("app/src/main/assets")
    doFirst { outDir.mkdirs() }
    commandLine(
        "$buildTools/d8",
        "--min-api", "30",
        "--output", "$outDir/",
        classes.get().asFile.absolutePath
    )
    // d8 emits classes.dex; rename to hotspot-daemon.dex in a follow-up task.
    doLast {
        rootProject.file("app/src/main/assets/classes.dex")
            .renameTo(rootProject.file("app/src/main/assets/hotspot-daemon.dex"))
    }
}
```

> Note for implementer: verify the installed build-tools version (`ls $ANDROID_HOME/build-tools`) and set the `buildTools` path accordingly; `34.0.0` is a placeholder that must match what is installed. Wire `:app:preBuild` to depend on `:daemon:daemonDex` so the asset exists before packaging.

- [ ] **Step 2: Create `daemon/src/main/AndroidManifest.xml`**

```xml
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android" />
```

- [ ] **Step 3: Implement `DaemonMain.java`**

```java
package com.stieneee.autohotspot.daemon;

import android.net.LocalServerSocket;
import android.net.LocalSocket;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

public final class DaemonMain {
    private static final String SOCKET = "auto_hotspot_daemon";

    public static void main(String[] args) throws Exception {
        LocalServerSocket server = new LocalServerSocket(SOCKET); // abstract namespace
        while (true) {
            LocalSocket client = server.accept();
            try {
                handle(client);
            } catch (Exception ignored) {
            } finally {
                try { client.close(); } catch (Exception ignored) {}
            }
        }
    }

    private static void handle(LocalSocket client) throws Exception {
        BufferedReader in = new BufferedReader(
                new InputStreamReader(client.getInputStream(), StandardCharsets.UTF_8));
        OutputStream out = client.getOutputStream();
        String line = in.readLine();
        String response;
        if (line == null) {
            response = "ERR empty";
        } else if (line.startsWith("START\t")) {
            String[] p = line.split("\t", -1); // START ssid sec pass band
            response = start(p[1], p[2], p[3], p[4]);
        } else if (line.equals("STOP")) {
            response = exec(new String[]{"cmd", "wifi", "stop-softap"}).contains("failed")
                    ? "ERR stop" : "OK";
        } else if (line.equals("STATUS")) {
            String s = exec(new String[]{"cmd", "wifi", "is-softap-enabled"});
            response = s.toLowerCase().contains("enabled") && !s.toLowerCase().contains("disabled")
                    ? "ON" : "OFF";
        } else {
            response = "ERR unknown";
        }
        out.write((response + "\n").getBytes(StandardCharsets.UTF_8));
        out.flush();
    }

    private static String start(String ssid, String sec, String pass, String band) throws Exception {
        String[] cmd;
        if ("open".equals(sec)) {
            cmd = new String[]{"cmd", "wifi", "start-softap", ssid, "open", "-b", band};
        } else {
            cmd = new String[]{"cmd", "wifi", "start-softap", ssid, "wpa2", pass, "-b", band};
        }
        String r = exec(cmd);
        return r.toLowerCase().contains("fail") ? "ERR " + r.trim() : "OK";
    }

    private static String exec(String[] cmd) throws Exception {
        Process p = Runtime.getRuntime().exec(cmd);
        p.waitFor();
        return readAll(p.getInputStream()) + readAll(p.getErrorStream());
    }

    private static String readAll(InputStream is) throws Exception {
        StringBuilder sb = new StringBuilder();
        BufferedReader r = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8));
        String l;
        while ((l = r.readLine()) != null) sb.append(l).append('\n');
        return sb.toString();
    }
}
```

- [ ] **Step 4: Build the dex**

Run: `./gradlew :daemon:daemonDex`
Expected: `app/src/main/assets/hotspot-daemon.dex` exists (`ls -l app/src/main/assets/hotspot-daemon.dex`).

- [ ] **Step 5: Commit**

```bash
git add daemon/ app/src/main/assets/hotspot-daemon.dex
git commit -m "feat: shell-uid hotspot daemon (LocalServerSocket + cmd wifi)"
```

---

## Task 9: ADB manager and daemon launcher (libadb-android)

**Files:**
- Create: `.../privilege/AdbManager.kt`
- Create: `.../privilege/DaemonLauncher.kt`

**Interfaces:**
- Consumes: libadb-android (`AbsAdbConnectionManager` subclass), app assets (`hotspot-daemon.dex`).
- Produces:
  ```kotlin
  object AdbManager {
      fun manager(context: Context): AbsAdbConnectionManager   // singleton, holds keypair
      suspend fun pair(host: String, port: Int, code: String): Result<Unit>
      suspend fun shell(host: String, port: Int, command: List<String>): Result<String>
  }
  class DaemonLauncher(context: Context) {
      suspend fun arm(host: String, port: Int): Result<Unit>  // push dex + launch app_process
      suspend fun isDaemonRunning(): Boolean                  // probe abstract socket
  }
  ```
- Launch command (run over ADB shell): copy dex out of assets to `/data/local/tmp/hotspot-daemon.dex`, then:
  ```
  CLASSPATH=/data/local/tmp/hotspot-daemon.dex nohup app_process /system/bin \
      com.stieneee.autohotspot.daemon.DaemonMain >/dev/null 2>&1 &
  ```
  The dex is written to `/data/local/tmp` by streaming its bytes through an ADB `shell:` exec that pipes to `dd`/`cat`, or via the sync (`push`) subsystem exposed by libadb-android.

- [ ] **Step 1: Implement `AdbManager.kt`**

```kotlin
package com.stieneee.autohotspot.privilege

import android.content.Context
import io.github.muntashirakon.adb.AbsAdbConnectionManager
import io.github.muntashirakon.adb.AdbStream
import io.github.muntashirakon.adb.android.AndroidUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyPair

// Concrete manager subclass. libadb-android requires supplying a keypair +
// device name + API level. Keys are generated once and persisted by the library.
class AutoHotspotAdbManager private constructor(context: Context) :
    AbsAdbConnectionManager() {
    private val appContext = context.applicationContext
    init { setApi(android.os.Build.VERSION.SDK_INT) }

    override fun getDeviceName(): String = "AutoHotspot"
    override fun getKeyPair(): KeyPair = KeyStoreHelper.getOrCreate(appContext)

    companion object {
        @Volatile private var instance: AutoHotspotAdbManager? = null
        fun get(context: Context): AutoHotspotAdbManager =
            instance ?: synchronized(this) {
                instance ?: AutoHotspotAdbManager(context).also { instance = it }
            }
    }
}

object AdbManager {
    suspend fun pair(context: Context, host: String, port: Int, code: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching { AutoHotspotAdbManager.get(context).pair(host, port, code); Unit }
        }

    suspend fun shell(context: Context, host: String, port: Int, command: List<String>): Result<String> =
        withContext(Dispatchers.IO) {
            runCatching {
                val mgr = AutoHotspotAdbManager.get(context)
                mgr.connect(host, port)
                val stream: AdbStream = mgr.openStream("shell:" + command.joinToString(" "))
                val output = stream.openInputStream().bufferedReader().readText()
                stream.close()
                output
            }
        }
}
```

> Implementer note: the exact `AbsAdbConnectionManager` abstract methods and the `KeyStoreHelper` (RSA keypair persistence, using BouncyCastle) come from the libadb-android README (v3.1.1). Follow its sample `AdbConnectionManager` verbatim; the shape above is the integration surface the rest of the app depends on. Verify method names against the resolved artifact before finalizing.

- [ ] **Step 2: Implement `DaemonLauncher.kt`**

```kotlin
package com.stieneee.autohotspot.privilege

import android.content.Context
import android.net.LocalSocket
import android.net.LocalSocketAddress
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class DaemonLauncher(private val context: Context) {

    suspend fun isDaemonRunning(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            LocalSocket().use {
                it.connect(LocalSocketAddress("auto_hotspot_daemon",
                    LocalSocketAddress.Namespace.ABSTRACT))
            }
            true
        }.getOrDefault(false)
    }

    suspend fun arm(host: String, port: Int): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            // 1. Stage the dex where shell UID can read it.
            val dexBytes = context.assets.open("hotspot-daemon.dex").readBytes()
            val b64 = android.util.Base64.encodeToString(dexBytes, android.util.Base64.NO_WRAP)
            // Write via shell: decode base64 into /data/local/tmp.
            AdbManager.shell(context, host, port, listOf(
                "sh", "-c",
                "echo $b64 | base64 -d > /data/local/tmp/hotspot-daemon.dex"
            )).getOrThrow()
            // 2. Launch the daemon detached; survives this ADB session until reboot.
            AdbManager.shell(context, host, port, listOf(
                "sh", "-c",
                "CLASSPATH=/data/local/tmp/hotspot-daemon.dex nohup app_process /system/bin " +
                    "com.stieneee.autohotspot.daemon.DaemonMain >/dev/null 2>&1 &"
            )).getOrThrow()
            Unit
        }
    }
}
```

> Implementer note: very large base64 on one command line can exceed ARG_MAX. If `arm` fails for that reason, switch to libadb-android's sync/push API to place the dex, or chunk the write. Determine empirically on-device (see Task 12).

- [ ] **Step 3: Build**

Run: `./gradlew :app:compileDebugKotlin`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 4: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/privilege/AdbManager.kt \
        app/src/main/java/com/stieneee/autohotspot/privilege/DaemonLauncher.kt
git commit -m "feat: libadb-android manager and daemon launcher"
```

---

## Task 10: Trigger dispatch + off-timer worker

**Files:**
- Create: `.../trigger/TriggerDispatcher.kt`
- Create: `.../trigger/OffTimerWorker.kt`
- Create: `.../trigger/BluetoothTriggerReceiver.kt`
- Create: `.../trigger/ChargerTriggerReceiver.kt`
- Modify: `AndroidManifest.xml` (register receivers)

**Interfaces:**
- Consumes: `StateMachine`, `SettingsRepository`, `Hotspot` (`HotspotDaemonClient`), `NotificationFallback`, `SoftApConfig`, classifiers.
- Produces:
  ```kotlin
  class TriggerDispatcher(context, repo, hotspot) {
      suspend fun onEvent(event: TriggerEvent)   // reduce → persist → execute actions
      suspend fun onOffTimerFired()
  }
  class OffTimerWorker(...) : CoroutineWorker    // calls TriggerDispatcher.onOffTimerFired()
  ```

- [ ] **Step 1: Implement `TriggerDispatcher.kt`**

```kotlin
package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.*
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.SettingsRepository
import com.stieneee.autohotspot.privilege.Hotspot
import com.stieneee.autohotspot.privilege.HotspotResult
import com.stieneee.autohotspot.privilege.NotificationFallback
import java.util.concurrent.TimeUnit

class TriggerDispatcher(
    private val context: Context,
    private val repo: SettingsRepository,
    private val hotspot: Hotspot,
) {
    private val offTimerWork = "off_timer"

    suspend fun onEvent(event: TriggerEvent) {
        val settings = repo.current()
        val hotspotState = hotspot.status()
        val decision = StateMachine.reduce(
            settings.state, event, hotspotState, settings.offDelayMinutes)
        persist(decision.newState)
        runActions(decision.actions, settings)
    }

    suspend fun onOffTimerFired() {
        val settings = repo.current()
        val decision = StateMachine.onOffTimerFired(settings.state)
        persist(decision.newState)
        runActions(decision.actions, settings)
    }

    private suspend fun persist(state: AutoHotspotState) {
        repo.update { it.copy(state = state) }
    }

    private suspend fun runActions(actions: List<HotspotAction>, settings: AppSettings) {
        for (a in actions) when (a) {
            is HotspotAction.TurnOn -> {
                val cfg = SoftApConfig(settings.hotspotSsid, settings.hotspotPassword, settings.hotspotBand)
                if (hotspot.on(cfg) == HotspotResult.Unavailable) {
                    NotificationFallback.postEnablePrompt(context)
                }
            }
            is HotspotAction.TurnOff -> hotspot.off()
            is HotspotAction.StartOffTimer -> scheduleOffTimer(a.delayMinutes)
            is HotspotAction.CancelOffTimer ->
                WorkManager.getInstance(context).cancelUniqueWork(offTimerWork)
            is HotspotAction.None -> {}
        }
    }

    private fun scheduleOffTimer(delayMinutes: Int) {
        val work = OneTimeWorkRequestBuilder<OffTimerWorker>()
            .setInitialDelay(delayMinutes.toLong(), TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context)
            .enqueueUniqueWork(offTimerWork, ExistingWorkPolicy.REPLACE, work)
    }
}
```

- [ ] **Step 2: Implement `OffTimerWorker.kt`**

```kotlin
package com.stieneee.autohotspot.trigger

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.HotspotDaemonClient

class OffTimerWorker(context: Context, params: WorkerParameters) :
    CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        TriggerDispatcher(
            applicationContext,
            DataStoreSettingsRepository(applicationContext),
            HotspotDaemonClient(),
        ).onOffTimerFired()
        return Result.success()
    }
}
```

- [ ] **Step 3: Implement the two receivers**

```kotlin
// BluetoothTriggerReceiver.kt
package com.stieneee.autohotspot.trigger

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.HotspotDaemonClient
import kotlinx.coroutines.runBlocking

class BluetoothTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val active = when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
            else -> return
        }
        val device: BluetoothDevice? =
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        val repo = DataStoreSettingsRepository(context.applicationContext)
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val macs = repo.current().carDeviceMacs
                    if (matchesCarDevice(device?.address, macs)) {
                        TriggerDispatcher(context.applicationContext, repo, HotspotDaemonClient())
                            .onEvent(TriggerEvent(TriggerSource.BLUETOOTH, active))
                    }
                }
            } finally { pending.finish() }
        }.start()
    }
}
```

```kotlin
// ChargerTriggerReceiver.kt
package com.stieneee.autohotspot.trigger

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.BatteryManager
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.HotspotDaemonClient
import kotlinx.coroutines.runBlocking

class ChargerTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val connected = when (intent.action) {
            Intent.ACTION_POWER_CONNECTED -> true
            Intent.ACTION_POWER_DISCONNECTED -> false
            else -> return
        }
        val repo = DataStoreSettingsRepository(context.applicationContext)
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val settings = repo.current()
                    if (!settings.chargerTriggerEnabled) return@runBlocking
                    // On connect, confirm it is wireless. On disconnect we cannot read the plug
                    // type (already 0), so treat any disconnect as clearing the charger trigger.
                    val fire = if (connected) {
                        val bm = context.registerReceiver(null,
                            android.content.IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                        val plugged = bm?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0
                        isWirelessCharge(plugged)
                    } else true
                    if (fire) {
                        TriggerDispatcher(context.applicationContext, repo, HotspotDaemonClient())
                            .onEvent(TriggerEvent(TriggerSource.CHARGER, connected))
                    }
                }
            } finally { pending.finish() }
        }.start()
    }
}
```

- [ ] **Step 4: Register receivers in `AndroidManifest.xml`**

Add inside `<application>`:

```xml
<receiver android:name=".trigger.BluetoothTriggerReceiver" android:exported="true">
    <intent-filter>
        <action android:name="android.bluetooth.device.action.ACL_CONNECTED" />
        <action android:name="android.bluetooth.device.action.ACL_DISCONNECTED" />
    </intent-filter>
</receiver>
<receiver android:name=".trigger.ChargerTriggerReceiver" android:exported="true">
    <intent-filter>
        <action android:name="android.intent.action.ACTION_POWER_CONNECTED" />
        <action android:name="android.intent.action.ACTION_POWER_DISCONNECTED" />
    </intent-filter>
</receiver>
```

- [ ] **Step 5: Build**

Run: `./gradlew :app:assembleDebug`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/trigger/ app/src/main/AndroidManifest.xml
git commit -m "feat: trigger receivers, dispatcher, off-timer worker"
```

---

## Task 11: UI screen and view model

**Files:**
- Modify: `.../ui/MainScreen.kt`
- Create: `.../ui/MainViewModel.kt`
- Modify: `.../ui/MainActivity.kt` (request runtime permissions)

**Interfaces:**
- Consumes: `SettingsRepository`, `AdbManager`, `DaemonLauncher`, `HotspotDaemonClient`, bonded BT devices from `BluetoothManager`.
- Produces: a single configuration screen with pairing, device selection, charger toggle, delay, hotspot SSID/password/band, and live status.

- [ ] **Step 1: Implement `MainViewModel.kt`**

```kotlin
package com.stieneee.autohotspot.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.stieneee.autohotspot.core.AppSettings
import com.stieneee.autohotspot.core.TriggerSource
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.AdbManager
import com.stieneee.autohotspot.privilege.DaemonLauncher
import com.stieneee.autohotspot.privilege.HotspotDaemonClient
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

data class UiState(
    val settings: AppSettings = AppSettings(),
    val daemonRunning: Boolean = false,
    val pairingMessage: String? = null,
)

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = DataStoreSettingsRepository(app)
    private val launcher = DaemonLauncher(app)
    private val hotspot = HotspotDaemonClient()

    private val extra = MutableStateFlow(UiState())
    val uiState: StateFlow<UiState> = combine(repo.settings, extra) { s, e ->
        e.copy(settings = s)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), UiState())

    init { refreshDaemon() }

    fun refreshDaemon() = viewModelScope.launch {
        extra.update { it.copy(daemonRunning = launcher.isDaemonRunning()) }
    }

    fun pairAndArm(host: String, pairPort: Int, code: String, connectPort: Int) =
        viewModelScope.launch {
            val ctx = getApplication<Application>()
            val paired = AdbManager.pair(ctx, host, pairPort, code)
            if (paired.isFailure) {
                extra.update { it.copy(pairingMessage = "Pairing failed: ${paired.exceptionOrNull()?.message}") }
                return@launch
            }
            val armed = launcher.arm(host, connectPort)
            extra.update {
                it.copy(
                    pairingMessage = if (armed.isSuccess) "Daemon armed" else "Arm failed: ${armed.exceptionOrNull()?.message}",
                    daemonRunning = launcher.isDaemonRunning(),
                )
            }
        }

    fun setDelay(min: Int) = viewModelScope.launch { repo.update { it.copy(offDelayMinutes = min) } }
    fun setCharger(on: Boolean) = viewModelScope.launch { repo.update { it.copy(chargerTriggerEnabled = on) } }
    fun toggleDevice(mac: String) = viewModelScope.launch {
        repo.update {
            val next = if (mac in it.carDeviceMacs) it.carDeviceMacs - mac else it.carDeviceMacs + mac
            it.copy(carDeviceMacs = next)
        }
    }
    fun setHotspot(ssid: String, pass: String, band: String) = viewModelScope.launch {
        repo.update { it.copy(hotspotSsid = ssid, hotspotPassword = pass, hotspotBand = band) }
    }
}
```

- [ ] **Step 2: Implement `MainScreen.kt`**

```kotlin
package com.stieneee.autohotspot.ui

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel

@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val ui by vm.uiState.collectAsState()
    val ctx = LocalContext.current
    val scroll = rememberScrollState()

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Auto-Hotspot", style = MaterialTheme.typography.headlineSmall)

        // --- Privilege status ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Daemon: " + if (ui.daemonRunning) "running" else "not running")
            ui.pairingMessage?.let { Text(it) }
            PairingForm(onPair = vm::pairAndArm)
            Button(onClick = vm::refreshDaemon) { Text("Refresh status") }
        } }

        // --- Hotspot config ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Hotspot", style = MaterialTheme.typography.titleMedium)
            var ssid by remember(ui.settings.hotspotSsid) { mutableStateOf(ui.settings.hotspotSsid) }
            var pass by remember(ui.settings.hotspotPassword) { mutableStateOf(ui.settings.hotspotPassword) }
            OutlinedTextField(ssid, { ssid = it }, label = { Text("SSID") })
            OutlinedTextField(pass, { pass = it }, label = { Text("Password (blank = open)") })
            Button(onClick = { vm.setHotspot(ssid, pass, ui.settings.hotspotBand) }) { Text("Save hotspot") }
        } }

        // --- Off delay ---
        Card { Column(Modifier.padding(12.dp)) {
            Text("Off delay: ${ui.settings.offDelayMinutes} min")
            Slider(
                value = ui.settings.offDelayMinutes.toFloat(),
                onValueChange = { vm.setDelay(it.toInt()) },
                valueRange = 0f..30f, steps = 29,
            )
        } }

        // --- Charger trigger ---
        Card { Row(Modifier.padding(12.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text("Wireless charger trigger", Modifier.weight(1f))
            Switch(ui.settings.chargerTriggerEnabled, onCheckedChange = vm::setCharger)
        } }

        // --- Bluetooth devices ---
        Card { Column(Modifier.padding(12.dp)) {
            Text("Car Bluetooth devices", style = MaterialTheme.typography.titleMedium)
            for ((name, mac) in bondedDevices(ctx)) {
                Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Checkbox(mac in ui.settings.carDeviceMacs, onCheckedChange = { vm.toggleDevice(mac) })
                    Text("$name ($mac)")
                }
            }
        } }
    }
}

@Composable
private fun PairingForm(onPair: (String, Int, String, Int) -> Unit) {
    var host by remember { mutableStateOf("127.0.0.1") }
    var pairPort by remember { mutableStateOf("") }
    var code by remember { mutableStateOf("") }
    var connectPort by remember { mutableStateOf("") }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("Wireless debugging → Pair device with code. Enter values below.")
        OutlinedTextField(host, { host = it }, label = { Text("Host") })
        OutlinedTextField(pairPort, { pairPort = it }, label = { Text("Pairing port") })
        OutlinedTextField(code, { code = it }, label = { Text("Pairing code") })
        OutlinedTextField(connectPort, { connectPort = it }, label = { Text("Connect port") })
        Button(onClick = {
            onPair(host, pairPort.toIntOrNull() ?: 0, code, connectPort.toIntOrNull() ?: 0)
        }) { Text("Pair & arm daemon") }
    }
}

private fun bondedDevices(ctx: Context): List<Pair<String, String>> = try {
    val mgr = ctx.getSystemService(BluetoothManager::class.java)
    mgr.adapter?.bondedDevices?.map { (it.name ?: "?") to it.address } ?: emptyList()
} catch (_: SecurityException) { emptyList() }
```

- [ ] **Step 3: Request runtime permissions in `MainActivity.kt`**

```kotlin
package com.stieneee.autohotspot.ui

import android.Manifest
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts

class MainActivity : ComponentActivity() {
    private val perms = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        perms.launch(arrayOf(
            Manifest.permission.BLUETOOTH_CONNECT,
            Manifest.permission.POST_NOTIFICATIONS,
        ))
        setContent { MainScreen() }
    }
}
```

- [ ] **Step 4: Build**

Run: `./gradlew :app:assembleDebug`
Expected: `BUILD SUCCESSFUL`.

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/stieneee/autohotspot/ui/
git commit -m "feat: configuration UI and view model"
```

---

## Task 12: On-device integration and empirical verification

This task has no unit tests — it is manual verification against the physical Pixel, and it resolves the two flagged unknowns (does `cmd wifi start-softap` work from shell UID on this device; does the daemon stay reachable with Wi-Fi off). Record findings in a new `docs/superpowers/notes/device-verification.md`.

**Files:**
- Create: `docs/superpowers/notes/device-verification.md`
- Possibly modify: `DaemonMain.java` / `DaemonLauncher.kt` based on findings.

- [ ] **Step 1: Install the app**

Run: `./gradlew :app:installDebug`
Expected: `Success`. Confirm app launches on the Pixel.

- [ ] **Step 2: Verify `cmd wifi start-softap` works from the ADB shell (shell UID)**

Run (with a real SSID/pass):
```bash
adb shell cmd wifi start-softap TestAP wpa2 testpass123 -b 2
adb shell cmd wifi is-softap-enabled
adb shell cmd wifi stop-softap
```
Expected: hotspot visibly turns on then off; `is-softap-enabled` reports enabled while on.
**If this fails from shell UID**, record the exact error and fall back to the daemon calling the framework `TetheringManager.startTethering` via reflection with `TETHER_PRIVILEGED` (shell holds it) — note this as a follow-up and stop for review.

- [ ] **Step 3: Pair and arm from within the app**

On the Pixel: Developer options → Wireless debugging → on. Note the **connect** IP:port shown on the main Wireless-debugging screen, and use **Pair device with pairing code** for the pairing IP:port + code. Enter host `127.0.0.1`, the pairing port, the code, and the connect port in the app; tap **Pair & arm daemon**.
Expected: "Daemon armed", status shows "running". Verify:
```bash
adb shell 'cat /proc/net/unix | grep auto_hotspot_daemon'   # abstract socket present
```

- [ ] **Step 4: Verify daemon toggles via the socket, independent of ADB**

With the daemon running, turn **off** Wireless debugging (kills ADB), then trigger a hotspot toggle through the app's live status/status probe (or temporarily add a debug "Test on/off" button). Expected: hotspot toggles with no active ADB connection — proving the abstract-socket path.

- [ ] **Step 5: Verify daemon survives with Wi-Fi off (the key limitation)**

Turn Wi-Fi off entirely. Confirm the abstract socket still responds (the daemon process is independent of Wi-Fi). Expected: toggles still work. Record the result — this is the behavior the whole design hinges on.

- [ ] **Step 6: End-to-end trigger tests**

- Select the car Bluetooth device in the app; connect to the car (or a stand-in bonded BT device); confirm hotspot turns on.
- Place the phone on the wireless charger; confirm hotspot turns on. Plug in via **cable**; confirm it does **not**.
- Disconnect all triggers; confirm hotspot turns off after the configured delay; re-trigger within the delay and confirm it stays on.
- With the hotspot enabled manually (not by the app), fire and clear a trigger; confirm the app never turns it off.

- [ ] **Step 7: Verify reboot behavior + fallback**

Reboot the phone. Before re-arming, fire a trigger with the daemon down; confirm the one-tap notification appears and opens tethering settings. Re-open the app on Wi-Fi, re-arm, confirm full automation returns.

- [ ] **Step 8: Record findings and commit**

```bash
git add docs/superpowers/notes/device-verification.md app/ daemon/
git commit -m "docs: on-device verification results; fixes from device testing"
```

---

## Self-Review

**Spec coverage:**
- Bluetooth trigger → Task 10 (receiver + classifier Task 4). ✓
- Wireless-charger-only trigger → Task 4 (`isWirelessCharge`) + Task 10. ✓
- Self-contained Shizuku-style privileges (no Shizuku app) → Tasks 8, 9. ✓ (library corrected to libadb-android; noted for user.)
- Silent hotspot toggle → Tasks 7, 8 (`cmd wifi start-softap`). ✓
- 5-min configurable off-timer → Task 3 + Task 10 (WorkManager) + Task 11 (slider). ✓
- Ownership / never kill manual hotspot → Task 3 tests + logic. ✓
- Notification fallback → Task 7 + Task 10 wiring + Task 12 verification. ✓
- No persistent foreground service for triggers → manifest receivers + short WorkManager jobs. ✓
- DataStore persistence surviving process death → Task 6. ✓
- UI single screen → Task 11. ✓
- Post-reboot limitation → Task 12 Step 7. ✓
- Pure-logic JVM unit tests → Tasks 3, 4, 5. ✓

**Deviations from spec (surface to user):**
1. `dadb` → `com.github.MuntashirAkon:libadb-android:3.1.1` (dadb cannot do wireless pairing).
2. `INTERNET` permission is required (localhost ADB TCP) — spec said "no internet permission".
3. Hotspot SSID/password/band are configured in-app because `cmd wifi start-softap` takes an explicit config; the app does not reuse the phone's saved hotspot profile.

**Placeholder scan:** The two `> Implementer note:` blocks (build-tools version in Task 8; exact libadb-android manager method names in Task 9) are genuine external-fact lookups the implementer must confirm against installed tooling and the resolved artifact, not hand-waved logic. Everything with runtime logic ships complete code.

**Type consistency:** `Hotspot.on(cfg)` takes `SoftApConfig` consistently (Tasks 7, 10). `AutoHotspotState`/`AppSettings` field names consistent across Tasks 2, 5, 6, 10. `StateMachine.Decision` used identically in Tasks 3 and 10. `HotspotResult.Unavailable` drives fallback in Task 10 and is defined in Task 7. ✓
