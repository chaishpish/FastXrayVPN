package com.fastxray.vpn

import com.fastxray.vpn.data.ConfigParser
import com.fastxray.vpn.data.XrayConfigBuilder
import com.fastxray.vpn.model.DelaySource
import com.fastxray.vpn.model.Protocol
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.vpn.OutboundStatsParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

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
