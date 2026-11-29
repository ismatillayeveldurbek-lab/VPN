package uz.tulpor.vpn.data

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files

/**
 * Talks to the real Go backend binary over pinned TLS. Run with
 * `-Dtulpor.backendBin=/path/to/tulpor-backend`; skipped otherwise.
 */
private const val JPEG = "/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oMCUoKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wAARCAAgACADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDgKKKK+eP2EKKKKACiiigAooooA//Z"

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class AccountApiTest {
    private lateinit var proc: Process
    private lateinit var dir: File
    private lateinit var log: File
    private var port = 0

    private fun env(): Map<String, String> = mapOf(
        "TULPOR_LISTEN" to "127.0.0.1:$port",
        "TULPOR_DATA" to File(dir, "data").path,
        "TULPOR_ADMIN_PASSWORD" to "test-admin-pass-1",
        "TULPOR_SERVER_ENV" to File(dir, "tulpor.env").path,
        "TULPOR_XRAY_API" to "127.0.0.1:1", // no Xray here; the backend logs and carries on
        "TULPOR_PAY_CARD" to "8600 1234 5678 9012",
        "TULPOR_PAY_HOLDER" to "ELDURBEK I.",
        "TULPOR_ADMIN_EMAIL" to "boss@example.com",
    )

    @Before fun start() {
        val bin = System.getProperty("tulpor.backendBin")
        assumeTrue("tulpor.backendBin not set", bin != null && File(bin).canExecute())
        dir = Files.createTempDirectory("tulpor").toFile()
        File(dir, "tulpor.env").writeText(
            "MODE=\"xhttp\"\nXPATH=\"/abc\"\nPORT=\"443\"\nSNI=\"www.microsoft.com\"\nNAME=\"DE-Test\"\n" +
                "SERVER_IP=\"127.0.0.1\"\nPUBLIC_KEY=\"Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw\"\nSHORT_ID=\"6b\"\n"
        )
        port = ServerSocket(0).use { it.localPort }
        log = File(dir, "backend.log")
        proc = ProcessBuilder(bin).apply { environment().putAll(env()) }
            .redirectErrorStream(true).redirectOutput(log).start()
        repeat(50) {
            if (log.readText().contains("Tulpor backend on")) return
            Thread.sleep(100)
        }
        fail("backend did not start: " + log.readText())
    }

    @After fun stop() {
        if (::proc.isInitialized) proc.destroy()
    }

    private fun pin(): String {
        val p = ProcessBuilder(System.getProperty("tulpor.backendBin"), "-print-pin")
            .apply { environment().putAll(env()) }.start()
        return p.inputStream.bufferedReader().readText().trim()
    }

    @Test fun loginFlowOverPinnedTls() = runBlocking {
        val api = AccountApi("https://127.0.0.1:$port", pin())
        api.requestCode("Test@Example.com")
        val code = Regex("LOGIN CODE for test@example.com: (\\d{6})").find(log.readText())!!.groupValues[1]

        try {
            api.verify("test@example.com", "000000")
            fail("wrong code accepted")
        } catch (e: AccountException) {
            assertEquals("invalid_code", e.code)
        }

        val (token, account) = api.verify("test@example.com", code)
        assertEquals("test@example.com", account.email)
        assertTrue(account.active)
        val link = account.servers.single().link
        val server = VlessLink.parse(link, Server.SOURCE_ACCOUNT)!!
        assertEquals("xhttp", server.network)
        assertEquals("/abc", server.path)
        assertEquals("DE", server.country)

        assertEquals(account.email, api.me(token).email)
        api.logout(token)
        try {
            api.me(token)
            fail("session still valid after logout")
        } catch (e: AccountException) {
            assertEquals(401, e.httpStatus)
        }
    }

    @Test fun wrongPinIsRejected() = runBlocking {
        val api = AccountApi("https://127.0.0.1:$port", "sha256/AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=")
        try {
            api.requestCode("a@b.cd")
            fail("connected despite pin mismatch")
        } catch (e: javax.net.ssl.SSLException) {
            // expected: certificate pin mismatch
        }
        Unit
    }

    @Test fun paymentFlow() = runBlocking {
        val api = AccountApi("https://127.0.0.1:$port", pin())
        val info = api.plans()
        assertTrue(info.enabled)
        assertEquals("8600 1234 5678 9012", info.card)
        assertEquals(listOf(30, 365), info.plans.map { it.days })

        api.requestCode("buyer@example.com")
        val code = Regex("LOGIN CODE for buyer@example.com: (\\d{6})").find(log.readText())!!.groupValues[1]
        val (token, _) = api.verify("buyer@example.com", code)

        // A real JPEG, as the app produces after downscaling the picked receipt.
        val jpeg = java.util.Base64.getDecoder().decode("/9j/4AAQSkZJRgABAQAAAQABAAD/2wBDAAYEBQYFBAYGBQYHBwYIChAKCgkJChQODwwQFxQYGBcUFhYaHSUfGhsjHBYWICwgIyYnKSopGR8tMC0oMCUoKSj/2wBDAQcHBwoIChMKChMoGhYaKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCj/wAARCAAgACADASIAAhEBAxEB/8QAHwAAAQUBAQEBAQEAAAAAAAAAAAECAwQFBgcICQoL/8QAtRAAAgEDAwIEAwUFBAQAAAF9AQIDAAQRBRIhMUEGE1FhByJxFDKBkaEII0KxwRVS0fAkM2JyggkKFhcYGRolJicoKSo0NTY3ODk6Q0RFRkdISUpTVFVWV1hZWmNkZWZnaGlqc3R1dnd4eXqDhIWGh4iJipKTlJWWl5iZmqKjpKWmp6ipqrKztLW2t7i5usLDxMXGx8jJytLT1NXW19jZ2uHi4+Tl5ufo6erx8vP09fb3+Pn6/8QAHwEAAwEBAQEBAQEBAQAAAAAAAAECAwQFBgcICQoL/8QAtREAAgECBAQDBAcFBAQAAQJ3AAECAxEEBSExBhJBUQdhcRMiMoEIFEKRobHBCSMzUvAVYnLRChYkNOEl8RcYGRomJygpKjU2Nzg5OkNERUZHSElKU1RVVldYWVpjZGVmZ2hpanN0dXZ3eHl6goOEhYaHiImKkpOUlZaXmJmaoqOkpaanqKmqsrO0tba3uLm6wsPExcbHyMnK0tPU1dbX2Nna4uPk5ebn6Onq8vP09fb3+Pn6/9oADAMBAAIRAxEAPwDgKKKK+eP2EKKKKACiiigAooooA//Z")
        val p = api.submitPayment(token, "d30", jpeg)
        assertTrue(p.pending)
        assertEquals(25000, p.amount)
        assertEquals(listOf(p.id), api.payments(token).map { it.id })

        try {
            api.submitPayment(token, "d30", "not an image at all, just some text padding padding padding padding padding padding padding".toByteArray())
            fail("text accepted as receipt")
        } catch (e: AccountException) {
            assertEquals("not_an_image", e.code)
        }
    }

    private suspend fun login(api: AccountApi, email: String): Pair<String, Account> {
        api.requestCode(email)
        val code = Regex("LOGIN CODE for ${Regex.escape(email)}: (\\d{6})").findAll(log.readText()).last().groupValues[1]
        return api.verify(email, code)
    }

    @Test fun adminFromApp() = runBlocking {
        val api = AccountApi("https://127.0.0.1:$port", pin())
        val (userTok, user) = login(api, "buyer2@example.com")
        val (bossTok, boss) = login(api, "boss@example.com")
        assertTrue(boss.admin)
        assertTrue(!user.admin)

        // A regular user cannot use admin endpoints.
        try {
            api.adminUsers(userTok, "")
            fail("regular user reached admin API")
        } catch (e: AccountException) {
            assertEquals(403, e.httpStatus)
        }

        val jpeg = java.util.Base64.getDecoder().decode(JPEG)
        val p = api.submitPayment(userTok, "d30", jpeg)

        val pending = api.adminPayments(bossTok, "pending")
        assertEquals(1, pending.pending)
        assertEquals("buyer2@example.com", pending.payments.single().email)
        assertTrue(api.adminReceipt(bossTok, p.id).contentEquals(jpeg))

        api.adminDecide(bossTok, p.id, approve = true, note = "")
        assertEquals("approved", api.payments(userTok).single().status)

        val row = api.adminUsers(bossTok, "buyer2").users.single()
        assertTrue(row.active)
        api.adminUserAction(bossTok, row.user.id, "expire")
        assertTrue(!api.adminUsers(bossTok, "buyer2").users.single().active)

        val s = api.adminSettings(bossTok)
        val saved = api.adminSaveSettings(bossTok, s.copy(card = "9860 1111 2222 3333", trialDays = 5,
            plans = s.plans + AdminPlan(90, 65000)))
        assertEquals("9860 1111 2222 3333", saved.card)
        assertEquals(listOf(30, 90, 365), saved.plans.map { it.days })
        assertEquals("9860 1111 2222 3333", api.plans().card)
        try {
            api.adminSaveSettings(bossTok, saved.copy(card = "12"))
            fail("invalid card saved")
        } catch (e: AccountException) {
            assertEquals("invalid_card", e.code)
        }
    }
}
