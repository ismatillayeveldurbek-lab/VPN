package uz.tulpor.vpn.ui.premium

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.HourglassTop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import kotlinx.coroutines.launch
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.Payment
import uz.tulpor.vpn.data.PaymentInfo
import uz.tulpor.vpn.data.Plan
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.components.loop
import uz.tulpor.vpn.ui.components.rememberMotionTransition
import uz.tulpor.vpn.ui.components.shimmerBrush
import uz.tulpor.vpn.ui.theme.TulporColors

/** "1 oy", "3 oy", "12 oy" or "N kun". */
@Composable
fun planTitle(days: Int): String = when {
    days % 30 == 0 && days < 360 -> stringResource(R.string.plan_months, days / 30)
    days == 365 || days == 360 -> stringResource(R.string.plan_months, 12)
    else -> stringResource(R.string.plan_days, days)
}

fun formatMoney(n: Int): String = "%,d".format(n).replace(',', ' ')

/** Price after a promo discount (same rounding as the server). */
fun discounted(price: Int, percent: Int): Int = price - price * percent / 100

@Composable
fun PremiumScreen(
    info: PaymentInfo?,
    loadFailed: Boolean,
    signedIn: Boolean,
    lastPayment: Payment?,
    onContinue: (Plan) -> Unit,
    onSignIn: () -> Unit,
    onRetry: () -> Unit,
    onClose: () -> Unit,
    promo: uz.tulpor.vpn.data.PromoCheck? = null,
    onApplyPromo: suspend (String) -> Unit = {},
    onClearPromo: () -> Unit = {},
    onSupport: (() -> Unit)? = null,
) {
    val plans = info?.plans.orEmpty()
    var selected by rememberSaveable { mutableStateOf<String?>(null) }
    val chosen = plans.firstOrNull { it.id == selected } ?: plans.maxByOrNull { it.days }

    val inf = rememberMotionTransition("premium")
    val float by inf.loop(-6f, 6f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "f", rest = 0f)
    val tilt by inf.loop(-2.5f, 2.5f, infiniteRepeatable(tween(3400, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "t", rest = 0f)
    val glow by inf.loop(0.35f, 0.7f, infiniteRepeatable(tween(2000, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "g")
    val shimmer by inf.loop(0f, 1f, infiniteRepeatable(tween(2400, delayMillis = 900, easing = LinearEasing)), label = "s")

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(horizontal = 22.dp)) {
        IconButton(onClick = onClose, modifier = Modifier.offset(x = (-10).dp)) {
            Icon(Icons.Rounded.Close, null, tint = TulporColors.Text2)
        }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Box(Modifier.fillMaxWidth().appear(0), contentAlignment = Alignment.Center) {
                Box(
                    Modifier.size(140.dp).graphicsLayer { alpha = glow }
                        .background(Brush.radialGradient(listOf(TulporColors.Amber.copy(alpha = .55f), Color.Transparent)), CircleShape)
                )
                Image(
                    painterResource(R.drawable.splash_icon), null,
                    Modifier.size(150.dp).graphicsLayer { translationY = float.dp.toPx(); rotationZ = tilt },
                )
            }
            Text(
                buildAnnotatedString {
                    append(stringResource(R.string.premium_title) + " ")
                    withStyle(SpanStyle(color = TulporColors.Gold)) { append(stringResource(R.string.premium)) }
                },
                style = MaterialTheme.typography.headlineMedium, maxLines = 1,
                modifier = Modifier.align(Alignment.CenterHorizontally).appear(1),
            )
            Text(
                stringResource(R.string.premium_subtitle), color = TulporColors.Text2, fontSize = 14.sp, maxLines = 2,
                textAlign = TextAlign.Center, modifier = Modifier.align(Alignment.CenterHorizontally).appear(2).padding(top = 4.dp),
            )
            Spacer(Modifier.height(16.dp))
            listOf(
                stringResource(R.string.premium_f2), stringResource(R.string.premium_f3),
                stringResource(R.string.premium_devices, info?.deviceLimit ?: 3),
            ).forEachIndexed { i, text ->
                Row(Modifier.appear(3 + i).padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Rounded.Check, null, tint = TulporColors.Gold, modifier = Modifier.size(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(text, fontSize = 15.sp)
                }
            }
            Spacer(Modifier.height(14.dp))

            if (lastPayment != null && lastPayment.pending) {
                Row(
                    Modifier.appear(6).fillMaxWidth().glass(RoundedCornerShape(16.dp), selected = true).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Rounded.HourglassTop, null, tint = TulporColors.Gold)
                    Spacer(Modifier.width(10.dp))
                    Text(stringResource(R.string.pay_pending_banner), color = TulporColors.Text1, fontSize = 14.sp)
                }
                Spacer(Modifier.height(12.dp))
            }

            when {
                info == null && !loadFailed -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(color = TulporColors.Gold)
                }
                info == null || plans.isEmpty() || !info.enabled -> Column(
                    Modifier.fillMaxWidth().glass(RoundedCornerShape(16.dp)).padding(16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        stringResource(if (info == null) R.string.pay_load_failed else R.string.premium_note),
                        color = TulporColors.Text2, fontSize = 14.sp, textAlign = TextAlign.Center,
                    )
                    if (info == null) {
                        Spacer(Modifier.height(8.dp))
                        androidx.compose.material3.TextButton(onClick = onRetry) {
                            Text(stringResource(R.string.refresh), color = TulporColors.Gold)
                        }
                    }
                }
                else -> {
                    val perDayBase = plans.minByOrNull { it.days }!!.let { it.price.toDouble() / it.days }
                    plans.sortedBy { it.days }.forEachIndexed { i, plan ->
                        // 365 days counts as 12 months, so 180 000 shows as 15 000 / month.
                        val months = maxOf(1, Math.round(plan.days / 30.0).toInt())
                        val price = promo?.let { discounted(plan.price, it.percent) } ?: plan.price
                        val perMonth = price / months
                        val saving = ((1 - (plan.price.toDouble() / plan.days) / perDayBase) * 100).toInt()
                        Box(Modifier.appear(6 + i)) {
                            PlanRow(
                                title = planTitle(plan.days),
                                sub = stringResource(R.string.pay_total, formatMoney(price), info.currency) +
                                    (if (price != plan.price) " (${formatMoney(plan.price)})" else ""),
                                price = formatMoney(perMonth),
                                unit = stringResource(R.string.per_month_unit, info.currency),
                                selected = plan.id == chosen?.id,
                                badge = if (saving >= 5) "−$saving%" else null,
                            ) { selected = plan.id }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    if (signedIn) PromoBox(promo, onApplyPromo, onClearPromo)
                }
            }
        }
        val ready = info?.enabled == true && chosen != null
        Box(
            Modifier.clip(RoundedCornerShape(16.dp)).drawWithContent {
                drawContent()
                if (ready) drawRect(shimmerBrush(shimmer, size.width))
            }
        ) {
            GoldButton(
                stringResource(if (signedIn) R.string.pay_continue else R.string.pay_sign_in_first),
                enabled = ready,
            ) { if (signedIn) chosen?.let(onContinue) else onSignIn() }
        }
        Text(
            stringResource(R.string.pay_manual_note), color = TulporColors.Text3, fontSize = 11.sp, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(top = 12.dp, bottom = if (onSupport == null) 12.dp else 0.dp),
        )
        if (onSupport != null) {
            androidx.compose.material3.TextButton(onClick = onSupport, modifier = Modifier.align(Alignment.CenterHorizontally)) {
                Text(stringResource(R.string.support_question), color = TulporColors.Gold, fontSize = 13.sp)
            }
        }
    }
}

/** "Have a promo code?" — collapsed link, then a field; an applied code shows as a chip. */
@Composable
private fun PromoBox(
    promo: uz.tulpor.vpn.data.PromoCheck?,
    onApply: suspend (String) -> Unit,
    onClear: () -> Unit,
) {
    val scope = androidx.compose.runtime.rememberCoroutineScope()
    var open by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by androidx.compose.runtime.remember { mutableStateOf(false) }
    var error by androidx.compose.runtime.remember { mutableStateOf<String?>(null) }
    val errors = mapOf(
        "invalid_promo" to stringResource(R.string.promo_err_invalid),
        "promo_expired" to stringResource(R.string.promo_err_expired),
        "promo_used_up" to stringResource(R.string.promo_err_used_up),
        "promo_already_used" to stringResource(R.string.promo_err_already),
    )
    val generic = stringResource(R.string.login_err_network)
    when {
        promo != null -> Row(
            Modifier.fillMaxWidth().glass(RoundedCornerShape(14.dp), selected = true).padding(start = 14.dp, top = 4.dp, bottom = 4.dp, end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(Icons.Rounded.Check, null, tint = TulporColors.Green, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                listOfNotNull(
                    promo.code,
                    if (promo.percent > 0) "−${promo.percent}%" else null,
                    if (promo.bonusDays > 0) stringResource(R.string.promo_bonus_days, promo.bonusDays) else null,
                ).joinToString(" · "),
                fontWeight = FontWeight.SemiBold, fontSize = 14.sp, modifier = Modifier.weight(1f),
            )
            IconButton(onClick = onClear) { Icon(Icons.Rounded.Close, null, tint = TulporColors.Text2) }
        }
        !open -> androidx.compose.material3.TextButton(onClick = { open = true }) {
            Text(stringResource(R.string.promo_have), color = TulporColors.Gold, fontSize = 14.sp)
        }
        else -> Column {
            Row(verticalAlignment = Alignment.CenterVertically) {
                androidx.compose.material3.OutlinedTextField(
                    code, { code = it.uppercase().filter { c -> c.isLetterOrDigit() || c == '_' || c == '-' }.take(20); error = null },
                    singleLine = true, label = { Text(stringResource(R.string.promo_code)) },
                    modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp),
                    colors = androidx.compose.material3.OutlinedTextFieldDefaults.colors(
                        focusedBorderColor = TulporColors.Gold, unfocusedBorderColor = Color.White.copy(alpha = .18f),
                        cursorColor = TulporColors.Gold, focusedLabelColor = TulporColors.Gold,
                    ),
                )
                Spacer(Modifier.width(8.dp))
                if (busy) {
                    CircularProgressIndicator(color = TulporColors.Gold, modifier = Modifier.size(28.dp))
                } else {
                    androidx.compose.material3.TextButton(enabled = code.length >= 3, onClick = {
                        scope.launch {
                            busy = true; error = null
                            runCatching { onApply(code) }
                                .onSuccess { open = false; code = "" }
                                .onFailure { e -> error = (e as? uz.tulpor.vpn.data.AccountException)?.code?.let { errors[it] } ?: generic }
                            busy = false
                        }
                    }) { Text(stringResource(R.string.promo_apply), color = TulporColors.Gold) }
                }
            }
            error?.let { Text(it, color = TulporColors.Red, fontSize = 13.sp, modifier = Modifier.padding(top = 4.dp)) }
        }
    }
}

@Composable
private fun PlanRow(
    title: String,
    sub: String,
    price: String,
    unit: String,
    selected: Boolean,
    badge: String?,
    onClick: () -> Unit,
) {
    Box {
        Row(
            Modifier.fillMaxWidth().bouncyClickable(RoundedCornerShape(16.dp), onClick = onClick)
                .glass(RoundedCornerShape(16.dp), selected = selected).padding(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioButton(selected, onClick = null, colors = RadioButtonDefaults.colors(selectedColor = TulporColors.Gold))
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(title, fontWeight = FontWeight.Bold, fontSize = 16.sp, maxLines = 1)
                Text(sub, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(price, fontWeight = FontWeight.Bold, fontSize = 17.sp, maxLines = 1)
                Text(unit, color = TulporColors.Text3, fontSize = 12.sp, maxLines = 1)
            }
        }
        if (badge != null) {
            Text(
                badge, color = Color(0xFF03250F), fontWeight = FontWeight.Bold, fontSize = 11.sp,
                modifier = Modifier.align(Alignment.TopEnd).offset(x = (-14).dp, y = (-9).dp)
                    .shadow(4.dp, CircleShape).clip(CircleShape).background(TulporColors.Green)
                    .padding(horizontal = 9.dp, vertical = 3.dp),
            )
        }
    }
}
