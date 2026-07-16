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
