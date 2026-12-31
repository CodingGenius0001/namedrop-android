package com.keshav.daptap

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.keshav.daptap.data.History
import com.keshav.daptap.data.Prefs
import com.keshav.daptap.relay.Relay
import com.keshav.daptap.tap.AndroidFeedback
import com.keshav.daptap.tap.TapEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class DapTapApp : Application() {
    lateinit var prefs: Prefs; private set
    lateinit var history: History; private set
    lateinit var engine: TapEngine; private set
    lateinit var updater: com.keshav.daptap.update.Updater; private set
    lateinit var logUploader: com.keshav.daptap.diag.LogUploader; private set
    lateinit var appleLink: com.keshav.daptap.applink.AppleLink; private set

    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    @Volatile var startedActivities = 0; private set
    /**
     * DapTap is on screen or a swap is running. Diagnostics and the link supervisor only work hard then; the rest
     * of the time DapTap sleeps (no foreground service, no polling), and Android can freeze it.
     */
    private val awake = kotlinx.coroutines.flow.MutableStateFlow(false)
    @Volatile private var swapping = false
    private fun updateAwake() { awake.value = startedActivities > 0 || swapping }
    @Volatile private var currentPeerNetwork: android.net.Network? = null
    @Volatile private var currentPeerIface: String? = null
    /** The iPhone has finished its handshake on the current link (repeat binds stop; see bindHelper). */
    @Volatile private var iphoneConnected = false
    /** DapTap left the Wi-Fi network for the current swap and should rejoin when it ends. */
    @Volatile private var leftWifi = false
    /** Binds the helper to a link (set once the bind logic exists; the helper-up callback is built before it). */
    @Volatile private var onHelperBind: ((String, android.net.Network, String) -> Unit)? = null

    override fun onCreate() {
        super.onCreate()
        recordCrashes()
        prefs = Prefs(this)
        history = History(this)
        engine = TapEngine(this, prefs, history, Relay(BuildConfig.RELAY_BASE), scope, AndroidFeedback(this))
        Notifications.createChannels(this)
        updater = com.keshav.daptap.update.Updater(this, BuildConfig.WEB_BASE)
        if (!BuildConfig.DEBUG) com.keshav.daptap.update.UpdateJob.schedule(this)
        reportLastCrash()
        // Testing mode keeps the tap log on disk for 96 hours, so it outlives DapTap's process and ntfy's cache.
        val logStore = com.keshav.daptap.diag.LogStore(filesDir) { com.keshav.daptap.diag.LogUploader.uploadedSeq(this) }
        engine.logSink = { line -> if (prefs.settings.value.testingMode) logStore.append(line) }
        logUploader = com.keshav.daptap.diag.LogUploader(this, BuildConfig.RELAY_BASE, logStore, engine.log,
            prefs.settings.map { it.testingMode }) {
            "DapTap ${BuildConfig.VERSION_NAME} · ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL} · Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})" +
                " · NameDrop beacon supported: ${com.keshav.daptap.nfc.NameDropBeacon.isSupported(android.nfc.NfcAdapter.getDefaultAdapter(this))}" +
                " · settings ${prefs.settings.value}"
        }.also { it.start(scope) }
        scope.launch {
            prefs.settings.map { it.testingMode }.distinctUntilChanged().collect { on ->
                com.keshav.daptap.diag.LogRefreshJob.set(this@DapTapApp, on)
            }
        }
        appleLink = com.keshav.daptap.applink.AppleLink(this, engine::log) {
            // A new helper process has no network bound yet: bind it to a link that's already up.
            val network = currentPeerNetwork
            val iface = currentPeerIface
            if (network != null && iface != null) onHelperBind?.invoke(iface, network, "new helper")
            engine.restartNameDropServer()
        }
        appleLink.helper.onNotice = { engine.log("iPhone link helper: $it") }
        engine.linkSocketProvider = {
            when {
                !appleLink.supported || !appleLink.enabled -> null
                appleLink.isDirect -> appleLink.directSocket() to com.keshav.daptap.applink.AppleLink.PATH_DIRECT
                // The state says whether the helper is up without a round trip; a quick ping covers a stale state.
                appleLink.state.value.phase == com.keshav.daptap.applink.AppleLink.Phase.RUNNING || appleLink.helper.ping(150) != null ->
                    appleLink.helper.relaySocket() to com.keshav.daptap.applink.AppleLink.PATH_HELPER
                else -> null
            }
        }
        engine.linkPath = { appleLink.path() }
        engine.appleLinkReady = { appleLink.readyForSwap() }
        engine.appleLinkAlreadyUp = { currentPeerNetwork != null }
        engine.startAppleLink = {
            scope.launch { if (appleLink.supported && appleLink.enabled && appleLink.paired && appleLink.canToggleWirelessDebugging) appleLink.start() }
        }
        // Per second during a swap: the Apple link's kernel counters and the iPhone's neighbour entry, so a stall
        // shows whether our packets still leave the phone and whether the kernel still knows where the iPhone is.
        val linkSamples = java.util.Collections.synchronizedList(mutableListOf<String>())
        var linkSampler: kotlinx.coroutines.Job? = null
        var wifiWatch: kotlinx.coroutines.Job? = null
        var radioWatch: kotlinx.coroutines.Job? = null
        engine.swapDiagnostics = {
            if (appleLink.supported) listOfNotNull(
                if (appleLink.isDirect) "iPhone link direct: ${appleLink.direct.stats()}" else appleLink.helper.stats()?.let { "iPhone link helper: $it" },
                appleLink.traffic.summary()?.let { "iPhone link traffic (per second, in/out): $it" },
                synchronized(linkSamples) { linkSamples.toList() }.takeIf { it.isNotEmpty() }?.let { "iPhone link kernel (per second): ${it.joinToString(" · ")}" },
            ).joinToString("\n").ifEmpty { null } else null
        }
        val radioAwake = com.keshav.daptap.applink.RadioAwake(this, engine::log)
        var awakeJob: kotlinx.coroutines.Job? = null
        var swapLinger: kotlinx.coroutines.Job? = null
        engine.onSwapActive = { on ->
            swapping = on
            updateAwake()
            swapLinger?.cancel()
            // In testing mode the swap's service stays a little longer, so the log uploads before Android freezes us.
            if (on || !prefs.settings.value.testingMode) com.keshav.daptap.tap.SwapService.set(this, on)
            else swapLinger = scope.launch { kotlinx.coroutines.delay(LOG_UPLOAD_GRACE_MS); com.keshav.daptap.tap.SwapService.set(this@DapTapApp, false) }
            linkSampler?.cancel()
            wifiWatch?.cancel()
            radioWatch?.cancel()
            awakeJob?.cancel()
            radioAwake.release()
            // Whether Wi-Fi is on or joined, and whether Wi-Fi Aware is available, decide whether the Apple link can
            // come up at all: on record at both ends of every swap, and every change in between (testing mode).
            scope.launch(Dispatchers.IO) { engine.log("radio at swap ${if (on) "start" else "end"}: ${com.keshav.daptap.diag.RadioState.snapshot(this@DapTapApp)}") }
            if (on && prefs.settings.value.testingMode) radioWatch = scope.launch(Dispatchers.IO) {
                val t0 = android.os.SystemClock.elapsedRealtime()
                var last: String? = null
                while (true) {
                    val now = com.keshav.daptap.diag.RadioState.brief(this@DapTapApp)
                    if (now != last) engine.log("radio +${android.os.SystemClock.elapsedRealtime() - t0} ms: $now")
                    last = now
                    kotlinx.coroutines.delay(RADIO_SAMPLE_MS)
                }
            }
            if (!on && leftWifi) {
                leftWifi = false
                scope.launch(Dispatchers.IO) { engine.log("Wi-Fi: rejoining after the swap -> ${appleLink.helper.wifi(true) ?: "helper didn't answer"}") }
            }
            if (on) {
                wifiWatch = scope.launch(Dispatchers.IO) { keepOffWifiDuringSwap() }
                appleLink.traffic.reset()
                appleLink.direct.resetStats()
                iphoneConnected = false
                radioAwake.lock()
                awakeJob = scope.launch(Dispatchers.IO) { keepLinkAwake(radioAwake) }
                linkSamples.clear()
                linkSampler = scope.launch(Dispatchers.IO) {
                    val t0 = android.os.SystemClock.elapsedRealtime()
                    var prev: String? = null
                    while (linkSamples.size < 90) {
                        val iface = currentPeerIface
                        val now = android.os.SystemClock.elapsedRealtime()
                        // The kernel's counters come through the helper, so a direct swap goes without them.
                        if (iface != null && appleLink.supported && !appleLink.isDirect) appleLink.helper.link(iface)?.let { r ->
                            linkSamples += "+${(now - t0) / 1000}s ${linkDelta(prev, r)}"
                            prev = r
                        }
                        kotlinx.coroutines.delay((1_000 - (android.os.SystemClock.elapsedRealtime() - now)).coerceAtLeast(100))
                    }
                }
            }
        }
        engine.onIphoneConnected = { iphoneConnected = true }
        engine.wifiRadioOn = { com.keshav.daptap.diag.RadioState.wifiOn(this) }
        /**
         * Ties the NameDrop socket (DapTap's own, or the helper's) to the Apple link. A bind made the moment the link's network appears can
         * be too early: the bind succeeds, sends "succeed", and nothing reaches the iPhone. Every working swap had a
         * second bind after mosey0 was fully up; 1.0.33 skipped repeats and the iPhone sat on "waiting". So this is
         * never deduplicated: [rebindSoon] repeats it over the first seconds of a link, and an iPhone's first packet
         * triggers one more (see onNewPeer). A bind is cheap: it only sets which network the socket's packets use.
         */
        val bindLink = { iface: String, network: android.net.Network, why: String ->
            scope.launch(Dispatchers.IO) {
                // Once the iPhone has connected, the path works: leave the socket alone. Every failed tap on
                // 1.0.34-1.0.38 had a repeat bind land mid-exchange (the +3400 ms one) and stalled around it;
                // the one that worked was done before it. A new helper or a new link still binds.
                if (iphoneConnected && why != "link up" && why != "new helper" && why != SEND_FAILED) {
                    engine.log("iPhone link: left $iface bound ($why): the iPhone is connected")
                } else if (appleLink.supported && appleLink.enabled) {
                    val result = if (appleLink.isDirect) appleLink.direct.bind(iface, network) else appleLink.helper.bind(network.networkHandle)
                    result?.let { r -> engine.log("iPhone link: $iface $r ($why)") }
                }
            }
        }
        onHelperBind = { iface, network, why -> bindLink(iface, network, why) }
        // The iPhone's first packet: the link is surely set up by now, so bind once more before we answer it.
        val onNewPeer = { peer: java.net.InetSocketAddress ->
            val network = currentPeerNetwork
            val iface = currentPeerIface
            if (network != null && iface != null) bindLink(iface, network, "iPhone ${peer.address.hostAddress} sent to us")
            Unit
        }
        appleLink.helper.onNewPeer = onNewPeer
        appleLink.direct.onNewPeer = onNewPeer
        // Sends that fail mean the socket isn't on the link any more: nothing to protect, so bind even mid-exchange.
        appleLink.direct.onSendFailed = {
            val network = currentPeerNetwork
            val iface = currentPeerIface
            if (network != null && iface != null) bindLink(iface, network, SEND_FAILED)
        }
        var rebindJob: kotlinx.coroutines.Job? = null
        val rebindSoon = { iface: String, network: android.net.Network ->
            rebindJob?.cancel()
            rebindJob = scope.launch(Dispatchers.IO) {
                var at = 0L
                for (gap in REBIND_GAPS_MS) {
                    kotlinx.coroutines.delay(gap); at += gap
                    if (currentPeerNetwork != network) break
                    bindLink(iface, network, "+$at ms").join()
                }
            }
        }
        val peerLink = com.keshav.daptap.diag.PeerLink(engine::log) {
            runCatching { com.keshav.daptap.nfc.SnapKeys.get(this).first.uuidString }.getOrNull()
        }
        /** The Apple link is up: announce our listener on it at once and send replies through it. */
        val onPeerLinkUp = { iface: String ->
            scope.launch(Dispatchers.IO) {
                // The interface can lag its network by a moment.
                var ni: java.net.NetworkInterface? = null
                for (i in 0 until 60) { ni = runCatching { java.net.NetworkInterface.getByName(iface) }.getOrNull(); if (ni != null) break; kotlinx.coroutines.delay(50) }
                ni?.let(peerLink::up) ?: engine.log("peer link: $iface not visible as an interface")
            }
            scope.launch { engine.keepProbe(true) }
        }
        val linkRoute = com.keshav.daptap.namedrop.LinkRoute(this, engine::log).apply {
            onPeerNetwork = { iface, network ->
                iphoneConnected = false
                currentPeerNetwork = network
                currentPeerIface = iface
                onPeerLinkUp(iface)
                bindLink(iface, network, "link up")
                rebindSoon(iface, network)
                engine.onAppleLinkUp()
            }
            onPeerNetworkLost = { _, network ->
                appleLink.direct.lost(network)
                // A late loss of an older link must not shut down the one that's up now.
                if (currentPeerNetwork == null || currentPeerNetwork == network) {
                    currentPeerNetwork = null
                    rebindJob?.cancel()
                    peerLink.down()
                    scope.launch { engine.keepProbe(false) }
                }
            }
            watch()
        }
        // Keep the iPhone link up whether or not testing mode is on: bring the helper back after a reboot, an update
        // (replacing an older one), or something switching debugging off; never in the middle of a swap.
        scope.launch {
            appleLink.refresh()
            appleLink.supervise(busy = { currentPeerNetwork != null }, idle = { !awake.value }) { problem ->
                if (problem != null) Notifications.linkProblem(this@DapTapApp, problem) else Notifications.cancelLinkProblem(this@DapTapApp)
            }
        }
        // Testing mode, while DapTap is open or swapping: log interface changes, and probe what can be sent on a new
        // Apple link (once per link).
        var probed: String? = null
        com.keshav.daptap.diag.InterfaceWatch(engine::log,
            onUp = { ni ->
                if (com.keshav.daptap.diag.PeerLink.isPeerLink(ni.name)) {
                    // Normally the network callback got here first; this covers a link Android shows no network for.
                    peerLink.up(ni)
                    scope.launch { engine.keepProbe(true) }
                    val first = probed != ni.name
                    probed = ni.name
                    scope.launch(Dispatchers.IO) {
                        linkRoute.networkFor(ni.name)?.let { bindLink(ni.name, it, "interface up") }
                        if (first) linkRoute.probe(ni) { handle, dst -> if (appleLink.supported) appleLink.helper.probe(handle, dst) else null }
                    }
                }
            },
            onGone = { name ->
                if (com.keshav.daptap.diag.PeerLink.isPeerLink(name)) { probed = null; peerLink.down(); scope.launch { engine.keepProbe(false) } }
            },
        ).start(scope, kotlinx.coroutines.flow.combine(prefs.settings.map { it.testingMode }, awake) { t, a -> t && a }.distinctUntilChanged())
        scope.launch(Dispatchers.IO) {
            // Testing mode: which of the phone's settings could be Samsung's Auto Blocker, so DapTap can learn to read it.
            if (prefs.settings.value.testingMode) engine.log("settings that may be Auto Blocker: ${com.keshav.daptap.diag.SettingsProbe.find(this@DapTapApp)}")
        }
        scope.launch(Dispatchers.IO) {
            val others = com.keshav.daptap.nfc.NfcRouting.otherNdefClaimants(this@DapTapApp)
            if (others.isNotEmpty()) engine.log("NFC: other apps also claim the tag AID: ${others.joinToString()}")
        }
        // The NameDrop identity is minted once; do it off the main thread so the NFC service never waits on it.
        scope.launch(Dispatchers.Default) { com.keshav.daptap.nfc.SnapKeys.warm(this@DapTapApp) }
        scope.launch {
            kotlinx.coroutines.flow.combine(prefs.card, prefs.photoVersion, prefs.settings) { _, _, _ -> }.collect {
                kotlinx.coroutines.withContext(Dispatchers.Default) { runCatching { engine.currentMessage() } }
            }
        }
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityStarted(activity: Activity) { startedActivities++; updateAwake() }
            override fun onActivityStopped(activity: Activity) { startedActivities = (startedActivities - 1).coerceAtLeast(0); updateAwake() }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
            override fun onActivityResumed(activity: Activity) {}
            override fun onActivityPaused(activity: Activity) {}
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
            override fun onActivityDestroyed(activity: Activity) {}
        })
    }

    /**
     * Samsung usually drops Wi-Fi as the Apple link comes up. On the one logged tap where it stayed connected, none
     * of our replies reached the iPhone, so during a swap DapTap does the same if Samsung hasn't. It gives Samsung a
     * moment first, and keeps checking in case Android rejoins. Leaving takes the helper, so a direct swap only
     * logs that it stayed connected. Runs until the swap ends and cancels it.
     */
    private suspend fun keepOffWifiDuringSwap() {
        while (currentPeerNetwork == null) kotlinx.coroutines.delay(100)
        kotlinx.coroutines.delay(WIFI_GRACE_MS)
        if (!wifiConnected()) engine.log("Wi-Fi: not connected with the iPhone link up, nothing to do")
        if (appleLink.isDirect) {
            if (wifiConnected()) engine.log("Wi-Fi: still connected with the iPhone link up; no helper to leave the network")
            return
        }
        while (true) {
            if (wifiConnected()) {
                val r = appleLink.helper.wifi(false)
                engine.log("Wi-Fi: still connected with the iPhone link up; leaving the network for this swap -> ${r ?: "helper didn't answer"}")
                if (r == "ok") leftWifi = true
                kotlinx.coroutines.delay(1_500)
            } else kotlinx.coroutines.delay(300)
        }
    }

    /**
     * From the iPhone's connection to the end of the swap: constant small traffic, so the link's radio doesn't doze
     * while the iPhone's owner decides on Share, and remedies when packets stop arriving anyway (see StallWatch).
     */
    private suspend fun keepLinkAwake(radio: com.keshav.daptap.applink.RadioAwake) {
        while (!iphoneConnected) kotlinx.coroutines.delay(20)
        val watch = com.keshav.daptap.applink.StallWatch()
        var wasStalled = false
        var pings = 0; var tickles = 0
        try {
            while (true) {
                if (engine.pingIphone()) pings++ else { appleLink.direct.tickle(); tickles++ }
                val remedy = watch.sample(android.os.SystemClock.elapsedRealtime(), appleLink.traffic.totalReceived)
                if (watch.stalled != wasStalled) {
                    wasStalled = watch.stalled
                    engine.log("iPhone link: ${if (wasStalled) "went quiet" else "flowing again"} (${appleLink.traffic.totalReceived} packets in, $pings pings and $tickles tickles out)")
                }
                when (remedy) {
                    1 -> { engine.log("iPhone link: remedy 1, Wi-Fi Aware instant mode"); radio.instantAware() }
                    2 -> { engine.log("iPhone link: remedy 2, reopening Quick Share"); engine.reopenQuickShare() }
                }
                kotlinx.coroutines.delay(KEEP_AWAKE_MS)
            }
        } finally {
            engine.log("iPhone link: keep-awake sent $pings pings and $tickles tickles")
        }
    }

    private fun wifiConnected(): Boolean = runCatching {
        val wifi = java.net.NetworkInterface.getByName("wlan0") ?: return false
        wifi.isUp && wifi.inetAddresses.toList().any { it is java.net.Inet4Address }
    }.getOrDefault(false)

    private val crashFile get() = java.io.File(filesDir, "last-crash.txt")

    /** Keeps the stack trace of a crash so the next launch can show it in the tap log. */
    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                crashFile.writeText("DapTap ${BuildConfig.VERSION_NAME} crashed on ${thread.name}:\n" + error.stackTraceToString().take(6000))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    private fun reportLastCrash() {
        reportLastFreeze()
        val text = runCatching { crashFile.takeIf { it.exists() }?.readText() }.getOrNull() ?: return
        crashFile.delete()
        text.lines().take(40).forEach { engine.log("CRASH $it") }
    }

    /** If Android last killed DapTap for not responding (ANR), log where the main thread was stuck. */
    private fun reportLastFreeze() {
        if (android.os.Build.VERSION.SDK_INT < 30) return
        scope.launch(Dispatchers.IO) {
            runCatching {
                val am = getSystemService(android.app.ActivityManager::class.java)
                val exit = am.getHistoricalProcessExitReasons(packageName, 0, 1).firstOrNull() ?: return@runCatching
                if (exit.reason != android.app.ApplicationExitInfo.REASON_ANR) return@runCatching
                val seen = getSharedPreferences("daptap_diag", MODE_PRIVATE)
                if (seen.getLong("anr_at", 0) == exit.timestamp) return@runCatching
                seen.edit().putLong("anr_at", exit.timestamp).apply()
                engine.log("FREEZE: Android stopped DapTap for not responding (${exit.description})")
                val trace = exit.traceInputStream?.bufferedReader()?.readText().orEmpty()
                val main = trace.substringAfter("\"main\"", "").lineSequence().takeWhile { it.isNotBlank() }.take(30)
                main.forEach { engine.log("FREEZE   ${it.trim()}") }
            }
        }
    }

    companion object {
        /** Between keep-awake packets: far shorter than the pauses the link's radio has dozed off in. */
        private const val KEEP_AWAKE_MS = 50L
        private const val SEND_FAILED = "a send failed"
        private val COUNTERS = Regex("tx (\\d+) txdrop (\\d+) txerr (\\d+) rx (\\d+) rxdrop (\\d+) ns (\\d+) na (\\d+) discards (\\d+)")

        /**
         * One kernel sample, against the one before: counter deltas, and the iPhone's neighbour entry in full the
         * first time and whenever it changes ("same" otherwise).
         */
        fun linkDelta(prev: String?, now: String): String {
            val a = prev?.let { COUNTERS.find(it)?.groupValues?.drop(1)?.map(String::toLong) }
            val b = COUNTERS.find(now)?.groupValues?.drop(1)?.map(String::toLong) ?: return now
            val peer = now.substringAfter(" | ", "")
            if (a == null) return "${now.substringBefore(" | ")} | $peer"
            val d = b.zip(a) { x, y -> x - y }
            val samePeer = prev?.substringAfter(" | ", "") == peer
            return "tx+${d[0]} rx+${d[3]}" + (if (d[1] + d[2] + d[4] + d[7] != 0L) " txdrop+${d[1]} txerr+${d[2]} rxdrop+${d[4]} discards+${d[7]}" else "") +
                (if (d[5] + d[6] != 0L) " ns+${d[5]} na+${d[6]}" else "") +
                if (samePeer) "" else " | $peer"
        }

        /** Gaps between the repeat binds after an Apple link appears: at +150, +400, +900, +1900 and +3400 ms. */
        private val REBIND_GAPS_MS = longArrayOf(150, 250, 500, 1_000, 1_500)

        /** Testing mode: how long the swap's foreground service outlives the swap, so the log gets uploaded. */
        private const val LOG_UPLOAD_GRACE_MS = 20_000L

        /** Testing mode: how often a swap samples the radios, logging only changes. */
        private const val RADIO_SAMPLE_MS = 250L

        /** How long after the Apple link appears Samsung gets to drop Wi-Fi by itself. */
        private const val WIFI_GRACE_MS = 800L
    }
}
