package uz.tulpor.vpn.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import dev.chrisbanes.haze.rememberHazeState
import org.junit.Test
import uz.tulpor.vpn.data.AppSettings
import uz.tulpor.vpn.data.VlessLink
import uz.tulpor.vpn.ui.components.GlassBackground
import uz.tulpor.vpn.ui.components.GlassNavBar
import uz.tulpor.vpn.ui.components.Glow
import uz.tulpor.vpn.ui.components.LocalHazeState
import uz.tulpor.vpn.ui.components.LocalMotionEnabled
import uz.tulpor.vpn.ui.components.NavItem
import uz.tulpor.vpn.ui.home.HomeScreen
import uz.tulpor.vpn.ui.premium.PremiumScreen
import uz.tulpor.vpn.ui.servers.ServersScreen
import uz.tulpor.vpn.ui.settings.AppsScreen
import uz.tulpor.vpn.ui.settings.SettingsScreen
import uz.tulpor.vpn.data.SplitMode
import uz.tulpor.vpn.ui.theme.TulporTheme
import uz.tulpor.vpn.vpn.Traffic
import uz.tulpor.vpn.vpn.VpnStatus

/**
 * Renders the real screens with sample data into app/screenshots/:
 * `./gradlew :app:testDebugUnitTest --tests '*ScreenshotTest*' -Droborazzi.test.record=true`
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "uz-w411dp-h891dp-xxhdpi", application = android.app.Application::class)
class ScreenshotTest {
    private fun shot(name: String, content: @Composable () -> Unit) =
        captureRoboImage("screenshots/$name.png") { content() }

    private fun link(country: String, ip: String) =
        "vless://b831381d-6324-4d53-ad4f-8cda48b30811@$ip:443?flow=xtls-rprx-vision&security=reality" +
            "&sni=www.microsoft.com&pbk=Z84J2IelR9ch3k8VtlVhhs5ycBUlXA7wHBWcBrjqnAw&sid=6b#$country"

    private val servers = listOf(
        VlessLink.parse(link("DE-Frankfurt", "1.1.1.1"))!!,
        VlessLink.parse(link("NL-Amsterdam", "1.1.1.2"))!!,
        VlessLink.parse(link("FI-Helsinki", "1.1.1.3"))!!,
        VlessLink.parse(link("PL-Warsaw", "1.1.1.4"))!!,
        VlessLink.parse(link("TR-Istanbul", "1.1.1.5"))!!,
    )
    private val pings = mapOf(servers[0].id to 48L, servers[1].id to 61L, servers[2].id to 39L, servers[3].id to 420L, servers[4].id to -1L)

    @Composable
    private fun Frame(glow: Glow, tab: String?, content: @Composable () -> Unit) {
        val haze = rememberHazeState()
        TulporTheme {
            CompositionLocalProvider(LocalHazeState provides haze, LocalMotionEnabled provides false) {
                GlassBackground(glow, haze) {
                    content()
                    if (tab != null) Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth()) {
                        GlassNavBar(
                            listOf(
                                NavItem(Routes.HOME, "Asosiy", Icons.Rounded.Shield),
                                NavItem(Routes.SERVERS, "Serverlar", Icons.Rounded.Language),
                                NavItem(Routes.SETTINGS, "Sozlamalar", Icons.Rounded.Settings),
                            ),
                            current = tab, onSelect = {},
                        )
                    }
                }
            }
        }
    }

    @Test fun home_disconnected() = shot("home_disconnected") {
        Frame(Glow.Default, Routes.HOME) {
            HomeScreen(VpnStatus.Disconnected, Traffic(), null, null, true, {}, {}, {})
        }
    }

    @Test fun home_connected() = shot("home_connected") {
        Frame(Glow.Connected, Routes.HOME) {
            HomeScreen(
                VpnStatus.Connected(servers[0], SystemClock.elapsedRealtime() - 765_000),
                Traffic(downBps = 3_075_000, upBps = 1_037_000), servers[0], 48, true, {}, {}, {},
            )
        }
    }

    @Test fun servers() = shot("servers") {
        Frame(Glow.Cool, Routes.SERVERS) {
            ServersScreen(servers, servers[0].id, pings, false, true, {}, {}, {})
        }
    }

    @Test fun settings() = shot("settings") {
        Frame(Glow.Cool, Routes.SETTINGS) {
            SettingsScreen(
                AppSettings(autoConnect = false), {}, {}, {}, accountEnabled = true,
                account = uz.tulpor.vpn.data.Account(email = "ali@mail.ru", active = true, expiresAt = "2026-12-29T18:02:00Z"),
                onOpenInvite = {}, referralDays = 7, onSupport = {},
            )
        }
    }

    @Test fun premium() = shot("premium") {
        Frame(Glow.Premium, null) { PremiumScreen(payInfo, false, false, null, {}, {}, {}, {}) }
    }

    // Narrow phone (360dp): catches labels that would wrap or overflow.
    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_apps() = shot("small_apps") {
        Frame(Glow.Cool, null) {
            AppsScreen(SplitMode.EXCEPT_SELECTED, emptySet(), {}, {}, {})
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_home_connected() = shot("small_home_connected") {
        Frame(Glow.Connected, Routes.HOME) {
            HomeScreen(
                VpnStatus.Connected(servers[0], SystemClock.elapsedRealtime() - 765_000),
                Traffic(downBps = 13_075_000, upBps = 2_037_000), servers[0], 48, true, {}, {}, {},
            )
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_settings() = shot("small_settings") {
        Frame(Glow.Cool, Routes.SETTINGS) {
            SettingsScreen(AppSettings(splitMode = SplitMode.EXCEPT_SELECTED, splitApps = setOf("a", "b", "c")), {}, {}, {})
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_account_login() = shot("small_account_login") {
        Frame(Glow.Cool, null) {
            uz.tulpor.vpn.ui.settings.AccountScreen(account = null, onRequestCode = {}, onVerify = { _, _ -> }, onLogout = {}, onBack = {})
        }
    }

    private val payInfo = uz.tulpor.vpn.data.PaymentInfo(
        enabled = true, card = "8600 1234 5678 9012", holder = "ELDURBEK I.",
        plans = listOf(uz.tulpor.vpn.data.Plan("d30", 30, 25000), uz.tulpor.vpn.data.Plan("d365", 365, 180000)),
    )

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_premium() = shot("small_premium") {
        Frame(Glow.Premium, null) {
            PremiumScreen(payInfo, false, true, null, {}, {}, {}, {})
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_payment() = shot("small_payment") {
        Frame(Glow.Premium, null) {
            uz.tulpor.vpn.ui.premium.PaymentScreen(payInfo.plans[0], payInfo, { _, _ -> }, {}, {})
        }
    }

    private val fakeAdmin = object : uz.tulpor.vpn.ui.admin.AdminActions {
        override suspend fun payments(status: String) = listOf(
            uz.tulpor.vpn.data.Payment(2, "vali@mail.ru", "d365", 365, 180000, "pending", "", "2026-11-29T19:40:00Z"),
            uz.tulpor.vpn.data.Payment(1, "ali.valiyev.long.email@example.com", "d30", 30, 25000, "pending", "", "2026-11-29T18:02:00Z"),
        )
        override suspend fun receipt(id: Long) = ByteArray(0)
        override suspend fun decide(id: Long, approve: Boolean, note: String) {}
        override suspend fun users(query: String) = listOf(
            uz.tulpor.vpn.data.AdminUserRow(uz.tulpor.vpn.data.AdminUser(1, "ali@example.com", expiresAt = "2026-12-29T18:02:00Z", note = "Click 25 000"), true),
            uz.tulpor.vpn.data.AdminUserRow(uz.tulpor.vpn.data.AdminUser(2, "vali@mail.ru", expiresAt = "2026-11-20T10:00:00Z"), false),
            uz.tulpor.vpn.data.AdminUserRow(uz.tulpor.vpn.data.AdminUser(3, "spam@x.com", expiresAt = "2026-11-20T10:00:00Z", blocked = true), false),
        )
        override suspend fun userAction(id: Long, action: String, body: String) {}
        override suspend fun settings() = uz.tulpor.vpn.data.AdminSettings("8600 1234 5678 9012", "ELDURBEK I.", "so'm",
            listOf(uz.tulpor.vpn.data.AdminPlan(30, 25000), uz.tulpor.vpn.data.AdminPlan(365, 180000)), 3, "tulporvpn@gmail.com")
        override suspend fun saveSettings(s: uz.tulpor.vpn.data.AdminSettings) = s
        override suspend fun stats() = uz.tulpor.vpn.data.Stats(
            currency = "rubl", users = 148, active = 63, paying = 71, newToday = 9, new7d = 41, new30d = 120,
            revenueToday = 1990, revenue7d = 11_940, revenue30d = 48_760, revenueAll = 61_300, pending = 2, expiring3d = 5,
            devices = 97, referrals = 12, promoPayments = 8,
            daily = listOf(0, 398, 199, 1490, 597, 0, 796, 1990, 398, 2487, 1194, 199, 2985, 1990).mapIndexed { i, v ->
                uz.tulpor.vpn.data.DayStat("%02d.11".format(17 + i), v, (v / 150) + 1)
            },
        )
        override suspend fun promos() = listOf(
            uz.tulpor.vpn.data.Promo("TULPOR20", percent = 20, maxUses = 100, used = 37, expiresAt = "2026-12-31T00:00:00Z"),
            uz.tulpor.vpn.data.Promo("BONUS7", bonusDays = 7, used = 4, active = false),
        )
        override suspend fun createPromo(code: String, percent: Int, bonusDays: Int, maxUses: Int, validDays: Int) {}
        override suspend fun setPromoActive(code: String, active: Boolean) {}
        override suspend fun deletePromo(code: String) {}
        override suspend fun release() = uz.tulpor.vpn.data.Release(12, "1.7.0", "Ilova ichidan yangilanish", false, 17_300_000)
        override suspend fun releaseMeta(notes: String, required: Boolean) = release()
        override suspend fun uploadRelease(uri: android.net.Uri, notes: String, required: Boolean, onProgress: (Float) -> Unit) = release()
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_release() = shot("small_admin_release") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.RELEASE) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_stats() = shot("small_admin_stats") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.STATS) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_promos() = shot("small_admin_promos") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.PROMOS) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_welcome() = shot("small_welcome") {
        Frame(Glow.Default, null) { uz.tulpor.vpn.ui.onboarding.WelcomeScreen({}, { _, _ -> }) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_invite() = shot("small_invite") {
        Frame(Glow.Cool, null) {
            uz.tulpor.vpn.ui.invite.InviteScreen(
                uz.tulpor.vpn.data.Referral("K7M2QX", invited = 5, rewarded = 3, bonusDays = 7, canEnter = true),
                false, "http://example.org/", {}, {}, {},
            )
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_account_devices() = shot("small_account_devices") {
        Frame(Glow.Cool, null) {
            uz.tulpor.vpn.ui.settings.AccountScreen(
                account = uz.tulpor.vpn.data.Account(email = "ali@mail.ru", active = true, expiresAt = "2026-12-29T18:02:00Z"),
                onRequestCode = {}, onVerify = { _, _ -> }, onLogout = {}, onBack = {},
                devices = uz.tulpor.vpn.data.Devices(
                    listOf(
                        uz.tulpor.vpn.data.Device(3, "Samsung SM-A546E", lastSeen = "2026-11-30T10:00:00Z", current = true),
                        uz.tulpor.vpn.data.Device(2, "Xiaomi Redmi Note 12", lastSeen = "2026-11-28T10:00:00Z"),
                    ), 3,
                ),
            )
        }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_premium_promo() = shot("small_premium_promo") {
        Frame(Glow.Premium, null) {
            PremiumScreen(
                payInfo.copy(currency = "rubl", plans = listOf(uz.tulpor.vpn.data.Plan("d30", 30, 199), uz.tulpor.vpn.data.Plan("d365", 365, 1490)), deviceLimit = 3),
                false, true, null, {}, {}, {}, {},
                promo = uz.tulpor.vpn.data.PromoCheck("TULPOR20", percent = 20), onSupport = {},
            )
        }
    }

    @Test fun home_expiring() = shot("home_expiring") {
        Frame(Glow.Default, "home") {
            HomeScreen(VpnStatus.Disconnected, Traffic(), null, null, true, {}, {}, {}, endsInHours = 40, premiumDaysLeft = 2)
        }
    }

    @Test fun home_locked() = shot("home_locked") {
        Frame(Glow.Default, "home") {
            HomeScreen(VpnStatus.Disconnected, Traffic(), null, null, hasServers = false, active = false, onToggle = {}, onOpenServers = {}, onOpenPremium = {})
        }
    }

    @Test fun servers_locked() = shot("servers_locked") {
        Frame(Glow.Cool, "servers") { ServersScreen(emptyList(), "auto", emptyMap(), false, false, {}, {}, {}) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_payments() = shot("small_admin_payments") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.PAYMENTS) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_users() = shot("small_admin_users") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.USERS) }
    }

    @Config(qualifiers = "uz-w360dp-h740dp-xxhdpi")
    @Test fun small_admin_settings() = shot("small_admin_settings") {
        Frame(Glow.Cool, null) { uz.tulpor.vpn.ui.admin.AdminScreen(fakeAdmin, {}, initialTab = uz.tulpor.vpn.ui.admin.AdminTab.SETTINGS) }
    }
}
