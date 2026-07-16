package com.stieneee.autohotspot.privilege

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume

/**
 * Discovers wireless-debugging mDNS/NSD service endpoints via Android's [NsdManager].
 *
 * The pairing service (`_adb-tls-pairing._tcp`) is only advertised while the user has the
 * "Pair device with pairing code" dialog open in Developer options, so discovery is expected to
 * time out unless that dialog is on screen — the UI layer starts discovery when the user taps
 * "Pair". libadb-android's own [AdbManager.autoConnect] already covers `_adb-tls-connect._tcp`,
 * so only pairing discovery is needed here.
 */
object PairingDiscovery {

    private const val PAIRING_SERVICE_TYPE = "_adb-tls-pairing._tcp"

    /** A resolved advertised endpoint (host + port). */
    data class Endpoint(val host: String, val port: Int)

    /**
     * Discover and resolve the first `_adb-tls-pairing._tcp` endpoint, or fail after [timeoutMs].
     * Discovery is always stopped before returning.
     */
    suspend fun discoverPairingEndpoint(context: Context, timeoutMs: Long = 30_000): Result<Endpoint> =
        withContext(Dispatchers.IO) {
            runCatching {
                withTimeoutOrNull(timeoutMs) {
                    discover(context, PAIRING_SERVICE_TYPE)
                } ?: throw java.util.concurrent.TimeoutException(
                    "No $PAIRING_SERVICE_TYPE service resolved within ${timeoutMs}ms"
                )
            }
        }

    /**
     * Suspends until the first service of [serviceType] is discovered and resolved to a host+port.
     * Discovery is torn down when the coroutine completes or is cancelled (e.g. by a timeout).
     */
    private suspend fun discover(context: Context, serviceType: String): Endpoint =
        suspendCancellableCoroutine { cont ->
            val nsd = context.applicationContext
                .getSystemService(Context.NSD_SERVICE) as NsdManager
            // Guards against resolving/resuming more than once across the many callbacks.
            val resolving = AtomicBoolean(false)
            val done = AtomicBoolean(false)
            // Guards the single stopServiceDiscovery: discovery must be torn down on EVERY
            // terminal path (success, failure, cancellation) but only once, never twice.
            val stopped = AtomicBoolean(false)

            lateinit var discoveryListener: NsdManager.DiscoveryListener
            val stopDiscovery = {
                if (stopped.compareAndSet(false, true)) {
                    runCatching { nsd.stopServiceDiscovery(discoveryListener) }
                }
            }

            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {}

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    // Only kick off one resolve at a time; the resolve callback finishes the job.
                    if (resolving.compareAndSet(false, true)) {
                        nsd.resolveService(
                            serviceInfo,
                            resolveListener(cont, resolving, done, stopDiscovery),
                        )
                    }
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {}

                override fun onDiscoveryStopped(serviceType: String) {}

                override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                    if (done.compareAndSet(false, true) && cont.isActive) {
                        // Failure is a terminal path too: stop discovery before resuming.
                        stopDiscovery()
                        cont.resumeWith(
                            Result.failure(
                                java.io.IOException("startDiscovery failed: error $errorCode")
                            )
                        )
                    }
                }

                override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            }

            nsd.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discoveryListener)

            // Cancellation path (e.g. a withTimeoutOrNull timeout cancels this coroutine).
            cont.invokeOnCancellation { stopDiscovery() }
        }

    private fun resolveListener(
        cont: CancellableContinuation<Endpoint>,
        resolving: AtomicBoolean,
        done: AtomicBoolean,
        stopDiscovery: () -> Unit,
    ) = object : NsdManager.ResolveListener {
        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
            // Allow a later onServiceFound to try again while discovery is still running.
            resolving.set(false)
        }

        @Suppress("DEPRECATION") // host/port on NsdServiceInfo; fine for a one-shot resolve.
        override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
            if (done.compareAndSet(false, true) && cont.isActive) {
                val host = serviceInfo.host?.hostAddress
                val port = serviceInfo.port
                if (host == null || port <= 0) {
                    done.set(false)
                    resolving.set(false)
                    return
                }
                // Success is a terminal path: resume() does NOT fire invokeOnCancellation,
                // so tear down discovery here or the NsdManager listener leaks forever.
                stopDiscovery()
                cont.resume(Endpoint(host, port))
            }
        }
    }
}
