package com.fastxray.vpn.data

import com.fastxray.vpn.model.ParseReport
import com.fastxray.vpn.model.Protocol
import com.fastxray.vpn.model.ServerNode
import com.fastxray.vpn.model.SkippedEntry
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64

/**
 * Parses VLESS, VMess, Trojan, and Shadowsocks URIs into structured [ServerNode] objects.
 *
 * Uses explicit RFC-tolerant splitting instead of java.net.URI so valid subscription links
 * containing unencoded spaces, brackets, emojis, IPv6 literals, or special characters in
 * fragments/passwords are never silently discarded.
 */
object ConfigParser {

    private val json = Json { ignoreUnknownKeys = true }

    private val supportedNetworks = setOf(
        "tcp", "ws", "grpc", "httpupgrade", "xhttp", "http", "kcp", "quic"
    )
    private val supportedSecurities = setOf("none", "tls", "xtls", "reality")
    private val supportedVlessFlows = setOf("", "xtls-rprx-vision")
    private val mlkemAppearances = setOf("native", "xorpub", "random")
    private val mlkemOutboundRtts = setOf("0rtt", "1rtt")

    fun parseSubscriptionText(text: String): List<ServerNode> = parseSubscriptionReport(text).servers

    fun parseSubscriptionReport(text: String): ParseReport {
        val cleanedText = text.removePrefix("\uFEFF")
        val seen = HashSet<String>()
        val servers = ArrayList<ServerNode>()
        val skippedEntries = ArrayList<SkippedEntry>()
        var totalLines = 0
        var duplicateCount = 0
        var skippedCount = 0

        for (rawLine in cleanedText.lineSequence()) {
            val line = rawLine.trim().removePrefix("\uFEFF")
            if (line.isEmpty() || line.startsWith("#") || line.startsWith("//")) continue
            totalLines += 1

            val (node, reason) = parseUriWithReason(line)
            if (node == null) {
                skippedCount += 1
                skippedEntries.add(
                    SkippedEntry(
                        uriPreview = previewUri(line),
                        reason = reason ?: "Malformed or unsupported URI"
                    )
                )
                continue
            }

            // Preserve distinct configs differing by transport, security, path, SNI, flow, or keys.
            val dedupeKey = buildDedupeKey(node)
            if (!seen.add(dedupeKey)) {
                duplicateCount += 1
                continue
            }
            servers.add(node)
        }

        return ParseReport(
            servers = servers,
            totalLines = totalLines,
            duplicateCount = duplicateCount,
            skippedCount = skippedCount,
            skippedEntries = skippedEntries
        )
    }

    fun parseUri(rawUri: String): ServerNode? = parseUriWithReason(rawUri).first

    fun parseUriWithReason(rawUri: String): Pair<ServerNode?, String?> {
        val trimmed = rawUri.trim().removePrefix("\uFEFF")
        return when {
            trimmed.startsWith("vless://", ignoreCase = true) -> parseVlessWithReason(trimmed)
            trimmed.startsWith("vmess://", ignoreCase = true) ->
                parseVmess(trimmed)?.let { it to null } ?: (null to "Malformed VMess Base64/JSON configuration")
            trimmed.startsWith("trojan://", ignoreCase = true) ->
                parseTrojan(trimmed)?.let { it to null } ?: (null to "Malformed Trojan URI")
            trimmed.startsWith("ss://", ignoreCase = true) ->
                parseShadowsocks(trimmed)?.let { it to null } ?: (null to "Malformed Shadowsocks URI")
            else -> null to "Unsupported scheme (expected vless://, vmess://, trojan://, or ss://)"
        }
    }

