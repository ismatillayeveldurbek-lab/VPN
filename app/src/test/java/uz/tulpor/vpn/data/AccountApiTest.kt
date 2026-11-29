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
}
