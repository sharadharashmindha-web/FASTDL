package com.personal.fastdl

import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.cos
import kotlin.math.sin

const val OWNER_NAME = "SHARADHA"
const val VOICE_GREETING_ENABLED = true

val BgDark = Color(0xFF040B14)
val SurfaceHud = Color(0xFF081624)
val BarBg = Color(0xFF0B2030)
val ArcCyan = Color(0xFF00E5FF)
val ArcDim = Color(0xFF007B9E)
val ArcSoft = Color(0xFFB8F6FF)
val MatrixGreen = Color(0xFF00FF66)
val StarkGold = Color(0xFFFFB300)
val AlertRed = Color(0xFFFF3B5C)

object UrlValidator {
    private val ALLOWED_HOSTS = setOf(
        "tiktok.com", "www.tiktok.com", "vm.tiktok.com", "vt.tiktok.com",
        "youtube.com", "www.youtube.com", "youtu.be", "m.youtube.com",
        "facebook.com", "www.facebook.com", "fb.watch", "m.facebook.com"
    )

    fun extractValidUrl(rawText: String?): String? {
        if (rawText.isNullOrBlank()) return null
        val trimmed = rawText.trim()
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return null
        if (uri.scheme != "https") return null
        val host = uri.host?.lowercase() ?: return null
        return if (host in ALLOWED_HOSTS) trimmed else null
    }
}

class MainActivity : ComponentActivity(), TextToSpeech.OnInitListener {
    private var tts: TextToSpeech? = null
    private var ttsSpoken = false

    private val detectedUrl = mutableStateOf("")
    private val hudHeader = mutableStateOf("SYSTEM READY")
    private val hudStatus = mutableStateOf("Copy a link to begin...")
    private val hudProgress = mutableStateOf(0f)
    private val hudError = mutableStateOf(false)
    private val isWorking = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (VOICE_GREETING_ENABLED) {
            tts = TextToSpeech(this, this)
        }

        setContent {
            var showSplash by remember { mutableStateOf(true) }

            LaunchedEffect(Unit) {
                delay(2400)
                showSplash = false
            }

            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = ArcCyan,
                    onPrimary = BgDark,
                    background = BgDark,
                    surface = SurfaceHud,
                    onBackground = ArcCyan,
                    onSurface = ArcSoft,
                    error = AlertRed
                )
            ) {
                Box(modifier = Modifier.fillMaxSize().background(BgDark)) {
                    if (showSplash) {
                        StarkSplashScreen(ownerName = OWNER_NAME)
                    } else {
                        FastDLHudScreen(
                            ownerName = OWNER_NAME,
                            initialUrl = detectedUrl.value,
                            header = hudHeader.value,
                            status = hudStatus.value,
                            progress = hudProgress.value,
                            isError = hudError.value,
                            isWorking = isWorking.value,
                            onPasteClick = { readClipboardUrl() },
                            onStatusUpdate = { h, s, p, err ->
                                hudHeader.value = h
                                hudStatus.value = s
                                hudProgress.value = p
                                hudError.value = err
                            },
                            onStartDownload = { url -> enqueueDownload(url) }
                        )
                    }
                }
            }
        }
    }

    override fun onInit(status: Int) {
        if (status == TextToSpeech.SUCCESS && !ttsSpoken) {
            ttsSpoken = true
            tts?.language = Locale.US
            tts?.setSpeechRate(0.95f)
            tts?.speak(
                "Welcome, $OWNER_NAME. Fast D L systems online.",
                TextToSpeech.QUEUE_FLUSH,
                null,
                "stark_welcome"
            )
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus && !isWorking.value) {
            val valid = readClipboardUrl()
            if (valid.isNotEmpty() && valid != detectedUrl.value) {
                detectedUrl.value = valid
                hudHeader.value = "TARGET ACQUIRED"
                hudStatus.value = "Ready for 1-click download..."
                hudProgress.value = 0f
                hudError.value = false
            }
        }
    }

    private fun readClipboardUrl(): String {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val text = cm.primaryClip?.getItemAt(0)?.text?.toString()
        return UrlValidator.extractValidUrl(text) ?: ""
    }

    private fun enqueueDownload(url: String) {
        if (isWorking.value) return
        isWorking.value = true
        hudHeader.value = "COPYING FILES"
        hudStatus.value = "Establishing uplink..."
        hudProgress.value = 2f
        hudError.value = false

        val request = OneTimeWorkRequestBuilder<DownloadWorker>()
            .setInputData(workDataOf(DownloadWorker.KEY_URL to url))
            .build()

        val wm = WorkManager.getInstance(applicationContext)
        wm.enqueue(request)

        wm.getWorkInfoByIdLiveData(request.id).observe(this) { info ->
            if (info == null) return@observe
            when (info.state) {
                WorkInfo.State.RUNNING -> {
                    val p = info.progress.getFloat(DownloadWorker.KEY_PROGRESS, hudProgress.value)
                    val s = info.progress.getString(DownloadWorker.KEY_STATUS) ?: "Process..."
                    hudHeader.value = "COPYING FILES"
                    hudStatus.value = s
                    hudProgress.value = p
                    hudError.value = false
                }
                WorkInfo.State.SUCCEEDED -> {
                    isWorking.value = false
                    hudHeader.value = "COMPLETE"
                    hudStatus.value = "Saved to Movies/FastDL"
                    hudProgress.value = 100f
                    hudError.value = false
                }
                WorkInfo.State.FAILED, WorkInfo.State.CANCELLED -> {
                    isWorking.value = false
                    hudHeader.value = "DOWNLOAD ERROR"
                    hudStatus.value = info.outputData.getString(DownloadWorker.KEY_ERROR) ?: "Failed"
                    hudProgress.value = 0f
                    hudError.value = true
                }
                else -> {}
            }
        }
    }

    override fun onDestroy() {
        tts?.stop()
        tts?.shutdown()
        super.onDestroy()
    }
}

