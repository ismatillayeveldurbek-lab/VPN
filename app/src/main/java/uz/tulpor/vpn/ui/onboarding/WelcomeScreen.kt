package uz.tulpor.vpn.ui.onboarding

import androidx.compose.animation.core.FastOutSlowInEasing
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import uz.tulpor.vpn.R
import uz.tulpor.vpn.ui.components.appear
import uz.tulpor.vpn.ui.components.loop
import uz.tulpor.vpn.ui.components.rememberMotionTransition
import uz.tulpor.vpn.ui.settings.LoginFlow
import uz.tulpor.vpn.ui.theme.TulporColors

/** First screen for a new user: a short welcome and email sign-in. The app opens after it. */
@Composable
fun WelcomeScreen(
    onRequestCode: suspend (String) -> Unit,
    onVerify: suspend (String, String) -> Unit,
) {
    val inf = rememberMotionTransition("welcome")
    val float by inf.loop(-5f, 5f, infiniteRepeatable(tween(2600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "f", rest = 0f)
    val glow by inf.loop(0.35f, 0.65f, infiniteRepeatable(tween(2200, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "g")

    Column(
        Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
            .verticalScroll(rememberScrollState()).padding(horizontal = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(28.dp))
        Box(Modifier.appear(0), contentAlignment = Alignment.Center) {
            Box(
                Modifier.size(130.dp).graphicsLayer { alpha = glow }
                    .background(Brush.radialGradient(listOf(TulporColors.Amber.copy(alpha = .55f), Color.Transparent)), CircleShape)
            )
            Image(
                painterResource(R.drawable.splash_icon), null,
                Modifier.size(120.dp).graphicsLayer { translationY = float.dp.toPx() },
            )
        }
        Text(
            buildAnnotatedString {
                append("Tulpor ")
                withStyle(SpanStyle(color = TulporColors.Gold)) { append("VPN") }
            },
            style = MaterialTheme.typography.headlineMedium, maxLines = 1, modifier = Modifier.appear(1),
        )
        Text(
            stringResource(R.string.welcome_subtitle), color = TulporColors.Text2, fontSize = 14.sp,
            textAlign = TextAlign.Center, modifier = Modifier.appear(2).padding(top = 6.dp),
        )
        Spacer(Modifier.height(18.dp))
        Column(Modifier.fillMaxWidth().appear(3).padding(horizontal = 6.dp)) {
            Feature(Icons.Rounded.Public, stringResource(R.string.welcome_f1))
            Feature(Icons.Rounded.Bolt, stringResource(R.string.welcome_f2))
            Feature(Icons.Rounded.Lock, stringResource(R.string.welcome_f3))
        }
        Spacer(Modifier.height(18.dp))
        Box(Modifier.appear(4)) { LoginFlow(onRequestCode, onVerify) }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun Feature(icon: ImageVector, text: String) {
    Row(Modifier.padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = TulporColors.Gold, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(10.dp))
        Text(text, fontSize = 14.sp, color = TulporColors.Text1)
    }
}
