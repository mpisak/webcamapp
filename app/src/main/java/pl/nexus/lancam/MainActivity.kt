package pl.nexus.lancam

import android.Manifest
import android.content.*
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.camera.core.Preview as CameraPreview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.*
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.*
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.accompanist.permissions.ExperimentalPermissionsApi
import com.google.accompanist.permissions.rememberMultiplePermissionsState

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            LanCamTheme {
                LanCamApp()
            }
        }
    }
}

// ── Theme ─────────────────────────────────────────────────────────────────────

val BgColor      = Color(0xFF0A0A0A)
val SurfaceColor = Color(0xFF131313)
val CardColor    = Color(0xFF1A1A1A)
val AccentGreen  = Color(0xFF6ABF3E)
val AccentOrange = Color(0xFFE8621A)
val TextPrimary  = Color(0xFFF0F0F0)
val TextDim      = Color(0xFF666666)
val RedStop      = Color(0xFFE05050)

@Composable
fun LanCamTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            background = BgColor,
            surface = SurfaceColor,
            primary = AccentGreen,
            onBackground = TextPrimary,
            onSurface = TextPrimary,
        ),
        content = content
    )
}

// ── Main screen ───────────────────────────────────────────────────────────────

@OptIn(ExperimentalPermissionsApi::class)
@Composable
fun LanCamApp() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val lifecycleOwner = LocalLifecycleOwner.current

    // Permissions
    val perms = buildList {
        add(Manifest.permission.CAMERA)
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
    }
    val permState = rememberMultiplePermissionsState(perms)

    // Settings state — initialize isRunning/fps from StreamState so we sync with
    // already-running service even if the Activity was recreated
    var settings by remember { mutableStateOf(StreamSettings()) }
    var isRunning by remember { mutableStateOf(StreamState.isRunning) }
    var fps by remember { mutableStateOf(StreamState.currentFps) }
    var showPreview by remember { mutableStateOf(false) }
    var portInput by remember(settings.port) { mutableStateOf(settings.port.toString()) }
    val localIp = remember { NetworkUtils.getLocalIp(context) }
    val streamUrl = "http://$localIp:${settings.port}"

    // Broadcast receiver for service status
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                isRunning = intent?.getBooleanExtra(CameraStreamService.EXTRA_RUNNING, false) ?: false
                fps = intent?.getIntExtra(CameraStreamService.EXTRA_FPS, 0) ?: 0
            }
        }
        val filter = IntentFilter(CameraStreamService.BROADCAST_STATUS)
        if (Build.VERSION.SDK_INT >= 33)
            context.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
        else
            context.registerReceiver(receiver, filter)
        onDispose { context.unregisterReceiver(receiver) }
    }

    fun startService() {
        context.startForegroundService(Intent(context, CameraStreamService::class.java).apply {
            action = CameraStreamService.ACTION_START
            putExtra(CameraStreamService.EXTRA_SETTINGS, settings)
        })
    }

    fun stopService() {
        context.startService(Intent(context, CameraStreamService::class.java).apply {
            action = CameraStreamService.ACTION_STOP
        })
    }

    fun updateSettings(newSettings: StreamSettings) {
        settings = newSettings
        if (isRunning) {
            context.startService(Intent(context, CameraStreamService::class.java).apply {
                action = CameraStreamService.ACTION_UPDATE
                putExtra(CameraStreamService.EXTRA_SETTINGS, newSettings)
            })
        }
    }

    // ── UI ────────────────────────────────────────────────────────────────────

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(BgColor)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp, vertical = 32.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {

        // Header
        Column {
            Text(
                "LanCam",
                fontSize = 28.sp,
                fontWeight = FontWeight.Black,
                color = AccentGreen,
                letterSpacing = 2.sp
            )
            Text(
                "kamera → sieć lokalna → OBS",
                fontSize = 11.sp,
                color = TextDim,
                letterSpacing = 1.sp
            )
        }

        // Permissions gate
        if (!permState.allPermissionsGranted) {
            PermissionCard { permState.launchMultiplePermissionRequest() }
        } else {

        // Status / URL card
        UrlCard(
            streamUrl = streamUrl,
            isRunning = isRunning,
            fps = fps,
            onCopy = { clipboard.setText(AnnotatedString(streamUrl)) }
        )

        // Start / stop button
        Button(
            onClick = { if (isRunning) stopService() else startService() },
            colors = ButtonDefaults.buttonColors(
                containerColor = if (isRunning) RedStop else AccentGreen
            ),
            shape = RoundedCornerShape(4.dp),
            modifier = Modifier.fillMaxWidth().height(52.dp)
        ) {
            Icon(
                if (isRunning) Icons.Default.Stop else Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text(
                if (isRunning) "ZATRZYMAJ STREAM" else "URUCHOM STREAM",
                fontWeight = FontWeight.Bold,
                letterSpacing = 1.5.sp
            )
        }

        // Preview toggle button
        OutlinedButton(
            onClick = { showPreview = !showPreview },
            shape = RoundedCornerShape(4.dp),
            border = BorderStroke(1.dp, if (showPreview) AccentGreen else Color(0xFF333333)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                if (showPreview) Icons.Default.VideocamOff else Icons.Default.Videocam,
                contentDescription = null,
                tint = if (showPreview) AccentGreen else TextDim,
                modifier = Modifier.padding(end = 8.dp)
            )
            Text(
                if (showPreview) "UKRYJ PODGLĄD" else "PODGLĄD KAMERY",
                color = if (showPreview) AccentGreen else TextDim,
                letterSpacing = 1.sp,
                fontSize = 13.sp
            )
        }

        // Camera preview
        if (showPreview) {
            CameraPreviewCard(
                useFrontCamera = settings.useFrontCamera,
                lifecycleOwner = lifecycleOwner,
                context = context
            )
        }

        Divider(color = Color(0xFF222222))

        // Camera selector
        SectionLabel("KAMERA")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            listOf(false to "Tylna", true to "Przednia").forEach { (front, label) ->
                ToggleChip(
                    label = label,
                    selected = settings.useFrontCamera == front,
                    modifier = Modifier.weight(1f)
                ) { updateSettings(settings.copy(useFrontCamera = front)) }
            }
        }

        // Resolution
        SectionLabel("ROZDZIELCZOŚĆ")
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier.fillMaxWidth()
        ) {
            Resolution.values().forEach { res ->
                ToggleChip(
                    label = res.name,
                    selected = settings.resolution == res,
                    modifier = Modifier.weight(1f)
                ) { updateSettings(settings.copy(resolution = res)) }
            }
        }

        // Aspect ratio
        SectionLabel("PROPORCJE")
        Row(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
        ) {
            AspectRatioMode.values().forEach { ar ->
                ToggleChip(
                    label = ar.label,
                    selected = settings.aspectRatio == ar,
                ) { updateSettings(settings.copy(aspectRatio = ar)) }
            }
        }

        // Rotation
        SectionLabel("OBRÓT  —  ${settings.rotation}°")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(
                onClick = { updateSettings(settings.copy(rotation = (settings.rotation - 90 + 360) % 360)) },
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                modifier = Modifier.weight(1f)
            ) {
                Icon(Icons.Default.RotateLeft, contentDescription = null, tint = TextDim, modifier = Modifier.padding(end = 6.dp))
                Text("W lewo", color = TextDim, fontSize = 13.sp)
            }
            OutlinedButton(
                onClick = { updateSettings(settings.copy(rotation = (settings.rotation + 90) % 360)) },
                shape = RoundedCornerShape(4.dp),
                border = BorderStroke(1.dp, Color(0xFF2A2A2A)),
                modifier = Modifier.weight(1f)
            ) {
                Text("W prawo", color = TextDim, fontSize = 13.sp)
                Icon(Icons.Default.RotateRight, contentDescription = null, tint = TextDim, modifier = Modifier.padding(start = 6.dp))
            }
        }

        // JPEG quality slider
        SectionLabel("JAKOŚĆ JPEG  —  ${settings.jpegQuality}%")
        Slider(
            value = settings.jpegQuality.toFloat(),
            onValueChange = { updateSettings(settings.copy(jpegQuality = it.toInt())) },
            valueRange = 20f..95f,
            steps = 14,
            colors = SliderDefaults.colors(thumbColor = AccentGreen, activeTrackColor = AccentGreen)
        )

        // Port
        SectionLabel("PORT")
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            OutlinedTextField(
                value = portInput,
                onValueChange = { portInput = it.filter { c -> c.isDigit() }.take(5) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedBorderColor = AccentOrange,
                    unfocusedBorderColor = Color(0xFF2A2A2A),
                    focusedTextColor = TextPrimary,
                    unfocusedTextColor = TextPrimary,
                    cursorColor = AccentOrange
                ),
                shape = RoundedCornerShape(4.dp),
                modifier = Modifier.weight(1f)
            )
            Button(
                onClick = {
                    val p = portInput.toIntOrNull()
                    if (p != null && p in 1024..65535) updateSettings(settings.copy(port = p))
                    else portInput = settings.port.toString()
                },
                colors = ButtonDefaults.buttonColors(containerColor = AccentOrange),
                shape = RoundedCornerShape(4.dp)
            ) {
                Text("Zapisz", fontWeight = FontWeight.Bold)
            }
        }

        Spacer(Modifier.height(24.dp))
        } // end else
    }
}

