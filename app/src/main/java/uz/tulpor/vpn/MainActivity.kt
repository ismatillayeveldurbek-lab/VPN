package uz.tulpor.vpn

import android.Manifest
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import uz.tulpor.vpn.ui.MainViewModel
import uz.tulpor.vpn.ui.TulporRoot
import uz.tulpor.vpn.ui.components.LocalMotionEnabled
import uz.tulpor.vpn.ui.theme.TulporTheme
import uz.tulpor.vpn.vpn.VpnStatus

class MainActivity : AppCompatActivity() {
    private val vm: MainViewModel by viewModels()
    /** Set while the user is in system settings allowing installs; resumes the install on return. */
    private var installAfterPermission = false

    private val vpnPermission = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (VpnService.prepare(this) == null) {
            vm.connect()
        } else {
            // Denied, or the system refused silently because another app is the always-on VPN.
            vm.showMessage(getString(if (otherVpnActive()) R.string.vpn_other_active else R.string.vpn_permission_denied))
        }
    }

    /** True when some VPN (not ours, since we are not connected) is currently running. */
    private fun otherVpnActive(): Boolean {
        val cm = getSystemService(android.net.ConnectivityManager::class.java) ?: return false
        return cm.allNetworks.any {
            cm.getNetworkCapabilities(it)?.hasTransport(android.net.NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        // Keep the splash until we know whether the user is signed in (no login-screen flash).
        installSplashScreen().setKeepOnScreenCondition { !vm.accountLoaded.value }
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        handleIntent(intent)

        setContent {
            val motion = remember {
                android.provider.Settings.Global.getFloat(contentResolver, android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
            }
            TulporTheme {
                CompositionLocalProvider(LocalMotionEnabled provides motion) {
                TulporRoot(
                    vm = vm,
                    onToggleVpn = ::toggleVpn,
                    onInstallUpdate = ::installUpdate,
                )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        vm.refreshAccount()
        vm.checkUpdate()
    }

    override fun onResume() {
        super.onResume()
        if (installAfterPermission) {
            installAfterPermission = false
            if (vm.updater.canInstall()) installUpdate()
        }
    }

    /** Hands the downloaded APK to the system installer, asking for the install permission first. */
    private fun installUpdate() {
        val ready = vm.update.value as? uz.tulpor.vpn.update.UpdateState.Ready ?: return
        if (!vm.updater.canInstall()) {
            installAfterPermission = true
            vm.showMessage(getString(R.string.update_allow))
            runCatching { startActivity(vm.updater.allowInstallIntent()) }
            return
        }
        runCatching { startActivity(vm.updater.installIntent(ready.file)) }
            .onFailure { vm.showMessage(getString(R.string.update_err_network)) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent?) {
        intent ?: return
        if (intent.getBooleanExtra(EXTRA_CONNECT, false)) {
            intent.removeExtra(EXTRA_CONNECT)
            startVpn()
        }
    }

    private fun toggleVpn() {
        when (vm.status.value) {
            is VpnStatus.Connected, VpnStatus.Connecting -> vm.disconnect()
            else -> startVpn()
        }
    }

    private fun startVpn() {
        if (Build.VERSION.SDK_INT >= 33) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        val prepare = VpnService.prepare(this)
        if (prepare != null) vpnPermission.launch(prepare) else vm.connect()
    }

    companion object {
        const val EXTRA_CONNECT = "connect"
    }
}