    /**
     * Validates a VLESS outbound `encryption` string against the exact rules in
     * XTLS/Xray-core (v26.12.22, infra/conf/vless.go parseVLESSEncryption).
     *
     * Returns null if valid for outbound connections, or a human-readable reason if invalid/unsupported.
     */
    fun validateVlessEncryption(raw: String): String? {
        val value = raw.trim()
        if (value.isEmpty() || value == "none") return null
        val parts = value.split('.')
        if (parts.size < 4 || parts[0] != "mlkem768x25519plus") {
            return "Unsupported VLESS encryption: ${value.take(40)}"
        }
        val appearance = parts[1]
        if (appearance !in mlkemAppearances) {
            return "Unsupported ML-KEM appearance mode: $appearance"
        }
        val rtt = parts[2]
        if (rtt !in mlkemOutboundRtts) {
            return "Unsupported ML-KEM handshake mode: $rtt (expected 0rtt or 1rtt)"
        }

        // Optional padding segments (length < 20), followed by RawURL Base64 key segments
        // whose decoded lengths must be 32 bytes (X25519) or 1184 bytes (ML-KEM-768).
        val tail = parts.subList(3, parts.size)
        val firstKeyIndex = tail.indexOfFirst { it.length >= 20 }
        if (firstKeyIndex < 0) {
            return "Invalid ML-KEM encryption: missing key segment"
        }
        for (segment in tail.subList(firstKeyIndex, tail.size)) {
            if (segment.contains('=')) {
                return "Invalid ML-KEM encryption key: padding '=' not allowed in RawURL Base64"
            }
            val decoded = runCatching { Base64.getUrlDecoder().decode(segment) }.getOrNull()
                ?: return "Invalid ML-KEM encryption key: not valid Base64URL"
            if (decoded.size != 32 && decoded.size != 1184) {
                return "Invalid ML-KEM encryption key length (${decoded.size} bytes; expected 32 or 1184)"
            }
        }
        return null
    }

    private fun previewUri(line: String): String {
        val hashIdx = line.indexOf('#')
        val label = if (hashIdx >= 0) decodeUrl(line.substring(hashIdx + 1)).trim() else ""
        if (label.isNotEmpty()) return label.take(48)
        return if (line.length > 48) line.take(48) + "..." else line
    }

    private fun buildDedupeKey(node: ServerNode): String {
        return listOf(
            node.protocol.scheme,
            node.address.lowercase(),
            node.port.toString(),
            node.uuid,
            node.password,
            node.method,
            node.encryption,
            node.flow,
            node.alterId.toString(),
            node.network.lowercase(),
            node.headerType.lowercase(),
            node.host.lowercase(),
            node.path,
            node.serviceName,
            node.mode,
            node.authority,
            node.kcpSeed,
            node.quicSecurity,
            node.quicKey,
            node.security.lowercase(),
            node.sni.lowercase(),
            node.alpn.joinToString(","),
            node.fingerprint,
            node.publicKey,
            node.shortId,
            node.spiderX,
            node.allowInsecure.toString(),
            node.plugin,
            node.pluginOpts
        ).joinToString("|")
    }

    private data class SplitUri(
        val userInfo: String,
        val host: String,
        val port: Int,
        val query: String,
        val fragment: String
    )

    private fun splitStandardUri(rawUri: String, defaultPort: Int? = null): SplitUri? {
        val schemeSep = rawUri.indexOf("://")
        if (schemeSep < 0) return null
        val afterScheme = rawUri.substring(schemeSep + 3)

        val hashIdx = afterScheme.indexOf('#')
        val fragment = if (hashIdx >= 0) afterScheme.substring(hashIdx + 1) else ""
        val beforeHash = if (hashIdx >= 0) afterScheme.substring(0, hashIdx) else afterScheme

        val queryIdx = beforeHash.indexOf('?')
        val query = if (queryIdx >= 0) beforeHash.substring(queryIdx + 1) else ""
        val authorityPart = (if (queryIdx >= 0) beforeHash.substring(0, queryIdx) else beforeHash)
            .substringBefore('/')

        val atIdx = authorityPart.lastIndexOf('@')
        if (atIdx <= 0) return null
        val userInfo = authorityPart.substring(0, atIdx)
        val hostPortRaw = authorityPart.substring(atIdx + 1).trim()
        val (host, port) = parseHostPort(hostPortRaw, defaultPort) ?: return null

        return SplitUri(
            userInfo = userInfo,
            host = host,
            port = port,
            query = query,
            fragment = fragment
        )
    }

    private fun parseHostPort(raw: String, defaultPort: Int?): Pair<String, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null

