package com.framescope.monitor.adb

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * Finds the two short-lived ports Wireless Debugging advertises over mDNS.
 *
 * The pairing port exists only while the "Pair device with pairing code" sheet
 * is open. The connect port appears as soon as Wireless Debugging is on. Both
 * ports belong to the phone's own adbd, so the client always uses loopback.
 */
internal class WirelessAdbDiscovery(context: Context) {
    private val manager =
        context.applicationContext.getSystemService(Context.NSD_SERVICE) as NsdManager

    fun discover(serviceType: String, timeoutMs: Long): Int? {
        val found = AtomicReference<Int?>(null)
        val done = CountDownLatch(1)
        var started = false

        val resolve = object : NsdManager.ResolveListener {
            override fun onResolveFailed(serviceInfo: NsdServiceInfo?, errorCode: Int) {
                done.countDown()
            }

            override fun onServiceResolved(serviceInfo: NsdServiceInfo?) {
                val port = serviceInfo?.port?.takeIf { it in 1024..65535 }
                if (port != null) found.set(port)
                done.countDown()
            }
        }

        val discovery = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) = done.countDown()
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) = done.countDown()
            override fun onDiscoveryStarted(serviceType: String?) {
                started = true
            }

            override fun onDiscoveryStopped(serviceType: String?) = Unit

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null || done.count == 0L) return
                runCatching { manager.resolveService(serviceInfo, resolve) }
                    .onFailure { done.countDown() }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) = Unit
        }

        val ok = runCatching {
            manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, discovery)
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
        }.getOrDefault(false)
        if (started) runCatching { manager.stopServiceDiscovery(discovery) }
        return if (ok) found.get() else null
    }

    internal companion object {
        const val PAIRING = "_adb-tls-pairing._tcp."
        const val CONNECT = "_adb-tls-connect._tcp."
        const val TIMEOUT_MS = 12_000L
    }
}
