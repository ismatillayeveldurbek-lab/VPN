package uz.tulpor.vpn.vpn

import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.TrafficStats
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.Process
import android.os.SystemClock
import android.service.quicksettings.TileService
import android.content.ComponentName
import android.text.format.Formatter
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import uz.tulpor.vpn.MainActivity
import uz.tulpor.vpn.R
import uz.tulpor.vpn.TulporApp
import uz.tulpor.vpn.data.AppSettings
import uz.tulpor.vpn.data.ConfigBuilder
import uz.tulpor.vpn.data.Countries
import uz.tulpor.vpn.data.Server
import uz.tulpor.vpn.data.SplitMode
import uz.tulpor.tulpor.Tulpor

class TulporVpnService : VpnService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Mutex()
    private var tun: ParcelFileDescriptor? = null
    private var statsJob: Job? = null
    private var watchdogJob: Job? = null
    private var currentServer: Server? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    @Volatile private var activeNetwork: Network? = null
    @Volatile private var online = true

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_DISCONNECT -> {
                scope.launch { disconnect(stopService = true) }
                return START_NOT_STICKY
            }
            else -> {
                // ACTION_CONNECT, or null when the system restarts us / always-on VPN starts us.
                goForeground(buildNotification(getString(R.string.status_connecting), null))
                scope.launch { connect() }
            }
        }
        return START_STICKY
    }

    /**
     * Connects, or switches servers when [reconnect] is true. The new VPN interface is
     * established before the old one is closed, so traffic never leaks outside the tunnel
     * during a switch.
     */
    private suspend fun connect(reconnect: Boolean = false) = lock.withLock {
        val wasConnected = VpnState.status.value as? VpnStatus.Connected
        if (!reconnect) VpnState.set(VpnStatus.Connecting)
        refreshTile()
        var newPfd: ParcelFileDescriptor? = null
        try {
            val app = application as TulporApp
            val settings = app.settings.current()
            if (reconnect) {
                ConnectionLog.add(this, "Qayta ulanish…")
            } else {
                ConnectionLog.start(this, "Ulanish boshlandi · Tulpor ${uz.tulpor.vpn.BuildConfig.VERSION_NAME} · Xray ${runCatching { Tulpor.version() }.getOrDefault("?")}")
            }
            val server = pickServer(app.servers.all(), settings)
            ConnectionLog.add(this, "Server: ${server.name} (${server.address}:${server.port}, ${server.network}/${server.security})")

            statsJob?.cancel()
            newPfd = buildTun(settings) ?: throw IllegalStateException(getString(R.string.error_vpn_permission))
            ConnectionLog.add(this, "VPN interfeysi tayyor, split=${settings.splitMode}")
            val options = ConfigBuilder.Options(
                bypassUz = false, // all traffic through the VPN (only the local network stays direct)
                errorLogPath = ConnectionLog.file(this).absolutePath,
            )
            // Tulpor.start stops the previous Xray instance itself before starting the new one.
            Tulpor.start(ConfigBuilder.vpnConfig(server, options), newPfd.fd.toLong())
            val old = tun
            tun = newPfd
            newPfd = null
            runCatching { old?.close() }
            ConnectionLog.add(this, if (reconnect) "Qayta ulandi ✓" else "Ulandi ✓")

            currentServer = server
            val since = if (reconnect && wasConnected != null) wasConnected.sinceElapsedMs else SystemClock.elapsedRealtime()
            VpnState.set(VpnStatus.Connected(server, since))
            val title = getString(if (reconnect) R.string.status_reconnected else R.string.status_connected)
            notify(buildNotification(title, server))
            startStats(server)
            startMonitoring()
        } catch (e: Throwable) {
            runCatching { newPfd?.close() }
            if (reconnect && tun != null) {
                // Keep the existing tunnel (and the user's traffic protected) and try again later.
                ConnectionLog.add(this, "Qayta ulanib bo'lmadi: ${e.message ?: e.javaClass.simpleName}")
                currentServer?.let { startStats(it) }
                refreshTile()
                return@withLock
            }
            Log.e(TAG, "connect failed", e)
            ConnectionLog.add(this, "XATO: ${e.message ?: e.javaClass.simpleName}")
            stopEngine()
            VpnState.set(VpnStatus.Failed(e.message ?: e.javaClass.simpleName))
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        refreshTile()
    }

    /**
     * Chooses the server and makes sure it actually answers before we take over the
     * phone's traffic, so the user gets a clear error instead of "Connected" with no internet.
     */
    private suspend fun pickServer(all: List<Server>, settings: AppSettings): Server {
        val usable = all.filter { !it.premium || settings.isPremium }
        if (usable.isEmpty()) throw IllegalStateException(getString(R.string.error_no_server))

        val chosen = usable.firstOrNull { it.id == settings.selectedServerId }
        if (chosen != null) {
            val cached = Pinger.results.value[chosen.id]
            val delay = if (cached != null && cached >= 0) cached else Pinger.measure(chosen)
            ConnectionLog.add(this, "Tekshiruv ${chosen.name}: ${if (delay >= 0) "$delay ms" else "javob yo'q"}")
            if (delay < 0) throw IllegalStateException(getString(R.string.error_server_unreachable, chosen.name))
            return chosen
        }
        ConnectionLog.add(this, "Eng tez server qidirilmoqda (${usable.size} ta)…")
        val fastest = Pinger.fastest(usable)
        Pinger.results.value.forEach { (id, d) ->
            usable.firstOrNull { it.id == id }?.let { ConnectionLog.add(this, "  ${it.name}: ${if (d >= 0) "$d ms" else "javob yo'q"}") }
        }
        return fastest ?: throw IllegalStateException(getString(R.string.error_none_reachable))
    }

    private fun buildTun(settings: AppSettings): ParcelFileDescriptor? {
        val b = Builder()
            .setSession(getString(R.string.app_name))
            .setMtu(ConfigBuilder.TUN_MTU)
            .addAddress("172.19.0.1", 30)
            .addRoute("0.0.0.0", 0)
            .addAddress("fdfe:dcba:9876::1", 126)
            .addRoute("::", 0)
        ConfigBuilder.DNS_SERVERS.forEach { b.addDnsServer(it) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) b.setMetered(false)

        val apps = settings.splitApps.filter { isInstalled(it) && it != packageName }
        when {
            settings.splitMode == SplitMode.ONLY_SELECTED && apps.isNotEmpty() ->
                apps.forEach { b.addAllowedApplication(it) }
            else -> {
                // Our own traffic (the tunnel itself) must never loop back into the VPN.
                b.addDisallowedApplication(packageName)
                if (settings.splitMode == SplitMode.EXCEPT_SELECTED) apps.forEach { b.addDisallowedApplication(it) }
            }
        }
        b.setConfigureIntent(
            PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        )
        return b.establish()
    }

    private fun isInstalled(pkg: String) = try {
        packageManager.getApplicationInfo(pkg, 0); true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun startStats(server: Server) {
        statsJob?.cancel()
        statsJob = scope.launch {
            val uid = Process.myUid()
            val rx0 = TrafficStats.getUidRxBytes(uid)
            val tx0 = TrafficStats.getUidTxBytes(uid)
            var lastRx = rx0
            var lastTx = tx0
            var tick = 0
            while (isActive) {
                delay(1000)
                val rx = TrafficStats.getUidRxBytes(uid)
                val tx = TrafficStats.getUidTxBytes(uid)
                val t = Traffic(
                    downBps = (rx - lastRx).coerceAtLeast(0),
                    upBps = (tx - lastTx).coerceAtLeast(0),
                    downTotal = (rx - rx0).coerceAtLeast(0),
                    upTotal = (tx - tx0).coerceAtLeast(0),
                )
                lastRx = rx; lastTx = tx
                VpnState.setTraffic(t)
                if (++tick % 2 == 0 && online) notify(buildNotification(getString(R.string.status_connected), server, t))
            }
        }
    }

    private suspend fun disconnect(stopService: Boolean) = lock.withLock {
        VpnState.set(VpnStatus.Disconnecting)
        if (currentServer != null) ConnectionLog.add(this, "Uzildi")
        stopEngine()
        currentServer = null
        VpnState.set(VpnStatus.Disconnected)
        refreshTile()
        if (stopService) {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun stopEngine() {
        stopMonitoring()
        statsJob?.cancel()
        statsJob = null
        runCatching { Tulpor.stop() }
        runCatching { tun?.close() }
        tun = null
    }

    // --- auto-reconnect ---------------------------------------------------------------

    /**
     * Follows the phone's real (non-VPN) network and periodically verifies the server.
     * Our own app is excluded from the VPN, so the default network seen here is Wi-Fi or
     * mobile data, and the health check reaches the server directly.
     */
    private fun startMonitoring() {
        if (networkCallback == null) {
            val cm = getSystemService(ConnectivityManager::class.java)
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val changed = activeNetwork != null && activeNetwork != network
                    val cameBack = !online
                    activeNetwork = network
                    online = true
                    setUnderlyingNetworks(arrayOf(network))
                    if (changed || cameBack) {
                        ConnectionLog.add(this@TulporVpnService, if (cameBack) "Internet qaytdi" else "Tarmoq o'zgardi")
                        scheduleHealthCheck(delayMs = 2_000)
                    }
                }

                override fun onLost(network: Network) {
                    if (network != activeNetwork) return
                    online = false
                    setUnderlyingNetworks(null)
                    ConnectionLog.add(this@TulporVpnService, "Internet uzildi, kutilmoqda…")
                    currentServer?.let { notify(buildNotification(getString(R.string.status_waiting_network), it)) }
                }
            }
            runCatching { cm.registerDefaultNetworkCallback(cb) }.onSuccess { networkCallback = cb }
        }
        scheduleHealthCheck(delayMs = HEALTH_INTERVAL_MS)
    }

    private fun stopMonitoring() {
        watchdogJob?.cancel()
        watchdogJob = null
        networkCallback?.let { cb ->
            runCatching { getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
        }
        networkCallback = null
        activeNetwork = null
        online = true
    }

    /** (Re)starts the watchdog loop, first check after [delayMs]. */
    private fun scheduleHealthCheck(delayMs: Long) {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            delay(delayMs)
            var failures = 0
            while (isActive) {
                val server = currentServer ?: return@launch
                if (online) {
                    val d = Pinger.measure(server)
                    if (d >= 0) {
                        if (failures > 0) {
                            ConnectionLog.add(this@TulporVpnService, "Server yana javob beryapti ($d ms)")
                            notify(buildNotification(getString(R.string.status_connected), server))
                        }
                        failures = 0
                    } else {
                        failures++
                        ConnectionLog.add(this@TulporVpnService, "Server tekshiruvi: javob yo'q ($failures)")
                        if (failures >= 2) onServerDown(server)
                    }
                }
                delay(if (failures > 0) HEALTH_RETRY_MS else HEALTH_INTERVAL_MS)
            }
        }
    }

    /**
     * In "fastest server" mode, switch to another server that answers. When the user picked
     * a specific server we keep it (and keep retrying) instead of silently moving them.
     */
    private suspend fun onServerDown(server: Server) {
        val app = application as TulporApp
        val settings = app.settings.current()
        notify(buildNotification(getString(R.string.status_server_not_responding), server))
        if (settings.selectedServerId != AppSettings.AUTO_SERVER) return
        val others = app.servers.all().filter { it.id != server.id && (!it.premium || settings.isPremium) }
        if (others.isEmpty()) return
        Pinger.measureAll(others)
        if (others.any { (Pinger.results.value[it.id] ?: -1) >= 0 }) {
            ConnectionLog.add(this, "Boshqa serverga o'tilmoqda…")
            scope.launch { connect(reconnect = true) }
        }
    }

    override fun onRevoke() {
        ConnectionLog.add(this, "VPN tizim tomonidan to'xtatildi (boshqa VPN yoqildi yoki ruxsat olib tashlandi)")
        // Another VPN took over or the user revoked permission in system settings.
        scope.launch { disconnect(stopService = true) }
    }

    override fun onDestroy() {
        stopEngine()
        if (VpnState.status.value !is VpnStatus.Failed) VpnState.set(VpnStatus.Disconnected)
        refreshTile()
        scope.cancel()
        super.onDestroy()
    }

    // --- notification -------------------------------------------------------------------

    private fun goForeground(n: Notification) {
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, n, type)
    }

    private fun notify(n: Notification) {
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED || Build.VERSION.SDK_INT < 33
        ) {
            NotificationManagerCompat.from(this).notify(NOTIFICATION_ID, n)
        }
    }

    private fun buildNotification(title: String, server: Server?, t: Traffic? = null): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, TulporVpnService::class.java).setAction(ACTION_DISCONNECT),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val text = buildString {
            if (server != null) append(serverLabel(server))
            if (t != null) {
                append("  ↓ ").append(Formatter.formatShortFileSize(this@TulporVpnService, t.downBps)).append("/s")
                append("  ↑ ").append(Formatter.formatShortFileSize(this@TulporVpnService, t.upBps)).append("/s")
            }
        }
        return NotificationCompat.Builder(this, TulporApp.CHANNEL_VPN)
            .setSmallIcon(R.drawable.ic_stat_tulpor)
            .setColor(getColor(R.color.notification_accent))
            .setContentTitle("${getString(R.string.app_name)} · $title")
            .setContentText(text.ifBlank { null })
            .setContentIntent(open)
            .addAction(0, getString(R.string.action_disconnect), stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun serverLabel(s: Server): String {
        val country = if (s.country.isNotBlank()) Countries.displayName(s.country) else s.name
        return if (s.city.isNotBlank()) "$country · ${s.city}" else country
    }

    private fun refreshTile() {
        runCatching {
            TileService.requestListeningState(this, ComponentName(this, TulporTileService::class.java))
        }
    }

    companion object {
        private const val TAG = "TulporVpn"
        private const val NOTIFICATION_ID = 1
        private const val HEALTH_INTERVAL_MS = 60_000L
        private const val HEALTH_RETRY_MS = 15_000L
        const val ACTION_CONNECT = "uz.tulpor.vpn.CONNECT"
        const val ACTION_DISCONNECT = "uz.tulpor.vpn.DISCONNECT"

        /** Starts the VPN. The caller must have obtained permission via [VpnService.prepare]. */
        fun connect(context: Context) {
            ContextCompat.startForegroundService(
                context, Intent(context, TulporVpnService::class.java).setAction(ACTION_CONNECT)
            )
        }

        fun disconnect(context: Context) {
            context.startService(Intent(context, TulporVpnService::class.java).setAction(ACTION_DISCONNECT))
        }
    }
}
