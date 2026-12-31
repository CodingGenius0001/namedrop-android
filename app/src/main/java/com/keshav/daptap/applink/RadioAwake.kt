package com.keshav.daptap.applink

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PublishConfig
import android.net.wifi.aware.PublishDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.Looper

/** Asks Android to keep the Wi-Fi radio awake during a swap. Whether Samsung's Apple link listens is what the logs tell. */
class RadioAwake(private val context: Context, private val log: (String) -> Unit) {
    private val lock by lazy {
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        context.getSystemService(WifiManager::class.java)?.createWifiLock(mode, "daptap:swap")?.apply { setReferenceCounted(false) }
    }
    private var session: WifiAwareSession? = null
    /** Raised when the swap ends: a session Android hands over late is closed at once. */
    private var generation = 0

    fun lock() { runCatching { lock?.acquire() }.onFailure { log("radio: no Wi-Fi lock (${it.message})") } }

    /**
     * Our own Wi-Fi Aware session in "instant communication" mode, in which Android keeps the Aware radio on instead
     * of waking it for short windows. Could disturb Samsung's link, so it's only tried once that has stalled.
     */
    @Synchronized
    fun instantAware() {
        if (Build.VERSION.SDK_INT < 33) return
        if (context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED) {
            log("radio: Wi-Fi Aware instant mode needs the Nearby devices permission"); return
        }
        val mine = ++generation
        runCatching {
            val am = context.getSystemService(WifiAwareManager::class.java) ?: return
            val supported = am.characteristics?.isInstantCommunicationModeSupported == true
            log("radio: Wi-Fi Aware instant mode supported=$supported available=${am.isAvailable}")
            if (!supported) return
            am.attach(object : AttachCallback() {
                override fun onAttached(s: WifiAwareSession) {
                    if (!keep(s, mine)) { s.close(); return }
                    runCatching {
                        s.publish(PublishConfig.Builder().setServiceName("daptap-awake")
                            .setInstantCommunicationModeEnabled(true, android.net.wifi.ScanResult.WIFI_BAND_5_GHZ).build(),
                            object : DiscoverySessionCallback() {
                                override fun onPublishStarted(p: PublishDiscoverySession) = log("radio: Wi-Fi Aware instant mode on")
                                override fun onSessionConfigFailed() = log("radio: Wi-Fi Aware refused instant mode")
                                override fun onSessionTerminated() = log("radio: Wi-Fi Aware instant mode ended")
                            }, Handler(Looper.getMainLooper()))
                    }.onFailure { log("radio: Wi-Fi Aware publish failed (${it.javaClass.simpleName}: ${it.message})") }
                }
                override fun onAttachFailed() = log("radio: Wi-Fi Aware wouldn't attach")
            }, Handler(Looper.getMainLooper()))
        }.onFailure { log("radio: Wi-Fi Aware failed (${it.javaClass.simpleName}: ${it.message})") }
    }

    @Synchronized
    private fun keep(s: WifiAwareSession, mine: Int): Boolean {
        if (mine != generation) return false
        session = s
        return true
    }

    /** The swap is over: let the radio rest. */
    @Synchronized
    fun release() {
        generation++
        runCatching { if (lock?.isHeld == true) lock?.release() }
        runCatching { session?.close() }
        session = null
    }
}
