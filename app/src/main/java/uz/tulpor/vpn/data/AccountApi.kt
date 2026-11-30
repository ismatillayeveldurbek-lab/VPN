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
    val support: String = "",
    val deviceLimit: Int = 3,
    val referralDays: Int = 0,
)

@Serializable
data class Device(
    val id: Long,
    val name: String = "",
    val createdAt: String = "",
    val lastSeen: String = "",
    val current: Boolean = false,
)

@Serializable
data class Devices(val devices: List<Device> = emptyList(), val limit: Int = 3)

@Serializable
data class Referral(
    val code: String = "",
    val invited: Int = 0,
    val rewarded: Int = 0,
    val bonusDays: Int = 0,
    val canEnter: Boolean = false,
    val entered: Boolean = false,
)

@Serializable
data class PromoCheck(val code: String, val percent: Int = 0, val bonusDays: Int = 0, val price: Int? = null)

@Serializable
data class Promo(
    val code: String,
    val percent: Int = 0,
    val bonusDays: Int = 0,
    val maxUses: Int = 0,
    val used: Int = 0,
    val expiresAt: String = "",
    val active: Boolean = true,
)

@Serializable
data class DayStat(val date: String, val revenue: Int = 0, val users: Int = 0)

@Serializable
data class Stats(
    val currency: String = "",
    val users: Int = 0,
    val active: Int = 0,
    val paying: Int = 0,
    val newToday: Int = 0,
    val new7d: Int = 0,
    val new30d: Int = 0,
    val revenueToday: Int = 0,
    val revenue7d: Int = 0,
    val revenue30d: Int = 0,
    val revenueAll: Int = 0,
    val pending: Int = 0,
    val expiring3d: Int = 0,
    val devices: Int = 0,
    val referrals: Int = 0,
    val promoPayments: Int = 0,
    val daily: List<DayStat> = emptyList(),
)

@Serializable
private data class PromosResponse(val promos: List<Promo> = emptyList())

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
    val promo: String = "",
    val bonusDays: Int = 0,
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
    val support: String = "",
    val deviceLimit: Int = 3,
    val referralDays: Int = 7,
)

@Serializable
data class AdminPlan(val days: Int, val price: Int)

/** A version published by the admin for in-app updates. */
@Serializable
data class Release(
    val versionCode: Int,
    val versionName: String,
    val notes: String = "",
    val required: Boolean = false,
    val size: Long = 0,
    val sha256: String = "",
    val uploadedAt: String = "",
)

@Serializable
private data class LatestResponse(val available: Boolean = false, val release: Release? = null)

