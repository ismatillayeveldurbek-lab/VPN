package uz.tulpor.vpn.ui.premium

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.AddPhotoAlternate
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uz.tulpor.vpn.R
import uz.tulpor.vpn.data.AccountException
import uz.tulpor.vpn.data.PaymentInfo
import uz.tulpor.vpn.data.Plan
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.theme.TulporColors
import java.io.ByteArrayOutputStream

private class Receipt(val jpeg: ByteArray, val preview: ImageBitmap)

/** Card transfer instructions and receipt upload for [plan]. */
@Composable
fun PaymentScreen(
    plan: Plan,
    info: PaymentInfo,
    onSubmit: suspend (planId: String, jpeg: ByteArray) -> Unit,
    onDone: () -> Unit,
    onBack: () -> Unit,
    promo: uz.tulpor.vpn.data.PromoCheck? = null,
) {
    val amount = promo?.let { discounted(plan.price, it.percent) } ?: plan.price
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    @Suppress("DEPRECATION") val clipboard = LocalClipboardManager.current
    var receipt by remember { mutableStateOf<Receipt?>(null) }
    var busy by remember { mutableStateOf(false) }
    var sent by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var copied by remember { mutableStateOf(false) }

    val errors = mapOf(
        "too_many_pending" to stringResource(R.string.pay_err_pending),
        "receipt_too_large" to stringResource(R.string.pay_err_large),
        "not_an_image" to stringResource(R.string.pay_err_image),
        "payments_disabled" to stringResource(R.string.premium_note),
        "invalid_promo" to stringResource(R.string.promo_err_invalid),
        "promo_expired" to stringResource(R.string.promo_err_expired),
        "promo_used_up" to stringResource(R.string.promo_err_used_up),
        "promo_already_used" to stringResource(R.string.promo_err_already),
    )
    val generic = stringResource(R.string.login_err_network)
    val badImage = stringResource(R.string.pay_err_image)

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch {
            error = null
            receipt = withContext(Dispatchers.IO) { runCatching { loadReceipt(ctx, uri) }.getOrNull() }
            if (receipt == null) error = badImage
        }
    }

    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
        Row(Modifier.padding(start = 8.dp, end = 20.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Rounded.ArrowBack, null) }
            Text(stringResource(R.string.pay_title), style = MaterialTheme.typography.titleLarge, maxLines = 1)
        }

        AnimatedContent(
            sent,
            transitionSpec = { (fadeIn() + scaleIn(spring(dampingRatio = 0.6f, stiffness = Spring.StiffnessLow), 0.9f)) togetherWith fadeOut() },
            label = "sent",
        ) { done ->
            if (done) {
                Column(
                    Modifier.fillMaxSize().padding(24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(Icons.Rounded.CheckCircle, null, tint = TulporColors.Green, modifier = Modifier.size(84.dp))
                    Spacer(Modifier.height(16.dp))
                    Text(stringResource(R.string.pay_sent_title), style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(8.dp))
                    Text(stringResource(R.string.pay_sent_text), color = TulporColors.Text2, fontSize = 14.sp, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(28.dp))
                    GoldButton(stringResource(R.string.done), onClick = onDone)
                }
            } else {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
                    // Amount
                    Column(
                        Modifier.appear(0).fillMaxWidth().glass(RoundedCornerShape(20.dp), selected = true).padding(18.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(planTitle(plan.days), color = TulporColors.Text2, fontSize = 14.sp)
                        Text(
                            "${formatMoney(amount)} ${info.currency}",
                            fontWeight = FontWeight.Bold, fontSize = 30.sp, color = TulporColors.GoldLight,
                        )
                        if (promo != null) {
                            Text(
                                listOfNotNull(
                                    promo.code,
                                    if (amount != plan.price) "${formatMoney(plan.price)} → ${formatMoney(amount)}" else null,
                                    if (promo.bonusDays > 0) stringResource(R.string.promo_bonus_days, promo.bonusDays) else null,
                                ).joinToString(" · "),
                                color = TulporColors.Green, fontSize = 13.sp,
                            )
                        }
                    }
                    Spacer(Modifier.height(16.dp))

                    // Step 1: transfer
                    Step(1, stringResource(R.string.pay_step1), Modifier.appear(1))
                    Column(Modifier.appear(2).fillMaxWidth().glass(RoundedCornerShape(18.dp)).padding(16.dp)) {
                        Text(stringResource(R.string.pay_card), color = TulporColors.Text3, fontSize = 12.sp)
                        // Card number always on one line; shrinks to fit narrow screens.
                        androidx.compose.foundation.text.BasicText(
                            info.card,
                            maxLines = 1, softWrap = false,
                            color = { TulporColors.Text1 },
                            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(14.sp, 24.sp, 0.5.sp),
                            style = androidx.compose.ui.text.TextStyle(fontFamily = FontFamily.Monospace, fontWeight = FontWeight.Bold),
                            modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                if (info.holder.isNotBlank()) stringResource(R.string.pay_holder, info.holder) else "",
                                color = TulporColors.Text2, fontSize = 13.sp, maxLines = 2, modifier = Modifier.weight(1f),
                            )
                            Row(
                                Modifier.bouncyClickable(CircleShape) {
                                    clipboard.setText(AnnotatedString(info.card.filter(Char::isDigit)))
                                    copied = true
                                }.glass(CircleShape).padding(horizontal = 12.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    if (copied) Icons.Rounded.CheckCircle else Icons.Rounded.ContentCopy, null,
                                    tint = TulporColors.Gold, modifier = Modifier.size(16.dp),
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(if (copied) R.string.copied else R.string.copy), fontSize = 13.sp)
                            }
                        }
                    }
                    Spacer(Modifier.height(18.dp))

                    // Step 2: receipt
                    Step(2, stringResource(R.string.pay_step2), Modifier.appear(3))
                    Box(
                        Modifier.appear(4).fillMaxWidth().heightIn(min = 150.dp)
                            .bouncyClickable(RoundedCornerShape(18.dp), pressedScale = 0.98f) {
                                pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                            }
                            .glass(RoundedCornerShape(18.dp)),
                        contentAlignment = Alignment.Center,
                    ) {
                        val r = receipt
                        if (r == null) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(20.dp)) {
                                Icon(Icons.Rounded.AddPhotoAlternate, null, tint = TulporColors.Gold, modifier = Modifier.size(40.dp))
                                Spacer(Modifier.height(8.dp))
                                Text(stringResource(R.string.pay_pick), color = TulporColors.Text1, fontWeight = FontWeight.Medium)
                                Text(stringResource(R.string.pay_pick_hint), color = TulporColors.Text3, fontSize = 12.sp, textAlign = TextAlign.Center)
                            }
                        } else {
                            Image(
                                r.preview, null, contentScale = ContentScale.Fit,
                                modifier = Modifier.fillMaxWidth().heightIn(max = 320.dp).padding(8.dp).clip(RoundedCornerShape(12.dp)),
                            )
                        }
                    }
                    if (receipt != null) {
                        TextButton(onClick = { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                            Text(stringResource(R.string.pay_change), color = TulporColors.Gold)
                        }
                    }
                    error?.let {
                        Spacer(Modifier.height(8.dp))
                        Text(it, color = TulporColors.Red, fontSize = 13.sp)
                    }
                    Spacer(Modifier.height(18.dp))
                    if (busy) {
                        Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator(color = TulporColors.Gold)
                        }
                    } else {
                        GoldButton(stringResource(R.string.pay_send), enabled = receipt != null) {
                            val r = receipt ?: return@GoldButton
                            scope.launch {
                                busy = true; error = null
                                runCatching { onSubmit(plan.id, r.jpeg) }
                                    .onSuccess { sent = true }
                                    .onFailure { e -> error = (e as? AccountException)?.code?.let { errors[it] } ?: generic }
                                busy = false
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun Step(n: Int, text: String, modifier: Modifier) {
    Row(modifier.padding(bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(26.dp).clip(CircleShape).background(TulporColors.Gold)
                .border(1.dp, androidx.compose.ui.graphics.Color.White.copy(alpha = .4f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Text("$n", color = TulporColors.OnGold, fontWeight = FontWeight.Bold, fontSize = 13.sp) }
        Spacer(Modifier.width(10.dp))
        Text(text, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
    }
}

/** Decodes the picked image, scales it to at most 1600 px and re-encodes as JPEG. */
private fun loadReceipt(ctx: Context, uri: Uri): Receipt {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= 1600) sample *= 2
    val decoded = ctx.contentResolver.openInputStream(uri)!!.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
    } ?: error("not an image")
    val scale = 1600f / maxOf(decoded.width, decoded.height)
    val bmp = if (scale < 1f) {
        Bitmap.createScaledBitmap(decoded, (decoded.width * scale).toInt(), (decoded.height * scale).toInt(), true)
    } else decoded
    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.JPEG, 85, out)
    return Receipt(out.toByteArray(), bmp.asImageBitmap())
}
