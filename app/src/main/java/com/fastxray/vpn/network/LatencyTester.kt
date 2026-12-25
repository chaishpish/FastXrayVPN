package com.fastxray.vpn.network

import android.content.Context
import com.fastxray.vpn.data.XrayConfigBuilder
import com.fastxray.vpn.model.DelaySource
import com.fastxray.vpn.model.ServerNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import libv2ray.Libv2ray
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Tests real proxy connectivity and latency using Xray-core's [Libv2ray.measureOutboundDelay]
 * against https://www.gstatic.com/generate_204.
 *
 * TCP handshake timing is used ONLY as an optional preliminary filter to avoid spinning up
 * Go Xray instances for unreachable endpoints; it is never used as final latency or ranking.
 */
object LatencyTester {

    const val DELAY_TEST_URL = "https://www.gstatic.com/generate_204"
    private const val TCP_PRECHECK_TIMEOUT_MS = 3000
    private const val XRAY_TEST_TIMEOUT_MS = 8000L
    private const val MAX_CONCURRENCY = 4

    private val coreEnvInitialized = AtomicBoolean(false)

    fun ensureCoreEnv(context: Context) {
        if (coreEnvInitialized.compareAndSet(false, true)) {
            runCatching {
                Libv2ray.initCoreEnv(context.filesDir.absolutePath, "")
            }.onFailure {
                coreEnvInitialized.set(false)
            }
        }
    }

    suspend fun testAll(
        context: Context,
        servers: List<ServerNode>,
        useTcpPrecheck: Boolean = true,
        onProgress: ((ServerNode) -> Unit)? = null
    ): List<ServerNode> = coroutineScope {
        ensureCoreEnv(context.applicationContext)
        val semaphore = Semaphore(MAX_CONCURRENCY)

        val tested = servers.map { node ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val result = testSingleServer(node, useTcpPrecheck)
                    onProgress?.invoke(result)
                    result
                }
            }
        }.awaitAll()

        // Rank strictly by successful real Xray outbound delay tests.
        tested.sortedWith(
            compareBy<ServerNode> {
                !(it.isReachable == true && it.delaySource == DelaySource.XRAY_PROXY && it.latencyMs != null)
            }.thenBy { it.latencyMs ?: Long.MAX_VALUE }
        )
    }

    suspend fun testSingleServer(
        node: ServerNode,
        useTcpPrecheck: Boolean = true
    ): ServerNode = withContext(Dispatchers.IO) {
        var tcpPing: Long? = null
        if (useTcpPrecheck) {
            tcpPing = measureTcpPrecheck(node.address, node.port)
            if (tcpPing == null) {
                return@withContext node.copy(
                    tcpLatencyMs = null,
                    latencyMs = null,
                    delaySource = DelaySource.NONE,
                    isReachable = false
                )
            }
        }

        val xrayDelay = measureXrayOutboundDelay(node)
        if (xrayDelay != null && xrayDelay > 0L) {
            node.copy(
                tcpLatencyMs = tcpPing,
                latencyMs = xrayDelay,
                delaySource = DelaySource.XRAY_PROXY,
                isReachable = true
            )
        } else {
            node.copy(
                tcpLatencyMs = tcpPing,
                latencyMs = null,
                delaySource = DelaySource.NONE,
                isReachable = false
            )
        }
    }

    /**
     * Actual end-to-end outbound proxy test executed via Xray-core.
     */
    suspend fun measureXrayOutboundDelay(node: ServerNode): Long? = withContext(Dispatchers.IO) {
        withTimeoutOrNull(XRAY_TEST_TIMEOUT_MS) {
            runCatching {
                val configJson = XrayConfigBuilder.buildDelayTestConfig(node)
                val delay = Libv2ray.measureOutboundDelay(configJson, DELAY_TEST_URL)
                if (delay > 0L) delay else null
            }.getOrNull()
        }
    }

    private fun measureTcpPrecheck(host: String, port: Int): Long? {
        return runCatching {
            val startNs = System.nanoTime()
            Socket().use { socket ->
                socket.tcpNoDelay = true
                socket.connect(InetSocketAddress(host, port), TCP_PRECHECK_TIMEOUT_MS)
            }
            ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)
        }.getOrNull()
    }
}