// ── Camera preview card ───────────────────────────────────────────────────────

@Composable
fun CameraPreviewCard(
    useFrontCamera: Boolean,
    lifecycleOwner: androidx.lifecycle.LifecycleOwner,
    context: android.content.Context
) {
    val cameraSelector = if (useFrontCamera)
        androidx.camera.core.CameraSelector.DEFAULT_FRONT_CAMERA
    else
        androidx.camera.core.CameraSelector.DEFAULT_BACK_CAMERA

    Surface(
        color = Color.Black,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, Color(0xFF222222)),
        modifier = Modifier.fillMaxWidth().aspectRatio(16f / 9f)
    ) {
        AndroidView(
            factory = { ctx ->
                PreviewView(ctx).apply {
                    scaleType = PreviewView.ScaleType.FILL_CENTER
                    implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                }
            },
            modifier = Modifier.fillMaxSize()
        ) { previewView ->
            val future = ProcessCameraProvider.getInstance(context)
            future.addListener({
                val provider = future.get()
                val preview = CameraPreview.Builder().build()
                    .also { it.setSurfaceProvider(previewView.surfaceProvider) }
                try {
                    provider.unbind(preview)
                    provider.bindToLifecycle(lifecycleOwner, cameraSelector, preview)
                } catch (e: Exception) {
                    android.util.Log.e("CameraPreview", "Bind failed", e)
                }
            }, ContextCompat.getMainExecutor(context))
        }
    }
}