@Composable
fun StarkSplashScreen(ownerName: String) {
    val infinite = rememberInfiniteTransition(label = "reactor")
    val angle by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 2800, easing = LinearEasing)
        ),
        label = "angle"
    )
    var bootProgress by remember { mutableStateOf(0f) }

    LaunchedEffect(Unit) {
        val steps = 40
        for (i in 1..steps) {
            bootProgress = i / steps.toFloat()
            delay(50)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .border(2.dp, ArcCyan)
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Canvas(modifier = Modifier.size(150.dp)) {
            val cx = size.width / 2f
            val cy = size.height / 2f

            rotate(angle, pivot = Offset(cx, cy)) {
                for (i in 0 until 360 step 45) {
                    drawArc(
                        color = ArcCyan,
                        startAngle = i.toFloat(),
                        sweepAngle = 28f,
                        useCenter = false,
                        topLeft = Offset(cx - 64.dp.toPx(), cy - 64.dp.toPx()),
                        size = Size(128.dp.toPx(), 128.dp.toPx()),
                        style = Stroke(width = 4.dp.toPx())
                    )
                }
            }

            rotate(-angle * 1.4f, pivot = Offset(cx, cy)) {
                for (i in 0 until 360 step 90) {
                    drawArc(
                        color = StarkGold,
                        startAngle = i.toFloat(),
                        sweepAngle = 52f,
                        useCenter = false,
                        topLeft = Offset(cx - 46.dp.toPx(), cy - 46.dp.toPx()),
                        size = Size(92.dp.toPx(), 92.dp.toPx()),
                        style = Stroke(width = 2.5.dp.toPx())
                    )
                }
            }

            drawCircle(color = SurfaceHud, radius = 30.dp.toPx(), center = Offset(cx, cy))
            drawCircle(color = ArcSoft, radius = 30.dp.toPx(), center = Offset(cx, cy), style = Stroke(width = 2.dp.toPx()))
            val path = Path()
            for (k in 0..2) {
                val rad = Math.toRadians((k * 120 - 90).toDouble() + angle * 0.6)
                val px = cx + (20.dp.toPx() * cos(rad)).toFloat()
                val py = cy + (20.dp.toPx() * sin(rad)).toFloat()
                if (k == 0) path.moveTo(px, py) else path.lineTo(px, py)
            }
            path.close()
            drawPath(path, color = Color(0xFF0D3A4E))
            drawPath(path, color = ArcCyan, style = Stroke(width = 2.dp.toPx()))
            drawCircle(color = ArcSoft, radius = 7.dp.toPx(), center = Offset(cx, cy))
        }

        Spacer(modifier = Modifier.height(24.dp))
        Text(
            text = "WELCOME, ${ownerName.uppercase()}",
            color = ArcCyan,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 20.sp
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = if (bootProgress < 0.7f) "INITIALIZING HUD SYSTEMS..." else "FAST_DL CORE // ONLINE",
            color = if (bootProgress < 0.7f) ArcSoft else StarkGold,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(18.dp))
        LinearProgressIndicator(
            progress = { bootProgress },
            modifier = Modifier.fillMaxWidth(0.7f).height(6.dp),
            color = ArcCyan,
            trackColor = SurfaceHud
        )
    }
}

