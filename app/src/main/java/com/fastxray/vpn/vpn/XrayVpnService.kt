package com.fastxray.vpn.vpn

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.fastxray.vpn.FastXrayApp
import com.fastxray.vpn.MainActivity
import com.fastxray.vpn.R
import com.fastxray.vpn.data.XrayConfigBuilder
import com.fastxray.vpn.model.ConnectionState
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.model.StatsSource
import com.fastxray.vpn.model.TrafficSnapshot
import com.fastxray.vpn.network.LatencyTester
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import libv2ray.CoreCallbackHandler
import libv2ray.CoreController
import libv2ray.Libv2ray
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * Parses CoreController.queryAllOutboundTrafficStats() output verified from
 * AndroidLibXrayLite v26.12.22:
 *   format: "tag,direction,value;tag,direction,value;"
 * Note: queryAllOutboundTrafficStats() retrieves AND resets counters in Go.
 */
object OutboundStatsParser {
    data class Delta(val uplinkBytes: Long = 0L, val downlinkBytes: Long = 0L)

    fun parse(raw: String?, targetTag: String = "proxy"): Delta {
        if (raw.isNullOrBlank()) return Delta()
        var up = 0L
        var down = 0L
        for (entry in raw.split(';')) {
            val trimmed = entry.trim()
            if (trimmed.isEmpty()) continue
            val parts = trimmed.split(',')
            if (parts.size != 3) continue
            val tag = parts[0].trim()
            val direction = parts[1].trim().lowercase()
            val value = parts[2].trim().toLongOrNull() ?: continue
            if (tag != targetTag || value < 0L) continue
            when (direction) {
                "uplink" -> up += value
                "downlink" -> down += value
            }
        }
        return Delta(uplinkBytes = up, downlinkBytes = down)
    }
}

/**
 * Real Android VpnService backed by pinned AndroidLibXrayLite v26.12.22 and
 * hev-socks5-tunnel 2.21.0.
 *
 * Uses exact verified native APIs:
 * - Libv2ray.initCoreEnv(String, String)
 * - Libv2ray.newCoreController(CoreCallbackHandler)
 * - CoreController.startLoop(String, int) / stopLoop() / getIsRunning() / queryAllOutboundTrafficStats()
 * - hev.htproxy.TProxyService.TProxyStartService(String, int) / TProxyStopService() / TProxyIsRunning() / TProxyGetStats()
 *
 * Connectivity verification honesty:
 * - The SOCKS5 HTTPS 204 probe verifies the Xray outbound path from this app.
 * - Cross-app TUN routing is continuously monitored via hev-socks5-tunnel txPackets/rxPackets counters.
 * - For guaranteed OS-level leak blocking, enable Android Always-on VPN + "Block connections without VPN".
 */