        return if (trimmed.startsWith("[")) {
            // Bracketed IPv6 literal: [2001:db8::1]:443 or [2001:db8::1]
            val closeBracket = trimmed.indexOf(']')
            if (closeBracket <= 1) return null
            val host = trimmed.substring(1, closeBracket)
            val rest = trimmed.substring(closeBracket + 1)
            val port = when {
                rest.isEmpty() -> defaultPort
                rest.startsWith(":") -> rest.substring(1).toIntOrNull()
                else -> null
            } ?: return null
            if (port !in 1..65535) return null
            host to port
        } else {
            val firstColon = trimmed.indexOf(':')
            val lastColon = trimmed.lastIndexOf(':')
            if (firstColon != lastColon) {
                // Unbracketed IPv6 literal without port
                val port = defaultPort ?: return null
                trimmed to port
            } else if (lastColon > 0) {
                val host = trimmed.substring(0, lastColon).trim()
                val port = trimmed.substring(lastColon + 1).trim().toIntOrNull() ?: return null
                if (host.isEmpty() || port !in 1..65535) return null
                host to port
            } else {
                val port = defaultPort ?: return null
                trimmed to port
            }
        }
    }

    private fun parseVlessWithReason(rawUri: String): Pair<ServerNode?, String?> = runCatching {
        val parts = splitStandardUri(rawUri, defaultPort = 443)
            ?: return@runCatching null to "Malformed VLESS URI (invalid host, port, or missing '@')"
        val uuid = decodeUrl(parts.userInfo).trim()
        if (uuid.isEmpty()) {
            return@runCatching null to "Malformed VLESS URI (missing UUID)"
        }
        val params = parseQueryParams(parts.query)
        val remark = decodeUrl(parts.fragment).ifBlank { formatEndpoint(parts.host, parts.port) }
        val network = normalizeNetwork(params["type"] ?: params["net"])
        if (network !in supportedNetworks) {
            return@runCatching null to "Unsupported VLESS transport: $network"
        }

        val security = (params["security"] ?: "none").trim().lowercase().ifBlank { "none" }
        if (security !in supportedSecurities) {
            return@runCatching null to "Unsupported VLESS security: $security"
        }

        val encryptionRaw = params["encryption"].orEmpty().trim().ifBlank { "none" }
        val encryptionError = validateVlessEncryption(encryptionRaw)
        if (encryptionError != null) {
            return@runCatching null to encryptionError
        }

        val flow = params["flow"].orEmpty().trim()
        if (flow !in supportedVlessFlows) {
            return@runCatching null to "Unsupported VLESS flow: $flow"
        }

        val publicKey = params["pbk"].orEmpty().trim()
        if (security == "reality" && publicKey.isEmpty()) {
            return@runCatching null to "REALITY config missing required public key (pbk)"
        }

        val node = ServerNode(
            id = stableId(rawUri),
            remark = remark,
            protocol = Protocol.VLESS,
            address = parts.host,
            port = parts.port,
            uuid = uuid,
            encryption = encryptionRaw,
            flow = flow,
            network = network,
            headerType = params["headerType"].orEmpty().ifBlank { params["type_header"].orEmpty() }.ifBlank { "none" },
            host = params["host"].orEmpty(),
            path = params["path"].orEmpty(),
            serviceName = params["serviceName"].orEmpty(),
            mode = params["mode"].orEmpty(),
            authority = params["authority"].orEmpty(),
            kcpSeed = params["seed"].orEmpty(),
            quicSecurity = params["quicSecurity"].orEmpty().ifBlank { "none" },
            quicKey = params["key"].orEmpty(),
            extraJson = params["extra"].orEmpty(),
            security = security,
            sni = params["sni"].orEmpty().ifBlank { params["peer"].orEmpty() },
            alpn = splitAlpn(params["alpn"]),
            fingerprint = params["fp"].orEmpty().ifBlank { if (security == "reality" || security == "tls") "chrome" else "" },
            publicKey = publicKey,
            shortId = params["sid"].orEmpty(),
            spiderX = params["spx"].orEmpty(),
            allowInsecure = parseBooleanFlag(params["allowInsecure"] ?: params["insecure"]),
            rawUri = rawUri
        )
        node to null
    }.getOrElse { null to "Malformed VLESS URI: ${it.localizedMessage ?: "parse error"}" }

    private fun parseVmess(rawUri: String): ServerNode? = runCatching {
        val payload = rawUri.substringAfter("://").substringBefore("#").trim()
        val decoded = decodeBase64Flexible(payload)
        val obj = json.parseToJsonElement(decoded).jsonObject

        val rawHost = obj["add"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        val host = rawHost.trim('[', ']')
        if (host.isEmpty()) return null
        val port = obj["port"]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }
            ?.takeIf { it in 1..65535 } ?: return null
        val uuid = obj["id"]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val remark = obj["ps"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { formatEndpoint(host, port) }
        val network = normalizeNetwork(obj["net"]?.jsonPrimitive?.contentOrNull)
        val tlsRaw = obj["tls"]?.jsonPrimitive?.contentOrNull?.lowercase().orEmpty()
        val security = when (tlsRaw) {
            "tls", "reality" -> tlsRaw
            else -> "none"
        }
        val pathRaw = obj["path"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val headerType = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "none" }
        val isGrpc = network == "grpc"
        val isKcp = network == "kcp"
        val isQuic = network == "quic"

        ServerNode(
            id = stableId(rawUri),
            remark = remark,
            protocol = Protocol.VMESS,
            address = host,
            port = port,
            uuid = uuid,
            alterId = obj["aid"]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() } ?: 0,
            encryption = obj["scy"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "auto" },
            network = network,
            headerType = headerType,
            host = obj["host"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            path = if (isGrpc || isKcp || isQuic) "" else pathRaw,
            serviceName = if (isGrpc) obj["serviceName"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { pathRaw } else "",
            mode = if (isGrpc) headerType.takeIf { it == "multi" || it == "gun" }.orEmpty() else obj["mode"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            authority = obj["authority"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            kcpSeed = if (isKcp) pathRaw else "",
            quicSecurity = if (isQuic) obj["host"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "none" } else "none",
            quicKey = if (isQuic) pathRaw else "",
            security = security,
            sni = obj["sni"]?.jsonPrimitive?.contentOrNull.orEmpty(),
            alpn = splitAlpn(obj["alpn"]?.jsonPrimitive?.contentOrNull),
            fingerprint = obj["fp"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { if (security == "tls") "chrome" else "" },
            allowInsecure = parseBooleanFlag(obj["allowInsecure"]?.jsonPrimitive?.contentOrNull ?: obj["insecure"]?.jsonPrimitive?.contentOrNull),
            rawUri = rawUri
        )
    }.getOrNull()

    private fun parseTrojan(rawUri: String): ServerNode? = runCatching {
        val parts = splitStandardUri(rawUri, defaultPort = 443) ?: return null
        val password = decodeUrl(parts.userInfo)
        if (password.isEmpty()) return null
        val params = parseQueryParams(parts.query)
        val remark = decodeUrl(parts.fragment).ifBlank { formatEndpoint(parts.host, parts.port) }
        val network = normalizeNetwork(params["type"])
        val security = (params["security"] ?: "tls").lowercase().ifBlank { "tls" }

        ServerNode(
            id = stableId(rawUri),
            remark = remark,
            protocol = Protocol.TROJAN,
            address = parts.host,
            port = parts.port,
            password = password,
            flow = params["flow"].orEmpty(),
            network = network,
            headerType = params["headerType"].orEmpty().ifBlank { "none" },
            host = params["host"].orEmpty(),
            path = params["path"].orEmpty(),
            serviceName = params["serviceName"].orEmpty(),
            mode = params["mode"].orEmpty(),
            authority = params["authority"].orEmpty(),
            kcpSeed = params["seed"].orEmpty(),
            extraJson = params["extra"].orEmpty(),
            security = security,
            sni = params["sni"].orEmpty().ifBlank { params["peer"].orEmpty() },
            alpn = splitAlpn(params["alpn"]),
            fingerprint = params["fp"].orEmpty().ifBlank { if (security == "tls" || security == "reality") "chrome" else "" },
            publicKey = params["pbk"].orEmpty(),
            shortId = params["sid"].orEmpty(),
            spiderX = params["spx"].orEmpty(),
            allowInsecure = parseBooleanFlag(params["allowInsecure"] ?: params["insecure"]),
            rawUri = rawUri
        )
    }.getOrNull()

    private fun parseShadowsocks(rawUri: String): ServerNode? = runCatching {
        val withoutScheme = rawUri.substringAfter("://")
        val hashIdx = withoutScheme.indexOf('#')
        val fragment = if (hashIdx >= 0) withoutScheme.substring(hashIdx + 1) else ""
        val remark = decodeUrl(fragment)
        val beforeFragment = if (hashIdx >= 0) withoutScheme.substring(0, hashIdx) else withoutScheme

        val queryIdx = beforeFragment.indexOf('?')
        val query = if (queryIdx >= 0) beforeFragment.substring(queryIdx + 1) else ""
        val mainPart = (if (queryIdx >= 0) beforeFragment.substring(0, queryIdx) else beforeFragment)
            .substringBefore('/')
            .trim()
        val params = parseQueryParams(query)

        val (method, password, hostPortRaw) = if (mainPart.contains("@")) {
            // SIP002: ss://base64(method:password)@host:port OR ss://method:password@host:port
            val atIdx = mainPart.lastIndexOf('@')
            val userInfoRaw = mainPart.substring(0, atIdx)
            val serverPart = mainPart.substring(atIdx + 1)
            val decodedUser = decodeUrl(userInfoRaw)
            val creds = if (decodedUser.contains(":") && !looksLikePureBase64Creds(userInfoRaw)) {
                decodedUser
            } else {
                runCatching { decodeBase64Flexible(decodedUser) }
                    .getOrElse { decodedUser }
            }
            val colonIdx = creds.indexOf(':')
            if (colonIdx <= 0) return null
            Triple(creds.substring(0, colonIdx), creds.substring(colonIdx + 1), serverPart)
        } else {
            // Legacy: ss://base64(method:password@host:port)
            val decoded = decodeBase64Flexible(mainPart)
            val atIdx = decoded.lastIndexOf('@')
            if (atIdx <= 0) return null
            val creds = decoded.substring(0, atIdx)
            val serverPart = decoded.substring(atIdx + 1)
            val colonIdx = creds.indexOf(':')
            if (colonIdx <= 0) return null
            Triple(creds.substring(0, colonIdx), creds.substring(colonIdx + 1), serverPart)
        }

        if (method.isBlank()) return null
        val (host, port) = parseHostPort(hostPortRaw, defaultPort = null) ?: return null

        val pluginRaw = params["plugin"].orEmpty()
        val pluginName = pluginRaw.substringBefore(';')
        val pluginOpts = if (pluginRaw.contains(';')) pluginRaw.substringAfter(';') else ""

        ServerNode(
            id = stableId(rawUri),
            remark = remark.ifBlank { formatEndpoint(host, port) },
            protocol = Protocol.SHADOWSOCKS,
            address = host,
            port = port,
            method = method.trim(),
            password = password,
            plugin = pluginName,
            pluginOpts = pluginOpts,
            network = "tcp",
            security = "none",
            rawUri = rawUri
        )
    }.getOrNull()

    private fun looksLikePureBase64Creds(raw: String): Boolean {
        return !raw.contains(':') && !raw.contains('%') && raw.matches(Regex("[A-Za-z0-9+/=_-]+"))
    }

    private fun normalizeNetwork(raw: String?): String {
        return when (raw?.trim()?.lowercase()) {
            null, "", "raw" -> "tcp"
            "h2" -> "http"
            "splithttp" -> "xhttp"
            "mkcp" -> "kcp"
            else -> raw.trim().lowercase()
        }
    }

    private fun splitAlpn(raw: String?): List<String> {
        if (raw.isNullOrBlank()) return emptyList()
        return raw.split(",").map { it.trim() }.filter { it.isNotEmpty() }
    }

    private fun parseBooleanFlag(raw: String?): Boolean {
        return when (raw?.trim()?.lowercase()) {
            "1", "true", "yes" -> true
            else -> false
        }
    }

    private fun formatEndpoint(host: String, port: Int): String {
        return if (host.contains(':') && !host.startsWith('[')) "[$host]:$port" else "$host:$port"
    }

    private fun parseQueryParams(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrBlank()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split("&")) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = decodeUrl(pair.substring(0, idx))
            val value = decodeUrl(pair.substring(idx + 1))
            out[key] = value
        }
        return out
    }

    private fun decodeBase64Flexible(input: String): String {
        val sanitized = input.trim().replace(Regex("\\s+"), "").replace('-', '+').replace('_', '/')
        val padded = sanitized.padEnd(sanitized.length + ((4 - sanitized.length % 4) % 4), '=')
        return String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
    }

    private fun decodeUrl(value: String?): String {
        if (value.isNullOrEmpty()) return ""
        return runCatching {
            // Preserve literal '+' signs in base64 query values (e.g., reality keys or paths)
            URLDecoder.decode(value.replace("+", "%2B"), Charsets.UTF_8.name())
        }.getOrDefault(value)
    }

    private fun stableId(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(10).joinToString("") { "%02x".format(it) }
    }
}
