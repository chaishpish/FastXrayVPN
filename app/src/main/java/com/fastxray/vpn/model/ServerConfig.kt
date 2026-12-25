package com.fastxray.vpn.model

import kotlinx.serialization.Serializable

@Serializable
enum class Protocol(val displayName: String, val scheme: String, val xrayOutboundProtocol: String) {
    VLESS("VLESS", "vless", "vless"),
    VMESS("VMess", "vmess", "vmess"),
    TROJAN("Trojan", "trojan", "trojan"),
    SHADOWSOCKS("Shadowsocks", "ss", "shadowsocks")
}

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    VERIFYING,
    CONNECTED,
    DISCONNECTING,
    ERROR
}

enum class ServerListSource {
    NONE,
    FRESH,
    CACHED
}

@Serializable
enum class DelaySource {
    NONE,
    TCP_PRECHECK,
    XRAY_PROXY
}

enum class StatsSource {
    NONE,
    TUNNEL_NATIVE,
    XRAY_CORE
}

@Serializable
data class ServerNode(
    val id: String,
    val remark: String,
    val protocol: Protocol,
    val address: String,
    val port: Int,
    // Auth credentials
    val uuid: String = "",
    val password: String = "",
    val encryption: String = "none",
    val method: String = "",
    val flow: String = "",
    val alterId: Int = 0,
    val plugin: String = "",
    val pluginOpts: String = "",
    // Transport settings
    val network: String = "tcp",
    val headerType: String = "none",
    val host: String = "",
    val path: String = "",
    val serviceName: String = "",
    val mode: String = "",
    val authority: String = "",
    val kcpSeed: String = "",
    val quicSecurity: String = "none",
    val quicKey: String = "",
    val extraJson: String = "",
    // TLS / Reality settings
    val security: String = "none",
    val sni: String = "",
    val alpn: List<String> = emptyList(),
    val fingerprint: String = "",
    val publicKey: String = "",
    val shortId: String = "",
    val spiderX: String = "",
    val allowInsecure: Boolean = false,
    // Runtime probe results
    val rawUri: String = "",
    val tcpLatencyMs: Long? = null,
    val latencyMs: Long? = null,
    val delaySource: DelaySource = DelaySource.NONE,
    val isReachable: Boolean? = null
)

data class TrafficSnapshot(
    val uploadBytesPerSec: Long = 0L,
    val downloadBytesPerSec: Long = 0L,
    val totalUploadBytes: Long = 0L,
    val totalDownloadBytes: Long = 0L,
    val txPackets: Long = 0L,
    val rxPackets: Long = 0L,
    val connectedDurationSec: Long = 0L,
    val statsSource: StatsSource = StatsSource.NONE
)

data class SkippedEntry(
    val uriPreview: String,
    val reason: String
)

data class ParseReport(
    val servers: List<ServerNode>,
    val totalLines: Int,
    val duplicateCount: Int,
    val skippedCount: Int,
    val skippedEntries: List<SkippedEntry> = emptyList()
)

data class VpnStatusSnapshot(
    val state: ConnectionState = ConnectionState.DISCONNECTED,
    val activeServer: ServerNode? = null,
    val traffic: TrafficSnapshot = TrafficSnapshot(),
    val errorMessage: String? = null
)
