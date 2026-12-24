package com.fastxray.vpn.vpn

import android.content.Context
import com.fastxray.vpn.data.XrayConfigBuilder
import hev.htproxy.TProxyService
import java.io.File

data class NativeTunnelStats(
    val txPackets: Long,
    val txBytes: Long,
    val rxPackets: Long,
    val rxBytes: Long
)

/**
 * Configures and controls the native hev-socks5-tunnel (tun2socks) packet bridge
 * connecting the Android VpnService TUN file descriptor to Xray's local SOCKS5 inbound.
 *
 * Verified upstream JNI class & methods (heiher/hev-socks5-tunnel AAR):
 *   package hev.htproxy;
 *   TProxyStartService(String configPath, int fd): boolean
 *   TProxyStopService(): boolean
 *   TProxyIsRunning(): boolean
 *   TProxyGetStats(): long[] -> [txPackets, txBytes, rxPackets, rxBytes]
 */
object Tun2SocksBridge {

    fun writeConfigFile(context: Context, mtu: Int = 1500): File {
        val configFile = File(context.cacheDir, "hev-socks5-tunnel.yml")
        val yaml = """
            tunnel:
              name: tun0
              mtu: $mtu
              multi-queue: false
              ipv4: 10.10.14.1
              ipv6: 'fc00::1'

            socks5:
              port: ${XrayConfigBuilder.LOCAL_SOCKS_PORT}
              address: ${XrayConfigBuilder.LOCAL_SOCKS_HOST}
              udp: 'udp'

            misc:
              task-stack-size: 81920
              connect-timeout: 5000
              read-write-timeout: 60000
              log-file: stderr
              log-level: warn
              limit-nofile: 65535
        """.trimIndent()
        configFile.writeText(yaml)
        return configFile
    }

    fun start(configFile: File, tunFd: Int): Boolean {
        return runCatching {
            TProxyService.TProxyStartService(configFile.absolutePath, tunFd)
        }.getOrDefault(false)
    }

    fun stop() {
        runCatching {
            if (TProxyService.TProxyIsRunning()) {
                TProxyService.TProxyStopService()
            }
        }
    }

    fun isRunning(): Boolean {
        return runCatching { TProxyService.TProxyIsRunning() }.getOrDefault(false)
    }

    /**
     * Reads exact tunnel counters from hev_socks5_tunnel_stats().
     * Array order: [0]=tx_packets, [1]=tx_bytes, [2]=rx_packets, [3]=rx_bytes.
     */
    fun getTypedStats(): NativeTunnelStats? {
        val raw = runCatching { TProxyService.TProxyGetStats() }.getOrNull() ?: return null
        if (raw.size < 4) return null
        return NativeTunnelStats(
            txPackets = raw[0].coerceAtLeast(0L),
            txBytes = raw[1].coerceAtLeast(0L),
            rxPackets = raw[2].coerceAtLeast(0L),
            rxBytes = raw[3].coerceAtLeast(0L)
        )
    }
}
