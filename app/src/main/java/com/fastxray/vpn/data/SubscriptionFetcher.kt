package com.fastxray.vpn.data

import com.fastxray.vpn.BuildConfig
import com.fastxray.vpn.model.ParseReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64
import java.util.concurrent.TimeUnit

sealed class FetchResult {
    data class Success(
        val report: ParseReport,
        val fetchedAtMillis: Long,
        val sourceUrl: String
    ) : FetchResult()

    data class Failure(
        val message: String,
        val cause: Throwable? = null
    ) : FetchResult()
}

/**
 * Fetches server configurations exclusively from the fixed, built-in TXT URL.
 * Users never enter subscription URLs or manual server configs.
 */
class SubscriptionFetcher(
    private val endpointUrl: String = BuildConfig.SUBSCRIPTION_URL
) {
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .callTimeout(25, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun fetchServers(): FetchResult = withContext(Dispatchers.IO) {
        try {
            val request = Request.Builder()
                .url(endpointUrl)
                .header("User-Agent", "FastXrayVPN-Android/1.0")
                .header("Accept", "text/plain, */*")
                .header("Cache-Control", "no-cache")
                .build()

            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext FetchResult.Failure(
                        "Server list returned HTTP ${response.code}."
                    )
                }

                val rawBody = response.body?.string()?.removePrefix("\uFEFF")?.trim().orEmpty()
                if (rawBody.isEmpty()) {
                    return@withContext FetchResult.Failure(
                        "Server list response was empty."
                    )
                }

                val normalizedText = decodeIfBase64(rawBody)
                val report = ConfigParser.parseSubscriptionReport(normalizedText)

                if (report.servers.isEmpty()) {
                    val lower = rawBody.lowercase()
                    val reason = when {
                        lower.contains("<html") || lower.contains("__test=") || lower.contains("aes.js") ->
                            "The endpoint returned a browser challenge page instead of raw proxy links."
                        report.skippedEntries.isNotEmpty() -> {
                            val topReasons = report.skippedEntries
                                .map { it.reason }
                                .distinct()
                                .take(2)
                                .joinToString("; ")
                            "Imported 0 servers (${report.skippedCount} skipped): $topReasons"
                        }
                        else ->
                            "No supported VLESS, VMess, Trojan, or Shadowsocks links were found."
                    }
                    return@withContext FetchResult.Failure(reason)
                }

                FetchResult.Success(
                    report = report,
                    fetchedAtMillis = System.currentTimeMillis(),
                    sourceUrl = endpointUrl
                )
            }
        } catch (e: Exception) {
            FetchResult.Failure(
                message = "Unable to refresh server list: ${e.localizedMessage ?: "network error"}",
                cause = e
            )
        }
    }

    private fun decodeIfBase64(content: String): String {
        val compact = content.replace(Regex("\\s+"), "")
        if (containsScheme(content)) return content

        return try {
            val sanitized = compact
                .replace('-', '+')
                .replace('_', '/')
            val padded = sanitized.padEnd(
                sanitized.length + ((4 - sanitized.length % 4) % 4),
                '='
            )
            val decoded = String(Base64.getDecoder().decode(padded), Charsets.UTF_8)
            if (containsScheme(decoded)) decoded else content
        } catch (_: IllegalArgumentException) {
            content
        }
    }

    private fun containsScheme(text: String): Boolean {
        return text.contains("vless://", ignoreCase = true) ||
            text.contains("vmess://", ignoreCase = true) ||
            text.contains("trojan://", ignoreCase = true) ||
            text.contains("ss://", ignoreCase = true)
    }
}
