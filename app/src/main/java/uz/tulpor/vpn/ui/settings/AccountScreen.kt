package uz.tulpor.vpn.ui.settings

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.remember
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.Account
import uz.tulpor.vpn.data.AccountException
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.theme.TulporColors

/** Email + one-time-code sign-in, or the signed-in account's plan. */
@Composable
fun AccountScreen(
    account: Account?,
    payments: List<uz.tulpor.vpn.data.Payment> = emptyList(),
    onRenew: () -> Unit = {},
    onRequestCode: suspend (String) -> Unit,
    onVerify: suspend (String, String) -> Unit,
    onLogout: () -> Unit,
    onBack: () -> Unit,
    devices: uz.tulpor.vpn.data.Devices? = null,
    onRemoveDevice: (uz.tulpor.vpn.data.Device) -> Unit = {},
) {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }
            Text(stringResource(R.string.account_title), style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        Box(Modifier.padding(horizontal = 20.dp).padding(top = 20.dp)) {
            if (account != null) {
                Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(bottom = 20.dp)) {
                    AccountInfo(account, onLogout, onRenew)
                    if (devices != null && devices.devices.isNotEmpty()) DevicesList(devices, onRemoveDevice)
                    if (payments.isNotEmpty()) PaymentsList(payments)
                }
            } else {
                LoginFlow(onRequestCode, onVerify)
            }
        }
    }
}

