package com.vidgrab.app

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo

private const val SERVICE_TYPE = "_vidgrab._tcp."

data class DiscoveredDevice(
    val serviceName: String,
    val host: String,
    val port: Int,
    val deviceId: String,
    val platform: String,
    val fingerprint: String, // public identity; verified again over TLS anyway
)

/**
 * mDNS/NSD discovery. Advertised data (name, host, port, fingerprint) is
 * UNTRUSTED reachability information: any LAN peer can publish it. Trust
 * comes only from the TLS fingerprint comparison in SendClient.
 */
class Nsd(context: Context) {

    private val manager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
    private var registrationListener: NsdManager.RegistrationListener? = null
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val found = mutableMapOf<String, DiscoveredDevice>()
    var onDevicesChanged: ((List<DiscoveredDevice>) -> Unit)? = null
    /** What the phone's own mDNS is doing, for the on-screen diagnostics line (plain facts, no guesses). */
    @Volatile var registerState = "not started"
    @Volatile var discoveryState = "not started"
    var onRegisterState: ((String) -> Unit)? = null

    fun advertise(name: String, port: Int, deviceId: String, fingerprint: String) {
        stopAdvertising()
        val info = NsdServiceInfo().apply {
            serviceName = name
            serviceType = SERVICE_TYPE
            setPort(port)
            setAttribute("v", "2")
            setAttribute("id", deviceId)
            setAttribute("platform", "android")
            setAttribute("fp", fingerprint)
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(info: NsdServiceInfo?, errorCode: Int) { registerState = "failed (code $errorCode)"; onRegisterState?.invoke(registerState) }
            override fun onUnregistrationFailed(info: NsdServiceInfo?, errorCode: Int) {}
            override fun onServiceRegistered(info: NsdServiceInfo?) { registerState = "yes"; onRegisterState?.invoke(registerState) }
            override fun onServiceUnregistered(info: NsdServiceInfo?) {}
        }
        registrationListener = listener
        registerState = "registering"
        manager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    fun stopAdvertising() {
        registrationListener?.let {
            try { manager.unregisterService(it) } catch (_: Exception) {}
        }
        registrationListener = null
    }

    fun startDiscovery() {
        stopDiscovery()
        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) { discoveryState = "failed to start (code $errorCode)" }
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) { discoveryState = "running" }
            override fun onDiscoveryStopped(serviceType: String?) {}
            override fun onServiceFound(info: NsdServiceInfo?) {
                info ?: return
                enqueueResolve(info, 0)
            }
            override fun onServiceLost(info: NsdServiceInfo?) {
                info ?: return
                synchronized(found) { found.remove(info.serviceName) }
                onDevicesChanged?.invoke(devices())
            }
        }
        discoveryListener = listener
        discoveryState = "starting"
        manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener)
    }

    // Android resolves ONE service at a time: a second resolveService while one is running fails at once with
    // FAILURE_ALREADY_ACTIVE, and the old code dropped that failure silently, so a device found at the same moment as
    // another never reached the list. Resolves now run one after another, and a failed one is tried again a few times.
    private val resolveQueue = java.util.ArrayDeque<Pair<NsdServiceInfo, Int>>()
    private var resolving = false
    private val handler = android.os.Handler(android.os.Looper.getMainLooper())

    private fun enqueueResolve(info: NsdServiceInfo, tries: Int) {
        synchronized(resolveQueue) { resolveQueue.add(info to tries) }
        pumpResolve()
    }

    private fun pumpResolve() {
        val next = synchronized(resolveQueue) {
            if (resolving) return
            val n = resolveQueue.poll() ?: return
            resolving = true
            n
        }
        val (info, tries) = next
        fun finish() { synchronized(resolveQueue) { resolving = false }; pumpResolve() }
        try {
            manager.resolveService(info, object : NsdManager.ResolveListener {
                override fun onResolveFailed(failed: NsdServiceInfo?, errorCode: Int) {
                    if (tries < 3) handler.postDelayed({ enqueueResolve(info, tries + 1) }, 600L * (tries + 1))
                    finish()
                }
                override fun onServiceResolved(resolved: NsdServiceInfo?) {
                    if (resolved != null) {
                        val host = resolved.host?.hostAddress
                        if (host != null) {
                            val attrs = resolved.attributes
                            val device = DiscoveredDevice(
                                serviceName = resolved.serviceName,
                                host = host,
                                port = resolved.port,
                                deviceId = attrs["id"]?.let { String(it) } ?: "",
                                platform = attrs["platform"]?.let { String(it) } ?: "",
                                fingerprint = attrs["fp"]?.let { String(it) } ?: "",
                            )
                            synchronized(found) { found[resolved.serviceName] = device }
                            onDevicesChanged?.invoke(devices())
                        }
                    }
                    finish()
                }
            })
        } catch (_: Exception) { finish() }
    }

    fun stopDiscovery() {
        synchronized(resolveQueue) { resolveQueue.clear() }
        discoveryListener?.let {
            try { manager.stopServiceDiscovery(it) } catch (_: Exception) {}
        }
        discoveryListener = null
    }

    fun devices(): List<DiscoveredDevice> = synchronized(found) { found.values.toList() }

    fun close() {
        stopAdvertising()
        stopDiscovery()
    }
}
