package org.ushastoe.atvremote.net

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Finds Android TV devices advertising the remote service over mDNS.
 *
 * Discovery is a convenience only — a device can always be reached by typing its IP,
 * which matters on networks where multicast is filtered.
 */
class Discovery(context: Context) {

    data class Device(val name: String, val host: String, val port: Int)

    private val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    fun devices(): Flow<List<Device>> = callbackFlow {
        val found = LinkedHashMap<String, Device>()

        // NsdManager on older releases handles a single resolve at a time and answers
        // "already active" for anything overlapping, so resolves are queued.
        val queue = ArrayDeque<NsdServiceInfo>()
        var resolving = false
        val lock = Any()

        fun publish() = trySend(found.values.sortedBy { it.name })

        lateinit var resolveNext: () -> Unit

        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                Log.d(TAG, "resolve failed for ${serviceInfo.serviceName}: $errorCode")
                synchronized(lock) { resolving = false }
                resolveNext()
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo) {
                val address = serviceInfo.hostAddress()
                if (address != null) {
                    synchronized(lock) {
                        found[serviceInfo.serviceName] =
                            Device(serviceInfo.serviceName, address, serviceInfo.port)
                    }
                    publish()
                }
                synchronized(lock) { resolving = false }
                resolveNext()
            }
        }

        resolveNext = {
            val next = synchronized(lock) {
                if (resolving) null else queue.removeFirstOrNull()?.also { resolving = true }
            }
            if (next != null) {
                @Suppress("DEPRECATION")
                runCatching { nsdManager.resolveService(next, resolveListener) }
                    .onFailure {
                        synchronized(lock) { resolving = false }
                        Log.d(TAG, "resolveService threw: ${it.message}")
                    }
            }
        }

        val discoveryListener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "discovery could not start: $errorCode")
                close()
            }

            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) = Unit

            override fun onDiscoveryStarted(serviceType: String) = Unit

            override fun onDiscoveryStopped(serviceType: String) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                synchronized(lock) { queue.addLast(serviceInfo) }
                resolveNext()
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                synchronized(lock) { found.remove(serviceInfo.serviceName) }
                publish()
            }
        }

        nsdManager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener)
        awaitClose {
            runCatching { nsdManager.stopServiceDiscovery(discoveryListener) }
        }
    }

    @Suppress("DEPRECATION")
    private fun NsdServiceInfo.hostAddress(): String? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            hostAddresses.firstOrNull()?.hostAddress
        } else {
            host?.hostAddress
        }

    private companion object {
        const val TAG = "Discovery"
        const val SERVICE_TYPE = "_androidtvremote2._tcp."
    }
}
