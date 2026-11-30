package uz.tulpor.vpn.ui

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import dev.chrisbanes.haze.rememberHazeState
import uz.tulpor.vpn.R
import uz.tulpor.vpn.ui.components.GlassBackground
import uz.tulpor.vpn.ui.components.GlassNavBar
import uz.tulpor.vpn.ui.components.Glow
import uz.tulpor.vpn.ui.components.LocalHazeState
import uz.tulpor.vpn.ui.components.NavItem
import uz.tulpor.vpn.ui.home.HomeScreen
import uz.tulpor.vpn.ui.premium.PremiumScreen
import uz.tulpor.vpn.ui.servers.ServersScreen
import uz.tulpor.vpn.ui.settings.AppsScreen
import uz.tulpor.vpn.ui.settings.SettingsScreen
import uz.tulpor.vpn.vpn.VpnStatus

object Routes {
    const val HOME = "home"
    const val SERVERS = "servers"
    const val SETTINGS = "settings"
    const val PREMIUM = "premium"
    const val APPS = "apps"
    const val LOG = "log"
    const val ACCOUNT = "account"
    const val PAY = "pay/{plan}"
    const val ADMIN = "admin"
    const val INVITE = "invite"
}

@Composable
fun TulporRoot(
    vm: MainViewModel,
    onToggleVpn: () -> Unit,
    onInstallUpdate: () -> Unit,
) {
    val nav = rememberNavController()
    val entry by nav.currentBackStackEntryAsState()
    val route = entry?.destination?.route
    val status by vm.status.collectAsStateWithLifecycle()
    val traffic by vm.traffic.collectAsStateWithLifecycle()
    val settings by vm.settings.collectAsStateWithLifecycle()
    val servers by vm.servers.collectAsStateWithLifecycle()
    val pings by vm.pings.collectAsStateWithLifecycle()
    val pinging by vm.pinging.collectAsStateWithLifecycle()
    val account by vm.account.collectAsStateWithLifecycle()
    val accountLoaded by vm.accountLoaded.collectAsStateWithLifecycle()
    val update by vm.update.collectAsStateWithLifecycle()
    val hazeState = rememberHazeState()
    val snackbar = remember { SnackbarHostState() }
    // VPN works only with an active subscription; servers come with the account.
    val active = account?.active == true || !vm.accountEnabled
    val running = status is VpnStatus.Connected || status == VpnStatus.Connecting
    val payInfo by vm.paymentInfo.collectAsStateWithLifecycle()
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    val support = payInfo?.support.orEmpty()
    val openSupport: (() -> Unit)? = if (support.isBlank()) null else {
        { runCatching { uriHandler.openUri("https://t.me/$support") } }
    }
    // Hours left when the subscription ends within 3 days (for the renewal banner).
    val endsInHours = account?.takeIf { it.active }?.let { a ->
        runCatching {
            val end = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(a.expiresAt)!!.time
            (end - System.currentTimeMillis()) / 3_600_000L
        }.getOrNull()
    }?.takeIf { it in 0..72 }
    val premiumDaysLeft = account?.takeIf { it.active }?.let { a ->
        runCatching {
            val end = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
                .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(a.expiresAt)!!.time
            ((end - System.currentTimeMillis() + 86_399_999L) / 86_400_000L).toInt().coerceAtLeast(0)
        }.getOrNull()
    }

    LaunchedEffect(Unit) {
        vm.messages.collect {
            snackbar.showSnackbar(it, duration = if (it.length > 60) SnackbarDuration.Long else SnackbarDuration.Short)
        }
    }
    // Subscription ended while connected: the server no longer accepts this user anyway.
    LaunchedEffect(active, accountLoaded) { if (accountLoaded && !active && running) vm.disconnect() }

    val glow = when {
        route == Routes.PREMIUM -> Glow.Premium
        route == Routes.HOME && status is VpnStatus.Connected -> Glow.Connected
        route == Routes.HOME || route == null -> Glow.Default
        else -> Glow.Cool
    }

    CompositionLocalProvider(LocalHazeState provides hazeState) {
        GlassBackground(glow, hazeState) {
          // A new user signs in first; the main app opens after that.
          val signedOut = vm.accountEnabled && account == null
          if (accountLoaded) androidx.compose.animation.Crossfade(signedOut, animationSpec = tween(350), label = "gate") { gate ->
          if (gate) {
            uz.tulpor.vpn.ui.onboarding.WelcomeScreen(
                onRequestCode = { vm.requestLoginCode(it) },
                onVerify = { e, c -> vm.verifyLogin(e, c) },
            )
          } else Box(Modifier.fillMaxSize()) {
            NavHost(
                nav, startDestination = Routes.HOME, modifier = Modifier.fillMaxSize(),
                // Tabs: soft fade with a slight zoom. Pushed screens override this below.
                enterTransition = { fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 0.985f) },
                exitTransition = { fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 1.01f) },
                popEnterTransition = { fadeIn(tween(180)) + scaleIn(tween(220), initialScale = 1.01f) },
                popExitTransition = { fadeOut(tween(120)) + scaleOut(tween(160), targetScale = 0.985f) },
            ) {
                composable(Routes.HOME) {
                    val shown = vm.displayServer()
                    HomeScreen(
                        status = status, traffic = traffic, server = shown,
                        serverPing = shown?.let { pings[it.id] },
                        hasServers = servers.isNotEmpty(),
                        active = active,
                        onToggle = { if (!active && !running) nav.navigate(Routes.PREMIUM) else onToggleVpn() },
                        onOpenServers = { if (!active) nav.navigate(Routes.PREMIUM) else nav.navigateTab(Routes.SERVERS) },
                        onOpenPremium = { nav.navigate(Routes.PREMIUM) },
                        endsInHours = endsInHours,
                        premiumDaysLeft = if (vm.accountEnabled) premiumDaysLeft else null,
                        onOpenAccount = { nav.navigate(Routes.ACCOUNT) },
                    )
                }
                composable(Routes.SERVERS) {
                    ServersScreen(
                        servers = servers, selectedId = settings.selectedServerId, pings = pings, pinging = pinging,
                        active = active,
                        onSelect = vm::selectServer, onPingAll = vm::pingAll, onPremium = { nav.navigate(Routes.PREMIUM) },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        settings = settings, onAutoConnect = vm::setAutoConnect,
                        onOpenApps = { nav.navigate(Routes.APPS) }, onCheckUpdate = { vm.checkUpdate(manual = true) },
                        onOpenLog = { nav.navigate(Routes.LOG) },
                        accountEnabled = vm.accountEnabled,
                        account = account,
                        onOpenAccount = { nav.navigate(Routes.ACCOUNT) },
                        onOpenAdmin = { nav.navigate(Routes.ADMIN) },
                        onOpenInvite = { nav.navigate(Routes.INVITE) },
                        referralDays = payInfo?.referralDays ?: 0,
                        onSupport = openSupport,
                    )
                }
                composable(
                    Routes.APPS,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) {
                    AppsScreen(
                        mode = settings.splitMode, selected = settings.splitApps,
                        onMode = vm::setSplitMode, onSelected = vm::setSplitApps, onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.ADMIN,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) { uz.tulpor.vpn.ui.admin.AdminScreen(vm.admin, onBack = { nav.popBackStack() }) }
                composable(
                    Routes.ACCOUNT,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) {
                    val payments by vm.payments.collectAsStateWithLifecycle()
                    val devices by vm.devices.collectAsStateWithLifecycle()
                    LaunchedEffect(account?.email) { if (account != null) vm.loadDevices() }
                    uz.tulpor.vpn.ui.settings.AccountScreen(
                        devices = devices,
                        onRemoveDevice = { vm.removeDevice(it) },
                        account = account,
                        payments = payments,
                        onRenew = { nav.navigate(Routes.PREMIUM) },
                        onRequestCode = { vm.requestLoginCode(it) },
                        onVerify = { e, c -> vm.verifyLogin(e, c) },
                        onLogout = { vm.logout() },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.INVITE,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) {
                    val referral by vm.referral.collectAsStateWithLifecycle()
                    val failed by vm.referralFailed.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { vm.loadReferral() }
                    uz.tulpor.vpn.ui.invite.InviteScreen(
                        referral = referral, loadFailed = failed, downloadUrl = vm.downloadUrl,
                        onEnterCode = { vm.enterReferral(it) }, onRetry = { vm.loadReferral() }, onBack = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.LOG,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    exitTransition = { fadeOut(tween(120)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) { uz.tulpor.vpn.ui.settings.LogScreen(onBack = { nav.popBackStack() }) }
                composable(
                    Routes.PREMIUM,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Up, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.Down, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) {
                    val info by vm.paymentInfo.collectAsStateWithLifecycle()
                    val failed by vm.paymentInfoFailed.collectAsStateWithLifecycle()
                    val payments by vm.payments.collectAsStateWithLifecycle()
                    val promo by vm.promo.collectAsStateWithLifecycle()
                    LaunchedEffect(Unit) { vm.loadPaymentInfo() }
                    PremiumScreen(
                        promo = promo,
                        onApplyPromo = { vm.applyPromo(it) },
                        onClearPromo = vm::clearPromo,
                        onSupport = openSupport,
                        info = info, loadFailed = failed || !vm.accountEnabled, signedIn = account != null,
                        lastPayment = payments.firstOrNull(),
                        onContinue = { plan -> nav.navigate("pay/${plan.id}") },
                        onSignIn = { nav.navigate(Routes.ACCOUNT) },
                        onRetry = { vm.loadPaymentInfo() },
                        onClose = { nav.popBackStack() },
                    )
                }
                composable(
                    Routes.PAY,
                    enterTransition = { slideIntoContainer(AnimatedContentTransitionScope.SlideDirection.Start, tween(260, easing = FastOutSlowInEasing)) + fadeIn(tween(180)) },
                    popExitTransition = { slideOutOfContainer(AnimatedContentTransitionScope.SlideDirection.End, tween(220, easing = FastOutSlowInEasing)) + fadeOut(tween(160)) },
                ) { entry ->
                    val info by vm.paymentInfo.collectAsStateWithLifecycle()
                    val plan = info?.plans?.firstOrNull { it.id == entry.arguments?.getString("plan") }
                    if (info != null && plan != null) {
                        uz.tulpor.vpn.ui.premium.PaymentScreen(
                            plan = plan, info = info!!,
                            onSubmit = { id, jpeg -> vm.submitPayment(id, jpeg) },
                            promo = vm.promo.collectAsStateWithLifecycle().value,
                            onDone = { nav.popBackStack(Routes.HOME, inclusive = false) },
                            onBack = { nav.popBackStack() },
                        )
                    } else {
                        LaunchedEffect(Unit) { nav.popBackStack() }
                    }
                }
            }

            val tabs = listOf(Routes.HOME, Routes.SERVERS, Routes.SETTINGS)
            // The bar slides away on pushed screens (apps, premium) instead of popping out.
            AnimatedVisibility(
                visible = route == null || route in tabs,
                enter = slideInVertically(tween(260)) { it } + fadeIn(tween(180)),
                exit = slideOutVertically(tween(220)) { it } + fadeOut(tween(160)),
                modifier = Modifier.align(Alignment.BottomCenter),
            ) { Box {
                // Fade content out under the floating bar, like the mockup.
                Box(
                    Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(120.dp)
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE00C0924))))
                )
                GlassNavBar(
                    items = listOf(
                        NavItem(Routes.HOME, stringResource(R.string.nav_home), Icons.Rounded.Shield),
                        NavItem(Routes.SERVERS, stringResource(R.string.nav_servers), Icons.Rounded.Language),
                        NavItem(Routes.SETTINGS, stringResource(R.string.nav_settings), Icons.Rounded.Settings),
                    ),
                    current = route ?: Routes.HOME,
                    onSelect = { nav.navigateTab(it) },
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding(),
                )
            } }
          }
          }
            SnackbarHost(snackbar, Modifier.align(Alignment.TopCenter).statusBarsPadding())
        }
    }

    if (update !is uz.tulpor.vpn.update.UpdateState.None) {
        uz.tulpor.vpn.ui.update.UpdateDialog(
            state = update,
            onDownload = vm::downloadUpdate,
            onInstall = onInstallUpdate,
            onLater = { vm.updater.dismiss() },
        )
    }
}

private fun androidx.navigation.NavController.navigateTab(route: String) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) { saveState = true }
        launchSingleTop = true
        restoreState = true
    }
}
