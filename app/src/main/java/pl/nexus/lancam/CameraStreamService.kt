package pl.nexus.lancam

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.*
import android.os.*
import android.util.Log
import android.hardware.camera2.CaptureRequest
import android.util.Range
import androidx.camera.camera2.interop.Camera2Interop
import androidx.camera.core.*
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import java.io.ByteArrayOutputStream
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class CameraStreamService : LifecycleService() {

    companion object {
        const val TAG = "CameraStreamService"
        const val CHANNEL_ID = "lancam_channel"
        const val NOTIF_ID = 1

        const val ACTION_START  = "pl.nexus.lancam.START"
        const val ACTION_STOP   = "pl.nexus.lancam.STOP"
        const val ACTION_UPDATE = "pl.nexus.lancam.UPDATE"
        const val EXTRA_SETTINGS = "settings"

        const val BROADCAST_STATUS = "pl.nexus.lancam.STATUS"
        const val EXTRA_RUNNING = "running"
        const val EXTRA_FPS = "fps"
    }

    private var settings = StreamSettings()
    private var server: MjpegServer? = null
    private var currentAnalysis: ImageAnalysis? = null
    private val cameraExecutor: ExecutorService = Executors.newSingleThreadExecutor()

    private var frameCount = 0
    private var lastFpsTime = System.currentTimeMillis()
    private val frameOut = ByteArrayOutputStream(256 * 1024)

    override fun onCreate() {
        super.onCreate()
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> {
                val s = intentSettings(intent)
                if (s != null) settings = s
                startStreaming()
            }
            ACTION_UPDATE -> {
                val s = intentSettings(intent)
                if (s != null) {
                    settings = s
                    restartCamera()
                }
            }
            ACTION_STOP -> stopStreaming()
        }
        return START_STICKY
    }

    @Suppress("DEPRECATION")
    private fun intentSettings(intent: Intent): StreamSettings? =
        if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_SETTINGS, StreamSettings::class.java)
        else
            intent.getParcelableExtra(EXTRA_SETTINGS)

    // ── Streaming lifecycle ───────────────────────────────────────────────────

    private fun startStreaming() {
        startForegroundCompat()
        server = MjpegServer(settings.port).also { it.start() }
        bindCamera()
        broadcastStatus(true)
    }

    private fun stopStreaming() {
        server?.stop()
        server = null
        val analysis = currentAnalysis
        currentAnalysis = null
        ProcessCameraProvider.getInstance(this).addListener({
            try {
                val provider = ProcessCameraProvider.getInstance(this).get()
                if (analysis != null) provider.unbind(analysis) else provider.unbindAll()
            } catch (_: Exception) {}
        }, ContextCompat.getMainExecutor(this))
        broadcastStatus(false)
        stopSelf()
    }

    private fun restartCamera() {
        val analysis = currentAnalysis
        currentAnalysis = null
        ProcessCameraProvider.getInstance(this).addListener({
            try {
                val provider = ProcessCameraProvider.getInstance(this).get()
                if (analysis != null) provider.unbind(analysis) else provider.unbindAll()
            } catch (_: Exception) {}
            bindCamera()
        }, ContextCompat.getMainExecutor(this))
    }

    // ── Camera binding ────────────────────────────────────────────────────────

    @androidx.annotation.OptIn(androidx.camera.camera2.interop.ExperimentalCamera2Interop::class)
    private fun bindCamera() {
        val future = ProcessCameraProvider.getInstance(this)
        future.addListener({
            val provider = future.get()
            val res = settings.resolution

            val resolutionSelector = androidx.camera.core.resolutionselector.ResolutionSelector.Builder()
                .setResolutionStrategy(
                    androidx.camera.core.resolutionselector.ResolutionStrategy(
                        android.util.Size(res.width, res.height),
                        androidx.camera.core.resolutionselector.ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER
                    )
                )
                .build()

            val analysisBuilder = ImageAnalysis.Builder()
                .setResolutionSelector(resolutionSelector)
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)

            Camera2Interop.Extender(analysisBuilder)
                .setCaptureRequestOption(
                    CaptureRequest.CONTROL_AE_TARGET_FPS_RANGE,
                    Range(30, 60)
                )

            val analysis = analysisBuilder.build()
                .also { it.setAnalyzer(cameraExecutor, ::processFrame) }

            val selector = if (settings.useFrontCamera)
                CameraSelector.DEFAULT_FRONT_CAMERA
            else
                CameraSelector.DEFAULT_BACK_CAMERA

            try {
                currentAnalysis = analysis
                provider.bindToLifecycle(this, selector, analysis)
                Log.i(TAG, "Camera bound ${res.width}x${res.height}, front=${settings.useFrontCamera}")
            } catch (e: Exception) {
                Log.e(TAG, "Camera bind failed", e)
            }
        }, ContextCompat.getMainExecutor(this))
    }

    // ── Frame processing ──────────────────────────────────────────────────────

    private fun processFrame(proxy: ImageProxy) {
        try {
            // RGBA_8888 format — conversion done in hardware by the camera HAL
            val src = proxy.toBitmap()

            val bitmap = if (settings.rotation != 0) {
                Bitmap.createBitmap(
                    src, 0, 0, src.width, src.height,
                    Matrix().apply { postRotate(settings.rotation.toFloat()) }, false
                ).also { src.recycle() }
            } else src

            val cropped = cropBitmap(bitmap, settings.aspectRatio)

            server?.setResolution(cropped.width, cropped.height)

            frameOut.reset()
            cropped.compress(Bitmap.CompressFormat.JPEG, settings.jpegQuality, frameOut)
            // recycle after compress — frees ~3.7 MB immediately, avoids GC pauses
            if (cropped !== bitmap) cropped.recycle()
            bitmap.recycle()

            server?.pushFrame(frameOut.toByteArray())

            frameCount++
            val now = System.currentTimeMillis()
            if (now - lastFpsTime >= 2000) {
                val fps = (frameCount * 1000f / (now - lastFpsTime)).toInt()
                frameCount = 0; lastFpsTime = now
                broadcastStatus(true, fps)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Frame error: ${e.message}")
        } finally {
            proxy.close()
        }
    }

    // createBitmap(src, x, y, w, h) without Matrix shares pixel data — O(1), no copy
    private fun cropBitmap(src: Bitmap, ar: AspectRatioMode): Bitmap {
        val targetRatio = ar.widthRatio / ar.heightRatio
        val srcRatio = src.width.toFloat() / src.height.toFloat()
        return when {
            srcRatio > targetRatio -> {
                val newW = (src.height * targetRatio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(src, (src.width - newW) / 2, 0, newW, src.height)
            }
            srcRatio < targetRatio -> {
                val newH = (src.width / targetRatio).toInt().coerceAtLeast(1)
                Bitmap.createBitmap(src, 0, (src.height - newH) / 2, src.width, newH)
            }
            else -> src
        }
    }

    // ── Notification ──────────────────────────────────────────────────────────

    private fun createNotificationChannel() {
        val ch = NotificationChannel(CHANNEL_ID, "LanCam Stream", NotificationManager.IMPORTANCE_LOW)
            .apply { description = "Aktywny stream kamery LanCam" }
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(ch)
    }

    private fun buildNotification(): Notification {
        val stopPi = PendingIntent.getService(this, 0,
            Intent(this, CameraStreamService::class.java).apply { action = ACTION_STOP },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val ip = NetworkUtils.getLocalIp(this)
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("LanCam — stream aktywny")
            .setContentText("http://$ip:${settings.port}  |  ${settings.resolution.name}")
            .setSmallIcon(android.R.drawable.ic_menu_camera)
            .addAction(android.R.drawable.ic_delete, "Zatrzymaj", stopPi)
            .setOngoing(true)
            .build()
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 29)
            startForeground(NOTIF_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        else
            startForeground(NOTIF_ID, buildNotification())
    }

    private fun broadcastStatus(running: Boolean, fps: Int = 0) {
        StreamState.isRunning  = running
        StreamState.currentFps = fps
        sendBroadcast(Intent(BROADCAST_STATUS).apply {
            setPackage(packageName)
            putExtra(EXTRA_RUNNING, running)
            putExtra(EXTRA_FPS, fps)
        })
    }

    override fun onDestroy() {
        super.onDestroy()
        server?.stop()
        cameraExecutor.shutdown()
    }
}
