package com.fastxray.vpn.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.fastxray.vpn.model.ServerNode
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

private val Context.serverCacheDataStore by preferencesDataStore(name = "fastxray_server_cache")

data class CachedServerList(
    val servers: List<ServerNode>,
    val updatedAtMillis: Long,
    val sourceUrl: String
)

/**
 * Persists the last valid server list in Jetpack DataStore.
 * Refuses to overwrite existing valid cache with an empty list.
 */
class ServerCacheStore(private val context: Context) {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun load(): CachedServerList? {
        return runCatching {
            val prefs = context.serverCacheDataStore.data.first()
            val serialized = prefs[KEY_SERVERS_JSON] ?: return@runCatching null
            val updatedAt = prefs[KEY_UPDATED_AT_MS] ?: 0L
            val sourceUrl = prefs[KEY_SOURCE_URL].orEmpty()
            val servers = json.decodeFromString<List<ServerNode>>(serialized)
            if (servers.isEmpty()) return@runCatching null
            CachedServerList(
                servers = servers,
                updatedAtMillis = updatedAt,
                sourceUrl = sourceUrl
            )
        }.getOrNull()
    }

    suspend fun saveIfValid(servers: List<ServerNode>, updatedAtMillis: Long, sourceUrl: String) {
        if (servers.isEmpty()) return
        val serialized = json.encodeToString(servers)
        context.serverCacheDataStore.edit { prefs ->
            prefs[KEY_SERVERS_JSON] = serialized
            prefs[KEY_UPDATED_AT_MS] = updatedAtMillis
            prefs[KEY_SOURCE_URL] = sourceUrl
        }
    }

    companion object {
        private val KEY_SERVERS_JSON = stringPreferencesKey("servers_json")
        private val KEY_UPDATED_AT_MS = longPreferencesKey("updated_at_ms")
        private val KEY_SOURCE_URL = stringPreferencesKey("source_url")
    }
}
