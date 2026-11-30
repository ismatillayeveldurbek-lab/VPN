package uz.tulpor.vpn.ui.invite

import android.content.Intent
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.AccountException
import uz.tulpor.vpn.data.Referral
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.theme.TulporColors

/** Invite friends: your code to share, and a field for the code of whoever invited you. */
@Composable
fun InviteScreen(
    referral: Referral?,
    loadFailed: Boolean,
    downloadUrl: String,
    onEnterCode: suspend (String) -> Unit,
    onRetry: () -> Unit,
    onBack: () -> Unit,
) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()) {
        Row(Modifier.padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }
            Text(stringResource(R.string.invite_title), style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }
        if (referral == null) {
            Box(Modifier.fillMaxWidth().padding(40.dp), contentAlignment = Alignment.Center) {
                if (loadFailed) {
                    TextButton(onClick = onRetry) { Text(stringResource(R.string.refresh), color = TulporColors.Gold) }
                } else {
                    CircularProgressIndicator(color = TulporColors.Gold)
                }
            }
            return@Column
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(20.dp)) {
            Column(
                Modifier.appear(0).fillMaxWidth().glass(RoundedCornerShape(22.dp), selected = true).padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.CardGiftcard, null, tint = TulporColors.Gold, modifier = Modifier.size(44.dp))
                Spacer(Modifier.height(10.dp))
                Text(
                    stringResource(R.string.invite_headline, referral.bonusDays), style = MaterialTheme.typography.titleMedium,
                    textAlign = TextAlign.Center,
                )
                Spacer(Modifier.height(6.dp))
                Text(stringResource(R.string.invite_how, referral.bonusDays), color = TulporColors.Text2, fontSize = 14.sp, textAlign = TextAlign.Center)
                Spacer(Modifier.height(18.dp))
                Text(stringResource(R.string.invite_your_code), color = TulporColors.Text3, fontSize = 12.sp)
                var copied by remember { mutableStateOf(false) }
                Row(
                    Modifier.padding(top = 4.dp).bouncyClickable(RoundedCornerShape(14.dp)) {
                        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("Tulpor", referral.code))
                        copied = true
                    }.glass(RoundedCornerShape(14.dp)).padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(referral.code, fontSize = 28.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp, color = TulporColors.GoldLight)
                    Spacer(Modifier.width(12.dp))
                    Icon(Icons.Rounded.ContentCopy, null, tint = if (copied) TulporColors.Green else TulporColors.Text2, modifier = Modifier.size(20.dp))
                }
                Spacer(Modifier.height(18.dp))
                val shareText = stringResource(R.string.invite_share_text, referral.code, referral.bonusDays, downloadUrl)
                GoldButton(stringResource(R.string.invite_share)) {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, shareText)
                    ctx.startActivity(Intent.createChooser(send, null))
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(Modifier.appear(1).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Stat(Modifier.weight(1f), referral.invited.toString(), stringResource(R.string.invite_invited))
                Stat(Modifier.weight(1f), referral.rewarded.toString(), stringResource(R.string.invite_paid))
            }
            if (referral.canEnter) {
                Spacer(Modifier.height(18.dp))
                EnterCode(onEnterCode)
            } else if (referral.entered) {
                Spacer(Modifier.height(18.dp))
                Text(stringResource(R.string.invite_entered), color = TulporColors.Green, fontSize = 14.sp, modifier = Modifier.appear(2))
            }
        }
    }
}

@Composable
private fun Stat(modifier: Modifier, value: String, label: String) {
    Column(modifier.glass(RoundedCornerShape(16.dp)).padding(14.dp)) {
        Text(value, fontWeight = FontWeight.Bold, fontSize = 22.sp)
        Text(label, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 2)
    }
}

@Composable
private fun EnterCode(onEnter: suspend (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val errors = mapOf(
        "invalid_code" to stringResource(R.string.invite_err_invalid),
        "own_code" to stringResource(R.string.invite_err_own),
        "already_entered" to stringResource(R.string.invite_entered),
        "not_allowed" to stringResource(R.string.invite_err_not_allowed),
    )
    val generic = stringResource(R.string.login_err_network)
    Column(Modifier.appear(2).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(16.dp)) {
        Text(stringResource(R.string.invite_enter_title), fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
        Text(stringResource(R.string.invite_enter_sub), color = TulporColors.Text3, fontSize = 12.sp)
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            OutlinedTextField(
                code, { code = it.uppercase().filter(Char::isLetterOrDigit).take(8); error = null }, singleLine = true,
                label = { Text(stringResource(R.string.invite_code_label)) }, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = TulporColors.Gold, unfocusedBorderColor = Color.White.copy(alpha = .18f),
                    cursorColor = TulporColors.Gold, focusedLabelColor = TulporColors.Gold,
                ),
            )
            Spacer(Modifier.width(8.dp))
            if (busy) {
                CircularProgressIndicator(color = TulporColors.Gold, modifier = Modifier.size(28.dp))
            } else {
                TextButton(enabled = code.length >= 4, onClick = {
                    scope.launch {
                        busy = true; error = null
                        runCatching { onEnter(code) }.onFailure { e -> error = (e as? AccountException)?.code?.let { errors[it] } ?: generic }
                        busy = false
                    }
                }) { Text(stringResource(R.string.promo_apply), color = TulporColors.Gold) }
            }
        }
        error?.let { Text(it, color = TulporColors.Red, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
    }
}
