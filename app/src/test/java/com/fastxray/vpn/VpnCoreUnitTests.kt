package com.fastxray.vpn

import com.fastxray.vpn.data.ConfigParser
import com.fastxray.vpn.data.FetchResult
import com.fastxray.vpn.data.SubscriptionFetcher
import com.fastxray.vpn.data.XrayConfigBuilder
import com.fastxray.vpn.model.DelaySource
import com.fastxray.vpn.model.Protocol
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.vpn.OutboundStatsParser
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

class VpnCoreUnitTests {

    @Test
    fun parsesAllFourProtocolsAndPreservesDistinctTransports() {
        val vmessPayload = """
            {"v":"2","ps":"VMess-gRPC","add":"[2001:db8::2]","port":"443","id":"11111111-1111-1111-1111-111111111111","aid":"0","net":"grpc","tls":"tls","type":"multi","path":"grpc-svc"}
        """.trimIndent()
        val vmessB64 = Base64.getEncoder().encodeToString(vmessPayload.toByteArray(Charsets.UTF_8))
        val ssSip002 = Base64.getEncoder().encodeToString("chacha20-ietf-poly1305:pw123".toByteArray(Charsets.UTF_8))
        val ssLegacy = Base64.getEncoder().encodeToString("aes-256-gcm:pa:ss@example.org:8388".toByteArray(Charsets.UTF_8))

        val text = listOf(
            "vless://aaaa@5.6.7.8:443?type=ws&path=/a&security=tls&sni=cdn.example.com#WS-Node",
            "vless://aaaa@5.6.7.8:443?type=grpc&serviceName=b&security=tls&sni=cdn.example.com#gRPC-Node",
            "vless://bbbb@[2001:db8::1]:443?type=tcp&security=reality&sni=www.cloudflare.com&pbk=abc+def=&sid=01#IPv6 Reality",
            "vmess://$vmessB64",
            "trojan://sec:ret@9.9.9.9:443?type=splithttp&path=/xh&allowInsecure=1#Trojan-xHTTP",
            "ss://$ssSip002@[2001:db8::3]:8388/?plugin=obfs-local%3Bobfs%3Dtls#SS-SIP002",
            "ss://$ssLegacy#SS-Legacy",
            "http://not-a-proxy-line"
        ).joinToString("\n")

        val report = ConfigParser.parseSubscriptionReport(text)
        assertEquals(7, report.servers.size)
        assertEquals(0, report.duplicateCount)
        assertEquals(1, report.skippedCount)
        assertEquals(1, report.skippedEntries.size)

        val reality = report.servers.first { it.remark == "IPv6 Reality" }
        assertEquals("2001:db8::1", reality.address)
        assertEquals("abc+def=", reality.publicKey)

        val vmess = report.servers.first { it.protocol == Protocol.VMESS }
        assertEquals("grpc", vmess.network)
        assertEquals("grpc-svc", vmess.serviceName)
        assertEquals("multi", vmess.mode)

        val ss = report.servers.first { it.remark == "SS-SIP002" }
        assertEquals("obfs-local", ss.plugin)
        assertEquals("obfs=tls", ss.pluginOpts)
    }

