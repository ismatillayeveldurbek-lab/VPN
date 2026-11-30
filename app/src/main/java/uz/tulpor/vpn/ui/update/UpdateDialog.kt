package uz.tulpor.vpn.ui.update

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import uz.tulpor.vpn.R
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.update.UpdateState
import uz.tulpor.vpn.update.release

/**
 * Tells the user a new version is out and walks through download → install. A release
 * the admin marked "required" cannot be dismissed.
 */
@Composable
fun UpdateDialog(
    state: UpdateState,
    onDownload: () -> Unit,
    onInstall: () -> Unit,
    onLater: () -> Unit,
) {
    val r = state.release ?: return
    Dialog(
        onDismissRequest = { if (!r.required && state !is UpdateState.Downloading) onLater() },
        properties = DialogProperties(dismissOnBackPress = !r.required, dismissOnClickOutside = false),
    ) {
        Column(
            Modifier.fillMaxWidth().glass(RoundedCornerShape(26.dp), selected = true).padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Icon(Icons.Rounded.SystemUpdate, null, tint = uz.tulpor.vpn.ui.theme.TulporColors.Gold, modifier = Modifier.size(44.dp))
            Spacer(Modifier.height(10.dp))
            Text(stringResource(R.string.update_title, r.versionName), style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            if (r.required) {
                Text(stringResource(R.string.update_required), color = uz.tulpor.vpn.ui.theme.TulporColors.Gold, fontSize = 13.sp,
                    textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
            }
            if (r.notes.isNotBlank()) {
                Text(
                    r.notes, color = uz.tulpor.vpn.ui.theme.TulporColors.Text2, fontSize = 14.sp,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(max = 200.dp).verticalScroll(rememberScrollState()),
                )
            }
            Text("%.1f MB".format(r.size / 1048576f), color = uz.tulpor.vpn.ui.theme.TulporColors.Text3, fontSize = 12.sp,
                modifier = Modifier.padding(top = 8.dp))
            Spacer(Modifier.height(18.dp))
            when (state) {
                is UpdateState.Downloading -> {
                    LinearProgressIndicator(
                        progress = { state.progress }, color = uz.tulpor.vpn.ui.theme.TulporColors.Gold,
                        trackColor = Color.White.copy(alpha = .12f), modifier = Modifier.fillMaxWidth().height(6.dp).clip(CircleShape),
                    )
                    Text(stringResource(R.string.update_downloading, (state.progress * 100).toInt()),
                        color = uz.tulpor.vpn.ui.theme.TulporColors.Text2, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp))
                }
                is UpdateState.Ready -> GoldButton(stringResource(R.string.update_install), onClick = onInstall)
                is UpdateState.Failed -> {
                    Text(
                        stringResource(if (state.reason == UpdateState.Reason.CHECKSUM) R.string.update_err_checksum else R.string.update_err_network),
                        color = uz.tulpor.vpn.ui.theme.TulporColors.Red, fontSize = 13.sp, textAlign = TextAlign.Center,
                    )
                    Spacer(Modifier.height(10.dp))
                    GoldButton(stringResource(R.string.update_retry), onClick = onDownload)
                }
                else -> GoldButton(stringResource(R.string.update_now), onClick = onDownload)
            }
            if (!r.required && state !is UpdateState.Downloading) {
                Row(Modifier.padding(top = 4.dp)) {
                    TextButton(onClick = onLater) { Text(stringResource(R.string.update_later), color = uz.tulpor.vpn.ui.theme.TulporColors.Text2) }
                }
            }
        }
    }
    Spacer(Modifier.width(0.dp))
}
