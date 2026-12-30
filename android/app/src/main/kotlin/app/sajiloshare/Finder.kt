package app.sajiloshare

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import app.halostudio.capture.mirror.MirrorProtocol
import java.net.Inet4Address

/** Finds phones with Sajilo Live open on the same Wi-Fi. Everything happens on the main thread. */
class Finder(context: Context, private val changed: () -> Unit) {
    var found = emptyList<Target>(); private set
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private val main = Handler(Looper.getMainLooper())
    private var listener: NsdManager.DiscoveryListener? = null
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var busy = false

    fun start() {
        if (listener != null || nsd == null) return
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) {}
            override fun onDiscoveryStopped(type: String) {}
            override fun onStartDiscoveryFailed(type: String, code: Int) { main.post { listener = null } }
            override fun onStopDiscoveryFailed(type: String, code: Int) {}
            override fun onServiceFound(i: NsdServiceInfo) { main.post { waiting.add(i); next() } }
            override fun onServiceLost(i: NsdServiceInfo) { main.post { found = found.filterNot { it.name == i.serviceName }; changed() } }
        }
        listener = l
        runCatching { nsd!!.discoverServices(MirrorProtocol.SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, l) }.onFailure { listener = null }
    }

    fun stop() {
        listener?.let { l -> runCatching { nsd?.stopServiceDiscovery(l) } }
        listener = null; waiting.clear(); found = emptyList()
    }

    /** Older Android looks up one address at a time. */
    @Suppress("DEPRECATION")
    private fun next() {
        if (busy) return
        val i = waiting.removeFirstOrNull() ?: return
        busy = true
        runCatching {
            nsd!!.resolveService(i, object : NsdManager.ResolveListener {
                override fun onResolveFailed(i: NsdServiceInfo, code: Int) { main.post { busy = false; next() } }
                override fun onServiceResolved(i: NsdServiceInfo) {
                    val a = if (Build.VERSION.SDK_INT >= 34) i.hostAddresses.firstOrNull { it is Inet4Address } ?: i.hostAddresses.firstOrNull() else i.host
                    val t = a?.hostAddress?.let { Target(i.serviceName, it, i.port) }
                    main.post {
                        if (t != null && listener != null) { found = (found.filterNot { it.name == t.name } + t).sortedBy { it.name }; changed() }
                        busy = false; next()
                    }
                }
            })
        }.onFailure { busy = false }
    }
}
