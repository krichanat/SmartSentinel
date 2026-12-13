package com.smartsentinel.data

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.Executors

/**
 * Finds hubs on the local network through mDNS (service "_sentinel._tcp", advertised by the firmware).
 * Works without internet: it only needs the home router (or the hub's own Wi-Fi).
 * Emits the current set of host addresses.
 */
class HubDiscovery(context: Context) {
    private val nsd = context.getSystemService(NsdManager::class.java)

    fun hosts(): Flow<Set<String>> = callbackFlow {
        val found = java.util.concurrent.ConcurrentHashMap<String, String>()
        val infoCallbacks = mutableMapOf<String, NsdManager.ServiceInfoCallback>()

        fun publish() = trySend(found.values.toSet())

        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) { close() }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}

            override fun onServiceFound(service: NsdServiceInfo) {
                val name = service.serviceName
                if (Build.VERSION.SDK_INT >= 34) {
                    // Android 14+: the callback keeps the address up to date.
                    val cb = object : NsdManager.ServiceInfoCallback {
                        override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {}
                        override fun onServiceUpdated(info: NsdServiceInfo) {
                            info.hostAddresses.firstOrNull { it is java.net.Inet4Address }?.hostAddress?.let {
                                found[name] = it
                                publish()
                            }
                        }
                        override fun onServiceLost() { found.remove(name); publish() }
                        override fun onServiceInfoCallbackUnregistered() {}
                    }
                    // The hub re-announces itself (e.g. after a reboot): keep the one callback we have.
                    synchronized(infoCallbacks) {
                        if (name in infoCallbacks) return
                        infoCallbacks[name] = cb
                    }
                    nsd.registerServiceInfoCallback(service, executor, cb)
                } else {
                    @Suppress("DEPRECATION")
                    nsd.resolveService(service, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
                        override fun onServiceResolved(info: NsdServiceInfo) {
                            @Suppress("DEPRECATION")
                            info.host?.hostAddress?.let { found[name] = it; publish() }
                        }
                    })
                }
            }

            override fun onServiceLost(service: NsdServiceInfo) {
                found.remove(service.serviceName)
                publish()
            }
        }
        nsd.discoverServices("_sentinel._tcp", NsdManager.PROTOCOL_DNS_SD, listener)
        awaitClose {
            runCatching { nsd.stopServiceDiscovery(listener) }
            synchronized(infoCallbacks) { infoCallbacks.values.forEach { runCatching { nsd.unregisterServiceInfoCallback(it) } } }
            // The executor is not shut down: NsdManager can still deliver queued callbacks after
            // unregistering, and a terminated executor makes it throw on its ConnectivityThread (app crash).
        }
    }

    private companion object {
        /** One long-lived thread for all NSD callbacks. */
        val executor: java.util.concurrent.Executor = Executors.newSingleThreadExecutor()
    }
}