@Serializable
private data class ReleaseResponse(val release: Release? = null)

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

    /** Returns the session token and account; [device] names this phone in the device list. */
    suspend fun verify(email: String, code: String, device: String = ""): Pair<String, Account> {
        val r = json.decodeFromString<VerifyResponse>(
            post("/api/auth/verify", """{"email":${q(email)},"code":${q(code)},"device":${q(device)}}""")
        )
        return r.token to r.account
    }

    suspend fun me(token: String): Account = json.decodeFromString(request("GET", "/api/me", null, token))

    suspend fun plans(): PaymentInfo = json.decodeFromString(request("GET", "/api/plans", null, null))

    /** Uploads a receipt photo (JPEG bytes) for [planId] (with an optional [promo]); the admin reviews it. */
    suspend fun submitPayment(token: String, planId: String, jpeg: ByteArray, promo: String = ""): Payment =
        json.decodeFromString<PaymentResponse>(
            request(
                "POST",
                "/api/payments?plan=" + enc(planId) + (if (promo.isNotBlank()) "&promo=" + enc(promo) else ""),
                jpeg, token, "image/jpeg",
            )
        ).payment

    suspend fun devices(token: String): Devices = json.decodeFromString(request("GET", "/api/devices", null, token))

    suspend fun removeDevice(token: String, id: Long) {
        request("DELETE", "/api/devices/$id", null, token)
    }

    suspend fun referral(token: String): Referral = json.decodeFromString(request("GET", "/api/referral", null, token))

    suspend fun enterReferral(token: String, code: String): Referral =
        json.decodeFromString(request("POST", "/api/referral", """{"code":${q(code)}}""".toByteArray(), token))

    suspend fun checkPromo(token: String, code: String, planId: String): PromoCheck = json.decodeFromString(
        request("POST", "/api/promo/check", """{"code":${q(code)},"plan":${q(planId)}}""".toByteArray(), token)
    )

    suspend fun adminStats(token: String): Stats = json.decodeFromString(request("GET", "/admin/api/stats", null, token))

    suspend fun adminPromos(token: String): List<Promo> =
        json.decodeFromString<PromosResponse>(request("GET", "/admin/api/promos", null, token)).promos

    suspend fun adminCreatePromo(token: String, code: String, percent: Int, bonusDays: Int, maxUses: Int, validDays: Int) {
        val body = """{"code":${q(code)},"percent":$percent,"bonusDays":$bonusDays,"maxUses":$maxUses,"validDays":$validDays}"""
        request("POST", "/admin/api/promos", body.toByteArray(), token)
    }

    suspend fun adminSetPromoActive(token: String, code: String, active: Boolean) {
        request("POST", "/admin/api/promos/${enc(code)}/active", """{"active":$active}""".toByteArray(), token)
    }

    suspend fun adminDeletePromo(token: String, code: String) {
        request("DELETE", "/admin/api/promos/${enc(code)}", null, token)
    }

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

    /** The newest published version, or null when the admin has not uploaded one. */
    suspend fun latestRelease(): Release? =
        json.decodeFromString<LatestResponse>(request("GET", "/api/app/latest", null, null)).release

    /**
     * Streams the published APK into [target], reporting progress (0..1). Returns the
     * file's SHA-256 in hex so the caller can compare it with [Release.sha256].
     */
    suspend fun downloadRelease(target: java.io.File, onProgress: (Float) -> Unit): String = withContext(Dispatchers.IO) {
        val conn = open("/api/app/download", null)
        try {
            conn.readTimeout = 30_000
            val status = conn.responseCode
            if (status !in 200..299) throw AccountException("http_$status", status)
            val total = conn.contentLengthLong
            val md = MessageDigest.getInstance("SHA-256")
            conn.inputStream.use { input ->
                target.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastReport = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n); md.update(buf, 0, n); done += n
                        if (total > 0 && done - lastReport > 256 * 1024) { lastReport = done; onProgress(done.toFloat() / total) }
                    }
                    if (total > 0 && done != total) throw AccountException("download_incomplete", 0)
                }
            }
            onProgress(1f)
            md.digest().joinToString("") { "%02x".format(it) }
        } finally {
            conn.disconnect()
        }
    }

    suspend fun adminRelease(token: String): Release? =
        json.decodeFromString<ReleaseResponse>(request("GET", "/admin/api/release", null, token)).release

    suspend fun adminReleaseMeta(token: String, notes: String, required: Boolean): Release? {
        val body = kotlinx.serialization.json.buildJsonObject {
            put("notes", kotlinx.serialization.json.JsonPrimitive(notes))
            put("required", kotlinx.serialization.json.JsonPrimitive(required))
        }.toString()
        return json.decodeFromString<ReleaseResponse>(request("POST", "/admin/api/release/meta", body.toByteArray(), token)).release
    }

    /** Uploads an APK of [size] bytes read from [input]; the server reads its version. */
    suspend fun adminUploadRelease(
        token: String,
        notes: String,
        required: Boolean,
        size: Long,
        input: java.io.InputStream,
        onProgress: (Float) -> Unit,
    ): Release? = withContext(Dispatchers.IO) {
        val q = "?notes=" + java.net.URLEncoder.encode(notes, "UTF-8") + "&required=" + (if (required) "1" else "0")
        val conn = open("/admin/api/release$q", token)
        try {
            conn.requestMethod = "POST"
            conn.readTimeout = 120_000
            conn.setRequestProperty("Content-Type", "application/vnd.android.package-archive")
            conn.doOutput = true
            conn.setFixedLengthStreamingMode(size)
            conn.outputStream.use { out ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n); done += n
                    onProgress(if (size > 0) done.toFloat() / size else 0f)
                }
            }
            val status = conn.responseCode
            val bytes = (if (status in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            val text = bytes.toString(Charsets.UTF_8)
            if (status !in 200..299) {
                val code = runCatching { json.decodeFromString<ErrorResponse>(text).error }.getOrNull().orEmpty()
                throw AccountException(code.ifBlank { "http_$status" }, status)
            }
            json.decodeFromString<ReleaseResponse>(text).release
        } finally {
            conn.disconnect()
        }
    }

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
            val conn = open(path, token)
            try {
                conn.requestMethod = method
                conn.readTimeout = if (body != null && body.size > 64_000) 60_000 else 15_000
                conn.setRequestProperty("Content-Type", contentType)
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

    /** Opens a pinned connection to [path], with the session [token] if given. */
    private fun open(path: String, token: String?): HttpsURLConnection {
        if (!configured) throw AccountException("not_configured", 0)
        val conn = URL(baseUrl.trimEnd('/') + path).openConnection() as HttpsURLConnection
        conn.sslSocketFactory = sslContext.socketFactory
        // The pin above authenticates the server; it is reached by IP, so skip hostname checks.
        conn.hostnameVerifier = javax.net.ssl.HostnameVerifier { host, _ -> host == URL(baseUrl).host }
        conn.connectTimeout = 10_000
        token?.let { conn.setRequestProperty("Authorization", "Bearer $it") }
        return conn
    }

    private fun enc(s: String) = java.net.URLEncoder.encode(s, "UTF-8").replace("+", "%20")

    private fun q(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

    companion object {
        fun spkiPin(cert: X509Certificate): String {
            val sha = MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)
            return "sha256/" + android.util.Base64.encodeToString(sha, android.util.Base64.NO_WRAP)
        }
    }
}
