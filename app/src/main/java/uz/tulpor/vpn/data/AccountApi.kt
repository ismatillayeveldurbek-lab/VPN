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
    val admin: Boolean = false,
    val email: String,
    val active: Boolean,
    val expiresAt: String,
    val servers: List<AccountServer> = emptyList(),
)

@Serializable
data class Plan(val id: String, val days: Int, val price: Int)

@Serializable
data class PaymentInfo(
    val enabled: Boolean = false,
    val card: String = "",
    val holder: String = "",
    val currency: String = "so'm",
    val plans: List<Plan> = emptyList(),
)

@Serializable
data class Payment(
    val id: Long,
    val email: String = "",
    val planId: String,
    val days: Int,
    val amount: Int,
    val status: String,
    val note: String = "",
    val createdAt: String = "",
) {
    val pending get() = status == "pending"
    val approved get() = status == "approved"
    val rejected get() = status == "rejected"
}

// --- admin ---------------------------------------------------------------------------

@Serializable
data class AdminUser(
    val id: Long,
    val email: String,
    val createdAt: String = "",
    val expiresAt: String = "",
    val blocked: Boolean = false,
    val lastSeen: String = "",
    val note: String = "",
)

@Serializable
data class AdminUserRow(val user: AdminUser, val active: Boolean)

@Serializable
data class AdminUsers(val users: List<AdminUserRow> = emptyList())

@Serializable
data class AdminPayments(val payments: List<Payment> = emptyList(), val pending: Int = 0)

@Serializable
data class AdminSettings(
    val card: String = "",
    val holder: String = "",
    val currency: String = "so'm",
    val plans: List<AdminPlan> = emptyList(),
    val trialDays: Int = 0,
    val adminEmail: String = "",
)

@Serializable
data class AdminPlan(val days: Int, val price: Int)

@Serializable
private data class PaymentResponse(val payment: Payment)

@Serializable
private data class PaymentsResponse(val payments: List<Payment> = emptyList())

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
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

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

    suspend fun plans(): PaymentInfo = json.decodeFromString(request("GET", "/api/plans", null, null))

    /** Uploads a receipt photo (JPEG bytes) for [planId]; the admin reviews it. */
    suspend fun submitPayment(token: String, planId: String, jpeg: ByteArray): Payment =
        json.decodeFromString<PaymentResponse>(
            request("POST", "/api/payments?plan=" + java.net.URLEncoder.encode(planId, "UTF-8"), jpeg, token, "image/jpeg")
        ).payment

    suspend fun payments(token: String): List<Payment> =
        json.decodeFromString<PaymentsResponse>(request("GET", "/api/payments", null, token)).payments

    // Admin endpoints accept the session of the configured admin email.
    suspend fun adminUsers(token: String, query: String): AdminUsers = json.decodeFromString(
        request("GET", "/admin/api/users?q=" + java.net.URLEncoder.encode(query, "UTF-8"), null, token)
    )

    suspend fun adminUserAction(token: String, id: Long, action: String, body: String = "{}") {
        request("POST", "/admin/api/users/$id/$action", body.toByteArray(), token)
    }

    suspend fun adminPayments(token: String, status: String): AdminPayments =
        json.decodeFromString(request("GET", "/admin/api/payments?status=$status", null, token))

    suspend fun adminReceipt(token: String, id: Long): ByteArray =
        requestBytes("GET", "/admin/api/payments/$id/receipt", null, token)

    suspend fun adminDecide(token: String, id: Long, approve: Boolean, note: String) {
        val body = kotlinx.serialization.json.buildJsonObject { put("note", kotlinx.serialization.json.JsonPrimitive(note)) }.toString()
        request("POST", "/admin/api/payments/$id/" + (if (approve) "approve" else "reject"), body.toByteArray(), token)
    }

    suspend fun adminSettings(token: String): AdminSettings =
        json.decodeFromString(request("GET", "/admin/api/settings", null, token))

    suspend fun adminSaveSettings(token: String, s: AdminSettings): AdminSettings =
        json.decodeFromString(request("PUT", "/admin/api/settings", json.encodeToString(s).toByteArray(), token))

    suspend fun logout(token: String) {
        runCatching { request("POST", "/api/logout", "{}".toByteArray(), token) }
    }

    private suspend fun post(path: String, body: String) = request("POST", path, body.toByteArray(), null)

    private suspend fun request(
        method: String,
        path: String,
        body: ByteArray?,
        token: String?,
        contentType: String = "application/json",
    ): String = requestBytes(method, path, body, token, contentType).toString(Charsets.UTF_8)

    private suspend fun requestBytes(
        method: String,
        path: String,
        body: ByteArray?,
        token: String?,
        contentType: String = "application/json",
    ): ByteArray =
        withContext(Dispatchers.IO) {
            if (!configured) throw AccountException("not_configured", 0)
            val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpsURLConnection
            try {
                conn.sslSocketFactory = sslContext.socketFactory
                // The pin above authenticates the server; it is reached by IP, so skip hostname checks.
                conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> host == URL(baseUrl).host }
                conn.requestMethod = method
                conn.connectTimeout = 10_000
                conn.readTimeout = if (body != null && body.size > 64_000) 60_000 else 15_000
                conn.setRequestProperty("Content-Type", contentType)
                token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
                if (body != null) {
                    conn.doOutput = true
                    // Streaming avoids buffering big receipts, but in streaming mode a 401 body
                    // cannot be read, so keep small JSON requests buffered.
                    if (body.size > 64_000) conn.setFixedLengthStreamingMode(body.size)
                    conn.outputStream.use { it.write(body) }
                }
                val status = conn.responseCode
                val bytes = (if (status in 200..299) conn.inputStream else conn.errorStream)
                    ?.use { it.readBytes() } ?: ByteArray(0)
                if (status !in 200..299) {
                    val code = runCatching { json.decodeFromString<ErrorResponse>(bytes.toString(Charsets.UTF_8)).error }
                        .getOrNull().orEmpty()
                    throw AccountException(code.ifBlank { "http_$status" }, status)
                }
                bytes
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
