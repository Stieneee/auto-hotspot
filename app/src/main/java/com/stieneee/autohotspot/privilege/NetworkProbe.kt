package com.stieneee.autohotspot.privilege

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.stieneee.autohotspot.core.ReadinessPolicy
import java.net.Inet4Address

interface NetworkProbe {
    fun onWifi(): Boolean
    /** Hashed identity of the active network, or null without an IPv4 default gateway. */
    fun fingerprint(): String?
}

class SystemNetworkProbe(context: Context) : NetworkProbe {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun onWifi(): Boolean {
        val net = cm.activeNetwork ?: return false
        return cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
    }

    override fun fingerprint(): String? {
        val net = cm.activeNetwork ?: return null
        if (cm.getNetworkCapabilities(net)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) return null
        val props = cm.getLinkProperties(net) ?: return null
        val gateway = props.routes
            .firstOrNull { it.isDefaultRoute && it.gateway is Inet4Address }
            ?.gateway?.hostAddress
        val prefix = props.linkAddresses.firstOrNull { it.address is Inet4Address }?.prefixLength
        return ReadinessPolicy.fingerprint(gateway, prefix, props.dnsServers.mapNotNull { it.hostAddress })
    }
}
