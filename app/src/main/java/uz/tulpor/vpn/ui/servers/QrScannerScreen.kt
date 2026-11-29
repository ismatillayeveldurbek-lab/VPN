package uz.tulpor.vpn.ui.servers

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Image
import androidx.compose.material.icons.rounded.NoPhotography
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import uz.tulpor.vpn.R
import uz.tulpor.vpn.ui.components.loop
import uz.tulpor.vpn.ui.components.rememberMotionTransition
import uz.tulpor.vpn.ui.components.GoldButton
import uz.tulpor.vpn.ui.components.bouncyClickable
import uz.tulpor.vpn.ui.components.glass
import uz.tulpor.vpn.ui.theme.TulporColors

/** True for QR contents we can import: vless:// links or a subscription URL. */
fun isImportable(text: String): Boolean =
    text.contains("vless://", ignoreCase = true) ||
        text.startsWith("https://", ignoreCase = true) || text.startsWith("http://", ignoreCase = true)

/**
 * Full-screen camera that reads a server QR code (as printed by server/install.sh)
 * and returns its text once. A QR saved as an image can be picked from the gallery.
 */
@Composable
fun QrScannerScreen(onResult: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val haptics = LocalHapticFeedback.current
    var hasPermission by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    var message by remember { mutableStateOf<String?>(null) }
    val notServer = stringResource(R.string.qr_not_server)
    val notFound = stringResource(R.string.qr_not_found)
    val delivered = remember { AtomicBoolean(false) }
    val currentOnResult by rememberUpdatedState(onResult)

    fun deliver(text: String) {
        if (!isImportable(text)) {
            message = notServer; return
        }
        if (delivered.compareAndSet(false, true)) {
            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnResult(text)
        }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { hasPermission = it }
    LaunchedEffect(Unit) { if (!hasPermission) permission.launch(Manifest.permission.CAMERA) }

    val scanner = remember {
        BarcodeScanning.getClient(BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE).build())
    }
    DisposableEffect(Unit) { onDispose { scanner.close() } }

    val pickImage = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) {
            runCatching { InputImage.fromFilePath(ctx, uri) }.onSuccess { image ->
                scanner.process(image)
                    .addOnSuccessListener { codes ->
                        val text = codes.firstNotNullOfOrNull { it.rawValue }
                        if (text == null) message = notFound else deliver(text)
                    }
                    .addOnFailureListener { message = notFound }
            }.onFailure { message = notFound }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasPermission) {
            CameraPreview(scanner, onCode = ::deliver)
            ScanOverlay()
        } else {
            Column(
                Modifier.fillMaxSize().padding(32.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Icon(Icons.Rounded.NoPhotography, null, tint = TulporColors.Text2, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(12.dp))
                Text(stringResource(R.string.qr_camera_denied), color = TulporColors.Text1, textAlign = TextAlign.Center)
                Spacer(Modifier.height(20.dp))
                GoldButton(stringResource(R.string.qr_allow_camera)) { permission.launch(Manifest.permission.CAMERA) }
            }
        }

        // Top bar
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onClose, modifier = Modifier.glass(CircleShape)) {
                Icon(Icons.Rounded.Close, stringResource(R.string.cancel), tint = Color.White)
            }
            Spacer(Modifier.width(12.dp))
            Text(stringResource(R.string.qr_title), color = Color.White, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }

        // Bottom: hint + pick from gallery
        Column(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                message ?: stringResource(R.string.qr_hint),
                color = if (message != null) TulporColors.GoldLight else Color.White.copy(alpha = .85f),
                fontSize = 14.sp, textAlign = TextAlign.Center,
                modifier = Modifier.glass(RoundedCornerShape(14.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
            )
            Spacer(Modifier.height(14.dp))
            Row(
                Modifier
                    .bouncyClickable(CircleShape) {
                        message = null
                        pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
                    }
                    .glass(CircleShape)
                    .padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Image, null, tint = TulporColors.Gold, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(8.dp))
                Text(stringResource(R.string.qr_from_image), color = Color.White, fontWeight = FontWeight.Medium)
            }
        }
    }
}

