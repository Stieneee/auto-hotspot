package com.stieneee.autohotspot.ui

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stieneee.autohotspot.core.ActivityEvent
import com.stieneee.autohotspot.privilege.ArmState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MainScreen(vm: MainViewModel = viewModel()) {
    val ui by vm.uiState.collectAsState()
    val activity by vm.activity.collectAsState()
    val ctx = LocalContext.current
    val scroll = rememberScrollState()

    // When the app returns to the foreground (e.g. after the user pairs via the notification while
    // the pair dialog was open), re-check arm status so the status card flips to Ready once armed.
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { vm.onResumed() }

    Column(
        Modifier.fillMaxSize().padding(16.dp).verticalScroll(scroll),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Auto-Hotspot", style = MaterialTheme.typography.headlineSmall)

        // --- Status ---
        Card(Modifier.fillMaxWidth()) { Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("Status", style = MaterialTheme.typography.titleMedium)
            StatusSection(ui, vm, ctx)
        } }

        // --- Hotspot config ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Hotspot", style = MaterialTheme.typography.titleMedium)
            Text(
                "The app toggles your phone's existing hotspot — no SSID or password needed.",
                style = MaterialTheme.typography.bodySmall,
            )
            // The SSID/password fields are only a per-device fallback, so keep them collapsed.
            var showFallback by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clickable { showFallback = !showFallback },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Custom hotspot fallback", Modifier.weight(1f))
                Text(if (showFallback) "▾" else "▸", style = MaterialTheme.typography.titleMedium)
            }
            if (showFallback) {
                Text(
                    "Only used if this device won't let the app toggle the saved hotspot directly.",
                    style = MaterialTheme.typography.bodySmall,
                )
                var ssid by remember(ui.settings.hotspotSsid) { mutableStateOf(ui.settings.hotspotSsid) }
                var pass by remember(ui.settings.hotspotPassword) { mutableStateOf(ui.settings.hotspotPassword) }
                OutlinedTextField(ssid, { ssid = it }, label = { Text("SSID") })
                OutlinedTextField(pass, { pass = it }, label = { Text("Password (blank = open)") })
                Button(onClick = { vm.setHotspot(ssid, pass, ui.settings.hotspotBand) }) {
                    Text("Save hotspot")
                }
            }
        } }

        // --- Turn On (triggers that enable the hotspot) ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Turn On", style = MaterialTheme.typography.titleMedium)
            Text("Enable the hotspot when:", style = MaterialTheme.typography.bodySmall)

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("On a wireless charger", Modifier.weight(1f))
                Switch(ui.settings.chargerTriggerEnabled, onCheckedChange = vm::setCharger)
            }

            // Car Bluetooth devices (collapsible).
            var expanded by remember { mutableStateOf(false) }
            val selectedCount = ui.settings.carDeviceMacs.size
            Row(
                Modifier.fillMaxWidth().clickable { expanded = !expanded },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text("Connected to a car Bluetooth device")
                    Text(
                        if (selectedCount == 0) "None selected" else "$selectedCount selected",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(if (expanded) "▾" else "▸", style = MaterialTheme.typography.titleMedium)
            }
            if (expanded) {
                val devices = bondedDevices(ctx)
                if (devices.isEmpty()) {
                    Text("No paired Bluetooth devices found.", style = MaterialTheme.typography.bodySmall)
                } else {
                    for ((name, mac) in devices) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                mac in ui.settings.carDeviceMacs,
                                onCheckedChange = { vm.toggleDevice(mac) },
                            )
                            Text("$name ($mac)")
                        }
                    }
                }
            }
        } }

        // --- Turn Off (delay after all triggers clear) ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Turn Off", style = MaterialTheme.typography.titleMedium)
            // Live value so dragging the slider updates only local state; commit to
            // DataStore once, when the drag finishes (not on every tick).
            var delay by remember(ui.settings.offDelayMinutes) {
                mutableFloatStateOf(ui.settings.offDelayMinutes.toFloat())
            }
            Text(
                "Disable the hotspot ${delay.toInt()} min after every trigger clears.",
                style = MaterialTheme.typography.bodySmall,
            )
            Slider(
                value = delay,
                onValueChange = { delay = it },
                onValueChangeFinished = { vm.setDelay(delay.toInt()) },
                valueRange = 0f..30f, steps = 29,
            )
        } }

        // --- Activity (collapsible log of recent events) ---
        Card(Modifier.fillMaxWidth()) { Column(
            Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            var showActivity by remember { mutableStateOf(false) }
            Row(
                Modifier.fillMaxWidth().clickable { showActivity = !showActivity },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Activity", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                Text(if (showActivity) "▾" else "▸", style = MaterialTheme.typography.titleMedium)
            }
            if (showActivity) {
                if (activity.isEmpty()) {
                    Text("No activity yet.", style = MaterialTheme.typography.bodySmall)
                } else {
                    // Render the most recent rows directly (capped for perf) — the outer Column
                    // already scrolls, so avoid a nested same-direction scroller here.
                    for (e in activity.take(50)) ActivityRow(e)
                    OutlinedButton(onClick = vm::clearActivity) { Text("Clear") }
                }
            }
        } }
    }
}

