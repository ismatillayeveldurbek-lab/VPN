package uz.tulpor.vpn.ui.admin

import android.graphics.BitmapFactory
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.AccountException
import uz.tulpor.vpn.data.AdminPlan
import uz.tulpor.vpn.data.AdminSettings
import uz.tulpor.vpn.data.AdminUserRow
import uz.tulpor.vpn.data.Payment
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.SegmentedControl
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.rememberEntranceWindow
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.premium.formatMoney
import uz.tulpor.vpn.ui.premium.planTitle
import uz.tulpor.vpn.ui.theme.TulporColors

/** Everything the admin screen needs from the backend (implemented by the view model). */
interface AdminActions {
    suspend fun payments(status: String): List<Payment>
    suspend fun receipt(id: Long): ByteArray
    suspend fun decide(id: Long, approve: Boolean, note: String)
    suspend fun users(query: String): List<AdminUserRow>
    suspend fun userAction(id: Long, action: String, body: String = "{}")
    suspend fun settings(): AdminSettings
    suspend fun saveSettings(s: AdminSettings): AdminSettings
    suspend fun release(): uz.tulpor.vpn.data.Release?
    suspend fun releaseMeta(notes: String, required: Boolean): uz.tulpor.vpn.data.Release?
    suspend fun uploadRelease(uri: android.net.Uri, notes: String, required: Boolean, onProgress: (Float) -> Unit): uz.tulpor.vpn.data.Release?
    suspend fun stats(): uz.tulpor.vpn.data.Stats
    suspend fun promos(): List<uz.tulpor.vpn.data.Promo>
    suspend fun createPromo(code: String, percent: Int, bonusDays: Int, maxUses: Int, validDays: Int)
    suspend fun setPromoActive(code: String, active: Boolean)
    suspend fun deletePromo(code: String)
}

/** Admin tabs, in the order they are shown. */
object AdminTab {
    const val STATS = 0
    const val PAYMENTS = 1
    const val USERS = 2
    const val PROMOS = 3
    const val SETTINGS = 4
    const val RELEASE = 5
}

/** In-app admin panel, shown only to the configured admin email. */
@Composable
fun AdminScreen(actions: AdminActions, onBack: () -> Unit, initialTab: Int = 0) {
    var tab by rememberSaveable { mutableIntStateOf(initialTab) }
    var refresh by remember { mutableIntStateOf(0) }
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }
            Text(stringResource(R.string.admin_title), style = MaterialTheme.typography.titleLarge, maxLines = 1,
                modifier = Modifier.weight(1f))
            if (tab <= AdminTab.PROMOS) IconButton(onClick = { refresh++ }) { Icon(Icons.Rounded.Refresh, null, tint = TulporColors.Text2) }
        }
        // Six sections don't fit a segmented control on a phone: a scrollable row of chips.
        val tabNames = listOf(
            stringResource(R.string.admin_tab_stats), stringResource(R.string.admin_tab_payments), stringResource(R.string.admin_tab_users),
            stringResource(R.string.admin_tab_promos), stringResource(R.string.admin_tab_settings), stringResource(R.string.admin_tab_release),
        )
        val tabScroll = rememberScrollState()
        Row(
            Modifier.fillMaxWidth().horizontalScroll(tabScroll).padding(horizontal = 20.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            tabNames.forEachIndexed { i, name -> FilterChip(name, tab == i) { tab = i } }
        }
        AnimatedContent(tab, transitionSpec = { fadeIn() togetherWith fadeOut() }, label = "admintab") { t ->
            when (t) {
                AdminTab.STATS -> StatsTab(actions, refresh)
                AdminTab.PAYMENTS -> PaymentsTab(actions, refresh)
                AdminTab.USERS -> UsersTab(actions, refresh)
                AdminTab.PROMOS -> PromosTab(actions, refresh)
                AdminTab.SETTINGS -> SettingsTab(actions)
                else -> ReleaseTab(actions)
            }
        }
    }
}

private fun errorText(e: Throwable): String = (e as? AccountException)?.code ?: (e.message ?: "error")