@Composable
private fun CameraPreview(scanner: com.google.mlkit.vision.barcode.BarcodeScanner, onCode: (String) -> Unit) {
    val ctx = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val currentOnCode by rememberUpdatedState(onCode)
    val executor = remember { Executors.newSingleThreadExecutor() }
    DisposableEffect(Unit) { onDispose { executor.shutdown() } }

    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            val view = PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
            val providerFuture = ProcessCameraProvider.getInstance(context)
            providerFuture.addListener({
                val provider = providerFuture.get()
                val preview = Preview.Builder().build().also { it.surfaceProvider = view.surfaceProvider }
                val analysis = ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build()
                analysis.setAnalyzer(executor) { proxy ->
                    val media = proxy.image
                    if (media == null) {
                        proxy.close(); return@setAnalyzer
                    }
                    val image = InputImage.fromMediaImage(media, proxy.imageInfo.rotationDegrees)
                    scanner.process(image)
                        .addOnSuccessListener { codes ->
                            codes.firstNotNullOfOrNull { it.rawValue }?.let { text ->
                                ContextCompat.getMainExecutor(ctx).execute { currentOnCode(text) }
                            }
                        }
                        .addOnCompleteListener { proxy.close() }
                }
                runCatching {
                    provider.unbindAll()
                    provider.bindToLifecycle(lifecycleOwner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis)
                }
            }, ContextCompat.getMainExecutor(context))
            view
        },
    )
}

/** Darkens everything except a rounded window, with gold corners and a moving scan line. */
@Composable
private fun ScanOverlay() {
    val inf = rememberMotionTransition("scan")
    val line by inf.loop(
        0.08f, 0.92f, infiniteRepeatable(tween(1800, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "line",
    )
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                .drawWithContent {
                    val side = size.minDimension * 0.68f
                    val topLeft = Offset((size.width - side) / 2, (size.height - side) / 2 - size.height * 0.04f)
                    val r = CornerRadius(28.dp.toPx())
                    drawRect(Color.Black.copy(alpha = .55f))
                    drawRoundRect(Color.Transparent, topLeft, Size(side, side), r, blendMode = BlendMode.Clear)
                    // gold corner brackets
                    val len = side * 0.16f
                    val w = 5.dp.toPx()
                    val gold = TulporColors.Gold
                    listOf(
                        Triple(topLeft, Offset(len, 0f), Offset(0f, len)),
                        Triple(Offset(topLeft.x + side, topLeft.y), Offset(-len, 0f), Offset(0f, len)),
                        Triple(Offset(topLeft.x, topLeft.y + side), Offset(len, 0f), Offset(0f, -len)),
                        Triple(Offset(topLeft.x + side, topLeft.y + side), Offset(-len, 0f), Offset(0f, -len)),
                    ).forEach { (p, h, v) ->
                        drawLine(gold, p, p + h, w, StrokeCap.Round)
                        drawLine(gold, p, p + v, w, StrokeCap.Round)
                    }
                    // sweeping line
                    val y = topLeft.y + side * line
                    drawLine(
                        Brush.horizontalGradient(
                            listOf(Color.Transparent, gold, Color.Transparent), topLeft.x, topLeft.x + side,
                        ),
                        Offset(topLeft.x + 12.dp.toPx(), y), Offset(topLeft.x + side - 12.dp.toPx(), y), 3.dp.toPx(),
                    )
                    drawRoundRect(Color.White.copy(alpha = .25f), topLeft, Size(side, side), r, style = Stroke(1.dp.toPx()))
                }
        )
        // keeps a square aspect for accessibility tools; visual is drawn above
        Box(Modifier.fillMaxWidth(0.68f).aspectRatio(1f))
    }
}