private val activityTimeFormat = SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault())

@Composable
private fun ActivityRow(e: ActivityEvent) {
    Column(Modifier.fillMaxWidth()) {
        Text(activityTimeFormat.format(Date(e.epochMillis)), style = MaterialTheme.typography.bodySmall)
        Text("${e.type.name.lowercase()} · ${e.message}", style = MaterialTheme.typography.bodyMedium)
    }
}

/**
 * Status card body, driven by [UiState.armState]. Shows "Ready" when armed, a one-tap deep-link
 * when wireless debugging must be turned on, and the code-only pairing section when the device
 * is not paired.
 */
@Composable
private fun StatusSection(ui: UiState, vm: MainViewModel, ctx: Context) {
    val state = ui.armState
    when (state) {
        is ArmState.Armed -> {
            Text("✓ Ready — hotspot control active", style = MaterialTheme.typography.titleMedium)
        }

        is ArmState.NeedsWirelessDebugging -> {
            Text("Turn on Wireless debugging to finish", style = MaterialTheme.typography.titleMedium)
            Button(onClick = { openDeveloperOptions(ctx) }) {
                Text("Open Wireless debugging settings")
            }
            OutlinedButton(onClick = vm::autoArm) { Text("Re-arm") }
        }

        is ArmState.NeedsPairing -> {
            Text("Pair this device to continue", style = MaterialTheme.typography.titleMedium)
        }

        is ArmState.Failed -> {
            Text("Could not arm the daemon", style = MaterialTheme.typography.titleMedium)
            ui.message?.let { Text(it) }
            OutlinedButton(onClick = vm::autoArm) { Text("Re-arm") }
        }

        null -> {
            // autoArm() still in flight on first open.
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("Checking status…")
            }
            // Never-paired devices land here after a Failed/NeedsPairing too, but while null we
            // just wait; the message (if any) is still worth showing.
        }
    }

    // Show the notification pairing flow whenever the device needs pairing, or the user has an
    // in-progress pairing (posted the notification) regardless of the last arm classification.
    if (state !is ArmState.Armed &&
        (state is ArmState.NeedsPairing || ui.pairing == PairingUi.AwaitingCodeViaNotification)
    ) {
        PairingSection(ui, vm, ctx)
    }

    // Surface the latest human-readable message under every non-armed state (armed already says
    // "Ready"). Avoid duplicating it for Failed, which prints it inline above.
    if (state !is ArmState.Armed && state !is ArmState.Failed) {
        ui.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/**
 * Notification-based pairing flow. The 6-digit code is typed into a direct-reply notification (not
 * an in-app field) because the system pair dialog only advertises its mDNS pairing service while it
 * is foreground — so the user must keep it open and type the code from the notification shade,
 * without switching back to this app until the notification says paired.
 */
@Composable
private fun PairingSection(ui: UiState, vm: MainViewModel, ctx: Context) {
    Text("To pair this device:", style = MaterialTheme.typography.bodyMedium)
    Text(
        "1. Tap \"Pair device\" below (posts a notification).",
        style = MaterialTheme.typography.bodySmall,
    )
    Text(
        "2. Open Settings ▸ Developer options ▸ Wireless debugging ▸ " +
            "\"Pair device with pairing code\".",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = { openDeveloperOptions(ctx) }) { Text("Open Developer options") }
    Text(
        "3. Pull down the notification shade and type the 6-digit code into the Auto-Hotspot " +
            "notification. Keep the pair dialog open — don't switch back to this app until it " +
            "says paired.",
        style = MaterialTheme.typography.bodySmall,
    )

    when (ui.pairing) {
        PairingUi.Idle -> {
            Button(onClick = vm::beginPairing) { Text("Pair device") }
        }

        PairingUi.AwaitingCodeViaNotification -> {
            Text(
                "Waiting for the code from your notification…",
                style = MaterialTheme.typography.bodyMedium,
            )
            OutlinedButton(onClick = vm::cancelPairing) { Text("Cancel") }
        }
    }
}

private fun bondedDevices(ctx: Context): List<Pair<String, String>> = try {
    val mgr = ctx.getSystemService(BluetoothManager::class.java)
    mgr.adapter?.bondedDevices?.map { (it.name ?: "?") to it.address } ?: emptyList()
} catch (_: SecurityException) { emptyList() }
