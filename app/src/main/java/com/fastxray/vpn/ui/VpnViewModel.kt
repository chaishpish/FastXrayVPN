package com.fastxray.vpn.ui

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.fastxray.vpn.data.FetchResult
import com.fastxray.vpn.data.ServerCacheStore
import com.fastxray.vpn.data.SubscriptionFetcher
import com.fastxray.vpn.model.ConnectionState
import com.fastxray.vpn.model.DelaySource
import com.fastxray.vpn.model.ServerListSource
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.model.StatsSource
import com.fastxray.vpn.model.TrafficSnapshot
import com.fastxray.vpn.network.LatencyTester
import com.fastxray.vpn.vpn.VpnController
import com.fastxray.vpn.vpn.XrayVpnService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class MainUiState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val servers: List<ServerNode> = emptyList(),
    val selectedServer: ServerNode? = null,
    val listSource: ServerListSource = ServerListSource.NONE,
    val traffic: TrafficSnapshot = TrafficSnapshot(),
    val isRefreshing: Boolean = false,
    val isTestingLatency: Boolean = false,
    val testedCount: Int = 0,
    val fallbackStatusMessage: String? = null,
    val errorMessage: String? = null,
    val lastUpdatedMillis: Long? = null,
    val skippedConfigCount: Int = 0,
    val skippedReasons: List<String> = emptyList()
)

class VpnViewModel(application: Application) : AndroidViewModel(application) {

    private val fetcher = SubscriptionFetcher()
    private val cacheStore = ServerCacheStore(application)
    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    // Bounded automatic fallback state (prevents infinite reconnection loops)
    private val attemptedServerIds = LinkedHashSet<String>()
    private var userInitiatedDisconnect = false
    private val maxFallbackAttempts = 3
    private var lastFetchAttemptMs = 0L
    private val startRefreshDebounceMs = 5_000L