class XrayVpnService : VpnService() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var vpnInterface: ParcelFileDescriptor? = null
    private var coreController: CoreController? = null
    private var connectJob: Job? = null
    private var trafficJob: Job? = null
    private var activeNode: ServerNode? = null
    private val sessionSeq = AtomicLong(0L)
    private var networkCallback: ConnectivityManager.NetworkCallback? = null

    private val coreCallback = object : CoreCallbackHandler {
        override fun startup(): Long = 0L
        override fun shutdown(): Long = 0L
        override fun onEmitStatus(p0: Long, p1: String?): Long = 0L
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> {
                val nodeJson = intent.getStringExtra(EXTRA_SERVER_JSON)
                if (nodeJson.isNullOrBlank()) {
                    broadcastState(
                        state = ConnectionState.ERROR,
                        server = null,
                        traffic = TrafficSnapshot(),
                        errorMessage = "Missing server configuration.",
                        failedServerId = null,
                        verifiedPingMs = null
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                val node = runCatching { Json.decodeFromString<ServerNode>(nodeJson) }.getOrNull()
                if (node == null) {
                    broadcastState(
                        state = ConnectionState.ERROR,
                        server = null,
                        traffic = TrafficSnapshot(),
                        errorMessage = "Invalid server configuration.",
                        failedServerId = null,
                        verifiedPingMs = null
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }
                startVpn(node)
            }

            ACTION_STOP -> stopVpn()
        }
        return START_STICKY
    }

    private fun startVpn(node: ServerNode) {
        val currentSession = sessionSeq.incrementAndGet()
        connectJob?.cancel()
        stopCoreAndTunnel()

        activeNode = node
        broadcastState(ConnectionState.CONNECTING, node, TrafficSnapshot(), null, null, null)
        startForegroundWithNotification("Connecting to ${node.remark}...")

        connectJob = serviceScope.launch {
            try {
                // 1. Initialize Xray runtime environment inside :vpn process
                Libv2ray.initCoreEnv(filesDir.absolutePath, "")

                // 2. Build valid Xray JSON config for the selected server (including DNS-out rule)
                val configJson = XrayConfigBuilder.build(node)

                // 3. Start Xray CoreController on local SOCKS5/HTTP inbounds (tunFd = 0 when using hev-socks5-tunnel)
                val controller = Libv2ray.newCoreController(coreCallback)
                controller.startLoop(configJson, 0)
                coreController = controller

                // 4. Verify Xray core actually entered running state
                val coreReady = awaitCondition(timeoutMs = 3500L, stepMs = 150L) {
                    controller.isRunning
                }
                if (!coreReady) {
                    throw IllegalStateException("Xray core did not start within 3.5 seconds.")
                }

                // 5. Establish Android IPv4 + IPv6 TUN interface and exclude this app to avoid loops
                val builder = Builder()
                    .setSession("FastXray VPN")
                    .setMtu(VPN_MTU)
                    .setMetered(false)
                    .addAddress("10.10.14.1", 30)
                    .addRoute("0.0.0.0", 0)
                    .addAddress("fc00::1", 128)
                    .addRoute("::", 0)
                    .addDnsServer("1.1.1.1")
                    .addDnsServer("8.8.8.8")
                    .addDnsServer("2606:4700:4700::1111")
                    .addDisallowedApplication(packageName)

                val pfd = builder.establish()
                    ?: throw IllegalStateException("Android VPN permission was denied or revoked.")
                vpnInterface = pfd

                // Track Wi-Fi / cellular handoffs so Android updates the VPN's underlying network
                registerNetworkChangeCallback(currentSession)

                // 6. Start native hev-socks5-tunnel bridge and verify it is running
                val hevConfig = Tun2SocksBridge.writeConfigFile(this@XrayVpnService, VPN_MTU)
                val bridgeStarted = Tun2SocksBridge.start(hevConfig, pfd.fd)
                val bridgeReady = bridgeStarted && awaitCondition(timeoutMs = 2500L, stepMs = 150L) {
                    Tun2SocksBridge.isRunning()
                }
                if (!bridgeReady) {
                    throw IllegalStateException("Native tun2socks bridge failed to enter running state.")
                }

                // 7. Real connectivity verification through the active Xray SOCKS5 inbound
                if (sessionSeq.get() != currentSession) return@launch
                broadcastState(ConnectionState.VERIFYING, node, TrafficSnapshot(), null, null, null)
                updateNotification("Verifying tunnel · ${node.remark}")

                val verifiedPingMs = verifyProxyConnectivity()
                    ?: throw IllegalStateException("Tunnel started, but HTTPS traffic check failed through ${node.remark}.")

                // 8. Re-verify both native engines remain alive after probe
                if (!controller.isRunning || !Tun2SocksBridge.isRunning()) {
                    throw IllegalStateException("VPN tunnel stopped unexpectedly during verification.")
                }

                if (sessionSeq.get() != currentSession) return@launch
                broadcastState(
                    state = ConnectionState.CONNECTED,
                    server = node,
                    traffic = TrafficSnapshot(),
                    errorMessage = null,
                    failedServerId = null,
                    verifiedPingMs = verifiedPingMs
                )
                updateNotification("Connected · ${node.remark} (${verifiedPingMs} ms)")
                startTrafficMonitor(node, currentSession)
            } catch (e: Exception) {
                if (sessionSeq.get() != currentSession) return@launch
                stopCoreAndTunnel()
                broadcastState(
                    state = ConnectionState.ERROR,
                    server = node,
                    traffic = TrafficSnapshot(),
                    errorMessage = e.localizedMessage ?: "Failed to establish verified VPN connection.",
                    failedServerId = node.id,
                    verifiedPingMs = null
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun registerNetworkChangeCallback(sessionId: Long) {
        unregisterNetworkChangeCallback()
        val cm = getSystemService(ConnectivityManager::class.java) ?: return
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (sessionSeq.get() != sessionId) return
                runCatching { setUnderlyingNetworks(arrayOf(network)) }
            }

            override fun onLost(network: Network) {
                if (sessionSeq.get() != sessionId) return
                runCatching { setUnderlyingNetworks(null) }
            }
        }
        runCatching {
            cm.registerNetworkCallback(request, callback)
            networkCallback = callback
        }
    }

    private fun unregisterNetworkChangeCallback() {
        val cb = networkCallback ?: return
        networkCallback = null
        runCatching {
            getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(cb)
        }
    }

    /**
     * Executes a real HTTPS GET to https://www.gstatic.com/generate_204 explicitly routed
     * through Xray's local SOCKS5 inbound (127.0.0.1:10808).
     *
     * Note: This proves the Xray outbound proxy passes HTTPS traffic, NOT that another app's
     * traffic has crossed the TUN interface. Cross-app TUN traffic is confirmed via txPackets/rxPackets.
     */
    private suspend fun verifyProxyConnectivity(): Long? = withContext(Dispatchers.IO) {
        runCatching {
            val socksProxy = Proxy(
                Proxy.Type.SOCKS,
                InetSocketAddress(XrayConfigBuilder.LOCAL_SOCKS_HOST, XrayConfigBuilder.LOCAL_SOCKS_PORT)
            )
            val client = OkHttpClient.Builder()
                .proxy(socksProxy)
                .connectTimeout(7, TimeUnit.SECONDS)
                .readTimeout(7, TimeUnit.SECONDS)
                .callTimeout(9, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()

            val request = Request.Builder()
                .url(LatencyTester.DELAY_TEST_URL)
                .header("Connection", "close")
                .build()

            val startNs = System.nanoTime()
            client.newCall(request).execute().use { response ->
                if (response.code in 200..204) {
                    ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
                } else {
                    null
                }
            }
        }.getOrNull()
    }

    private suspend fun awaitCondition(
        timeoutMs: Long,
        stepMs: Long,
        condition: () -> Boolean
    ): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            delay(stepMs)
        }
        return condition()
    }

    /**
     * Monitors actual VPN tunnel bytes using hev-socks5-tunnel TProxyGetStats()
     * (txBytes = upload, rxBytes = download), falling back to AndroidLibXrayLite v26.12.22's
     * queryAllOutboundTrafficStats() (which returns & resets deltas per call).
     */
    private fun startTrafficMonitor(node: ServerNode, sessionId: Long) {
        trafficJob?.cancel()
        val connectedAtMs = SystemClock.elapsedRealtime()
        var prevSampleMs = connectedAtMs
        var prevNativeUp = 0L
        var prevNativeDown = 0L
        var baseNativeUp: Long? = null
        var baseNativeDown: Long? = null
        var nativeInitialized = false

        var cumulativeCoreUp = 0L
        var cumulativeCoreDown = 0L

        trafficJob = serviceScope.launch {
            while (isActive && sessionSeq.get() == sessionId) {
                delay(1000L)
                val nowMs = SystemClock.elapsedRealtime()

                val coreAlive = coreController?.isRunning == true
                val bridgeAlive = Tun2SocksBridge.isRunning()
                if (!coreAlive || !bridgeAlive) {
                    if (sessionSeq.get() == sessionId) {
                        stopCoreAndTunnel()
                        broadcastState(
                            state = ConnectionState.ERROR,
                            server = node,
                            traffic = TrafficSnapshot(),
                            errorMessage = "VPN tunnel interrupted unexpectedly.",
                            failedServerId = node.id,
                            verifiedPingMs = null
                        )
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                    break
                }

                val elapsedSec = ((nowMs - prevSampleMs) / 1000.0).coerceAtLeast(0.1)
                val nativeStats = Tun2SocksBridge.getTypedStats()
                val snapshot = if (nativeStats != null) {
                    if (!nativeInitialized) {
                        baseNativeUp = nativeStats.txBytes
                        baseNativeDown = nativeStats.rxBytes
                        prevNativeUp = nativeStats.txBytes
                        prevNativeDown = nativeStats.rxBytes
                        nativeInitialized = true
                    }
                    val deltaUp = (nativeStats.txBytes - prevNativeUp).coerceAtLeast(0L)
                    val deltaDown = (nativeStats.rxBytes - prevNativeDown).coerceAtLeast(0L)
                    prevNativeUp = nativeStats.txBytes
                    prevNativeDown = nativeStats.rxBytes

                    TrafficSnapshot(
                        uploadBytesPerSec = (deltaUp / elapsedSec).toLong(),
                        downloadBytesPerSec = (deltaDown / elapsedSec).toLong(),
                        totalUploadBytes = (nativeStats.txBytes - (baseNativeUp ?: 0L)).coerceAtLeast(0L),
                        totalDownloadBytes = (nativeStats.rxBytes - (baseNativeDown ?: 0L)).coerceAtLeast(0L),
                        txPackets = nativeStats.txPackets,
                        rxPackets = nativeStats.rxPackets,
                        connectedDurationSec = ((nowMs - connectedAtMs) / 1000L).coerceAtLeast(0L),
                        statsSource = StatsSource.TUNNEL_NATIVE
                    )
                } else {
                    // AndroidLibXrayLite v26.12.22 retrieves AND resets counters on each call.
                    val raw = runCatching { coreController?.queryAllOutboundTrafficStats() }.getOrNull()
                    val delta = OutboundStatsParser.parse(raw, "proxy")
                    cumulativeCoreUp += delta.uplinkBytes
                    cumulativeCoreDown += delta.downlinkBytes

                    TrafficSnapshot(
                        uploadBytesPerSec = (delta.uplinkBytes / elapsedSec).toLong(),
                        downloadBytesPerSec = (delta.downlinkBytes / elapsedSec).toLong(),
                        totalUploadBytes = cumulativeCoreUp,
                        totalDownloadBytes = cumulativeCoreDown,
                        txPackets = 0L,
                        rxPackets = 0L,
                        connectedDurationSec = ((nowMs - connectedAtMs) / 1000L).coerceAtLeast(0L),
                        statsSource = StatsSource.XRAY_CORE
                    )
                }

                prevSampleMs = nowMs
                broadcastState(ConnectionState.CONNECTED, node, snapshot, null, null, null)
            }
        }
    }

    private fun stopVpn() {
        sessionSeq.incrementAndGet()
        connectJob?.cancel()
        connectJob = null

        val lastNode = activeNode
        broadcastState(ConnectionState.DISCONNECTING, lastNode, TrafficSnapshot(), null, null, null)
        stopCoreAndTunnel()
        broadcastState(ConnectionState.DISCONNECTED, lastNode, TrafficSnapshot(), null, null, null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopCoreAndTunnel() {
        unregisterNetworkChangeCallback()
        trafficJob?.cancel()
        trafficJob = null

        Tun2SocksBridge.stop()
        runCatching {
            coreController?.let { controller ->
                if (controller.isRunning) {
                    controller.stopLoop()
                }
            }
        }
        coreController = null

        runCatching { vpnInterface?.close() }
        vpnInterface = null
        activeNode = null
    }

    override fun onRevoke() {
        stopVpn()
        super.onRevoke()
    }

    override fun onDestroy() {
        sessionSeq.incrementAndGet()
        connectJob?.cancel()
        stopCoreAndTunnel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startForegroundWithNotification(contentText: String) {
        val notification = buildNotification(contentText)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startForeground(
                FastXrayApp.VPN_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
            )
        } else {
            startForeground(FastXrayApp.VPN_NOTIFICATION_ID, notification)
        }
    }

    private fun updateNotification(contentText: String) {
        getSystemService(NotificationManager::class.java)
            ?.notify(FastXrayApp.VPN_NOTIFICATION_ID, buildNotification(contentText))
    }

    private fun buildNotification(contentText: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val disconnectIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, XrayVpnService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        return NotificationCompat.Builder(this, FastXrayApp.VPN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_vpn_shield)
            .setContentTitle(getString(R.string.app_name))
            .setContentText(contentText)
            .setOngoing(true)
            .setContentIntent(openIntent)
            .addAction(0, getString(R.string.action_disconnect), disconnectIntent)
            .build()
    }

    private fun broadcastState(
        state: ConnectionState,
        server: ServerNode?,
        traffic: TrafficSnapshot,
        errorMessage: String?,
        failedServerId: String?,
        verifiedPingMs: Long?
    ) {
        val intent = Intent(ACTION_STATE_CHANGED).apply {
            setPackage(packageName)
            putExtra(EXTRA_STATE, state.name)
            putExtra(EXTRA_SERVER_ID, server?.id)
            putExtra(EXTRA_FAILED_SERVER_ID, failedServerId)
            putExtra(EXTRA_UP_SPEED, traffic.uploadBytesPerSec)
            putExtra(EXTRA_DOWN_SPEED, traffic.downloadBytesPerSec)
            putExtra(EXTRA_TOTAL_UP, traffic.totalUploadBytes)
            putExtra(EXTRA_TOTAL_DOWN, traffic.totalDownloadBytes)
            putExtra(EXTRA_TX_PACKETS, traffic.txPackets)
            putExtra(EXTRA_RX_PACKETS, traffic.rxPackets)
            putExtra(EXTRA_DURATION_SEC, traffic.connectedDurationSec)
            putExtra(EXTRA_STATS_SOURCE, traffic.statsSource.name)
            putExtra(EXTRA_VERIFIED_PING_MS, verifiedPingMs ?: -1L)
            putExtra(EXTRA_ERROR_MSG, errorMessage)
        }
        sendBroadcast(intent)
    }

    companion object {
        const val ACTION_START = "com.fastxray.vpn.START"
        const val ACTION_STOP = "com.fastxray.vpn.STOP"
        const val ACTION_STATE_CHANGED = "com.fastxray.vpn.STATE_CHANGED"

        const val EXTRA_SERVER_JSON = "extra_server_json"
        const val EXTRA_STATE = "extra_state"
        const val EXTRA_SERVER_ID = "extra_server_id"
        const val EXTRA_FAILED_SERVER_ID = "extra_failed_server_id"
        const val EXTRA_UP_SPEED = "extra_up_speed"
        const val EXTRA_DOWN_SPEED = "extra_down_speed"
        const val EXTRA_TOTAL_UP = "extra_total_up"
        const val EXTRA_TOTAL_DOWN = "extra_total_down"
        const val EXTRA_TX_PACKETS = "extra_tx_packets"
        const val EXTRA_RX_PACKETS = "extra_rx_packets"
        const val EXTRA_DURATION_SEC = "extra_duration_sec"
        const val EXTRA_STATS_SOURCE = "extra_stats_source"
        const val EXTRA_VERIFIED_PING_MS = "extra_verified_ping_ms"
        const val EXTRA_ERROR_MSG = "extra_error_msg"

        private const val VPN_MTU = 1500
    }
}