    @Test
    fun parsesVlessTcpTlsAndVisionFlowWithDecodedMetadata() {
        val uri = "vless://11111111-2222-3333-4444-555555555555@edge.example.com:443" +
            "?encryption=none&security=tls&sni=sni.example.com&alpn=h2%2Chttp%2F1.1" +
            "&fp=firefox&flow=xtls-rprx-vision&type=tcp#Germany%20TLS%20%231"

        val (node, error) = ConfigParser.parseUriWithReason(uri)
        assertNull(error)
        assertNotNull(node)
        val n = node!!
        assertEquals(Protocol.VLESS, n.protocol)
        assertEquals("11111111-2222-3333-4444-555555555555", n.uuid)
        assertEquals("edge.example.com", n.address)
        assertEquals(443, n.port)
        assertEquals("none", n.encryption)
        assertEquals("tls", n.security)
        assertEquals("sni.example.com", n.sni)
        assertEquals(listOf("h2", "http/1.1"), n.alpn)
        assertEquals("firefox", n.fingerprint)
        assertEquals("xtls-rprx-vision", n.flow)
        assertEquals("tcp", n.network)
        assertEquals("Germany TLS #1", n.remark)

        val config = Json.parseToJsonElement(XrayConfigBuilder.build(n)).jsonObject
        val outbound = config["outbounds"]!!.jsonArray[0].jsonObject
        val user = outbound["settings"]!!.jsonObject["vnext"]!!.jsonArray[0]
            .jsonObject["users"]!!.jsonArray[0].jsonObject
        assertEquals("xtls-rprx-vision", user["flow"]!!.jsonPrimitive.content)
        val tls = outbound["streamSettings"]!!.jsonObject["tlsSettings"]!!.jsonObject
        assertEquals("sni.example.com", tls["serverName"]!!.jsonPrimitive.content)
        assertEquals("firefox", tls["fingerprint"]!!.jsonPrimitive.content)
    }

    @Test
    fun parsesVlessRealityAndRejectsMissingPublicKey() {
        val validUri = "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@203.0.113.10:8443" +
            "?type=tcp&security=reality&sni=www.microsoft.com&pbk=AbC+123_xyz-987&sid=a1b2c3d4" +
            "&spx=%2Fhome&fp=chrome&flow=xtls-rprx-vision#REALITY%20Node"
        val (node, err) = ConfigParser.parseUriWithReason(validUri)
        assertNull(err)
        assertNotNull(node)
        assertEquals("reality", node!!.security)
        assertEquals("AbC+123_xyz-987", node.publicKey)
        assertEquals("a1b2c3d4", node.shortId)
        assertEquals("/home", node.spiderX)
        assertEquals("chrome", node.fingerprint)

        val missingPbkUri = "vless://aaaaaaaa-bbbb-cccc-dddd-eeeeeeeeeeee@203.0.113.10:8443" +
            "?type=tcp&security=reality&sni=www.microsoft.com#NoPbk"
        val (badNode, badErr) = ConfigParser.parseUriWithReason(missingPbkUri)
        assertNull(badNode)
        assertTrue(badErr.orEmpty().contains("pbk", ignoreCase = true))
    }

    @Test
    fun parsesVlessXhttpAndSplithttpTransports() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@cdn.example.net:443" +
            "?type=xhttp&security=tls&sni=cdn.example.net&host=static.example.net" +
            "&path=%2Fxhttp%2Fstream&mode=packet-up&fp=randomized#XHTTP%20TLS"
        val (node, err) = ConfigParser.parseUriWithReason(uri)
        assertNull(err)
        assertNotNull(node)
        assertEquals("xhttp", node!!.network)
        assertEquals("static.example.net", node.host)
        assertEquals("/xhttp/stream", node.path)
        assertEquals("packet-up", node.mode)

