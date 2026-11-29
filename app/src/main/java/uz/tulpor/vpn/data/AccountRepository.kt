package uz.tulpor.vpn.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import uz.tulpor.vpn.BuildConfig

/** Signed-in account: session token, last known plan, and its personal servers. */
class AccountRepository(private val context: Context, private val servers: ServerRepository) {
    val api = AccountApi(BuildConfig.API_URL, BuildConfig.API_PIN)
    private val tokenKey = stringPreferencesKey("account_token")
    private val accountKey = stringPreferencesKey("account_json")
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    val account: Flow<Account?> = context.dataStore.data.map { p ->
        p[accountKey]?.let { runCatching { json.decodeFromString<Account>(it) }.getOrNull() }
    }

    private suspend fun token(): String? = context.dataStore.data.first()[tokenKey]

    suspend fun requestCode(email: String) = api.requestCode(email.trim())

    suspend fun verify(email: String, code: String): Account {
        val (token, account) = api.verify(email.trim(), code.trim())
        context.dataStore.edit { it[tokenKey] = token }
        save(account)
        return account
    }

    /** Re-reads the plan and personal links; signs out locally if the session is gone. */
    suspend fun refresh(): Account? {
        val t = token() ?: return null
        return try {
            api.me(t).also { save(it) }
        } catch (e: AccountException) {
            if (e.httpStatus == 401 || e.httpStatus == 403) clearLocal()
            null
        }
    }

    suspend fun plans(): PaymentInfo = api.plans()

    suspend fun submitPayment(planId: String, jpeg: ByteArray): Payment {
        val t = token() ?: throw AccountException("unauthorized", 401)
        return api.submitPayment(t, planId, jpeg)
    }

    suspend fun payments(): List<Payment> = token()?.let { runCatching { api.payments(it) }.getOrNull() }.orEmpty()

    /** Runs an admin call with the current session (the server checks admin rights). */
    suspend fun <T> admin(block: suspend AccountApi.(token: String) -> T): T {
        val t = token() ?: throw AccountException("unauthorized", 401)
        return api.block(t)
    }

    suspend fun logout() {
        token()?.let { api.logout(it) }
        clearLocal()
    }

    private suspend fun save(account: Account) {
        context.dataStore.edit { it[accountKey] = json.encodeToString(account) }
        servers.setAccountServers(account.servers.mapNotNull { VlessLink.parse(it.link, Server.SOURCE_ACCOUNT) })
    }

    private suspend fun clearLocal() {
        context.dataStore.edit { it.remove(tokenKey); it.remove(accountKey) }
        servers.setAccountServers(emptyList())
    }
}
