package com.fastxray.vpn.data

import com.fastxray.vpn.model.Protocol
import com.fastxray.vpn.model.ServerNode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Generates real Xray-core JSON configuration files compatible with libv2ray.aar.
 */
object XrayConfigBuilder {

    const val LOCAL_SOCKS_HOST = "127.0.0.1"
    const val LOCAL_SOCKS_PORT = 10808
    const val LOCAL_HTTP_PORT = 10809

    /**
     * Full client configuration including local SOCKS5/HTTP inbounds, DNS, routing, and stats.
     */
    fun build(node: ServerNode): String {
        val root: JsonObject = buildJsonObject {
            putJsonObject("log") {
                put("loglevel", "warning")
            }

            putJsonObject("stats") {}

            putJsonObject("policy") {
                putJsonObject("levels") {
                    putJsonObject("0") {
                        put("handshake", 4)
                        put("connIdle", 300)
                        put("uplinkOnly", 1)
                        put("downlinkOnly", 1)
                        put("statsUserUplink", true)
                        put("statsUserDownlink", true)
                    }
                }
                putJsonObject("system") {
                    put("statsInboundUplink", true)
                    put("statsInboundDownlink", true)
                    put("statsOutboundUplink", true)
                    put("statsOutboundDownlink", true)
                }
            }

            putJsonArray("inbounds") {
                add(buildJsonObject {
                    put("tag", "socks")
                    put("listen", LOCAL_SOCKS_HOST)
                    put("port", LOCAL_SOCKS_PORT)
                    put("protocol", "socks")
                    putJsonObject("settings") {
                        put("auth", "noauth")
                        put("udp", true)
                        put("userLevel", 0)
                    }
                    putJsonObject("sniffing") {
                        put("enabled", true)
                        putJsonArray("destOverride") {
                            add("http")
                            add("tls")
                            add("quic")
                        }
                        put("routeOnly", false)
                    }
                })

                add(buildJsonObject {
                    put("tag", "http")
                    put("listen", LOCAL_SOCKS_HOST)
                    put("port", LOCAL_HTTP_PORT)
                    put("protocol", "http")
                    putJsonObject("settings") {
                        put("userLevel", 0)
                    }
                })
            }

            putJsonArray("outbounds") {
                add(buildProxyOutbound(node))
                add(buildJsonObject {
                    put("tag", "dns-out")
                    put("protocol", "dns")
                    putJsonObject("settings") {
                        put("network", "tcp")
                        put("address", "1.1.1.1")
                        put("port", 53)
                    }
                })
                add(buildJsonObject {
                    put("tag", "direct")
                    put("protocol", "freedom")
                    putJsonObject("settings") {}
                })
                add(buildJsonObject {
                    put("tag", "block")
                    put("protocol", "blackhole")
                    putJsonObject("settings") {
                        putJsonObject("response") {
                            put("type", "http")
                        }
                    }
                })
            }

            putJsonObject("dns") {
                putJsonArray("servers") {
                    add("https://1.1.1.1/dns-query")
                    add("https://dns.google/dns-query")
                }
                put("queryStrategy", "UseIP")
            }

            putJsonObject("routing") {
                put("domainStrategy", "IPIfNonMatch")
                putJsonArray("rules") {
                    add(buildJsonObject {
                        put("type", "field")
                        putJsonArray("inboundTag") {
                            add("socks")
                        }
                        put("port", "53")
                        put("outboundTag", "dns-out")
                    })
                    add(buildJsonObject {
                        put("type", "field")
                        putJsonArray("ip") {
                            add("10.0.0.0/8")
                            add("127.0.0.0/8")
                            add("172.16.0.0/12")
                            add("192.168.0.0/16")
                            add("fc00::/7")
                            add("fe80::/10")
                        }
                        put("outboundTag", "direct")
                    })
                }
            }
        }
        return root.toString()
    }

    /**
     * Minimal outbound-only JSON configuration tailored for Libv2ray.measureOutboundDelay().
     */
    fun buildDelayTestConfig(node: ServerNode): String {
        val root: JsonObject = buildJsonObject {
            putJsonObject("log") {
                put("loglevel", "none")
            }
            putJsonArray("outbounds") {
                add(buildProxyOutbound(node))
            }
        }
        return root.toString()
    }

    private fun buildProxyOutbound(node: ServerNode): JsonObject = buildJsonObject {
        put("tag", "proxy")
        put("protocol", node.protocol.xrayOutboundProtocol)

        putJsonObject("settings") {
            when (node.protocol) {
                Protocol.VLESS -> {
                    putJsonArray("vnext") {
                        add(buildJsonObject {
                            put("address", node.address)
                            put("port", node.port)
                            putJsonArray("users") {
                                add(buildJsonObject {
                                    put("id", node.uuid)
                                    put("encryption", node.encryption.ifBlank { "none" })
                                    put("level", 0)
                                    if (node.flow.isNotBlank()) {
                                        put("flow", node.flow)
                                    }
                                })
                            }
                        })
                    }
                }

                Protocol.VMESS -> {
                    putJsonArray("vnext") {
                        add(buildJsonObject {
                            put("address", node.address)
                            put("port", node.port)
                            putJsonArray("users") {
                                add(buildJsonObject {
                                    put("id", node.uuid)
                                    put("alterId", node.alterId)
                                    put("security", node.encryption.ifBlank { "auto" })
                                    put("level", 0)
                                })
                            }
                        })
                    }
                }

                Protocol.TROJAN -> {
                    putJsonArray("servers") {
                        add(buildJsonObject {
                            put("address", node.address)
                            put("port", node.port)
                            put("password", node.password)
                            put("level", 0)
                        })
                    }
                }

                Protocol.SHADOWSOCKS -> {
                    putJsonArray("servers") {
                        add(buildJsonObject {
                            put("address", node.address)
                            put("port", node.port)
                            put("method", node.method)
                            put("password", node.password)
                            put("level", 0)
                        })
                    }
                }
            }
        }

        put("streamSettings", buildStreamSettings(node))
    }

