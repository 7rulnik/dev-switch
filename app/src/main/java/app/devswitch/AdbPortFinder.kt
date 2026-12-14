package app.devswitch

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.InetAddress

/**
 * Finds the port wireless debugging listens on. adbd picks a random one and apps cannot read it
 * directly, but adbd advertises it over mDNS: look for this phone's own `_adb-tls-connect._tcp` service.
 * Callbacks arrive on the main thread.
 */
class AdbPortFinder(context: Context, private val onPort: (Int) -> Unit) {
    private val context = context.applicationContext
    private val nsd = context.getSystemService(NsdManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val queue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var listener: NsdManager.DiscoveryListener? = null

    fun start() {
        if (listener != null || nsd == null) return
        val discovery = object : NsdManager.DiscoveryListener {
            override fun onServiceFound(info: NsdServiceInfo) {
                main.post { enqueue(info) }
            }

            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "mDNS discovery failed: $errorCode")
                main.post { if (listener === this) listener = null }
            }

            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
        }
        listener = discovery
        nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discovery)
    }

    fun stop() {
        listener?.let { runCatching { nsd?.stopServiceDiscovery(it) } }
        listener = null
        queue.clear()
    }

    // Before Android 14 NsdManager resolves one service at a time, so take them in turn.
    private fun enqueue(info: NsdServiceInfo) {
        if (listener == null) return
        queue.addLast(info)
        resolveNext()
    }

    private fun resolveNext() {
        if (resolving || listener == null) return
        val info = queue.removeFirstOrNull() ?: return
        resolving = true
        @Suppress("DEPRECATION") // registerServiceInfoCallback is API 34+ and needs more plumbing.
        nsd?.resolveService(info, object : NsdManager.ResolveListener {
            override fun onServiceResolved(resolved: NsdServiceInfo) {
                main.post {
                    resolving = false
                    @Suppress("DEPRECATION")
                    val host = resolved.host
                    Log.d(TAG, "resolved ${resolved.serviceName} at $host:${resolved.port}")
                    if (listener != null && host != null && isOwn(host)) onPort(resolved.port)
                    resolveNext()
                }
            }

            override fun onResolveFailed(failed: NsdServiceInfo, errorCode: Int) {
                main.post {
                    resolving = false
                    resolveNext()
                }
            }
        })
    }

    /** Other phones on the network advertise the same service; ours resolves to one of our own addresses. */
    private fun isOwn(host: InetAddress): Boolean {
        if (host.isLoopbackAddress) return true
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return false
        @Suppress("DEPRECATION")
        return cm.allNetworks.any { network ->
            cm.getLinkProperties(network)?.linkAddresses.orEmpty().any { it.address == host }
        }
    }

    private companion object {
        const val TAG = "DevSwitch"
        const val SERVICE_TYPE = "_adb-tls-connect._tcp"
    }
}