@Composable
fun HolographicProgressBox(
    header: String,
    status: String,
    progressPercent: Float,
    isError: Boolean
) {
    val clamped = progressPercent.coerceIn(0f, 100f)
    val accent = if (isError) AlertRed else ArcCyan

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(SurfaceHud, RoundedCornerShape(4.dp))
            .border(2.dp, accent, RoundedCornerShape(4.dp))
            .padding(16.dp)
    ) {
        Text(
            text = header,
            color = if (isError) AlertRed else ArcSoft,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp
        )
        Spacer(modifier = Modifier.height(10.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(28.dp)
                .background(BarBg)
                .border(1.dp, accent)
                .padding(3.dp)
        ) {
            val segments = 20
            val gap = 4.dp.toPx()
            val segW = (size.width - gap * (segments - 1)) / segments
            val filled = ((clamped / 100f) * segments).toInt()

            for (i in 0 until segments) {
                val x = i * (segW + gap)
                val segColor = when {
                    isError -> if (i < 4) AlertRed else Color(0xFF18242F)
                    i < filled -> lerp(MatrixGreen, ArcCyan, i / (segments - 1).toFloat())
                    else -> Color(0xFF0D2436)
                }
                drawRoundRect(
                    color = segColor,
                    topLeft = Offset(x, 0f),
                    size = Size(segW, size.height),
                    cornerRadius = CornerRadius(2f, 2f)
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = status,
                color = if (isError) AlertRed else ArcSoft,
                fontFamily = FontFamily.Monospace,
                fontSize = 12.sp
            )
            Text(
                text = "${clamped.toInt()}%",
                color = when {
                    isError -> AlertRed
                    clamped >= 100f -> MatrixGreen
                    else -> ArcCyan
                },
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 22.sp
            )
        }
    }
}

@Composable
fun FastDLHudScreen(
    ownerName: String,
    initialUrl: String,
    header: String,
    status: String,
    progress: Float,
    isError: Boolean,
    isWorking: Boolean,
    onPasteClick: () -> String,
    onStatusUpdate: (String, String, Float, Boolean) -> Unit,
    onStartDownload: (String) -> Unit
) {
    var urlInput by remember(initialUrl) { mutableStateOf(initialUrl) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgDark)
            .border(1.dp, ArcDim)
            .padding(20.dp)
    ) {
        Spacer(modifier = Modifier.height(18.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "◈ FAST_DL HUD",
                color = ArcCyan,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp
            )
            Text(
                text = "OP: ${ownerName.uppercase()}",
                color = StarkGold,
                fontFamily = FontFamily.Monospace,
                fontWeight = FontWeight.Bold,
                fontSize = 11.sp
            )
        }

        Spacer(modifier = Modifier.height(4.dp))
        Text(
            text = "SECURE HTTPS // PUBLIC NON-DRM LINKS // H.264",
            color = ArcDim,
            fontFamily = FontFamily.Monospace,
            fontSize = 10.sp
        )

        Spacer(modifier = Modifier.height(14.dp))
        Box(modifier = Modifier.fillMaxWidth().height(1.dp).background(ArcDim))
        Spacer(modifier = Modifier.height(22.dp))

        Text(
            text = "TARGET LINK (HTTPS):",
            color = ArcSoft,
            fontFamily = FontFamily.Monospace,
            fontSize = 12.sp
        )
        Spacer(modifier = Modifier.height(6.dp))

        OutlinedTextField(
            value = urlInput,
            onValueChange = { urlInput = it },
            singleLine = true,
            placeholder = { Text("https://...", color = ArcDim, fontFamily = FontFamily.Monospace) },
            modifier = Modifier.fillMaxWidth(),
            colors = OutlinedTextFieldDefaults.colors(
                focusedBorderColor = ArcCyan,
                unfocusedBorderColor = ArcDim,
                focusedTextColor = ArcCyan,
                unfocusedTextColor = ArcCyan,
                focusedContainerColor = SurfaceHud,
                unfocusedContainerColor = SurfaceHud
            )
        )

        Spacer(modifier = Modifier.height(16.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            OutlinedButton(
                enabled = !isWorking,
                onClick = {
                    val pasted = onPasteClick()
                    if (pasted.isNotEmpty()) {
                        urlInput = pasted
                        onStatusUpdate("LINK VERIFIED", "Valid HTTPS link loaded", 0f, false)
                    } else {
                        onStatusUpdate("INVALID LINK", "Only TikTok / YT / FB HTTPS", 0f, true)
                    }
                },
                border = BorderStroke(1.dp, ArcCyan),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                Text("PASTE", color = ArcCyan, fontFamily = FontFamily.Monospace)
            }

            Button(
                enabled = !isWorking,
                onClick = {
                    val valid = UrlValidator.extractValidUrl(urlInput)
                    if (valid != null) {
                        onStartDownload(valid)
                    } else {
                        onStatusUpdate("INVALID LINK", "Enter valid HTTPS URL", 0f, true)
                    }
                },
                shape = RoundedCornerShape(4.dp),
                colors = ButtonDefaults.buttonColors(containerColor = ArcCyan),
                modifier = Modifier.weight(1f)
            ) {
                Text(
                    if (isWorking) "WORKING..." else "DOWNLOAD",
                    color = BgDark,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold
                )
            }
        }

        Spacer(modifier = Modifier.height(26.dp))

        HolographicProgressBox(
            header = header,
            status = status,
            progressPercent = progress,
            isError = isError
        )
    }
}
