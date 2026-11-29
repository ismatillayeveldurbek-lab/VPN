package uz.tulpor.vpn.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.net.URL
import java.security.MessageDigest
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

@Serializable
data class AccountServer(val name: String = "", val link: String)

@Serializable
data class Account(
    val email: String,
    val active: Boolean,
    val expiresAt: String,
    val servers: List<AccountServer> = emptyList(),
)

@Serializable
private data class VerifyResponse(val token: String, val account: Account)

@Serializable
private data class ErrorResponse(val error: String = "")

class AccountException(val code: String, val httpStatus: Int) : Exception(code)

/**
 * Client for the Tulpor backend (backend/). The server uses its own certificate, so
 * instead of trusting certificate authorities we accept exactly one public key: [pin]
 * ("sha256/<base64 of the SPKI hash>", printed by `install.sh backend`).
 */
class AccountApi(private val baseUrl: String, private val pin: String) {
    private val json = Json { ignoreUnknownKeys = true }

    val configured: Boolean get() = baseUrl.isNotBlank() && pin.startsWith("sha256/")

    private val pinnedTrust = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) =
            throw java.security.cert.CertificateException("client certs not supported")

        override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) {
            val leaf = chain.firstOrNull() ?: throw java.security.cert.CertificateException("empty chain")
            leaf.checkValidity()
            if (spkiPin(leaf) != pin) throw java.security.cert.CertificateException("certificate pin mismatch")
        }

        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    private val sslContext by lazy {
        SSLContext.getInstance("TLS").apply { init(null, arrayOf(pinnedTrust), null) }
    }

    suspend fun requestCode(email: String) {
        post("/api/auth/request", """{"email":${q(email)}}""")
    }

    /** Returns the session token and account. */
    suspend fun verify(email: String, code: String): Pair<String, Account> {
        val r = json.decodeFromString<VerifyResponse>(post("/api/auth/verify", """{"email":${q(email)},"code":${q(code)}}"""))
        return r.token to r.account
    }

    suspend fun me(token: String): Account = json.decodeFromString(request("GET", "/api/me", null, token))

    suspend fun logout(token: String) {
        runCatching { request("POST", "/api/logout", "{}", token) }
    }

    private suspend fun post(path: String, body: String) = request("POST", path, body, null)

    private suspend fun request(method: String, path: String, body: String?, token: String?): String =
        withContext(Dispatchers.IO) {
            if (!configured) throw AccountException("not_configured", 0)
            val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpsURLConnection
            try {
                conn.sslSocketFactory = sslContext.socketFactory
                // The pin above authenticates the server; it is reached by IP, so skip hostname checks.
                conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> host == URL(baseUrl).host }
                conn.requestMethod = method
                conn.connectTimeout = 10_000
                conn.readTimeout = 15_000
                conn.setRequestProperty("Content-Type", "application/json")
                token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body.toByteArray()) }
                }
                val status = conn.responseCode
                val text = (if (status in 200..299) conn.inputStream else conn.errorStream)
                    ?.bufferedReader()?.use { it.readText() }.orEmpty()
                if (status !in 200..299) {
                    val code = runCatching { json.decodeFromString<ErrorResponse>(text).error }.getOrNull().orEmpty()
                    throw AccountException(code.ifBlank { "http_$status" }, status)
                }
                text
            } finally {
                conn.disconnect()
            }
        }

    private fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    companion object {
        fun spkiPin(cert: X509Certificate): String {
            val sha = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
            return "sha256/" + android.util.Base64.encodeToString(sha, android.util.Base64.NO_WRAP)
        }
    }
}
