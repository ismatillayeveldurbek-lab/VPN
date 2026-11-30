package uz.tulpor.vpn.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import uz.tulpor.vpn.R
import uz.tulpor.vpn.TulporApp
import uz.tulpor.vpn.data.AppSettings
import uz.tulpor.vpn.data.Server
import uz.tulpor.vpn.data.SplitMode
import uz.tulpor.vpn.vpn.Pinger
import uz.tulpor.vpn.vpn.Traffic
import uz.tulpor.vpn.vpn.TulporVpnService
import uz.tulpor.vpn.vpn.VpnState
import uz.tulpor.vpn.vpn.VpnStatus

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val tapp = app as TulporApp

    val settings: StateFlow<AppSettings> =
        tapp.settings.settings.stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())
    val servers: StateFlow<List<Server>> =
        tapp.servers.servers.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val status: StateFlow<VpnStatus> = VpnState.status
    val traffic: StateFlow<Traffic> = VpnState.traffic
    val pings: StateFlow<Map<String, Long>> = Pinger.results
    val pinging: StateFlow<Boolean> = Pinger.running
    val account: StateFlow<uz.tulpor.vpn.data.Account?> =
        tapp.account.account.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val accountEnabled: Boolean get() = tapp.account.api.configured

    /** False until the saved session has been read, so the sign-in screen never flashes. */
    val accountLoaded: StateFlow<Boolean> =
        tapp.account.account.map { true }.stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val update: StateFlow<uz.tulpor.vpn.update.UpdateState> = tapp.updater.state
    val updater get() = tapp.updater

    /** Looks for a newer version; [manual] also reports "you're up to date". */
    fun checkUpdate(manual: Boolean = false) = viewModelScope.launch {
        if (!accountEnabled) return@launch
        val found = tapp.updater.check()
        if (manual && !found) say(R.string.update_latest)
    }

    fun downloadUpdate() = viewModelScope.launch { tapp.updater.download() }

    suspend fun requestLoginCode(email: String) = tapp.account.requestCode(email)

    suspend fun verifyLogin(email: String, code: String) {
        tapp.account.verify(email, code)
        pingAll()
    }

    fun logout() = viewModelScope.launch {
        tapp.account.logout()
        _payments.value = emptyList()
        _devices.value = null
        _referral.value = null
        _promo.value = null
    }

    private val _paymentInfo = kotlinx.coroutines.flow.MutableStateFlow<uz.tulpor.vpn.data.PaymentInfo?>(null)
    val paymentInfo: StateFlow<uz.tulpor.vpn.data.PaymentInfo?> = _paymentInfo
    private val _paymentInfoFailed = kotlinx.coroutines.flow.MutableStateFlow(false)
    val paymentInfoFailed: StateFlow<Boolean> = _paymentInfoFailed
    private val _payments = kotlinx.coroutines.flow.MutableStateFlow<List<uz.tulpor.vpn.data.Payment>>(emptyList())
    val payments: StateFlow<List<uz.tulpor.vpn.data.Payment>> = _payments

    fun loadPaymentInfo() = viewModelScope.launch {
        _paymentInfoFailed.value = false
        runCatching { tapp.account.plans() }
            .onSuccess { _paymentInfo.value = it }
            .onFailure { if (_paymentInfo.value == null) _paymentInfoFailed.value = true }
        _payments.value = tapp.account.payments()
    }

    /** Admin calls; the server only answers when the signed-in email is the admin email. */
    val admin = object : uz.tulpor.vpn.ui.admin.AdminActions {
        private val acc get() = tapp.account
        override suspend fun payments(status: String) = acc.admin { adminPayments(it, status) }.payments
        override suspend fun receipt(id: Long) = acc.admin { adminReceipt(it, id) }
        override suspend fun decide(id: Long, approve: Boolean, note: String) = acc.admin { adminDecide(it, id, approve, note) }
        override suspend fun users(query: String) = acc.admin { adminUsers(it, query) }.users
        override suspend fun userAction(id: Long, action: String, body: String) = acc.admin { adminUserAction(it, id, action, body) }
        override suspend fun settings() = acc.admin { adminSettings(it) }
        override suspend fun saveSettings(s: uz.tulpor.vpn.data.AdminSettings) = acc.admin { adminSaveSettings(it, s) }
        override suspend fun stats() = acc.admin { adminStats(it) }
        override suspend fun promos() = acc.admin { adminPromos(it) }
        override suspend fun createPromo(code: String, percent: Int, bonusDays: Int, maxUses: Int, validDays: Int) =
            acc.admin { adminCreatePromo(it, code, percent, bonusDays, maxUses, validDays) }
        override suspend fun setPromoActive(code: String, active: Boolean) = acc.admin { adminSetPromoActive(it, code, active) }
        override suspend fun deletePromo(code: String) = acc.admin { adminDeletePromo(it, code) }
        override suspend fun release() = acc.admin { adminRelease(it) }
        override suspend fun releaseMeta(notes: String, required: Boolean) = acc.admin { adminReleaseMeta(it, notes, required) }
        override suspend fun uploadRelease(uri: android.net.Uri, notes: String, required: Boolean, onProgress: (Float) -> Unit): uz.tulpor.vpn.data.Release? {
            val cr = getApplication<Application>().contentResolver
            val size = cr.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
            if (size <= 0) throw uz.tulpor.vpn.data.AccountException("not_an_apk", 0)
            val input = cr.openInputStream(uri) ?: throw uz.tulpor.vpn.data.AccountException("not_an_apk", 0)
            return input.use { s -> acc.admin { adminUploadRelease(it, notes, required, size, s, onProgress) } }
        }
    }

    suspend fun submitPayment(planId: String, jpeg: ByteArray) {
        tapp.account.submitPayment(planId, jpeg, _promo.value?.code.orEmpty())
        _promo.value = null
        _payments.value = tapp.account.payments()
    }

    // --- promo code chosen on the Premium screen (used by the payment that follows) ---
    private val _promo = kotlinx.coroutines.flow.MutableStateFlow<uz.tulpor.vpn.data.PromoCheck?>(null)
    val promo: StateFlow<uz.tulpor.vpn.data.PromoCheck?> = _promo

    /** Throws [uz.tulpor.vpn.data.AccountException] with the reason when the code can't be used. */
    suspend fun applyPromo(code: String) {
        _promo.value = tapp.account.session { checkPromo(it, code.trim(), "") }
    }

    fun clearPromo() { _promo.value = null }

    // --- devices ---
    private val _devices = kotlinx.coroutines.flow.MutableStateFlow<uz.tulpor.vpn.data.Devices?>(null)
    val devices: StateFlow<uz.tulpor.vpn.data.Devices?> = _devices

    fun loadDevices() = viewModelScope.launch {
        runCatching { tapp.account.session { devices(it) } }.onSuccess { _devices.value = it }
    }

    fun removeDevice(d: uz.tulpor.vpn.data.Device) = viewModelScope.launch {
        runCatching { tapp.account.session { removeDevice(it, d.id) } }
            .onFailure { say(R.string.login_err_network) }
        loadDevices()
    }

    // --- invite friends ---
    private val _referral = kotlinx.coroutines.flow.MutableStateFlow<uz.tulpor.vpn.data.Referral?>(null)
    val referral: StateFlow<uz.tulpor.vpn.data.Referral?> = _referral
    private val _referralFailed = kotlinx.coroutines.flow.MutableStateFlow(false)
    val referralFailed: StateFlow<Boolean> = _referralFailed

    fun loadReferral() = viewModelScope.launch {
        _referralFailed.value = false
        runCatching { tapp.account.session { referral(it) } }
            .onSuccess { _referral.value = it }
            .onFailure { if (_referral.value == null) _referralFailed.value = true }
    }

    suspend fun enterReferral(code: String) {
        _referral.value = tapp.account.session { enterReferral(it, code) }
    }

    /** Public download page on the server (shared in invite messages). */
    val downloadUrl: String
        get() = runCatching { "http://" + java.net.URL(uz.tulpor.vpn.BuildConfig.API_URL).host + "/" }.getOrDefault("")

    /** Refreshes plan and personal servers (called when the app comes to the foreground). */
    fun refreshAccount() = viewModelScope.launch {
        tapp.account.refresh()
        if (accountEnabled) {
            _payments.value = tapp.account.payments()
            // Support contact, device limit and invite bonus come with the plans.
            runCatching { tapp.account.plans() }.onSuccess { _paymentInfo.value = it }
        }
    }

    private val _messages = MutableSharedFlow<String>(extraBufferCapacity = 4)
    val messages: SharedFlow<String> = _messages

    fun showMessage(text: String) {
        _messages.tryEmit(text)
    }

    private fun say(resId: Int, vararg args: Any) {
        _messages.tryEmit(getApplication<Application>().getString(resId, *args))
    }

    fun connect() = TulporVpnService.connect(getApplication())
    fun disconnect() = TulporVpnService.disconnect(getApplication())

    fun selectServer(id: String) = viewModelScope.launch {
        tapp.settings.setSelectedServer(id)
        // Switching while connected: reconnect to the new server.
        if (status.value is VpnStatus.Connected) connect()
    }

    fun pingAll() = viewModelScope.launch { Pinger.measureAll(servers.value) }

    fun setAutoConnect(v: Boolean) = viewModelScope.launch { tapp.settings.setAutoConnect(v) }
    fun setSplitMode(v: SplitMode) = viewModelScope.launch { tapp.settings.setSplitMode(v) }
    fun setSplitApps(v: Set<String>) = viewModelScope.launch { tapp.settings.setSplitApps(v) }

    /** Picks which server the home screen shows when "auto" is selected and not connected. */
    fun displayServer(): Server? {
        val st = status.value
        if (st is VpnStatus.Connected) return st.server
        val id = settings.value.selectedServerId
        return servers.value.firstOrNull { it.id == id }
    }

    init {
        // Old versions let users add their own servers; servers now come only from the
        // account, so a selection pointing at a removed server falls back to "fastest".
        viewModelScope.launch {
            val list = servers.first { true }
            val sel = tapp.settings.settings.first().selectedServerId
            if (sel != AppSettings.AUTO_SERVER && list.isNotEmpty() && list.none { it.id == sel }) {
                tapp.settings.setSelectedServer(AppSettings.AUTO_SERVER)
            }
        }
        // Measure latency once on start so "fastest server" is ready.
        viewModelScope.launch {
            servers.first { it.isNotEmpty() }
            if (Pinger.results.value.isEmpty()) Pinger.measureAll(servers.value)
        }
    }
}