    private val vpnStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != XrayVpnService.ACTION_STATE_CHANGED) return
            val stateName = intent.getStringExtra(XrayVpnService.EXTRA_STATE) ?: return
            val state = runCatching { ConnectionState.valueOf(stateName) }
                .getOrDefault(ConnectionState.DISCONNECTED)
            val error = intent.getStringExtra(XrayVpnService.EXTRA_ERROR_MSG)
            val failedServerId = intent.getStringExtra(XrayVpnService.EXTRA_FAILED_SERVER_ID)
            val verifiedPingMs = intent.getLongExtra(XrayVpnService.EXTRA_VERIFIED_PING_MS, -1L)
                .takeIf { it > 0L }
            val statsSourceName = intent.getStringExtra(XrayVpnService.EXTRA_STATS_SOURCE)
            val statsSource = runCatching {
                StatsSource.valueOf(statsSourceName ?: StatsSource.NONE.name)
            }.getOrDefault(StatsSource.NONE)

            val traffic = TrafficSnapshot(
                uploadBytesPerSec = intent.getLongExtra(XrayVpnService.EXTRA_UP_SPEED, 0L),
                downloadBytesPerSec = intent.getLongExtra(XrayVpnService.EXTRA_DOWN_SPEED, 0L),
                totalUploadBytes = intent.getLongExtra(XrayVpnService.EXTRA_TOTAL_UP, 0L),
                totalDownloadBytes = intent.getLongExtra(XrayVpnService.EXTRA_TOTAL_DOWN, 0L),
                txPackets = intent.getLongExtra(XrayVpnService.EXTRA_TX_PACKETS, 0L),
                rxPackets = intent.getLongExtra(XrayVpnService.EXTRA_RX_PACKETS, 0L),
                connectedDurationSec = intent.getLongExtra(XrayVpnService.EXTRA_DURATION_SEC, 0L),
                statsSource = statsSource
            )

            if (state == ConnectionState.CONNECTED) {
                attemptedServerIds.clear()
                _uiState.update { current ->
                    val updatedSelected = verifiedPingMs?.let { ping ->
                        current.selectedServer?.copy(
                            latencyMs = ping,
                            delaySource = DelaySource.XRAY_PROXY,
                            isReachable = true
                        )
                    } ?: current.selectedServer
                    current.copy(
                        connectionState = ConnectionState.CONNECTED,
                        selectedServer = updatedSelected,
                        traffic = traffic,
                        fallbackStatusMessage = null,
                        errorMessage = null
                    )
                }
                return
            }

            if (state == ConnectionState.ERROR && !userInitiatedDisconnect) {
                handleConnectionFailureWithFallback(failedServerId, error)
                return
            }

            _uiState.update { current ->
                current.copy(
                    connectionState = state,
                    traffic = traffic,
                    fallbackStatusMessage = if (state == ConnectionState.DISCONNECTED) null else current.fallbackStatusMessage,
                    errorMessage = error ?: current.errorMessage.takeIf { state == ConnectionState.ERROR }
                )
            }
        }
    }

    init {
        val filter = IntentFilter(XrayVpnService.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(
            application,
            vpnStateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        // Load persisted cache immediately (if any), then refresh live feed on launch.
        initializeAndRefresh()
    }

    private fun initializeAndRefresh() {
        viewModelScope.launch {
            val cached = cacheStore.load()
            if (cached != null) {
                _uiState.update {
                    it.copy(
                        servers = cached.servers,
                        selectedServer = selectFastestWorking(cached.servers),
                        listSource = ServerListSource.CACHED,
                        lastUpdatedMillis = cached.updatedAtMillis
                    )
                }
            }
            refreshAndSelectFastest()
        }
    }

    /**
     * Called from Activity ON_START so the subscription refreshes whenever the app starts,
     * while preventing duplicate requests when init and first ON_START fire back-to-back.
     */
    fun onAppStarted() {
        val state = _uiState.value
        if (state.isRefreshing || state.isTestingLatency) return
        val now = System.currentTimeMillis()
        if (now - lastFetchAttemptMs < startRefreshDebounceMs) return
        refreshAndSelectFastest()
    }

    fun refreshAndSelectFastest() {
        if (_uiState.value.isRefreshing) return
        lastFetchAttemptMs = System.currentTimeMillis()
        viewModelScope.launch {
            _uiState.update { it.copy(isRefreshing = true, testedCount = 0, errorMessage = null) }
            when (val result = fetcher.fetchServers()) {
                is FetchResult.Success -> {
                    val freshServers = result.report.servers
                    val reasons = result.report.skippedEntries
                        .map { "${it.uriPreview}: ${it.reason}" }
                        .take(5)
                    cacheStore.saveIfValid(
                        servers = freshServers,
                        updatedAtMillis = result.fetchedAtMillis,
                        sourceUrl = result.sourceUrl
                    )

                    _uiState.update { current ->
                        val keepActive = current.connectionState == ConnectionState.CONNECTED ||
                            current.connectionState == ConnectionState.VERIFYING ||
                            current.connectionState == ConnectionState.CONNECTING
                        val retainedSelection = current.selectedServer?.takeIf { prev ->
                            freshServers.any { s -> s.id == prev.id } &&
                                (keepActive || (prev.isReachable == true && prev.delaySource == DelaySource.XRAY_PROXY))
                        }
                        current.copy(
                            servers = freshServers,
                            selectedServer = retainedSelection,
                            listSource = ServerListSource.FRESH,
                            isRefreshing = false,
                            isTestingLatency = true,
                            testedCount = 0,
                            lastUpdatedMillis = result.fetchedAtMillis,
                            skippedConfigCount = result.report.skippedCount,
                            skippedReasons = reasons
                        )
                    }
                    runProxyLatencyScan(freshServers)
                }

                is FetchResult.Failure -> {
                    val cached = cacheStore.load()
                    if (cached != null) {
                        _uiState.update {
                            it.copy(
                                servers = cached.servers,
                                selectedServer = it.selectedServer ?: selectFastestWorking(cached.servers),
                                listSource = ServerListSource.CACHED,
                                lastUpdatedMillis = cached.updatedAtMillis,
                                isRefreshing = false,
                                isTestingLatency = true,
                                errorMessage = "${result.message} Showing cached servers."
                            )
                        }
                        runProxyLatencyScan(cached.servers)
                    } else {
                        _uiState.update {
                            it.copy(
                                listSource = ServerListSource.NONE,
                                isRefreshing = false,
                                isTestingLatency = false,
                                errorMessage = result.message
                            )
                        }
                    }
                }
            }
        }
    }

    private suspend fun runProxyLatencyScan(servers: List<ServerNode>) {
        var progressCount = 0
        val tested = LatencyTester.testAll(
            context = getApplication(),
            servers = servers,
            useTcpPrecheck = true
        ) {
            progressCount += 1
            _uiState.update { state -> state.copy(testedCount = progressCount) }
        }

        val fastestWorking = selectFastestWorking(tested)
        // Persist updated latency results only when at least one server passed verification
        // so an offline/captive-portal run never wipes a previously valid ranked cache.
        val lastTimestamp = _uiState.value.lastUpdatedMillis ?: System.currentTimeMillis()
        if (fastestWorking != null) {
            cacheStore.saveIfValid(
                servers = tested,
                updatedAtMillis = lastTimestamp,
                sourceUrl = com.fastxray.vpn.BuildConfig.SUBSCRIPTION_URL
            )
        }

        _uiState.update { current ->
            val keepConnectedNode = current.connectionState == ConnectionState.CONNECTED ||
                current.connectionState == ConnectionState.VERIFYING ||
                current.connectionState == ConnectionState.CONNECTING
            // Never automatically select a server that failed Xray outbound connectivity testing.
            val nextSelected = if (keepConnectedNode) {
                current.selectedServer ?: fastestWorking
            } else {
                fastestWorking
            }
            current.copy(
                servers = tested,
                selectedServer = nextSelected,
                isTestingLatency = false,
                errorMessage = if (fastestWorking == null && tested.isNotEmpty() && !keepConnectedNode) {
                    current.errorMessage ?: "Imported ${tested.size} server(s), but none passed Xray connectivity testing."
                } else {
                    current.errorMessage
                }
            )
        }
    }

    private fun handleConnectionFailureWithFallback(failedServerId: String?, error: String?) {
        if (!failedServerId.isNullOrBlank()) {
            attemptedServerIds.add(failedServerId)
            // Mark failed node unreachable for this session
            _uiState.update { current ->
                current.copy(
                    servers = current.servers.map { node ->
                        if (node.id == failedServerId) node.copy(isReachable = false) else node
                    }
                )
            }
        }

        val nextCandidate = _uiState.value.servers.firstOrNull { node ->
            node.id !in attemptedServerIds &&
                node.isReachable == true &&
                node.delaySource == DelaySource.XRAY_PROXY
        }

        if (nextCandidate != null && attemptedServerIds.size < maxFallbackAttempts) {
            attemptedServerIds.add(nextCandidate.id)
            val attemptNumber = attemptedServerIds.size
            _uiState.update {
                it.copy(
                    selectedServer = nextCandidate,
                    connectionState = ConnectionState.CONNECTING,
                    fallbackStatusMessage = "Fallback $attemptNumber/$maxFallbackAttempts · Trying ${nextCandidate.remark}",
                    errorMessage = null
                )
            }
            VpnController.start(getApplication(), nextCandidate)
        } else {
            val attempts = attemptedServerIds.size.coerceAtLeast(1)
            attemptedServerIds.clear()
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.ERROR,
                    fallbackStatusMessage = null,
                    errorMessage = error
                        ?: "All $attempts attempted server(s) failed connectivity verification."
                )
            }
        }
    }

    private fun selectFastestWorking(servers: List<ServerNode>): ServerNode? {
        return servers
            .filter { it.isReachable == true && it.delaySource == DelaySource.XRAY_PROXY && it.latencyMs != null }
            .minByOrNull { it.latencyMs ?: Long.MAX_VALUE }
    }

    fun selectServer(node: ServerNode) {
        userInitiatedDisconnect = false
        attemptedServerIds.clear()
        _uiState.update {
            it.copy(
                selectedServer = node,
                fallbackStatusMessage = null,
                errorMessage = null
            )
        }
        if (_uiState.value.connectionState == ConnectionState.CONNECTED) {
            attemptedServerIds.add(node.id)
            VpnController.start(getApplication(), node)
        }
    }

    fun connectSelected() {
        val target = _uiState.value.selectedServer
            ?: selectFastestWorking(_uiState.value.servers)
            ?: return
        userInitiatedDisconnect = false
        attemptedServerIds.clear()
        attemptedServerIds.add(target.id)
        _uiState.update {
            it.copy(
                selectedServer = target,
                fallbackStatusMessage = null,
                errorMessage = null
            )
        }
        VpnController.start(getApplication(), target)
    }

    fun disconnect() {
        userInitiatedDisconnect = true
        attemptedServerIds.clear()
        _uiState.update { it.copy(fallbackStatusMessage = null) }
        VpnController.stop(getApplication())
    }

    fun clearError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    override fun onCleared() {
        runCatching { getApplication<Application>().unregisterReceiver(vpnStateReceiver) }
        super.onCleared()
    }
}