// --- payments ------------------------------------------------------------------------

@Composable
private fun PaymentsTab(actions: AdminActions, refresh: Int) {
    val scope = rememberCoroutineScope()
    var status by rememberSaveable { mutableStateOf("pending") }
    var items by remember { mutableStateOf<List<Payment>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<ImageBitmap?>(null) }
    var rejecting by remember { mutableStateOf<Payment?>(null) }
    var approving by remember { mutableStateOf<Payment?>(null) }
    val entering = rememberEntranceWindow(windowMs = 1500) // first page arrives over the network

    suspend fun reload() {
        error = null
        runCatching { actions.payments(status) }.onSuccess { items = it }.onFailure { error = errorText(it) }
    }
    LaunchedEffect(status, refresh) { items = null; reload() }

    Column {
        Row(Modifier.padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically) {
            listOf("pending" to R.string.pay_status_pending, "approved" to R.string.pay_status_approved, "rejected" to R.string.pay_status_rejected)
                .forEach { (s, res) ->
                    FilterChip(stringResource(res), status == s) { status = s }
                    Spacer(Modifier.width(6.dp))
                }
        }
        when {
            error != null -> Message(stringResource(R.string.admin_error, error!!))
            items == null -> Loading()
            items!!.isEmpty() -> Message(stringResource(R.string.admin_no_payments))
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(items!!, key = { _, p -> p.id }) { i, p ->
                    PaymentCard(
                        p, actions, Modifier.animateItem().appear(i, entering()),
                        onView = { viewing = it },
                        onApprove = { approving = p },
                        onReject = { rejecting = p },
                    )
                }
            }
        }
    }

    viewing?.let { img ->
        Dialog(onDismissRequest = { viewing = null }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .9f)).bouncyClickable(RoundedCornerShape(0.dp), pressedScale = 1f) { viewing = null }) {
                Image(img, null, contentScale = ContentScale.Fit, modifier = Modifier.fillMaxSize().padding(12.dp))
                IconButton(onClick = { viewing = null }, modifier = Modifier.align(Alignment.TopEnd).statusBarsPadding()) {
                    Icon(Icons.Rounded.Close, null, tint = Color.White)
                }
            }
        }
    }
    approving?.let { p ->
        AlertDialog(
            onDismissRequest = { approving = null },
            title = { Text(stringResource(R.string.admin_approve_q)) },
            text = { Text(stringResource(R.string.admin_approve_text, p.email, p.days)) },
            confirmButton = {
                TextButton(onClick = {
                    approving = null
                    scope.launch { runCatching { actions.decide(p.id, true, "") }.onFailure { error = errorText(it) }; reload() }
                }) { Text(stringResource(R.string.admin_approve), color = TulporColors.Gold) }
            },
            dismissButton = { TextButton(onClick = { approving = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = Color(0xFF1D1750),
        )
    }
    rejecting?.let { p ->
        val default = stringResource(R.string.admin_reject_default)
        var note by remember { mutableStateOf(default) }
        AlertDialog(
            onDismissRequest = { rejecting = null },
            title = { Text(stringResource(R.string.admin_reject_q)) },
            text = {
                OutlinedTextField(note, { note = it.take(300) }, label = { Text(stringResource(R.string.admin_reject_reason)) },
                    colors = fieldColors(), shape = RoundedCornerShape(12.dp))
            },
            confirmButton = {
                TextButton(onClick = {
                    rejecting = null
                    scope.launch { runCatching { actions.decide(p.id, false, note) }.onFailure { error = errorText(it) }; reload() }
                }) { Text(stringResource(R.string.admin_reject), color = TulporColors.Red) }
            },
            dismissButton = { TextButton(onClick = { rejecting = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = Color(0xFF1D1750),
        )
    }
}

@Composable
private fun PaymentCard(
    p: Payment,
    actions: AdminActions,
    modifier: Modifier,
    onView: (ImageBitmap) -> Unit,
    onApprove: () -> Unit,
    onReject: () -> Unit,
) {
    var img by remember(p.id) { mutableStateOf<ImageBitmap?>(null) }
    LaunchedEffect(p.id) {
        img = withContext(Dispatchers.IO) {
            runCatching { actions.receipt(p.id) }.getOrNull()
                ?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
        }
    }
    Column(modifier.fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(76.dp).clip(RoundedCornerShape(12.dp)).background(Color.Black.copy(alpha = .3f))
                    .bouncyClickable(RoundedCornerShape(12.dp)) { img?.let(onView) },
                contentAlignment = Alignment.Center,
            ) {
                val bmp = img
                if (bmp != null) Image(bmp, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                else CircularProgressIndicator(color = TulporColors.Gold, modifier = Modifier.size(22.dp), strokeWidth = 2.dp)
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("${formatMoney(p.amount)} · ${planTitle(p.days)}", fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
                Text(p.email, color = TulporColors.Text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(p.createdAt.take(16).replace('T', ' '), color = TulporColors.Text3, fontSize = 12.sp)
                if (p.note.isNotBlank()) Text(p.note, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 2)
            }
        }
        if (p.pending) {
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SmallButton(stringResource(R.string.admin_approve), gold = true, modifier = Modifier.weight(1f), onClick = onApprove)
                SmallButton(stringResource(R.string.admin_reject), danger = true, modifier = Modifier.weight(1f), onClick = onReject)
            }
        }
    }
}

// --- users -----------------------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UsersTab(actions: AdminActions, refresh: Int) {
    val scope = rememberCoroutineScope()
    var query by rememberSaveable { mutableStateOf("") }
    var items by remember { mutableStateOf<List<AdminUserRow>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val entering = rememberEntranceWindow(windowMs = 1500) // first page arrives over the network

    suspend fun reload() {
        error = null
        runCatching { actions.users(query) }.onSuccess { items = it }.onFailure { error = errorText(it) }
    }
    LaunchedEffect(query, refresh) { kotlinx.coroutines.delay(250); reload() }

    Column {
        OutlinedTextField(
            query, { query = it }, singleLine = true,
            placeholder = { Text(stringResource(R.string.admin_search_email), color = TulporColors.Text3) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp), shape = RoundedCornerShape(14.dp), colors = fieldColors(),
        )
        when {
            error != null -> Message(stringResource(R.string.admin_error, error!!))
            items == null -> Loading()
            items!!.isEmpty() -> Message(stringResource(R.string.admin_no_users))
            else -> LazyColumn(
                contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 10.dp, bottom = 30.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(items!!, key = { _, r -> r.user.id }) { i, row ->
                    val u = row.user
                    fun act(action: String, body: String = "{}") = scope.launch {
                        runCatching { actions.userAction(u.id, action, body) }.onFailure { error = errorText(it) }
                        reload()
                    }
                    Column(Modifier.animateItem().appear(i, entering()).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(14.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(u.email, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1,
                                overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                            val (label, color) = when {
                                u.blocked -> stringResource(R.string.admin_blocked) to TulporColors.Text2
                                row.active -> stringResource(R.string.admin_active) to TulporColors.Green
                                else -> stringResource(R.string.admin_expired) to TulporColors.Red
                            }
                            Text(label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.background(color.copy(alpha = .15f), CircleShape).padding(horizontal = 10.dp, vertical = 3.dp))
                        }
                        Text(stringResource(R.string.admin_until, u.expiresAt.take(10)), color = TulporColors.Text3, fontSize = 12.sp)
                        if (u.note.isNotBlank()) Text(u.note, color = TulporColors.Text2, fontSize = 12.sp, maxLines = 2)
                        Spacer(Modifier.height(10.dp))
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            SmallButton("+7") { act("extend", """{"days":7}""") }
                            SmallButton("+30", gold = true) { act("extend", """{"days":30}""") }
                            SmallButton("+365") { act("extend", """{"days":365}""") }
                            SmallButton(stringResource(R.string.admin_stop)) { act("expire") }
                            SmallButton(stringResource(if (u.blocked) R.string.admin_unblock else R.string.admin_block), danger = !u.blocked) {
                                act("block", """{"blocked":${!u.blocked}}""")
                            }
                        }
                    }
                }
            }
        }
    }
}

// --- settings ----------------------------------------------------------------------------

@Composable
private fun SettingsTab(actions: AdminActions) {
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var card by remember { mutableStateOf("") }
    var holder by remember { mutableStateOf("") }
    var trial by remember { mutableStateOf("") }
    var email by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf("") }
    var support by remember { mutableStateOf("") }
    var devices by remember { mutableStateOf("") }
    var referral by remember { mutableStateOf("") }
    val plans = remember { mutableStateListOf<Pair<String, String>>() }
    var message by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val savedText = stringResource(R.string.admin_saved)
    val errorTexts = mapOf(
        "invalid_card" to stringResource(R.string.admin_err_card),
        "invalid_plans" to stringResource(R.string.admin_err_plans),
        "invalid_trial" to stringResource(R.string.admin_err_trial),
        "invalid_email" to stringResource(R.string.login_err_email),
        "invalid_holder" to stringResource(R.string.admin_err_holder),
        "invalid_currency" to stringResource(R.string.admin_err_currency),
        "invalid_support" to stringResource(R.string.admin_err_support),
        "invalid_devices" to stringResource(R.string.admin_err_devices),
        "invalid_referral" to stringResource(R.string.admin_err_referral),
    )

    fun fill(s: AdminSettings) {
        card = s.card; holder = s.holder; trial = s.trialDays.toString(); email = s.adminEmail
        currency = s.currency; support = if (s.support.isBlank()) "" else "@" + s.support
        devices = s.deviceLimit.toString(); referral = s.referralDays.toString()
        plans.clear(); plans.addAll(s.plans.map { it.days.toString() to it.price.toString() })
        loaded = true
    }
    LaunchedEffect(Unit) { runCatching { actions.settings() }.onSuccess(::fill).onFailure { message = errorText(it) } }

    if (!loaded) {
        if (message != null) Message(stringResource(R.string.admin_error, message!!)) else Loading()
        return
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
        Field(stringResource(R.string.admin_card), card, KeyboardType.Number) { card = it }
        Field(stringResource(R.string.admin_holder), holder) { holder = it }
        Text(stringResource(R.string.admin_plans), color = TulporColors.Text2, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp, bottom = 6.dp))
        plans.forEachIndexed { i, (d, p) ->
            Row(Modifier.padding(bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(d, { v -> plans[i] = v.filter(Char::isDigit).take(4) to p }, singleLine = true,
                    label = { Text(stringResource(R.string.admin_days)) }, modifier = Modifier.weight(1f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp), colors = fieldColors())
                Spacer(Modifier.width(8.dp))
                OutlinedTextField(p, { v -> plans[i] = d to v.filter(Char::isDigit).take(9) }, singleLine = true,
                    label = { Text(stringResource(R.string.admin_price)) }, modifier = Modifier.weight(1.4f),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), shape = RoundedCornerShape(12.dp), colors = fieldColors())
                IconButton(onClick = { plans.removeAt(i) }) { Icon(Icons.Rounded.Close, null, tint = TulporColors.Red) }
            }
        }
        if (plans.size < 6) {
            TextButton(onClick = { plans.add("" to "") }) { Text(stringResource(R.string.admin_add_plan), color = TulporColors.Gold) }
        }
        Field(stringResource(R.string.admin_trial), trial, KeyboardType.Number) { trial = it.filter(Char::isDigit).take(3) }
        Field(stringResource(R.string.admin_currency), currency) { currency = it.take(12) }
        Text(stringResource(R.string.admin_currency_hint), color = TulporColors.Text3, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
        Field(stringResource(R.string.admin_support), support) { support = it.trim() }
        Text(stringResource(R.string.admin_support_hint), color = TulporColors.Text3, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
        Field(stringResource(R.string.admin_devices), devices, KeyboardType.Number) { devices = it.filter(Char::isDigit).take(2) }
        Field(stringResource(R.string.admin_referral), referral, KeyboardType.Number) { referral = it.filter(Char::isDigit).take(3) }
        Text(stringResource(R.string.admin_referral_hint), color = TulporColors.Text3, fontSize = 12.sp, modifier = Modifier.padding(bottom = 6.dp))
        Field(stringResource(R.string.admin_email), email, KeyboardType.Email) { email = it.trim() }
        Text(stringResource(R.string.admin_email_hint), color = TulporColors.Text3, fontSize = 12.sp)
        Spacer(Modifier.height(16.dp))
        message?.let {
            Text(it, color = if (it == savedText) TulporColors.Green else TulporColors.Red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }
        if (saving) Loading() else GoldButton(stringResource(R.string.admin_save)) {
            scope.launch {
                saving = true; message = null
                val s = AdminSettings(
                    card = card, holder = holder, trialDays = trial.toIntOrNull() ?: -1, adminEmail = email,
                    currency = currency.trim(), support = support, deviceLimit = devices.toIntOrNull() ?: 0,
                    referralDays = referral.toIntOrNull() ?: -1,
                    plans = plans.map { (d, p) -> AdminPlan(d.toIntOrNull() ?: 0, p.toIntOrNull() ?: 0) },
                )
                runCatching { actions.saveSettings(s) }
                    .onSuccess { fill(it); message = savedText }
                    .onFailure { e -> message = (e as? AccountException)?.code?.let { errorTexts[it] } ?: errorText(e) }
                saving = false
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// --- small pieces ------------------------------------------------------------------------

// --- statistics ---------------------------------------------------------------------------

@Composable
private fun StatsTab(actions: AdminActions, refresh: Int) {
    var stats by remember { mutableStateOf<uz.tulpor.vpn.data.Stats?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(refresh) {
        runCatching { actions.stats() }.onSuccess { stats = it; error = null }.onFailure { error = errorText(it) }
    }
    val s = stats
    if (s == null) {
        if (error != null) Message(stringResource(R.string.admin_error, error!!)) else Loading()
        return
    }
    val cur = " " + s.currency
    fun money(n: Int) = uz.tulpor.vpn.ui.premium.formatMoney(n)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
        StatGrid(
            listOf(
                money(s.revenueToday) + cur to stringResource(R.string.stat_rev_today),
                money(s.revenue30d) + cur to stringResource(R.string.stat_rev_30),
                s.active.toString() to stringResource(R.string.stat_active),
                s.newToday.toString() to stringResource(R.string.stat_new_today),
                s.pending.toString() to stringResource(R.string.stat_pending),
                s.expiring3d.toString() to stringResource(R.string.stat_expiring),
            )
        )
        Spacer(Modifier.height(12.dp))
        BarChart(stringResource(R.string.stat_chart_revenue), s.daily.map { it.date to it.revenue })
        Spacer(Modifier.height(12.dp))
        BarChart(stringResource(R.string.stat_chart_users), s.daily.map { it.date to it.users })
        Spacer(Modifier.height(12.dp))
        StatGrid(
            listOf(
                money(s.revenue7d) + cur to stringResource(R.string.stat_rev_7),
                money(s.revenueAll) + cur to stringResource(R.string.stat_rev_all),
                s.users.toString() to stringResource(R.string.stat_users),
                s.paying.toString() to stringResource(R.string.stat_paying),
                s.devices.toString() to stringResource(R.string.stat_devices),
                s.referrals.toString() to stringResource(R.string.stat_referrals),
                s.promoPayments.toString() to stringResource(R.string.stat_promo),
                s.new30d.toString() to stringResource(R.string.stat_new_30),
            )
        )
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun StatGrid(items: List<Pair<String, String>>) {
    items.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(bottom = 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            row.forEach { (value, label) ->
                Column(Modifier.weight(1f).glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
                    androidx.compose.foundation.text.BasicText(
                        value, maxLines = 1, softWrap = false, color = { TulporColors.Text1 },
                        autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(13.sp, 22.sp, 0.5.sp),
                        style = androidx.compose.ui.text.TextStyle(fontWeight = FontWeight.Bold),
                    )
                    Text(label, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 2, lineHeight = 15.sp)
                }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

/** Simple gold bars, one per day, with the newest day on the right. */
@Composable
private fun BarChart(title: String, values: List<Pair<String, Int>>) {
    val max = (values.maxOfOrNull { it.second } ?: 0).coerceAtLeast(1)
    Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
        Text(title, color = TulporColors.Text2, fontSize = 13.sp)
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth().height(110.dp), horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.Bottom) {
            values.forEach { (_, v) ->
                Box(
                    Modifier.weight(1f).fillMaxHeight(maxOf(0.02f, v.toFloat() / max))
                        .clip(RoundedCornerShape(topStart = 4.dp, topEnd = 4.dp))
                        .background(uz.tulpor.vpn.ui.components.GoldBrush)
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(top = 6.dp)) {
            Text(values.firstOrNull()?.first.orEmpty(), color = TulporColors.Text3, fontSize = 11.sp, modifier = Modifier.weight(1f))
            Text(stringResource(R.string.stat_max, uz.tulpor.vpn.ui.premium.formatMoney(values.maxOfOrNull { it.second } ?: 0)),
                color = TulporColors.Text3, fontSize = 11.sp)
            Spacer(Modifier.weight(1f))
            Text(values.lastOrNull()?.first.orEmpty(), color = TulporColors.Text3, fontSize = 11.sp)
        }
    }
}

// --- promo codes --------------------------------------------------------------------------

@Composable
private fun PromosTab(actions: AdminActions, refresh: Int) {
    val scope = rememberCoroutineScope()
    var items by remember { mutableStateOf<List<uz.tulpor.vpn.data.Promo>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var code by remember { mutableStateOf("") }
    var percent by remember { mutableStateOf("20") }
    var days by remember { mutableStateOf("0") }
    var maxUses by remember { mutableStateOf("0") }
    var valid by remember { mutableStateOf("0") }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val errs = mapOf(
        "invalid_promo" to stringResource(R.string.admin_promo_err_invalid),
        "promo_exists" to stringResource(R.string.admin_promo_err_exists),
    )
    val createdText = stringResource(R.string.admin_promo_created)
    LaunchedEffect(refresh, reload) {
        runCatching { actions.promos() }.onSuccess { items = it; error = null }.onFailure { error = errorText(it) }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(stringResource(R.string.admin_promo_new), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Field(stringResource(R.string.admin_promo_code), code) { code = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' }.take(20) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field(stringResource(R.string.admin_promo_percent), percent, KeyboardType.Number) { percent = it.filter(Char::isDigit).take(2) } }
                Box(Modifier.weight(1f)) { Field(stringResource(R.string.admin_promo_days), days, KeyboardType.Number) { days = it.filter(Char::isDigit).take(3) } }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Box(Modifier.weight(1f)) { Field(stringResource(R.string.admin_promo_max), maxUses, KeyboardType.Number) { maxUses = it.filter(Char::isDigit).take(5) } }
                Box(Modifier.weight(1f)) { Field(stringResource(R.string.admin_promo_valid), valid, KeyboardType.Number) { valid = it.filter(Char::isDigit).take(4) } }
            }
            message?.let { (t, ok) -> Text(t, color = if (ok) TulporColors.Green else TulporColors.Red, fontSize = 13.sp, modifier = Modifier.padding(bottom = 8.dp)) }
            GoldButton(stringResource(R.string.admin_promo_create)) {
                scope.launch {
                    runCatching {
                        actions.createPromo(code, percent.toIntOrNull() ?: 0, days.toIntOrNull() ?: 0, maxUses.toIntOrNull() ?: 0, valid.toIntOrNull() ?: 0)
                    }.onSuccess { message = createdText to true; code = ""; reload++ }
                        .onFailure { e -> message = ((e as? AccountException)?.code?.let { errs[it] } ?: errorText(e)) to false }
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        val list = items
        when {
            list == null && error != null -> Message(stringResource(R.string.admin_error, error!!))
            list == null -> Loading()
            list.isEmpty() -> Message(stringResource(R.string.admin_promo_none))
            else -> list.forEach { p ->
                Column(Modifier.fillMaxWidth().padding(bottom = 10.dp).glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(p.code, fontWeight = FontWeight.Bold, fontSize = 17.sp, letterSpacing = 1.sp, modifier = Modifier.weight(1f))
                        val full = p.maxUses > 0 && p.used >= p.maxUses
                        val ok = p.active && !full
                        Text(
                            stringResource(if (!p.active) R.string.admin_promo_off else if (full) R.string.admin_promo_full else R.string.admin_promo_on),
                            color = if (ok) TulporColors.Green else TulporColors.Red, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                        )
                    }
                    Text(
                        listOfNotNull(
                            if (p.percent > 0) "−${p.percent}%" else null,
                            if (p.bonusDays > 0) stringResource(R.string.promo_bonus_days, p.bonusDays) else null,
                            stringResource(R.string.admin_promo_used, p.used, if (p.maxUses > 0) p.maxUses.toString() else "∞"),
                            p.expiresAt.takeIf { it.isNotBlank() && !it.startsWith("0001") }?.let { uz.tulpor.vpn.ui.settings.shortDate(it) },
                        ).joinToString(" · "),
                        color = TulporColors.Text3, fontSize = 13.sp,
                    )
                    Row(Modifier.padding(top = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SmallButton(stringResource(if (p.active) R.string.admin_promo_disable else R.string.admin_promo_enable)) {
                            scope.launch { runCatching { actions.setPromoActive(p.code, !p.active) }; reload++ }
                        }
                        SmallButton(stringResource(R.string.admin_promo_delete), danger = true) {
                            scope.launch { runCatching { actions.deletePromo(p.code) }; reload++ }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

// --- release ------------------------------------------------------------------------------

@Composable
private fun ReleaseTab(actions: AdminActions) {
    val scope = rememberCoroutineScope()
    val context = androidx.compose.ui.platform.LocalContext.current
    var loaded by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<uz.tulpor.vpn.data.Release?>(null) }
    var notes by remember { mutableStateOf("") }
    var required by remember { mutableStateOf(false) }
    var file by remember { mutableStateOf<android.net.Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var progress by remember { mutableStateOf<Float?>(null) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val errorTexts = mapOf(
        "not_an_apk" to stringResource(R.string.admin_rel_err_apk),
        "wrong_package" to stringResource(R.string.admin_rel_err_package),
        "version_not_newer" to stringResource(R.string.admin_rel_err_version),
        "no_release" to stringResource(R.string.admin_rel_none),
    )
    fun fail(e: Throwable) { message = ((e as? AccountException)?.code?.let { errorTexts[it] } ?: errorText(e)) to false }
    fun fill(r: uz.tulpor.vpn.data.Release?) {
        current = r; loaded = true
        if (r != null) { notes = r.notes; required = r.required }
    }
    val pick = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            file = uri
            fileName = context.contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: uri.lastPathSegment.orEmpty()
            message = null
        }
    }
    LaunchedEffect(Unit) { runCatching { actions.release() }.onSuccess(::fill).onFailure(::fail) }

    if (!loaded) {
        message?.let { Message(stringResource(R.string.admin_error, it.first)) } ?: Loading()
        return
    }
    val publishedText = stringResource(R.string.admin_rel_published)
    val savedText = stringResource(R.string.admin_saved)
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
        Column(Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
            Text(stringResource(R.string.admin_rel_current), color = TulporColors.Text3, fontSize = 12.sp)
            Text(
                current?.let { "${it.versionName} (${it.versionCode}) · %.1f MB".format(it.size / 1048576f) }
                    ?: stringResource(R.string.admin_rel_none),
                fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
            )
            Text(stringResource(R.string.admin_rel_this_app, uz.tulpor.vpn.BuildConfig.VERSION_NAME, uz.tulpor.vpn.BuildConfig.VERSION_CODE),
                color = TulporColors.Text3, fontSize = 12.sp)
        }
        Spacer(Modifier.height(12.dp))
        SmallButton(
            if (file == null) stringResource(R.string.admin_rel_pick) else fileName,
            modifier = Modifier.fillMaxWidth(),
        ) { pick.launch(arrayOf("application/vnd.android.package-archive", "application/octet-stream")) }
        Text(stringResource(R.string.admin_rel_hint), color = TulporColors.Text3, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            notes, { notes = it.take(2000) }, label = { Text(stringResource(R.string.admin_rel_notes)) },
            minLines = 3, modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(12.dp), colors = fieldColors(),
        )
        Row(
            Modifier.fillMaxWidth().padding(vertical = 8.dp).bouncyClickable(RoundedCornerShape(12.dp)) { required = !required },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            androidx.compose.material3.Checkbox(required, { required = it },
                colors = androidx.compose.material3.CheckboxDefaults.colors(checkedColor = TulporColors.Gold, checkmarkColor = TulporColors.OnGold))
            Text(stringResource(R.string.admin_rel_required), fontSize = 14.sp)
        }
        message?.let { (text, ok) ->
            Text(text, color = if (ok) TulporColors.Green else TulporColors.Red, fontSize = 13.sp)
            Spacer(Modifier.height(8.dp))
        }
        val p = progress
        if (p != null) {
            androidx.compose.material3.LinearProgressIndicator(
                progress = { p }, color = TulporColors.Gold, trackColor = Color.White.copy(alpha = .12f),
                modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
            )
            Text("${(p * 100).toInt()}%", color = TulporColors.Text2, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        } else {
            GoldButton(stringResource(R.string.admin_rel_publish), enabled = file != null) {
                val uri = file ?: return@GoldButton
                scope.launch {
                    progress = 0f; message = null
                    runCatching { actions.uploadRelease(uri, notes, required) { progress = it } }
                        .onSuccess { r -> fill(r); file = null; fileName = ""; message = publishedText.format(r?.versionName.orEmpty()) to true }
                        .onFailure(::fail)
                    progress = null
                }
            }
            if (current != null) {
                Spacer(Modifier.height(8.dp))
                SmallButton(stringResource(R.string.admin_rel_save_meta), modifier = Modifier.fillMaxWidth()) {
                    scope.launch {
                        runCatching { actions.releaseMeta(notes, required) }
                            .onSuccess { fill(it); message = savedText to true }.onFailure(::fail)
                    }
                }
            }
        }
        Spacer(Modifier.height(30.dp))
    }
}

@Composable
private fun fieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = TulporColors.Gold, unfocusedBorderColor = Color.White.copy(alpha = .18f),
    cursorColor = TulporColors.Gold, focusedLabelColor = TulporColors.Gold,
)

@Composable
private fun Field(label: String, value: String, keyboard: KeyboardType = KeyboardType.Text, onChange: (String) -> Unit) {
    OutlinedTextField(
        value, onChange, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = keyboard),
        modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp), shape = RoundedCornerShape(12.dp), colors = fieldColors(),
    )
}

@Composable
private fun SmallButton(text: String, gold: Boolean = false, danger: Boolean = false, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = CircleShape
    Box(
        modifier
            .bouncyClickable(shape, onClick = onClick)
            .then(
                if (gold) Modifier.clip(shape).background(uz.tulpor.vpn.ui.components.GoldBrush) else Modifier.glass(shape)
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text, fontSize = 13.sp, maxLines = 1, fontWeight = FontWeight.SemiBold,
            color = when {
                gold -> TulporColors.OnGold
                danger -> Color(0xFFFCA5A5)
                else -> TulporColors.Text1
            },
        )
    }
}

@Composable
private fun FilterChip(text: String, selected: Boolean, onClick: () -> Unit) =
    SmallButton(text, gold = selected, onClick = onClick)

@Composable
private fun Loading() = Box(Modifier.fillMaxWidth().padding(30.dp), contentAlignment = Alignment.Center) {
    CircularProgressIndicator(color = TulporColors.Gold)
}

@Composable
private fun Message(text: String) = Text(
    text, color = TulporColors.Text2, fontSize = 14.sp,
    modifier = Modifier.fillMaxWidth().padding(30.dp),
    textAlign = androidx.compose.ui.text.style.TextAlign.Center,
)
