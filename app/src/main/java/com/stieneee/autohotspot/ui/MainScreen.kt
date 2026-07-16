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