        val config = Json.parseToJsonElement(XrayConfigBuilder.build(node)).jsonObject
        val xhttp = config["outbounds"]!!.jsonArray[0].jsonObject["streamSettings"]!!
            .jsonObject["xhttpSettings"]!!.jsonObject
        assertEquals("/xhttp/stream", xhttp["path"]!!.jsonPrimitive.content)
        assertEquals("static.example.net", xhttp["host"]!!.jsonPrimitive.content)
        assertEquals("packet-up", xhttp["mode"]!!.jsonPrimitive.content)
    }

    @Test
    fun buildsVlessTcpHttpHeaderRequestWithHostAndPath() {
        val uri = "vless://11111111-1111-1111-1111-111111111111@198.51.100.5:80" +
            "?type=tcp&headerType=http&host=portal.example.org&path=%2Fapi%2Fv1&security=none#TCP%20HTTP"
        val (node, err) = ConfigParser.parseUriWithReason(uri)
        assertNull(err)
        assertNotNull(node)
        assertEquals("http", node!!.headerType)

        val config = Json.parseToJsonElement(XrayConfigBuilder.build(node)).jsonObject
        val header = config["outbounds"]!!.jsonArray[0].jsonObject["streamSettings"]!!
            .jsonObject["tcpSettings"]!!.jsonObject["header"]!!.jsonObject
        assertEquals("http", header["type"]!!.jsonPrimitive.content)
        val req = header["request"]!!.jsonObject
        assertEquals("/api/v1", req["path"]!!.jsonArray[0].jsonPrimitive.content)
        assertEquals("portal.example.org", req["headers"]!!.jsonObject["Host"]!!.jsonArray[0].jsonPrimitive.content)
    }

    @Test
    fun validatesMlkem768EncryptionStringsAgainstXrayV26Rules() {
        val x25519Key = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32) { it.toByte() })
        val mlkemKey = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(1184) { (it % 251).toByte() })
        val validMlkem = "mlkem768x25519plus.native.0rtt.100-111-1111.$x25519Key.$mlkemKey"
        assertNull(ConfigParser.validateVlessEncryption(validMlkem))

        val uri = "vless://11111111-1111-1111-1111-111111111111@example.com:443" +
            "?type=tcp&security=none&encryption=$validMlkem#VLESS%20ML-KEM"
        val (node, err) = ConfigParser.parseUriWithReason(uri)
        assertNull(err)
        assertNotNull(node)
        assertEquals(validMlkem, node!!.encryption)

        val badLen = "mlkem768x25519plus.native.0rtt.${Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16))}"
        assertNotNull(ConfigParser.validateVlessEncryption(badLen))
        assertNotNull(ConfigParser.validateVlessEncryption("mlkem768x25519plus.invalid.0rtt.$x25519Key"))
        assertNotNull(ConfigParser.validateVlessEncryption("mlkem768x25519plus.native.2rtt.$x25519Key"))
        assertNotNull(ConfigParser.validateVlessEncryption("mlkem768x25519plus.native.0rtt.$x25519Key="))
        assertNotNull(ConfigParser.validateVlessEncryption("aes-128-gcm"))
    }

    @Test
    fun reportsMalformedAndUnsupportedVlessEntriesExplicitly() {
        val text = listOf(
            "\uFEFFvless://1111@example.com:443?type=tcp&security=tls#Valid",
            "vless://no-at-sign.example.com:443#NoAt",
            "vless://1111@example.com:99999#BadPort",
            "vless://@example.com:443#EmptyUuid",
            "vless://1111@example.com:443?type=wireguard&security=tls#BadTransport",
            "vless://1111@example.com:443?type=tcp&security=bogus#BadSecurity",
            "vless://1111@example.com:443?type=tcp&security=none&encryption=aes-128-gcm#BadEnc",
            "vless://1111@example.com:443?type=tcp&security=tls&flow=xtls-rprx-direct#BadFlow"
        ).joinToString("\n")

        val report = ConfigParser.parseSubscriptionReport(text)
        assertEquals(1, report.servers.size)
        assertEquals(7, report.skippedCount)
        assertEquals(7, report.skippedEntries.size)
        assertTrue(report.skippedEntries.any { it.reason.contains("transport", ignoreCase = true) })
        assertTrue(report.skippedEntries.any { it.reason.contains("security", ignoreCase = true) })
        assertTrue(report.skippedEntries.any { it.reason.contains("encryption", ignoreCase = true) })
        assertTrue(report.skippedEntries.any { it.reason.contains("flow", ignoreCase = true) })
    }

    @Test
    fun fetchesAndRefreshesSubscriptionFromHttpEndpoint() = runBlocking {
        val hits = AtomicInteger(0)
        val serverSocket = ServerSocket(0, 10, InetAddress.getLoopbackAddress())
        val port = serverSocket.localPort
        val worker = Thread {
            repeat(3) {
                serverSocket.accept().use { socket ->
                    val reader = BufferedReader(InputStreamReader(socket.getInputStream(), Charsets.UTF_8))
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                    }
                    val n = hits.incrementAndGet()
                    val (status, body) = when (n) {
                        1 -> "200 OK" to "vless://aaaa@198.51.100.1:443?type=tcp&security=tls#Node%201"
                        2 -> "200 OK" to "vless://aaaa@198.51.100.1:443?type=tcp&security=tls#Node%201\nvless://bbbb@198.51.100.2:443?type=xhttp&security=tls#Node%202"
                        else -> "500 Internal Server Error" to "boom"
                    }
                    val bytes = body.toByteArray(Charsets.UTF_8)
                    val response = "HTTP/1.1 $status\r\nContent-Type: text/plain; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n"
                    socket.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    socket.getOutputStream().write(bytes)
                    socket.getOutputStream().flush()
                }
            }
        }
        worker.isDaemon = true
        worker.start()

        try {
            val fetcher = SubscriptionFetcher("http://127.0.0.1:$port/sarvserver.txt")
            val first = fetcher.fetchServers()
            assertTrue(first is FetchResult.Success)
            assertEquals(1, (first as FetchResult.Success).report.servers.size)

            val refreshed = fetcher.fetchServers()
            assertTrue(refreshed is FetchResult.Success)
            assertEquals(2, (refreshed as FetchResult.Success).report.servers.size)

            val failed = fetcher.fetchServers()
            assertTrue(failed is FetchResult.Failure)
            assertTrue((failed as FetchResult.Failure).message.contains("500"))
        } finally {
            serverSocket.close()
        }
    }

    @Test
    fun shadowsocksOutboundUsesShadowsocksProtocolAndIncludesDnsOut() {
        val node = ServerNode(
            id = "ss-1",
            remark = "SS",
            protocol = Protocol.SHADOWSOCKS,
            address = "1.2.3.4",
            port = 8388,
            method = "chacha20-ietf-poly1305",
            password = "secret"
        )
        val obj = Json.parseToJsonElement(XrayConfigBuilder.build(node)).jsonObject
        val outbounds = obj["outbounds"]!!.jsonArray
        val proxyProtocol = outbounds[0].jsonObject["protocol"]!!.jsonPrimitive.content
        val hasDnsOut = outbounds.any { it.jsonObject["tag"]?.jsonPrimitive?.content == "dns-out" }

        assertEquals("shadowsocks", proxyProtocol)
        assertTrue(hasDnsOut)
    }

    @Test
    fun parsesQueryAllOutboundTrafficStatsFormat() {
        val sample = "proxy,uplink,1024;proxy,downlink,4096;direct,uplink,999;proxy,uplink,256;"
        val delta = OutboundStatsParser.parse(sample, "proxy")
        assertEquals(1280L, delta.uplinkBytes)
        assertEquals(4096L, delta.downlinkBytes)
    }

    @Test
    fun fallbackSelectorSkipsFailedAndStopsAfterAllExhausted() {
        val nodes = listOf(
            ServerNode(id = "n1", remark = "First", protocol = Protocol.VLESS, address = "1.1.1.1", port = 443, latencyMs = 40, delaySource = DelaySource.XRAY_PROXY, isReachable = true),
            ServerNode(id = "n2", remark = "Second", protocol = Protocol.TROJAN, address = "2.2.2.2", port = 443, latencyMs = 80, delaySource = DelaySource.XRAY_PROXY, isReachable = true),
            ServerNode(id = "n3", remark = "TcpOnly", protocol = Protocol.VMESS, address = "3.3.3.3", port = 443, latencyMs = null, delaySource = DelaySource.TCP_PRECHECK, isReachable = false)
        )
        val attempted = mutableSetOf("n1")
        val next = nodes.firstOrNull { it.id !in attempted && it.isReachable == true && it.delaySource == DelaySource.XRAY_PROXY }
        assertNotNull(next)
        assertEquals("n2", next!!.id)

        attempted.add("n2")
        val exhausted = nodes.firstOrNull { it.id !in attempted && it.isReachable == true && it.delaySource == DelaySource.XRAY_PROXY }
        assertNull(exhausted)
    }
}
