package com.stieneee.autohotspot.ui

import android.bluetooth.BluetoothManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.stieneee.autohotspot.privilege.ArmState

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

        // --- Privilege / arm status ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusSection(ui, vm, ctx)
        } }

        // --- Hotspot config ---
        Card { Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Hotspot", style = MaterialTheme.typography.titleMedium)
            Text(
                "The app toggles your phone's existing hotspot (no SSID/password needed). " +
                    "These fields are an optional fallback: they're only used if this device " +
                    "won't let the app toggle the saved hotspot directly.",
                style = MaterialTheme.typography.bodySmall,
            )
            var ssid by remember(ui.settings.hotspotSsid) { mutableStateOf(ui.settings.hotspotSsid) }
            var pass by remember(ui.settings.hotspotPassword) { mutableStateOf(ui.settings.hotspotPassword) }
            OutlinedTextField(ssid, { ssid = it }, label = { Text("SSID") })
            OutlinedTextField(pass, { pass = it }, label = { Text("Password (blank = open)") })
            Button(onClick = { vm.setHotspot(ssid, pass, ui.settings.hotspotBand) }) { Text("Save hotspot") }
        } }

        // --- Off delay ---
        Card { Column(Modifier.padding(12.dp)) {
            // Live value so dragging the slider updates only local state; commit to
            // DataStore once, when the drag finishes (not on every tick).
            var delay by remember(ui.settings.offDelayMinutes) {
                mutableFloatStateOf(ui.settings.offDelayMinutes.toFloat())
            }
            Text("Off delay: ${delay.toInt()} min")
            Slider(
                value = delay,
                onValueChange = { delay = it },
                onValueChangeFinished = { vm.setDelay(delay.toInt()) },
                valueRange = 0f..30f, steps = 29,
            )
        } }

        // --- Charger trigger ---
        Card { Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Wireless charger trigger", Modifier.weight(1f))
            Switch(ui.settings.chargerTriggerEnabled, onCheckedChange = vm::setCharger)
        } }

        // --- Bluetooth devices ---
        Card { Column(Modifier.padding(12.dp)) {
            Text("Car Bluetooth devices", style = MaterialTheme.typography.titleMedium)
            for ((name, mac) in bondedDevices(ctx)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(mac in ui.settings.carDeviceMacs, onCheckedChange = { vm.toggleDevice(mac) })
                    Text("$name ($mac)")
                }
            }
        } }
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
            PairingSection(ui, vm, ctx)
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

    // Surface the latest human-readable message under every non-armed state (armed already says
    // "Ready"). Avoid duplicating it for Failed, which prints it inline above.
    if (state !is ArmState.Armed && state !is ArmState.Failed) {
        ui.message?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/**
 * Code-only pairing flow. "Pair device" starts mDNS discovery of the pairing endpoint so the user
 * types only the 6-digit code once the endpoint is found.
 */
@Composable
private fun PairingSection(ui: UiState, vm: MainViewModel, ctx: Context) {
    Text(
        "In Settings ▸ Developer options ▸ Wireless debugging, tap " +
            "'Pair device with pairing code'.",
        style = MaterialTheme.typography.bodySmall,
    )
    OutlinedButton(onClick = { openDeveloperOptions(ctx) }) { Text("Open Developer options") }

    when (ui.pairing) {
        PairingUi.Idle -> {
            Button(onClick = vm::beginPairing) { Text("Pair device") }
        }

        PairingUi.Discovering -> {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("Waiting for the Pair dialog…")
            }
        }

        PairingUi.AwaitingCode -> {
            var code by remember { mutableStateOf("") }
            OutlinedTextField(
                value = code,
                onValueChange = { code = it.filter(Char::isDigit).take(6) },
                label = { Text("6-digit pairing code") },
                singleLine = true,
            )
            Button(
                onClick = { vm.submitPairingCode(code) },
                enabled = code.length == 6,
            ) { Text("Pair") }
            // The pairing endpoint can go stale (Pair dialog closed / rotated); let the user
            // reset discovery and start over without leaving the screen.
            OutlinedButton(onClick = vm::cancelPairing) { Text("Restart pairing") }
        }

        PairingUi.Working -> {
            Row(verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CircularProgressIndicator(Modifier.size(20.dp))
                Text("Pairing…")
            }
            OutlinedButton(onClick = vm::cancelPairing) { Text("Cancel") }
        }
    }
}

private fun bondedDevices(ctx: Context): List<Pair<String, String>> = try {
    val mgr = ctx.getSystemService(BluetoothManager::class.java)
    mgr.adapter?.bondedDevices?.map { (it.name ?: "?") to it.address } ?: emptyList()
} catch (_: SecurityException) { emptyList() }