    private fun buildStreamSettings(node: ServerNode): JsonObject = buildJsonObject {
        val network = node.network.lowercase().ifBlank { "tcp" }
        put("network", network)
        put("security", node.security.lowercase().ifBlank { "none" })

        if (node.security.equals("tls", ignoreCase = true) ||
            node.security.equals("xtls", ignoreCase = true)
        ) {
            putJsonObject("tlsSettings") {
                put("serverName", node.sni.ifBlank { node.host.ifBlank { node.address } })
                put("allowInsecure", node.allowInsecure)
                if (node.fingerprint.isNotBlank()) {
                    put("fingerprint", node.fingerprint)
                }
                if (node.alpn.isNotEmpty()) {
                    putJsonArray("alpn") {
                        node.alpn.forEach { add(it) }
                    }
                }
            }
        }

        if (node.security.equals("reality", ignoreCase = true)) {
            putJsonObject("realitySettings") {
                put("serverName", node.sni.ifBlank { node.address })
                put("fingerprint", node.fingerprint.ifBlank { "chrome" })
                put("publicKey", node.publicKey)
                put("shortId", node.shortId)
                put("spiderX", node.spiderX.ifBlank { "/" })
                put("show", false)
            }
        }

        when (network) {
            "ws" -> {
                putJsonObject("wsSettings") {
                    put("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        putJsonObject("headers") {
                            put("Host", node.host)
                        }
                    }
                }
            }

            "grpc" -> {
                putJsonObject("grpcSettings") {
                    put("serviceName", node.serviceName)
                    put("multiMode", node.mode == "multi")
                    if (node.authority.isNotBlank()) {
                        put("authority", node.authority)
                    }
                }
            }

            "httpupgrade" -> {
                putJsonObject("httpupgradeSettings") {
                    put("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        put("host", node.host)
                    }
                }
            }

            "xhttp" -> {
                putJsonObject("xhttpSettings") {
                    put("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        put("host", node.host)
                    }
                    if (node.mode.isNotBlank()) {
                        put("mode", node.mode)
                    }
                    if (node.extraJson.isNotBlank()) {
                        runCatching { Json.parseToJsonElement(node.extraJson) }
                            .getOrNull()?.let { put("extra", it) }
                    }
                }
            }

            "http" -> {
                putJsonObject("httpSettings") {
                    put("path", node.path.ifBlank { "/" })
                    if (node.host.isNotBlank()) {
                        putJsonArray("host") {
                            node.host.split(",").map { it.trim() }.filter { it.isNotEmpty() }.forEach { add(it) }
                        }
                    }
                }
            }

            "kcp" -> {
                putJsonObject("kcpSettings") {
                    if (node.kcpSeed.isNotBlank()) {
                        put("seed", node.kcpSeed)
                    }
                    putJsonObject("header") {
                        put("type", node.headerType.ifBlank { "none" })
                    }
                }
            }

            "quic" -> {
                putJsonObject("quicSettings") {
                    put("security", node.quicSecurity.ifBlank { "none" })
                    if (node.quicKey.isNotBlank()) {
                        put("key", node.quicKey)
                    }
                    putJsonObject("header") {
                        put("type", node.headerType.ifBlank { "none" })
                    }
                }
            }

            "tcp" -> {
                if (node.headerType.equals("http", ignoreCase = true)) {
                    putJsonObject("tcpSettings") {
                        putJsonObject("header") {
                            put("type", "http")
                            putJsonObject("request") {
                                put("version", "1.1")
                                put("method", "GET")
                                putJsonArray("path") {
                                    val paths = node.path
                                        .split(",")
                                        .map { it.trim() }
                                        .filter { it.isNotEmpty() }
                                        .ifEmpty { listOf("/") }
                                    paths.forEach { add(it) }
                                }
                                putJsonObject("headers") {
                                    if (node.host.isNotBlank()) {
                                        putJsonArray("Host") {
                                            node.host
                                                .split(",")
                                                .map { it.trim() }
                                                .filter { it.isNotEmpty() }
                                                .forEach { add(it) }
                                        }
                                    }
                                    putJsonArray("User-Agent") {
                                        add("Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
                                    }
                                    putJsonArray("Accept-Encoding") {
                                        add("gzip, deflate")
                                    }
                                    putJsonArray("Connection") {
                                        add("keep-alive")
                                    }
                                    put("Pragma", "no-cache")
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
