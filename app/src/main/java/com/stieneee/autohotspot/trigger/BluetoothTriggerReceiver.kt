package com.stieneee.autohotspot.trigger

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import android.os.Build
import com.stieneee.autohotspot.core.*
import com.stieneee.autohotspot.data.DataStoreSettingsRepository
import com.stieneee.autohotspot.privilege.PrivilegedSession
import kotlinx.coroutines.runBlocking

class BluetoothTriggerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val active = when (intent.action) {
            BluetoothDevice.ACTION_ACL_CONNECTED -> true
            BluetoothDevice.ACTION_ACL_DISCONNECTED -> false
            else -> return
        }
        val device: BluetoothDevice? = extractDevice(intent)
        val repo = DataStoreSettingsRepository(context.applicationContext)
        val pending = goAsync()
        Thread {
            try {
                runBlocking {
                    val macs = repo.current().carDeviceMacs
                    if (matchesCarDevice(device?.address, macs)) {
                        TriggerDispatcher(context.applicationContext, repo,
                            PrivilegedSession.create(context.applicationContext))
                            .onEvent(TriggerEvent(TriggerSource.BLUETOOTH, active))
                    }
                }
            } catch (e: Exception) {
                // A storage or WorkManager error must not crash the process (plain thread).
                Log.w("BluetoothTrigger", "Trigger handling failed", e)
            } finally { pending.finish() }
        }.start()
    }

    private fun extractDevice(intent: Intent): BluetoothDevice? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
        }
}
