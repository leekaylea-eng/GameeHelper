package com.example.gameehelper

import android.app.*
import android.content.Context
import android.content.Intent
import android.graphics.PixelFormat
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.view.Gravity
import android.view.WindowManager
import android.widget.TextView
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.atomic.AtomicBoolean

class CaptureService : Service() {
    private var projection: MediaProjection? = null
    private var reader: ImageReader? = null
    private var display: VirtualDisplay? = null
    private var bubble: TextView? = null
    private var wm: WindowManager? = null
    private val busy = AtomicBoolean(false)
    private val recognizer by lazy { TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS) }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        createChannel()
        val notification = Notification.Builder(this, "capture")
            .setContentTitle("GAMEE Helper فعال است")
            .setContentText("در حال تشخیص متن روی صفحه")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .build()
        startForeground(7, notification)
        showBubble()
        val code = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED) ?: return START_NOT_STICKY
        val data = intent.getParcelableExtra<Intent>("data") ?: return START_NOT_STICKY
        val mgr = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mgr.getMediaProjection(code, data)
        startCapture()
        return START_NOT_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= 26) {
            val channel = NotificationChannel("capture", "Screen analysis", NotificationManager.IMPORTANCE_LOW)
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
        }
    }

    private fun showBubble() {
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        bubble = TextView(this).apply {
            text = "GAMEE\nدر انتظار سؤال…"
            textSize = 16f
            setTextColor(0xFFFFFFFF.toInt())
            setBackgroundColor(0xDD202020.toInt())
            setPadding(22, 16, 22, 16)
        }
        val type = if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_PHONE
        val params = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT, type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.END; x = 20; y = 180 }
        wm?.addView(bubble, params)
    }

    private fun startCapture() {
        val metrics = resources.displayMetrics
        reader = ImageReader.newInstance(metrics.widthPixels, metrics.heightPixels, PixelFormat.RGBA_8888, 2)
        display = projection?.createVirtualDisplay("GameeHelper", metrics.widthPixels, metrics.heightPixels, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader?.surface, null, null)
        reader?.setOnImageAvailableListener({ source ->
            val image = source.acquireLatestImage() ?: return@setOnImageAvailableListener
            if (!busy.compareAndSet(false, true)) { image.close(); return@setOnImageAvailableListener }
            process(image)
        }, null)
    }

    private fun process(image: Image) {
        try {
            val bitmap = image.toBitmap()
            val input = InputImage.fromBitmap(bitmap, 0)
            recognizer.process(input)
                .addOnSuccessListener { result ->
                    val expr = result.text.lines().firstOrNull { line ->
                        line.any { it.isDigit() } && line.any { it in "+-×x*/" } && line.length < 45
                    }
                    val answer = expr?.let { solveSimple(it) }
                    runOnUiThreadCompat {
                        bubble?.text = if (answer != null) "جواب\n$answer" else "GAMEE\nسؤال پیدا نشد"
                    }
                }
                .addOnCompleteListener { image.close(); busy.set(false) }
        } catch (_: Exception) {
            image.close(); busy.set(false)
        }
    }

    private fun solveSimple(raw: String): Int? {
        val s = raw.replace("×", "*").replace("x", "*").replace(" ", "")
        val tokens = Regex("\\d+|[+*/-]").findAll(s).map { it.value }.toList()
        if (tokens.size < 3 || tokens.size % 2 == 0) return null
        return try {
            var value = tokens[0].toInt()
            var i = 1
            while (i + 1 < tokens.size) {
                val n = tokens[i + 1].toInt()
                value = when (tokens[i]) { "+" -> value + n; "-" -> value - n; "*" -> value * n; "/" -> if (n != 0 && value % n == 0) value / n else return null; else -> return null }
                i += 2
            }
            if (value in 1..3) value else null
        } catch (_: Exception) { null }
    }

    private fun runOnUiThreadCompat(block: () -> Unit) { android.os.Handler(mainLooper).post(block) }

    override fun onDestroy() {
        try { bubble?.let { wm?.removeView(it) } } catch (_: Exception) {}
        display?.release(); reader?.close(); projection?.stop(); recognizer.close()
        super.onDestroy()
    }
    override fun onBind(intent: Intent?): IBinder? = null
}

// Converts the latest ImageReader frame to a Bitmap while respecting row padding.
private fun Image.toBitmap(): android.graphics.Bitmap {
    val plane = planes[0]
    val buffer = plane.buffer
    val pixelStride = plane.pixelStride
    val rowStride = plane.rowStride
    val rowPadding = rowStride - pixelStride * width
    val padded = android.graphics.Bitmap.createBitmap(width + rowPadding / pixelStride, height, android.graphics.Bitmap.Config.ARGB_8888)
    padded.copyPixelsFromBuffer(buffer)
    return android.graphics.Bitmap.createBitmap(padded, 0, 0, width, height)
}