// ── Sub-components ────────────────────────────────────────────────────────────

@Composable
fun UrlCard(streamUrl: String, isRunning: Boolean, fps: Int, onCopy: () -> Unit) {
    Surface(
        color = if (isRunning) Color(0xFF0D1F0A) else CardColor,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, if (isRunning) AccentGreen.copy(alpha = .4f) else Color(0xFF222222))
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(8.dp)
                        .background(
                            if (isRunning) AccentGreen else Color(0xFF444444),
                            shape = RoundedCornerShape(4.dp)
                        )
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (isRunning) "STREAM AKTYWNY${if (fps > 0) "  ·  ${fps} fps" else ""}" else "STREAM NIEAKTYWNY",
                    fontSize = 10.sp,
                    letterSpacing = 1.sp,
                    color = if (isRunning) AccentGreen else TextDim
                )
            }
            Spacer(Modifier.height(10.dp))
            Text("Adres w przeglądarce / OBS:", fontSize = 10.sp, color = TextDim)
            Spacer(Modifier.height(4.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    streamUrl,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 15.sp,
                    color = TextPrimary,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                IconButton(onClick = onCopy, modifier = Modifier.size(32.dp)) {
                    Icon(Icons.Default.ContentCopy, contentDescription = "Kopiuj", tint = TextDim, modifier = Modifier.size(16.dp))
                }
            }
            Text(
                "stream: $streamUrl/stream",
                fontFamily = FontFamily.Monospace,
                fontSize = 11.sp,
                color = TextDim
            )
        }
    }
}

@Composable
fun PermissionCard(onRequest: () -> Unit) {
    Surface(color = CardColor, shape = RoundedCornerShape(6.dp)) {
        Column(Modifier.fillMaxWidth().padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text("Wymagane uprawnienia", fontWeight = FontWeight.Bold)
            Text("Aplikacja potrzebuje dostępu do aparatu oraz (Android 13+) powiadomień.", fontSize = 13.sp, color = TextDim)
            Button(
                onClick = onRequest,
                colors = ButtonDefaults.buttonColors(containerColor = AccentGreen),
                shape = RoundedCornerShape(4.dp)
            ) { Text("Przyznaj uprawnienia") }
        }
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text, fontSize = 9.sp, color = TextDim, letterSpacing = 1.5.sp, modifier = Modifier.padding(top = 4.dp))
}

@Composable
fun ToggleChip(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        color = if (selected) AccentGreen.copy(alpha = .15f) else CardColor,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, if (selected) AccentGreen else Color(0xFF2A2A2A)),
        modifier = modifier
    ) {
        Text(
            label,
            fontSize = 11.sp,
            color = if (selected) AccentGreen else TextDim,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center
        )
    }
}
