package uz.tulpor.vpn.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/**
 * Servers come only from the signed-in account: the backend hands out personal links
 * while the subscription is active. Servers added by hand in older versions (vless://
 * links, QR codes, subscription URLs) are ignored and dropped on the next update.
 */
class ServerRepository(private val context: Context) {
    private val key = stringPreferencesKey("servers_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }

    val servers: Flow<List<Server>> = context.dataStore.data.map { p -> decode(p[key]).filter { it.source == Server.SOURCE_ACCOUNT } }

    suspend fun all(): List<Server> = servers.first()

    /** Replaces the servers that came with the signed-in account. */
    suspend fun setAccountServers(list: List<Server>) {
        context.dataStore.edit { p -> p[key] = json.encodeToString(list.map { it.copy(source = Server.SOURCE_ACCOUNT) }) }
    }

    private fun decode(s: String?): List<Server> =
        s?.let { runCatching { json.decodeFromString<List<Server>>(it) }.getOrNull() }.orEmpty()
}
