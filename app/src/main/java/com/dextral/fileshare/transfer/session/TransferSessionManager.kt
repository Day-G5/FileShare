package com.dextral.fileshare.transfer.session

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.util.Log
import com.dextral.fileshare.transfer.client.IntegrityException
import com.dextral.fileshare.transfer.client.TransferClient
import com.dextral.fileshare.transfer.net.HotspotController
import com.dextral.fileshare.transfer.net.HotspotInfo
import com.dextral.fileshare.transfer.net.CurrentWifi
import com.dextral.fileshare.transfer.net.NetworkAddresses
import com.dextral.fileshare.transfer.net.NetworkMode
import com.dextral.fileshare.transfer.net.NetworkPlanner
import com.dextral.fileshare.transfer.net.WifiJoiner
import com.dextral.fileshare.transfer.net.WifiDirect
import com.dextral.fileshare.transfer.net.ConnectLog
import com.dextral.fileshare.transfer.protocol.Hashing
import com.dextral.fileshare.transfer.protocol.PinGate
import com.dextral.fileshare.transfer.protocol.Hashing.toHex
import com.dextral.fileshare.transfer.protocol.Protocol
import com.dextral.fileshare.transfer.protocol.QrPayload
import com.dextral.fileshare.transfer.protocol.Tokens
import com.dextral.fileshare.transfer.protocol.WifiSecurity
import com.dextral.fileshare.transfer.server.ServedItem
import com.dextral.fileshare.transfer.server.ServerListener
import com.dextral.fileshare.transfer.server.ShareSource
import com.dextral.fileshare.transfer.server.TransferServer
import com.dextral.fileshare.transfer.server.UploadHandler
import com.dextral.fileshare.transfer.service.TransferService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.util.concurrent.ConcurrentHashMap

/**
 * Owns the one active transfer session (send, receive, or PC share) and exposes it as [state].
 * UI code only calls the public methods and renders [state]; it never touches sockets.
 *
 * Starting a session also starts [TransferService] (foreground) so the transfer survives the
 * app being backgrounded. The service stops itself when the phase becomes terminal.
 */
