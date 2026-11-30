package uz.tulpor.vpn.ui.settings

import android.content.Intent
import android.provider.Settings
import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.AdminPanelSettings
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.CardGiftcard
import androidx.compose.material.icons.rounded.SupportAgent
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.os.LocaleListCompat
import uz.tulpor.vpn.BuildConfig
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.AppSettings
import uz.tulpor.vpn.data.SplitMode
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.theme.TulporColors
import uz.tulpor.tulpor.Tulpor

@Composable
fun SettingsScreen(
    settings: AppSettings,
    onAutoConnect: (Boolean) -> Unit,
    onOpenApps: () -> Unit,
    onCheckUpdate: () -> Unit = {},
    onOpenLog: () -> Unit = {},
    accountEnabled: Boolean = false,
    account: uz.tulpor.vpn.data.Account? = null,
    onOpenAccount: () -> Unit = {},
    onOpenAdmin: () -> Unit = {},
    onOpenInvite: (() -> Unit)? = null,
    referralDays: Int = 0,
    onSupport: (() -> Unit)? = null,
) {
    val ctx = LocalContext.current
    var killDialog by remember { mutableStateOf(false) }
    var langDialog by remember { mutableStateOf(false) }

    var n = 0
    LazyColumn(
        Modifier.fillMaxSize().statusBarsPadding(),
        contentPadding = PaddingValues(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 110.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item { Text(stringResource(R.string.settings_title), style = MaterialTheme.typography.titleLarge, maxLines = 1, modifier = Modifier.padding(bottom = 6.dp)) }
        if (accountEnabled) {
            item { Section(R.string.section_account, n++) }
            item {
                SettingRow(
                    n++, Icons.Rounded.AccountCircle,
                    account?.email ?: stringResource(R.string.account_sign_in),
                    when {
                        account == null -> stringResource(R.string.account_sign_in_sub)
                        account.active -> stringResource(R.string.account_active)
                        else -> stringResource(R.string.account_expired)
                    },
                    onClick = onOpenAccount,
                ) { Chevron() }
            }
            if (account != null && onOpenInvite != null) item {
                SettingRow(n++, Icons.Rounded.CardGiftcard, stringResource(R.string.invite_title),
                    if (referralDays > 0) stringResource(R.string.invite_row_sub, referralDays) else stringResource(R.string.invite_row_sub_plain),
                    onClick = onOpenInvite) { Chevron() }
            }
            if (onSupport != null) item {
                SettingRow(n++, Icons.Rounded.SupportAgent, stringResource(R.string.support_title), stringResource(R.string.support_sub),
                    onClick = onSupport) { Chevron() }
            }
            if (account?.admin == true) item {
                SettingRow(n++, Icons.Rounded.AdminPanelSettings, stringResource(R.string.admin_title),
                    stringResource(R.string.admin_row_sub), onClick = onOpenAdmin) { Chevron() }
            }
        }
        item { Section(R.string.section_connection, n++) }
        item {
            SettingRow(n++, Icons.Rounded.Shield, stringResource(R.string.kill_switch), stringResource(R.string.kill_switch_sub),
                onClick = { killDialog = true }) { Chevron() }
        }
        item {
            SettingRow(n++, Icons.Rounded.Bolt, stringResource(R.string.auto_connect), stringResource(R.string.auto_connect_sub),
                onClick = { onAutoConnect(!settings.autoConnect) }) { GoldSwitch(settings.autoConnect, onAutoConnect) }
        }
        item {
            val value = when (settings.splitMode) {
                SplitMode.ALL -> stringResource(R.string.split_all)
                else -> stringResource(R.string.split_n_apps, settings.splitApps.size)
            }
            SettingRow(n++, Icons.Rounded.Apps, stringResource(R.string.split_tunneling), stringResource(R.string.split_tunneling_sub),
                onClick = onOpenApps) { Value(value) }
        }
        item { Section(R.string.section_app, n++) }
        item {
            val tag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
            val current = when {
                tag.startsWith("ru") -> "Русский"
                tag.startsWith("en") -> "English"
                tag.startsWith("uz") -> "O'zbekcha"
                else -> stringResource(R.string.language_system)
            }
            SettingRow(n++, Icons.Rounded.Language, stringResource(R.string.language), null, onClick = { langDialog = true }) { Value(current) }
        }
        item {
            SettingRow(n++, Icons.Rounded.Sync, stringResource(R.string.update_check), stringResource(R.string.update_check_sub),
                onClick = onCheckUpdate) { Chevron() }
        }
        item {
            // Hidden: tapping "About" 5 times opens the connection log (for troubleshooting).
            var taps by remember { mutableStateOf(0) }
            SettingRow(n++, Icons.Rounded.Info, stringResource(R.string.about),
                stringResource(R.string.version, BuildConfig.VERSION_NAME, remember { runCatching { Tulpor.version() }.getOrDefault("?") }),
                onClick = { if (++taps >= 5) { taps = 0; onOpenLog() } }) {}
        }
    }

    if (killDialog) {
        AlertDialog(
            onDismissRequest = { killDialog = false },
            title = { Text(stringResource(R.string.kill_switch)) },
            text = { Text(stringResource(R.string.kill_switch_dialog)) },
            confirmButton = {
                TextButton(onClick = {
                    killDialog = false
                    runCatching { ctx.startActivity(Intent(Settings.ACTION_VPN_SETTINGS)) }
                }) { Text(stringResource(R.string.open_settings), color = TulporColors.Gold) }
            },
            dismissButton = { TextButton(onClick = { killDialog = false }) { Text(stringResource(R.string.cancel)) } },
            containerColor = Color(0xFF1D1750),
        )
    }
    if (langDialog) {
        val options = listOf("" to stringResource(R.string.language_system), "uz" to "O'zbekcha", "ru" to "Русский", "en" to "English")
        val tag = AppCompatDelegate.getApplicationLocales().toLanguageTags()
        AlertDialog(
            onDismissRequest = { langDialog = false },
            title = { Text(stringResource(R.string.language)) },
            text = {
                Column {
                    options.forEach { (code, label) ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable {
                                langDialog = false
                                AppCompatDelegate.setApplicationLocales(
                                    if (code.isEmpty()) LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(code)
                                )
                            }.padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            RadioButton(
                                selected = if (code.isEmpty()) tag.isEmpty() else tag.startsWith(code), onClick = null,
                                colors = RadioButtonDefaults.colors(selectedColor = TulporColors.Gold),
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(label)
                        }
                    }
                }
            },
            confirmButton = {},
            containerColor = Color(0xFF1D1750),
        )
    }
}

@Composable
private fun Section(res: Int, index: Int) {
    Text(
        stringResource(res).uppercase(), style = MaterialTheme.typography.labelMedium, maxLines = 1,
        color = TulporColors.Text3, modifier = Modifier.appear(index).padding(start = 4.dp, top = 10.dp, bottom = 2.dp),
    )
}

@Composable
private fun SettingRow(
    index: Int,
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: (() -> Unit)?,
    trailing: @Composable () -> Unit,
) {
    Row(
        Modifier
            .appear(index)
            .fillMaxWidth()
            .then(if (onClick != null) Modifier.bouncyClickable(RoundedCornerShape(16.dp), pressedScale = 0.98f, onClick = onClick) else Modifier)
            .glass(RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(RoundedCornerShape(11.dp))
                .background(Color.White.copy(alpha = .10f))
                .border(1.dp, Color.White.copy(alpha = .12f), RoundedCornerShape(11.dp)),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, null, tint = TulporColors.Gold, modifier = Modifier.size(19.dp)) }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrBlank()) {
                Text(subtitle, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
        }
        Spacer(Modifier.width(8.dp))
        trailing()
    }
}

@Composable
private fun Chevron() = Icon(Icons.Rounded.ChevronRight, null, tint = TulporColors.Text3)

@Composable
private fun Value(text: String) = Text(
    text, color = TulporColors.Text2, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.widthIn(max = 130.dp),
)

@Composable
private fun GoldSwitch(checked: Boolean, onChange: (Boolean) -> Unit) = Switch(
    checked = checked, onCheckedChange = onChange,
    colors = SwitchDefaults.colors(
        checkedTrackColor = TulporColors.Amber, checkedThumbColor = Color.White,
        uncheckedTrackColor = Color.White.copy(alpha = .15f), uncheckedThumbColor = Color.White,
        uncheckedBorderColor = Color.Transparent,
    ),
)