@Composable
private fun AccountInfo(account: Account, onLogout: () -> Unit, onRenew: () -> Unit) {
    // Backend sends RFC 3339 in UTC ("2026-12-31T10:00:00Z"); java.time needs API 26, so parse manually.
    val until = runCatching {
        val utc = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(account.expiresAt)!!
        java.text.SimpleDateFormat("dd.MM.yyyy HH:mm", java.util.Locale.getDefault()).format(utc)
    }.getOrDefault(account.expiresAt)
    Column(
        Modifier.appear(0).fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(22.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(Icons.Rounded.AccountCircle, null, tint = TulporColors.Gold, modifier = Modifier.size(56.dp))
        Spacer(Modifier.height(10.dp))
        Text(account.email, fontWeight = FontWeight.SemiBold, fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(12.dp))
        Text(
            stringResource(if (account.active) R.string.account_active else R.string.account_expired),
            color = if (account.active) Color(0xFF03250F) else Color.White,
            fontWeight = FontWeight.Bold, fontSize = 13.sp,
            modifier = Modifier.background(if (account.active) TulporColors.Green else TulporColors.Red, CircleShape)
                .padding(horizontal = 12.dp, vertical = 4.dp),
        )
        Spacer(Modifier.height(10.dp))
        Text(stringResource(R.string.account_until, until), color = TulporColors.Text2, fontSize = 14.sp, textAlign = TextAlign.Center)
        Spacer(Modifier.height(18.dp))
        GoldButton(stringResource(if (account.active) R.string.account_extend else R.string.account_renew), onClick = onRenew)
        Spacer(Modifier.height(10.dp))
        TextButton(onClick = onLogout) { Text(stringResource(R.string.account_logout), color = TulporColors.Red) }
    }
}

@Composable
internal fun LoginFlow(onRequestCode: suspend (String) -> Unit, onVerify: suspend (String, String) -> Unit) {
    val scope = rememberCoroutineScope()
    var email by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var codeSent by rememberSaveable { mutableStateOf(false) }
    var busy by rememberSaveable { mutableStateOf(false) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    var resendIn by rememberSaveable { mutableIntStateOf(0) }
    LaunchedEffect(resendIn) { if (resendIn > 0) { delay(1000); resendIn-- } }

    val errors = mapOf(
        "invalid_email" to stringResource(R.string.login_err_email),
        "invalid_code" to stringResource(R.string.login_err_code),
        "too_many_attempts" to stringResource(R.string.login_err_attempts),
        "wait_before_resend" to stringResource(R.string.login_err_wait),
        "too_many_requests" to stringResource(R.string.login_err_wait),
        "blocked" to stringResource(R.string.login_err_blocked),
        "email_failed" to stringResource(R.string.login_err_send),
    )
    val generic = stringResource(R.string.login_err_network)
    fun fail(e: Throwable) {
        error = (e as? AccountException)?.code?.let { errors[it] } ?: generic
    }
    val colors = OutlinedTextFieldDefaults.colors(
        focusedBorderColor = TulporColors.Gold, unfocusedBorderColor = Color.White.copy(alpha = .18f),
        cursorColor = TulporColors.Gold, focusedLabelColor = TulporColors.Gold,
    )

    Column(Modifier.appear(0).fillMaxWidth().glass(RoundedCornerShape(22.dp)).padding(20.dp)) {
        AnimatedContent(
            codeSent,
            transitionSpec = {
                (slideInHorizontally(tween(320)) { if (targetState) it else -it } + fadeIn()) togetherWith
                    (slideOutHorizontally(tween(320)) { if (targetState) -it else it } + fadeOut())
            },
            label = "step",
        ) { step2 ->
            Column {
                Text(
                    stringResource(if (step2) R.string.login_code_title else R.string.login_title),
                    style = MaterialTheme.typography.titleMedium,
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    if (step2) stringResource(R.string.login_code_sent, email) else stringResource(R.string.login_subtitle),
                    color = TulporColors.Text2, fontSize = 14.sp,
                )
                Spacer(Modifier.height(16.dp))
                if (!step2) {
                    OutlinedTextField(
                        email, { email = it.trim(); error = null }, singleLine = true,
                        label = { Text(stringResource(R.string.login_email)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Email, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), colors = colors,
                    )
                } else {
                    OutlinedTextField(
                        code, { v -> code = v.filter(Char::isDigit).take(6); error = null }, singleLine = true,
                        label = { Text(stringResource(R.string.login_code)) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp), colors = colors,
                        textStyle = MaterialTheme.typography.titleLarge.copy(letterSpacing = 8.sp, textAlign = TextAlign.Center),
                    )
                }
            }
        }
        error?.let {
            Spacer(Modifier.height(10.dp))
            Text(it, color = TulporColors.Red, fontSize = 13.sp)
        }
        Spacer(Modifier.height(18.dp))
        if (busy) {
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { CircularProgressIndicator(color = TulporColors.Gold) }
        } else if (!codeSent) {
            GoldButton(stringResource(R.string.login_send_code), enabled = email.contains('@')) {
                scope.launch {
                    busy = true
                    runCatching { onRequestCode(email) }
                        .onSuccess { codeSent = true; resendIn = 60 }
                        .onFailure(::fail)
                    busy = false
                }
            }
        } else {
            GoldButton(stringResource(R.string.login_confirm), enabled = code.length == 6) {
                scope.launch {
                    busy = true
                    runCatching { onVerify(email, code) }.onFailure(::fail)
                    busy = false
                }
            }
            Row(Modifier.fillMaxWidth().padding(top = 8.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                TextButton(onClick = { codeSent = false; code = ""; error = null }) {
                    Text(stringResource(R.string.login_change_email), color = TulporColors.Text2)
                }
                TextButton(enabled = resendIn == 0, onClick = {
                    scope.launch {
                        busy = true
                        runCatching { onRequestCode(email) }.onSuccess { resendIn = 60 }.onFailure(::fail)
                        busy = false
                    }
                }) {
                    Text(
                        if (resendIn > 0) stringResource(R.string.login_resend_in, resendIn) else stringResource(R.string.login_resend),
                        color = if (resendIn > 0) TulporColors.Text3 else TulporColors.Gold,
                    )
                }
            }
        }
    }
    Spacer(Modifier.width(0.dp))
}

@Composable
private fun DevicesList(devices: uz.tulpor.vpn.data.Devices, onRemove: (uz.tulpor.vpn.data.Device) -> Unit) {
    var confirm by remember { mutableStateOf<uz.tulpor.vpn.data.Device?>(null) }
    Spacer(Modifier.height(18.dp))
    Text(
        stringResource(R.string.devices_title, devices.devices.size, devices.limit).uppercase(), style = MaterialTheme.typography.labelMedium,
        color = TulporColors.Text3, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
    devices.devices.forEachIndexed { i, d ->
        Row(
            Modifier.appear(1 + i).fillMaxWidth().padding(bottom = 8.dp).glass(RoundedCornerShape(14.dp), selected = d.current)
                .padding(start = 12.dp, top = 6.dp, bottom = 6.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.PhoneAndroid, null, tint = if (d.current) TulporColors.Gold else TulporColors.Text2, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(d.name.ifBlank { stringResource(R.string.device_unknown) }, fontWeight = FontWeight.SemiBold, fontSize = 14.sp,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    if (d.current) stringResource(R.string.device_this) else stringResource(R.string.device_last_seen, shortDate(d.lastSeen)),
                    color = if (d.current) TulporColors.Green else TulporColors.Text3, fontSize = 12.sp, maxLines = 1,
                )
            }
            if (!d.current) {
                IconButton(onClick = { confirm = d }) { Icon(Icons.Rounded.Close, stringResource(R.string.device_remove), tint = TulporColors.Text2) }
            }
        }
    }
    confirm?.let { d ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text(d.name.ifBlank { stringResource(R.string.device_unknown) }) },
            text = { Text(stringResource(R.string.device_remove_text)) },
            confirmButton = {
                TextButton(onClick = { onRemove(d); confirm = null }) { Text(stringResource(R.string.device_remove), color = TulporColors.Red) }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text(stringResource(R.string.cancel)) } },
            containerColor = Color(0xFF1D1750),
        )
    }
}

/** "2026-12-31T10:00:00Z" → "31.12.2026" in local time. */
internal fun shortDate(iso: String): String = runCatching {
    val utc = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", java.util.Locale.US)
        .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(iso)!!
    java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()).format(utc)
}.getOrDefault(iso.take(10))

@Composable
private fun PaymentsList(payments: List<uz.tulpor.vpn.data.Payment>) {
    Spacer(Modifier.height(18.dp))
    Text(
        stringResource(R.string.pay_history).uppercase(), style = MaterialTheme.typography.labelMedium,
        color = TulporColors.Text3, modifier = Modifier.padding(start = 4.dp, bottom = 8.dp),
    )
    payments.take(5).forEachIndexed { i, p ->
        Row(
            Modifier.appear(1 + i).fillMaxWidth().padding(bottom = 8.dp).glass(RoundedCornerShape(14.dp)).padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    uz.tulpor.vpn.ui.premium.planTitle(p.days) + " · " + uz.tulpor.vpn.ui.premium.formatMoney(p.amount),
                    fontWeight = FontWeight.SemiBold, fontSize = 14.sp, maxLines = 1,
                )
                if (p.rejected && p.note.isNotBlank()) {
                    Text(p.note, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            val (label, color) = when {
                p.approved -> stringResource(R.string.pay_status_approved) to TulporColors.Green
                p.rejected -> stringResource(R.string.pay_status_rejected) to TulporColors.Red
                else -> stringResource(R.string.pay_status_pending) to TulporColors.Amber
            }
            Text(
                label, color = color, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                modifier = Modifier.background(color.copy(alpha = .15f), CircleShape).padding(horizontal = 10.dp, vertical = 4.dp),
            )
        }
    }
}