class TransferSessionManager(
    context: Context,
    private val historySink: () -> HistorySink,
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val hotspot = HotspotController(appContext)
    private val joiner = WifiJoiner(appContext)
    private val direct = WifiDirect(appContext)
    val networkPrefs = com.dextral.fileshare.transfer.net.NetworkPrefs(appContext)
    private val store = ReceivedFileStore(appContext)

    private val _state = MutableStateFlow(SessionState())
    val state: StateFlow<SessionState> = _state.asStateFlow()

    @Volatile
    private var job: Job? = null
    private var bandFallbackJob: Job? = null

    @Volatile
    private var server: TransferServer? = null

    /** Hot progress counters written from server/client threads, published by the ticker. */
    private val liveBytes = ConcurrentHashMap<String, Long>()
    private val historyLogged = ConcurrentHashMap.newKeySet<String>()

    val deviceName: String by lazy {
        val n = runCatching { Settings.Global.getString(appContext.contentResolver, Settings.Global.DEVICE_NAME) }.getOrNull()
        if (!n.isNullOrBlank()) n else "${Build.MANUFACTURER} ${Build.MODEL}".trim()
    }

    /** What the current/last send or PC share was started with, for [restart]. */
    @Volatile
    private var lastServing: ServingRequest? = null

    /** Live endpoint of the current serving session, needed to rebuild QR/URL after a hotspot restart. */
    @Volatile
    private var endpoint: Endpoint? = null

    private class Endpoint(val role: SessionRole, val token: String, val port: Int, val pin: String?)

    @Volatile
    private var autoRestartsLeft = 0

    /** Item ids stay unique for the whole session, across [sendToPc] batches. */
    private val nextItemIndex = java.util.concurrent.atomic.AtomicInteger(0)

    init {
        scope.launch(Dispatchers.IO) { runCatching { store.cleanStaleParts() } }
        hotspot.onLost = { reason -> scope.launch { onHotspotLost(reason) } }
    }

    // ------------------------------------------------------------------ public API

    /**
     * Phone-to-phone send. Shows a QR for the receiver to scan.
     * [mode] null = default: current Wi-Fi when connected, else a hotspot (the other is the fallback).
     */
    fun startSend(sources: List<ShareSource>, mode: NetworkMode? = null) = startServing(SessionRole.SEND, sources, mode)

    /** Share with a PC browser (download from phone and upload to phone). [mode] as for [startSend]. */
    fun startPcShare(sources: List<ShareSource>, mode: NetworkMode? = null) = startServing(SessionRole.PC_SHARE, sources, mode)

    /**
     * "Share this app": serves a public page with FileShare's APK at http://<ip>:8080/app (no token,
     * no PIN) so any phone's camera or browser can open it. Same network choice as Share to PC.
     */
    fun startAppShare(mode: NetworkMode? = null) = startServing(SessionRole.APP_SHARE, emptyList(), mode)

    /** FileShare's own install is split APKs (Play): it can't be shared as one installable APK. */
    fun selfIsSplit(): Boolean = com.dextral.fileshare.transfer.apps.AppPackager.selfIsSplit(appContext)

    /**
     * PC share: offer more files to the connected browser without leaving the picker.
     * Items appear in [state] immediately (QUEUED while hashing) and on the PC page on its next poll.
     * Returns false if no PC share is running.
     */
    fun sendToPc(sources: List<ShareSource>): Boolean {
        val s = _state.value
        val srv = server
        if (s.role != SessionRole.PC_SHARE || !s.phase.isActive || srv == null || sources.isEmpty()) return false
        val ids = sources.map { itemId(nextItemIndex.getAndIncrement()) }
        _state.update { st ->
            if (!st.phase.isActive) return@update st
            st.copy(items = st.items + sources.mapIndexed { i, src -> TransferItemState(ids[i], src.name, src.size, src.mime) })
        }
        scope.launch(Dispatchers.IO) {
            val ready = ArrayList<ServedItem>(sources.size)
            sources.forEachIndexed { i, src ->
                try {
                    val size = src.size
                    ready += ServedItem(ids[i], src, hashSource(src), size)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setItem(ids[i]) { it.copy(status = ItemStatus.FAILED, error = "Couldn't read this file") }
                }
            }
            if (server === srv && _state.value.phase.isActive) srv.addItems(ready)
        }
        return true
    }

    /** The phone's own Wi-Fi right now, for the "Use current Wi-Fi / Create hotspot" choice. */
    fun currentWifi(): CurrentWifi = CurrentWifi(hotspot.isOnWifi(), currentWifiName())

    /** Receiver scanned a QR. Returns false (and does nothing) if it isn't a FileShare QR. */
    fun startReceive(qrContent: String): Boolean {
        val qr = QrPayload.decode(qrContent) ?: return false
        if (_state.value.phase.isActive) return false
        ConnectLog.start("QR scanned sec=${qr.security} p2p=${qr.viaP2p} hosts=${qr.hosts.joinToString()}", appContext)
        begin(SessionRole.RECEIVE)
        job = launchSession { runReceive(qr) }
        return true
    }

    /**
     * Receiver without a camera: joins [ssid] with [password] (null [ssid] = already on the same
     * Wi-Fi as the sender, then [address] is the sender's IP) and logs in with the sender's [code].
     */
    fun startReceiveWithCode(ssid: String?, password: String?, code: String, address: String?): Boolean {
        if (_state.value.phase.isActive) return false
        val name = ssid?.trim()?.takeIf { it.isNotEmpty() }
        val pass = password?.trim()?.takeIf { it.isNotEmpty() }
        val direct = name?.startsWith(WifiDirect.NAME_PREFIX) == true
        val host = address?.trim()?.takeIf { QrPayload.isIpv4(it) }
        if (name == null && host == null) return false
        val qr = QrPayload(
            ssid = name,
            password = pass,
            security = when {
                name == null -> WifiSecurity.NONE
                pass == null -> WifiSecurity.OPEN
                else -> WifiSecurity.WPA2
            },
            hosts = listOfNotNull(host),
            port = Protocol.DEFAULT_PORT,
            token = "",
            viaP2p = direct,
            // No QR to say which band the group uses: if we can do 5 GHz, join on any band with the
            // 7 s fallback (a 2.4 GHz group is found just as fast).
            band5 = direct && this.direct.canJoin && this.direct.supports5Ghz,
        )
        ConnectLog.start("code entry ssid=${ConnectLog.ssid(name)} p2p=$direct address=${host ?: "-"}", appContext)
        begin(SessionRole.RECEIVE)
        job = launchSession { runReceive(qr, code.trim()) }
        return true
    }

    /** Wi-Fi networks nearby for the no-QR receiver, Wi-Fi Direct (FileShare/Xender-style) ones first. */
    @android.annotation.SuppressLint("MissingPermission")
    @Suppress("DEPRECATION")
    fun nearbyNetworks(rescan: Boolean): List<String> = runCatching {
        val wm = appContext.getSystemService(android.net.wifi.WifiManager::class.java)
        if (rescan) wm.startScan()
        wm.scanResults.map { it.SSID.orEmpty().removeSurrounding("\"") }.filter { it.isNotBlank() }.distinct()
            .sortedWith(compareByDescending<String> { it.startsWith(WifiDirect.NAME_PREFIX) }.thenBy { it.lowercase() })
    }.getOrDefault(emptyList())

    /** No-QR path: finds the sender's server on the joined network and swaps the code for the session token. */
    private suspend fun resolveByCode(qr: QrPayload, code: String, opener: (java.net.URL) -> HttpURLConnection): QrPayload {
        status("Connected. Checking the code…")
        val hosts = buildList {
            addAll(qr.hosts)
            if (qr.viaP2p) add(WifiDirect.DEFAULT_OWNER_ADDRESS)
            gatewayAddress()?.let { add(it) }
        }.distinct()
        if (hosts.isEmpty()) throw IllegalStateException("Couldn't find the sender on this network. Enter its address.")
        var last: Exception? = null
        repeat(6) { attempt ->
            for (h in hosts) for (port in Protocol.DEFAULT_PORT until Protocol.DEFAULT_PORT + 4) {
                try {
                    val token = TransferClient.loginWithCode("http://$h:$port", code, opener)
                    ConnectLog.mark("code accepted by $h:$port")
                    return qr.copy(hosts = listOf(h), port = port, token = token)
                } catch (e: com.dextral.fileshare.transfer.client.TransferException) {
                    throw e // wrong code / locked: retrying won't help
                } catch (e: java.io.IOException) {
                    last = e
                }
            }
            if (attempt < 5) delay(1_500)
        }
        ConnectLog.mark("code login: sender not reachable (${last?.message})")
        throw IllegalStateException("Couldn't reach the sender on this network. Check that it is still sharing.")
    }

    /** Receiver: band of the link we joined (Wi-Fi Direct group, or the Wi-Fi connection). */
    @Suppress("DEPRECATION")
    private suspend fun linkFrequency(network: android.net.Network?): Int {
        if (network == null && direct.isActive) return direct.currentFrequencyMhz()
        return runCatching { appContext.getSystemService(android.net.wifi.WifiManager::class.java).connectionInfo?.frequency ?: 0 }.getOrDefault(0)
    }

    @Suppress("DEPRECATION")
    private fun gatewayAddress(): String? = runCatching {
        val g = appContext.getSystemService(android.net.wifi.WifiManager::class.java).dhcpInfo?.gateway ?: 0
        if (g == 0) null else "${g and 0xff}.${g shr 8 and 0xff}.${g shr 16 and 0xff}.${g ushr 24 and 0xff}"
    }.getOrNull()

    /** Runs a session body; network resources are always released when it ends or is cancelled. */
    private fun launchSession(body: suspend () -> Unit): Job = scope.launch {
        try {
            body()
        } finally {
            teardown()
        }
    }

    /**
     * Ends the session. PC share ends as COMPLETED if anything moved (it never ends by itself);
     * an unfinished send/receive ends as CANCELLED.
     */
    fun stop() {
        val s = _state.value
        if (!s.phase.isActive) return
        val endPhase = if (s.role == SessionRole.PC_SHARE && s.completedCount > 0) SessionPhase.COMPLETED else SessionPhase.CANCELLED
        // Publish the terminal phase first so late server/client callbacks can't revive the session,
        // then cancel; the session coroutine's finally block releases server, hotspot and network.
        _state.update { if (it.phase.isActive) it.copy(phase = endPhase, statusMessage = null, speedBps = 0) else it }
        job?.cancel()
        teardown()
    }

    /** Clears a finished session so a new one can start. */
    fun reset() {
        if (_state.value.phase.isActive) return
        _state.value = SessionState()
    }

    /**
     * Starts the last send / PC share again with the same files (after "Hotspot stopped").
     * Returns false if there is nothing to restart or a session is still running.
     */
    fun restart(): Boolean {
        if (_state.value.phase.isActive) return false
        val req = lastServing ?: return false
        startServing(req.role, req.sources, req.mode)
        return true
    }

    // ------------------------------------------------------------------ sending

    private class ServingRequest(val role: SessionRole, val sources: List<ShareSource>, val mode: NetworkMode?)

    private fun startServing(role: SessionRole, sources: List<ShareSource>, mode: NetworkMode?) {
        if (_state.value.phase.isActive) return
        ConnectLog.start("serve start role=$role mode=${mode ?: "default"} files=${sources.size}", appContext)
        lastServing = ServingRequest(role, sources, mode)
        autoRestartsLeft = 1
        begin(role)
        if (role == SessionRole.SEND && sources.isEmpty()) {
            fail("None of the selected files could be read")
            return
        }
        job = launchSession { runServer(role, sources, mode) }
    }

    private suspend fun runServer(role: SessionRole, sources: List<ShareSource>, mode: NetworkMode?) {
        try {
            // 1. Hash everything (the receiver verifies against these).
            val served = ArrayList<ServedItem>(sources.size)
            val ids = sources.map { itemId(nextItemIndex.getAndIncrement()) }
            _state.update { st ->
                st.copy(items = sources.mapIndexed { i, s -> TransferItemState(ids[i], s.name, s.size, s.mime) })
            }
            sources.forEachIndexed { i, src ->
                status("Preparing ${i + 1} of ${sources.size}…")
                val sizeAtHash = src.size
                val sha = withContext(Dispatchers.IO) { hashSource(src) }
                served += ServedItem(ids[i], src, sha, sizeAtHash)
            }

            // 2. Network: the chosen mode (default: current Wi-Fi if connected), the other as fallback.
            val net = chooseNetwork(role, mode)
            ConnectLog.mark("network chosen: ${if (net.p2p) "wifi-direct" else if (net.info != null) "local-only hotspot" else "current wifi"} hosts=${net.hosts.joinToString()}")

            // 3. Server.
            // Full token travels only inside QR codes; browsers that type the short URL use the PIN.
            val token = Tokens.generate(24)
            // Phone-to-phone also gets a code: a receiver that can't scan the QR types it instead.
            val pin = if (role == SessionRole.APP_SHARE) null else PinGate.generatePin()
            val srv = TransferServer(
                publicAppOnly = role == SessionRole.APP_SHARE,
                pin = pin,
                token = token,
                senderName = deviceName,
                items = served,
                listener = serverListener(role),
                uploadHandler = if (role == SessionRole.PC_SHARE) uploadHandler() else null,
                webPage = { webPageBytes },
                // "Get FileShare for Android" on the PC page (lets another phone bootstrap from a browser).
                selfApp = { kotlinx.coroutines.runBlocking { com.dextral.fileshare.transfer.apps.AppPackager.self(appContext) } },
            )
            server = srv // set before start so teardown() can always stop it
            withContext(Dispatchers.IO) { srv.start() }
            ConnectLog.mark("server listening on port ${srv.port}")
            ensureActiveSession()
            endpoint = Endpoint(role, token, srv.port, pin)
            publishEndpoint(net, phase = SessionPhase.WAITING_FOR_PEER)
            if (net.band5) bandFallbackJob = scope.launch { watchBandFallback(net) }
            tickProgressWhileActive()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e.message ?: "Couldn't start sharing")
        }
    }

    /** Puts the QR / URL / network details for [net] into the state. */
    private fun publishEndpoint(net: NetChoice, phase: SessionPhase?, note: String? = net.note) {
        val ep = endpoint ?: return
        val qr = QrPayload(
            // In Wi-Fi mode the SSID is informational (security NONE = no join), used in error hints.
            ssid = net.info?.ssid ?: net.lanName,
            password = net.info?.password,
            security = net.info?.security ?: WifiSecurity.NONE,
            hosts = net.hosts,
            port = ep.port,
            token = ep.token,
            senderName = deviceName,
            viaP2p = net.p2p,
            band5 = net.band5,
            freqMhz = if (net.p2p) net.freqMhz else 0,
        )
        val pcUrl = shortUrl(net.hosts.first(), ep.port)
        val pcQr = "$pcUrl/?${Protocol.TOKEN_PARAM}=${ep.token}"
        _state.update {
            if (!it.phase.isActive) return@update it
            it.copy(
                phase = phase ?: it.phase,
                qrContent = when (ep.role) {
                    SessionRole.PC_SHARE -> pcQr
                    SessionRole.APP_SHARE -> "$pcUrl${Protocol.PATH_APP_PAGE}"
                    else -> qr.encode()
                },
                pcUrl = pcUrl,
                pin = ep.pin,
                networkName = net.info?.ssid ?: net.lanName,
                networkPassword = net.info?.password,
                usingHotspot = net.info != null,
                networkFixed = net.fixedCredentials,
                bandMhz = net.freqMhz,
                networkRandomEachTime = net.p2p && !net.fixedCredentials && ep.role == SessionRole.PC_SHARE,
                networkMode = if (net.info != null) NetworkMode.HOTSPOT else NetworkMode.WIFI,
                statusMessage = note,
            )
        }
        ConnectLog.mark("QR shown")
    }

    /**
     * The system stopped our hotspot while sharing. Try once to bring it back (new SSID/password,
     * same server and token); otherwise end with a restartable failure instead of hanging.
     */
    private suspend fun onHotspotLost(reason: String) {
        val s = _state.value
        if (!s.phase.isActive || !s.usingHotspot || s.role == SessionRole.RECEIVE) return
        Log.w(TAG, "hotspot lost: $reason")
        if (autoRestartsLeft > 0) {
            autoRestartsLeft--
            status("Hotspot stopped — restarting…")
            try {
                val info = hotspot.start()
                val hosts = hotspot.awaitHotspotAddresses()
                if (hosts.isNotEmpty() && _state.value.phase.isActive) {
                    server?.restartIfDead()
                    publishEndpoint(
                        NetChoice(info, hosts, null, null),
                        phase = SessionPhase.WAITING_FOR_PEER,
                        note = "The hotspot restarted. Reconnect the other device to ${info.ssid}.",
                    )
                    return
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "hotspot auto-restart failed", e)
            }
        }
        failRestartable("Hotspot stopped. Tap Restart to share again.")
    }

    private fun failRestartable(message: String) {
        if (!_state.value.phase.isActive) return
        teardown()
        _state.update { it.copy(phase = SessionPhase.FAILED, error = message, statusMessage = null, speedBps = 0, restartable = true) }
        job?.cancel()
    }

    private class NetChoice(
        val info: HotspotInfo?,
        val hosts: List<String>,
        val lanName: String?,
        val note: String?,
        /** [info] is our Wi-Fi Direct group, not a local-only hotspot. */
        val p2p: Boolean = false,
        /** Name/password are the remembered ones (Android 10+ Wi-Fi Direct), not new random ones. */
        val fixedCredentials: Boolean = false,
        val freqMhz: Int = 0,
        /** 5 GHz group: watch for a receiver asking to drop to 2.4 GHz. */
        val band5: Boolean = false,
    )

    private suspend fun chooseNetwork(role: SessionRole, requested: NetworkMode?): NetChoice {
        val onWifi = hotspot.isOnWifi()
        val order = NetworkPlanner.attemptOrder(requested, onWifi)
        val wanted = requested ?: NetworkPlanner.defaultMode(onWifi)
        var firstError: String? = if (wanted == NetworkMode.WIFI && !onWifi) "This phone isn't on Wi-Fi" else null
        for (mode in order) {
            val fallbackPrefix = firstError?.let { "$it. " }.orEmpty()
            when (mode) {
                NetworkMode.WIFI -> {
                    // stationAddress() is the IPv4 of the Wi-Fi interface itself, so it's ranked first.
                    val hosts = NetworkAddresses.rankLanCandidates(NetworkAddresses.listIpv4(), hotspot.stationAddress())
                    if (hosts.isNotEmpty()) {
                        val name = currentWifiName()
                        return NetChoice(null, hosts, name, fallbackPrefix + wifiHint(role, name))
                    }
                    if (firstError == null) firstError = "Couldn't get this phone's Wi-Fi address"
                }
                NetworkMode.HOTSPOT -> {
                    // The phone's own hotspot is already on: serve on it instead of starting another one
                    // (a second hotspot usually fails or knocks the first one off).
                    tetheringChoice(role)?.let { return it }
                    status("Creating connection…")
                    // A 2.4 GHz Wi-Fi Direct group first (fast, joinable by low-end phones; PCs join it as plain
                    // Wi-Fi), the local-only hotspot as fallback. PC share keeps one remembered name/password
                    // (Android 10+) so the PC saves the network and the URL (192.168.49.1) stays the same.
                    if (direct.canHost) {
                        try {
                            val pc = role == SessionRole.PC_SHARE
                            var band5 = role == SessionRole.SEND && wantFiveGhz()
                            val g = if (pc) {
                                direct.createGroup(networkPrefs.pcNetworkName, networkPrefs.pcPassword)
                            } else if (band5) {
                                try {
                                    direct.createGroup(band5 = true)
                                } catch (e: com.dextral.fileshare.transfer.net.HotspotException) {
                                    ConnectLog.mark("5 GHz group failed (${e.message}); using 2.4 GHz")
                                    band5 = false
                                    direct.createGroup()
                                }
                            } else direct.createGroup()
                            return NetChoice(
                                g.info, g.hosts, null, firstError?.let { "$it. Using a direct connection instead." },
                                p2p = true, fixedCredentials = pc && g.fixedCredentials, freqMhz = g.freqMhz, band5 = band5,
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            ConnectLog.mark("p2p group failed: ${e.message}; falling back to local-only hotspot")
                            direct.stop()
                        }
                    }
                    try {
                        val info = hotspot.start()
                        val hosts = hotspot.awaitHotspotAddresses()
                        if (hosts.isNotEmpty()) {
                            return NetChoice(info, hosts, null, firstError?.let { "$it. Using a hotspot instead." })
                        }
                        hotspot.stop()
                        if (firstError == null) firstError = "Hotspot started but has no address"
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        // e.g. ERROR_INCOMPATIBLE_MODE because tethering came up meanwhile.
                        tetheringChoice(role)?.let { return it }
                        if (firstError == null) firstError = e.message ?: "Hotspot unavailable"
                    }
                }
            }
        }
        throw IllegalStateException("${firstError ?: "No network available"}. Connect to a Wi-Fi network or allow the hotspot and try again.")
    }

    /**
     * 5 GHz only when this phone (Android 10+) can and every FileShare receiver that answers a short
     * service discovery (Receive screen open) says it can too. No answer = 2.4 GHz, the safe choice.
     */
    private suspend fun wantFiveGhz(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < 29 || !direct.supports5Ghz) return false
        status("Looking for the other phone…")
        val rx = direct.findReceivers(timeoutMs = 1_500, settleMs = 300)
        ConnectLog.mark("band check: ${rx.size} receiver(s), 5g=${rx.map { it["5g"] }}")
        status("Creating connection…")
        return rx.isNotEmpty() && rx.all { it["5g"] == "1" }
    }

    /**
     * Sender on a 5 GHz group: if a receiver reports its 5 GHz join stalled (after 7 s), recreate the
     * group on 2.4 GHz with the same name and password, so the QR/code already shown stays valid.
     */
    private suspend fun watchBandFallback(net: NetChoice) {
        val info = net.info ?: return
        while (_state.value.phase == SessionPhase.WAITING_FOR_PEER && !_state.value.peerConnected) {
            val rx = direct.findReceivers(timeoutMs = 1_000, settleMs = 100)
            if (rx.any { it["fb"] == "1" } && _state.value.phase == SessionPhase.WAITING_FOR_PEER && !_state.value.peerConnected) {
                ConnectLog.mark("receiver asked for 2.4 GHz: recreating group")
                status("Switching to 2.4 GHz…")
                try {
                    val g = direct.createGroup(info.ssid, info.password, band5 = false)
                    publishEndpoint(NetChoice(g.info, g.hosts, null, null, p2p = true, freqMhz = g.freqMhz), phase = SessionPhase.WAITING_FOR_PEER)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    ConnectLog.mark("2.4 GHz recreate failed: ${e.message}")
                    failRestartable("Couldn't switch to 2.4 GHz. Tap Restart to share again.")
                }
                return
            }
            delay(200)
        }
    }

    /** Receive screen open: let senders see this phone and whether it can do 5 GHz. */
    fun startNearbyAdvert() {
        scope.launch { runCatching { direct.advertiseReceiver() } }
    }

    fun stopNearbyAdvert() = direct.stopAdvertising()

    private fun tetheringChoice(role: SessionRole): NetChoice? {
        if (hotspot.isRunning || direct.isActive) return null
        val hosts = NetworkAddresses.tetheringCandidates(NetworkAddresses.listIpv4())
        if (hosts.isEmpty()) return null
        ConnectLog.mark("tethering is on: serving on ${hosts.joinToString()}")
        val who = if (role == SessionRole.PC_SHARE) "computer" else "other phone"
        return NetChoice(
            null, hosts, "this phone's hotspot",
            "Your phone's hotspot is already on, so FileShare is using it. Connect the $who to this phone's hotspot.",
        )
    }

    private fun wifiHint(role: SessionRole, name: String?): String {
        val net = name?.let { "“$it”" } ?: "the same Wi-Fi"
        val who = if (role == SessionRole.PC_SHARE) "computer" else "other phone"
        return "Connect the $who to $net. If it can't connect, the router may block devices from seeing each other — use Create hotspot instead."
    }

    @Suppress("DEPRECATION")
    private fun currentWifiName(): String? = runCatching {
        val wm = appContext.getSystemService(android.net.wifi.WifiManager::class.java)
        wm.connectionInfo?.ssid?.removeSurrounding("\"")?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
    }.getOrNull()

    private fun serverListener(role: SessionRole) = object : ServerListener {
        override fun onSelfAppDownload(remote: String) {
            ConnectLog.mark("app download started by $remote")
            _state.update { it.copy(appDownloads = it.appDownloads + 1, peerConnected = true) }
        }

        override fun onManifestRequested(remote: String) {
            if (!_state.value.peerConnected) {
                ConnectLog.mark("first manifest request from $remote")
                ConnectLog.markTransferStart()
            }
            // Browsers poll the manifest every few seconds, so this is also the "PC connected" signal.
            if (_state.value.peerConnected) return
            _state.update {
                if (it.phase == SessionPhase.WAITING_FOR_PEER) {
                    it.copy(phase = SessionPhase.TRANSFERRING, peerName = remote, statusMessage = null, peerConnected = true)
                } else if (it.phase.isActive) it.copy(peerConnected = true, peerName = it.peerName ?: remote) else it
            }
        }

        override fun onBytesServed(id: String, position: Long, size: Long) {
            liveBytes.merge(id, position) { a, b -> maxOf(a, b) }
            if (_state.value.phase == SessionPhase.WAITING_FOR_PEER) {
                _state.update { if (it.phase == SessionPhase.WAITING_FOR_PEER) it.copy(phase = SessionPhase.TRANSFERRING) else it }
            }
        }

        override fun onDone(remote: String) {
            // Receiver finished (some items may have failed verification and were never acked).
            if (role == SessionRole.SEND) completeSendSoon()
        }

        override fun onItemServedFully(id: String) {
            // Browsers can't ack, so for PC share "fully served" counts as delivered.
            if (role == SessionRole.PC_SHARE) markSent(id, channel = "pc")
        }

        override fun onAck(id: String, remote: String) {
            markSent(id, channel = "phone")
            val s = _state.value
            if (role == SessionRole.SEND && s.items.all { it.status == ItemStatus.DONE }) completeSendSoon()
        }

        override fun onUploadProgress(uploadId: Int, name: String, bytes: Long, total: Long) {
            val id = "up-$uploadId"
            if (_state.value.items.none { it.id == id }) {
                _state.update {
                    if (!it.phase.isActive || it.items.any { i -> i.id == id }) return@update it
                    it.copy(
                        phase = SessionPhase.TRANSFERRING,
                        items = it.items + TransferItemState(id, name, total, mimeFor(name), status = ItemStatus.ACTIVE, incoming = true),
                    )
                }
            }
            liveBytes[id] = bytes
        }

        override fun onUploadFinished(uploadId: Int, name: String, total: Long, savedAs: String?, error: Throwable?) {
            val id = "up-$uploadId"
            liveBytes.remove(id)
            _state.update { st ->
                if (!st.phase.isActive) return@update st
                val exists = st.items.any { it.id == id }
                val base = if (exists) st.items else st.items + TransferItemState(id, name, total, mimeFor(name), incoming = true)
                st.copy(items = base.map {
                    if (it.id != id) it
                    else if (error == null) it.copy(status = ItemStatus.DONE, bytesDone = total, savedUri = savedAs)
                    else it.copy(status = ItemStatus.FAILED, error = error.message)
                })
            }
            logHistory(
                HistoryRecord(TransferDirection.RECEIVED, name, total, mimeFor(name), savedAs, _state.value.peerName, "pc", error == null),
                key = id,
            )
        }
    }

    private val completing = java.util.concurrent.atomic.AtomicBoolean(false)

    private fun completeSendSoon() {
        if (!completing.compareAndSet(false, true)) return
        scope.launch {
            delay(1_500) // let the last response flush before the hotspot goes away
            val s = _state.value
            finish(if (s.items.isNotEmpty() && s.completedCount == 0) SessionPhase.FAILED else SessionPhase.COMPLETED,
                error = if (s.completedCount < s.items.size) "${s.items.size - s.completedCount} file(s) weren't received" else null)
            job?.cancel()
        }
    }

    private fun ensureActiveSession() {
        if (!_state.value.phase.isActive) throw CancellationException("session ended")
    }

    private fun uploadHandler() = UploadHandler { name, _, mime, body, onProgress ->
        store.save(name, mime, null, body, onProgress).toString()
    }

    private fun markSent(id: String, channel: String) {
        var done: TransferItemState? = null
        _state.update { st ->
            st.copy(items = st.items.map {
                if (it.id == id && it.status != ItemStatus.DONE) it.copy(status = ItemStatus.DONE, bytesDone = it.size).also { d -> done = d } else it
            })
        }
        done?.let {
            logHistory(HistoryRecord(TransferDirection.SENT, it.name, it.size, it.mime, null, _state.value.peerName, channel, true), key = id)
        }
    }

    private suspend fun hashSource(src: ShareSource): String {
        val md = Hashing.newDigest()
        val ctx = kotlin.coroutines.coroutineContext
        src.open(0).use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                ctx.ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().toHex()
    }

    // ------------------------------------------------------------------ receiving

    private suspend fun runReceive(scanned: QrPayload, code: String? = null) {
        var qr = scanned
        try {
            val network = if (qr.needsWifiJoin) {
                _state.update { it.copy(phase = SessionPhase.CONNECTING, statusMessage = "Joining ${qr.ssid}…", networkName = qr.ssid) }
                if (joinDirect(qr)) null else {
                    status("Joining ${qr.ssid} as Wi-Fi…")
                    if (qr.band5 && !(qr.viaP2p && direct.canJoin)) {
                        // Not tried over Wi-Fi Direct (Android 8/9): same 7 s 5 GHz limit, then ask for 2.4 GHz.
                        try {
                            joiner.join(qr, timeoutMs = LEGACY_BAND5_JOIN_MS)
                        } catch (e: com.dextral.fileshare.transfer.net.WifiJoinException) {
                            requestBandFallback()
                            joiner.join(qr)
                        }
                    } else {
                        joiner.join(qr)
                    }
                }
            } else {
                _state.update { it.copy(phase = SessionPhase.CONNECTING, statusMessage = "Connecting to ${qr.senderName.ifEmpty { "sender" }}…") }
                null
            }
            val who = qr.senderName.ifEmpty { "sender" }
            status(if (qr.needsWifiJoin) "Connected. Contacting $who…" else "Connecting to $who…")
            val opener: (java.net.URL) -> HttpURLConnection = if (network != null) {
                { url -> network.openConnection(url) as HttpURLConnection }
            } else {
                { url -> url.openConnection() as HttpURLConnection }
            }
            if (code != null) qr = resolveByCode(qr, code, opener)
            val (client, manifest) = try {
                // A freshly joined network can need a few seconds for DHCP/routes on slow phones: retry longer.
                TransferClient.connectFirst(qr.baseUrls(), qr.token, opener, attempts = if (qr.needsWifiJoin) 6 else 3).also {
                    ConnectLog.mark("first HTTP response (manifest) OK")
                    ConnectLog.markTransferStart()
                }
            } catch (e: com.dextral.fileshare.transfer.client.TransferException) {
                if (qr.needsWifiJoin || e.message?.contains("token") == true) throw e
                // Same-Wi-Fi mode: most failures are "not on the same network" or router client isolation.
                val net = qr.ssid?.let { "“$it”" } ?: "the same Wi-Fi as the sender"
                throw IllegalStateException(
                    "Couldn't reach the sender. Make sure this phone is connected to $net. " +
                        "Some routers block devices from seeing each other; if so, ask the sender to use Create hotspot.",
                )
            }
            val peer = manifest.sender.ifEmpty { qr.senderName }
            if (qr.needsWifiJoin) linkFrequency(network).takeIf { it > 0 }?.let { f -> _state.update { it.copy(bandMhz = f) } }
            _state.update { st ->
                st.copy(
                    phase = SessionPhase.TRANSFERRING,
                    peerName = peer,
                    statusMessage = null,
                    items = manifest.items.map { TransferItemState(it.id, it.name, it.size, it.mime, incoming = true) },
                )
            }
            scope.launch { tickProgressWhileActive() }

            val ids = manifest.items.map { it.id }
            if (ids.any { !VALID_ID.matches(it) } || ids.toSet().size != ids.size) {
                throw IllegalStateException("The sender's file list is invalid")
            }

            val partDir = store.partDir(qr.token.hashCode().toUInt().toString(16))
            manifest.items.forEachIndexed { index, item ->
                ensureActiveSession()
                setItem(item.id) { it.copy(status = ItemStatus.ACTIVE) }
                // Local file name never comes from the peer.
                val part = java.io.File(partDir, "$index.part")
                try {
                    client.download(item, part) { liveBytes[item.id] = it }
                    ensureActiveSession()
                    val uri = withContext(Dispatchers.IO) { store.saveVerified(part, item.name, item.mime, item.group) }
                    part.delete()
                    liveBytes.remove(item.id)
                    setItem(item.id) { it.copy(status = ItemStatus.DONE, bytesDone = item.size, savedUri = uri.toString()) }
                    logHistory(HistoryRecord(TransferDirection.RECEIVED, item.name, item.size, item.mime, uri.toString(), peer, "phone", true), item.id)
                    retrying { client.ack(item.id) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: com.dextral.fileshare.transfer.client.TransferException) {
                    throw e // connection to the sender is gone: fail the session
                } catch (e: java.io.IOException) {
                    // Corrupt file or local save failure: mark this file failed, carry on with the rest.
                    part.delete()
                    liveBytes.remove(item.id)
                    val reason = if (e is IntegrityException) "File was corrupted in transit" else "Couldn't save: ${e.message}"
                    setItem(item.id) { it.copy(status = ItemStatus.FAILED, error = reason) }
                    logHistory(HistoryRecord(TransferDirection.RECEIVED, item.name, item.size, item.mime, null, peer, "phone", false), item.id)
                }
            }
            retrying { client.done() }
            partDir.deleteRecursively()
            val s = _state.value
            finish(if (s.completedCount == 0 && s.items.isNotEmpty()) SessionPhase.FAILED else SessionPhase.COMPLETED,
                error = if (s.failedCount > 0) "${s.failedCount} file(s) failed verification" else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "receive failed", e)
            fail(e.message ?: "Transfer failed")
        }
    }

    // ------------------------------------------------------------------ plumbing

    /** Best-effort notification to the sender; retried briefly, never fails the session. */
    /**
     * Android 10+ receiver and a Wi-Fi Direct sender: join through WifiP2pManager (no approval
     * dialog, no scan throttling). Returns false if the caller should join as plain Wi-Fi instead.
     */
    private suspend fun joinDirect(qr: QrPayload): Boolean {
        if (!qr.viaP2p || qr.password.isNullOrEmpty() || !direct.canJoin) return false
        return try {
            if (qr.band5) {
                try {
                    direct.join(qr.ssid!!, qr.password, timeoutMs = BAND5_JOIN_MS, anyBand = true, freqMhz = qr.freqMhz)
                } catch (e: com.dextral.fileshare.transfer.net.WifiJoinException) {
                    requestBandFallback()
                    // The sender recreates the group on 2.4 GHz (new channel): scan just that band.
                    direct.join(qr.ssid!!, qr.password, timeoutMs = 25_000)
                }
            } else {
                direct.join(qr.ssid!!, qr.password, freqMhz = qr.freqMhz)
            }
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ConnectLog.mark("p2p join failed: ${e.message}; falling back to Wi-Fi join")
            direct.stop()
            false
        }
    }

    /** 5 GHz join stalled: ask the sender (via our service advert) to recreate its group on 2.4 GHz. */
    private suspend fun requestBandFallback() {
        ConnectLog.mark("5 GHz join not done in ${BAND5_JOIN_MS}ms: asking sender for 2.4 GHz")
        status("Switching to 2.4 GHz…")
        direct.advertiseReceiver(fallback = true)
    }

    private suspend fun retrying(block: suspend () -> Unit) {
        repeat(3) { attempt ->
            try {
                block()
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt < 2) delay(500L * (attempt + 1))
            }
        }
    }

    private fun begin(role: SessionRole) {
        liveBytes.clear()
        historyLogged.clear()
        completing.set(false)
        nextItemIndex.set(0)
        _state.value = SessionState(role = role, phase = SessionPhase.PREPARING, startedAtMs = System.currentTimeMillis())
        TransferService.start(appContext)
    }

    /** Publishes [liveBytes] into [state] a few times a second and computes speed. */
    private suspend fun tickProgressWhileActive() {
        var lastBytes = _state.value.doneBytes
        var lastTime = System.currentTimeMillis()
        var speed = 0.0
        var ticks = 0
        while (scope.isActive && _state.value.phase.isActive) {
            delay(TICK_MS)
            // Watchdog: if the listening socket died, re-bind on the same port, or fail visibly.
            if (++ticks % WATCHDOG_TICKS == 0) {
                val srv = server
                if (srv != null && !srv.isAlive && !withContext(Dispatchers.IO) { srv.restartIfDead() }) {
                    failRestartable("Sharing stopped unexpectedly. Tap Restart to share again.")
                    return
                }
            }
            if (liveBytes.isNotEmpty()) {
                _state.update { st ->
                    st.copy(items = st.items.map { item ->
                        val live = liveBytes[item.id]
                        if (live != null && item.status != ItemStatus.DONE && item.status != ItemStatus.FAILED) {
                            item.copy(bytesDone = live, status = ItemStatus.ACTIVE)
                        } else item
                    })
                }
            }
            val now = System.currentTimeMillis()
            val bytes = _state.value.doneBytes
            val inst = (bytes - lastBytes).coerceAtLeast(0) * 1000.0 / (now - lastTime).coerceAtLeast(1)
            speed = if (speed == 0.0) inst else speed * 0.7 + inst * 0.3
            lastBytes = bytes
            lastTime = now
            _state.update { it.copy(speedBps = speed.toLong()) }
        }
    }

    private fun setItem(id: String, f: (TransferItemState) -> TransferItemState) =
        _state.update { st -> st.copy(items = st.items.map { if (it.id == id) f(it) else it }) }

    private fun status(msg: String) = _state.update { it.copy(statusMessage = msg) }

    private fun fail(message: String) = finish(SessionPhase.FAILED, message)

    private fun finish(phase: SessionPhase, error: String? = null) {
        if (!_state.value.phase.isActive) return
        _state.value.let { ConnectLog.logRate(it.doneBytes, it.bandMhz) }
        teardown()
        _state.update { it.copy(phase = phase, error = error, statusMessage = null, speedBps = 0) }
    }

    @Synchronized
    private fun teardown() {
        server?.let { s -> runCatching { s.stop() } }
        server = null
        endpoint = null
        bandFallbackJob?.cancel()
        bandFallbackJob = null
        hotspot.stop()
        joiner.leave()
        direct.stop()
    }

    private fun logHistory(record: HistoryRecord, key: String) {
        if (!historyLogged.add(key)) return
        scope.launch(Dispatchers.IO) {
            runCatching { historySink().record(record) }.onFailure { Log.w(TAG, "history write failed", it) }
        }
    }

    private val webPageBytes: ByteArray by lazy {
        runCatching { appContext.assets.open("web/index.html").use { it.readBytes() } }
            .getOrElse { "<h1>FileShare</h1>".toByteArray() }
    }

    private fun mimeFor(name: String): String =
        android.webkit.MimeTypeMap.getSingleton()
            .getMimeTypeFromExtension(name.substringAfterLast('.', "").lowercase()) ?: "application/octet-stream"

    companion object {
        private const val TAG = "TransferSession"
        private const val TICK_MS = 250L
        private const val WATCHDOG_TICKS = 8 // every 2 s
        private val VALID_ID = Regex("^[A-Za-z0-9_-]{1,32}$")

        /** "http://192.168.1.5:8080" (no path, no token; ":80" omitted). */
        fun shortUrl(host: String, port: Int) = if (port == 80) "http://$host" else "http://$host:$port"
        private fun itemId(i: Int) = "f$i"
        /** A one-channel Wi-Fi Direct join normally forms the group in 1–2 s; past 3 s, drop to 2.4 GHz. */
        private const val BAND5_JOIN_MS = 3_000L
        /** Android 8/9 plain Wi-Fi join (rare here: they advertise 2.4 GHz only). */
        private const val LEGACY_BAND5_JOIN_MS = 7_000L
    }
}
