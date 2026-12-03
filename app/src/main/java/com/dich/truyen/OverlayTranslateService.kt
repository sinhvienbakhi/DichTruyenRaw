package com.dich.truyen

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.util.DisplayMetrics
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.Text
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import com.google.mlkit.vision.text.japanese.JapaneseTextRecognizerOptions
import com.google.mlkit.vision.text.korean.KoreanTextRecognizerOptions
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.resume
import kotlin.math.abs

class OverlayTranslateService : Service() {

    companion object {
        @Volatile var isRunning = false
        @Volatile var currentLangCode = "ja"
        @Volatile var currentApiKey = ""
        private const val CHANNEL_ID = "DichTruyenRawChannel"
        private const val NOTIFICATION_ID = 101
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var windowManager: WindowManager
    private lateinit var overlayView: TranslationOverlayView
    private lateinit var floatingPill: LinearLayout
    private lateinit var btnTranslate: TextView
    private lateinit var btnClear: TextView

    private var mediaProjection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null
    private var captureThread: HandlerThread? = null
    private var captureHandler: Handler? = null

    private var screenWidth = 1080
    private var screenHeight = 2400
    private var screenDensity = 420
    private var statusBarHeight = 72

    private val captureRequested = AtomicBoolean(false)
    @Volatile private var captureDeferred: CompletableDeferred<Bitmap?>? = null
    private val isTranslating = AtomicBoolean(false)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundSafe()

        val resultCode = intent?.getIntExtra("resultCode", Activity.RESULT_CANCELED)
            ?: Activity.RESULT_CANCELED
        val resultData: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent?.getParcelableExtra("resultData", Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra("resultData")
        }

        if (resultCode != Activity.RESULT_OK || resultData == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        currentLangCode = intent?.getStringExtra("langCode") ?: "ja"
        currentApiKey = intent?.getStringExtra("apiKey") ?: BuildConfig.GEMINI_API_KEY

        windowManager = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        initScreenMetrics()
        setupOverlayAndPill()
        setupMediaProjection(resultCode, resultData)

        isRunning = true
        return START_NOT_STICKY
    }

    private fun startForegroundSafe() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Dịch Truyện Raw",
            NotificationManager.IMPORTANCE_LOW
        )
        manager.createNotificationChannel(channel)

        val openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE
        )

        val notification: Notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Dịch Truyện Raw đang chạy")
            .setContentText("Chạm nút Dịch ở mép màn hình để dịch đè lên khung thoại")
            .setSmallIcon(android.R.drawable.ic_menu_search)
            .setContentIntent(openAppIntent)
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }
    }

    private fun initScreenMetrics() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bounds = windowManager.maximumWindowMetrics.bounds
            screenWidth = bounds.width()
            screenHeight = bounds.height()
            screenDensity = resources.displayMetrics.densityDpi
        } else {
            val metrics = DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
            screenDensity = metrics.densityDpi
        }
        val resId = resources.getIdentifier("status_bar_height", "dimen", "android")
        statusBarHeight = if (resId > 0) resources.getDimensionPixelSize(resId) else dp(28f).toInt()
    }

    private fun setupOverlayAndPill() {
        // 1. Lớp phủ bản dịch XUYÊN CẢM ỨNG (FLAG_NOT_TOUCHABLE -> lướt truyện thoải mái)
        overlayView = TranslationOverlayView(this)
        val overlayParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                layoutInDisplayCutoutMode =
                    WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        windowManager.addView(overlayView, overlayParams)

        // 2. Thanh nút nổi siêu gọn ở mép màn hình (kéo thả được)
        floatingPill = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(5f).toInt(), dp(6f).toInt(), dp(5f).toInt(), dp(6f).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#E61A1D27"))
                cornerRadius = dp(22f)
                setStroke(dp(1f).toInt(), Color.parseColor("#475569"))
            }
        }

        btnTranslate = TextView(this).apply {
            text = "Dịch"
            setTextColor(Color.WHITE)
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10f).toInt(), dp(8f).toInt(), dp(10f).toInt(), dp(8f).toInt())
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#6366F1"))
                cornerRadius = dp(16f)
            }
        }

        btnClear = TextView(this).apply {
            text = "✕"
            setTextColor(Color.parseColor("#CBD5E1"))
            textSize = 13f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            setPadding(dp(10f).toInt(), dp(6f).toInt(), dp(10f).toInt(), dp(6f).toInt())
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            lp.topMargin = dp(4f).toInt()
            layoutParams = lp
        }

        floatingPill.addView(btnTranslate)
        floatingPill.addView(btnClear)

        val pillParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = screenWidth - dp(68f).toInt()
            y = screenHeight / 2
        }

        attachDragAndClick(btnTranslate, pillParams) {
            triggerTranslateCurrentScreen()
        }
        attachDragAndClick(btnClear, pillParams) {
            overlayView.clear()
        }

        windowManager.addView(floatingPill, pillParams)
    }

    private fun attachDragAndClick(
        target: View,
        pillParams: WindowManager.LayoutParams,
        onClick: () -> Unit
    ) {
        var initialX = 0
        var initialY = 0
        var initialTouchX = 0f
        var initialTouchY = 0f
        var isDragging = false

        target.setOnTouchListener { _, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialX = pillParams.x
                    initialY = pillParams.y
                    initialTouchX = event.rawX
                    initialTouchY = event.rawY
                    isDragging = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (event.rawX - initialTouchX).toInt()
                    val dy = (event.rawY - initialTouchY).toInt()
                    if (abs(dx) > 10 || abs(dy) > 10) {
                        isDragging = true
                        pillParams.x = initialX + dx
                        pillParams.y = initialY + dy
                        windowManager.updateViewLayout(floatingPill, pillParams)
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isDragging) onClick()
                    true
                }
                else -> false
            }
        }
    }

    private fun setupMediaProjection(resultCode: Int, resultData: Intent) {
        captureThread = HandlerThread("ScreenCaptureThread").apply { start() }
        captureHandler = Handler(captureThread!!.looper)

        val projectionManager =
            getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        mediaProjection = projectionManager.getMediaProjection(resultCode, resultData)

        mediaProjection?.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() {
                stopSelf()
            }
        }, captureHandler)

        imageReader = ImageReader.newInstance(screenWidth, screenHeight, PixelFormat.RGBA_8888, 2)
        imageReader?.setOnImageAvailableListener({ reader ->
            val image = reader.acquireLatestImage() ?: return@setOnImageAvailableListener
            try {
                if (captureRequested.compareAndSet(true, false)) {
                    val plane = image.planes[0]
                    val buffer = plane.buffer
                    val pixelStride = plane.pixelStride
                    val rowStride = plane.rowStride
                    val rowPadding = rowStride - pixelStride * screenWidth

                    val fullBitmap = Bitmap.createBitmap(
                        screenWidth + rowPadding / pixelStride,
                        screenHeight,
                        Bitmap.Config.ARGB_8888
                    )
                    fullBitmap.copyPixelsFromBuffer(buffer)
                    val cropped = Bitmap.createBitmap(fullBitmap, 0, 0, screenWidth, screenHeight)
                    if (cropped !== fullBitmap) fullBitmap.recycle()
                    captureDeferred?.complete(cropped)
                }
            } finally {
                image.close()
            }
        }, captureHandler)

        virtualDisplay = mediaProjection?.createVirtualDisplay(
            "DichTruyenRawDisplay",
            screenWidth,
            screenHeight,
            screenDensity,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            imageReader?.surface,
            null,
            captureHandler
        )
    }

    private fun triggerTranslateCurrentScreen() {
        if (!isTranslating.compareAndSet(false, true)) return

        serviceScope.launch {
            try {
                // Ẩn bản dịch cũ & thanh nổi để chụp sạch khung truyện gốc
                overlayView.clear()
                floatingPill.alpha = 0f
                delay(160)

                val deferred = CompletableDeferred<Bitmap?>()
                captureDeferred = deferred
                captureRequested.set(true)
                // Ép Android vẽ 1 khung hình mới (vẫn vô hình với mắt người) để ImageReader bắt ảnh ngay
                floatingPill.alpha = 0.01f

                val bitmap = withTimeoutOrNull(1200L) { deferred.await() }
                floatingPill.alpha = 1f

                if (bitmap == null) {
                    Toast.makeText(
                        this@OverlayTranslateService,
                        "Không chụp được màn hình, hãy thử chạm Dịch lại.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                btnTranslate.text = "..."
                val ocrBlocks = runOcr(bitmap, currentLangCode)
                bitmap.recycle()

                if (ocrBlocks.isEmpty()) {
                    Toast.makeText(
                        this@OverlayTranslateService,
                        "Không tìm thấy chữ nào trên màn hình.",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@launch
                }

                val translatedList = withContext(Dispatchers.IO) {
                    translateWithGemini(ocrBlocks.map { it.first }, currentLangCode, currentApiKey)
                }

                val finalBlocks = ocrBlocks.mapIndexedNotNull { index, (_, rect) ->
                    val viText = translatedList[index]
                    if (!viText.isNullOrBlank()) TranslatedBlock(rect, viText) else null
                }

                overlayView.updateBlocks(finalBlocks)
            } catch (e: Exception) {
                Toast.makeText(
                    this@OverlayTranslateService,
                    "Lỗi dịch: ${e.message ?: "Kiểm tra mạng hoặc API Key"}",
                    Toast.LENGTH_LONG
                ).show()
            } finally {
                floatingPill.alpha = 1f
                btnTranslate.text = "Dịch"
                isTranslating.set(false)
            }
        }
    }

    private suspend fun runOcr(bitmap: Bitmap, langCode: String): List<Pair<String, Rect>> {
        val recognizer = when (langCode) {
            "ja" -> TextRecognition.getClient(JapaneseTextRecognizerOptions.Builder().build())
            "zh" -> TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())
            "ko" -> TextRecognition.getClient(KoreanTextRecognizerOptions.Builder().build())
            else -> TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS)
        }

        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val visionText: Text? = suspendCancellableCoroutine { cont ->
            recognizer.process(inputImage)
                .addOnSuccessListener { result ->
                    recognizer.close()
                    if (cont.isActive) cont.resume(result)
                }
                .addOnFailureListener {
                    recognizer.close()
                    if (cont.isActive) cont.resume(null)
                }
        }

        if (visionText == null) return emptyList()

        return visionText.textBlocks.mapNotNull { block ->
            val rect = block.boundingBox ?: return@mapNotNull null
            val cleanText = block.text.replace("\n", " ").trim()
            if (cleanText.isEmpty() || rect.bottom <= statusBarHeight) {
                null
            } else {
                Pair(cleanText, rect)
            }
        }
    }

    private fun translateWithGemini(
        texts: List<String>,
        langCode: String,
        apiKey: String
    ): Map<Int, String> {
        val langName = when (langCode) {
            "ja" -> "Tiếng Nhật"
            "zh" -> "Tiếng Trung"
            "ko" -> "Tiếng Hàn"
            else -> "Tiếng Anh"
        }

        val sb = StringBuilder()
        sb.append("Bạn là biên dịch viên truyện tranh chuyên nghiệp. ")
        sb.append("Dịch các khung thoại sau từ $langName sang Tiếng Việt tự nhiên, ngắn gọn để vừa bóng thoại. ")
        sb.append("Chỉ trả về đúng từng dòng theo mẫu [số] bản dịch, không thêm lời giải thích:\n")
        texts.forEachIndexed { idx, txt ->
            sb.append("[$idx] $txt\n")
        }

        val endpoint =
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$apiKey"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            connectTimeout = 15000
            readTimeout = 20000
            doOutput = true
        }

        val body = JSONObject().apply {
            put("contents", JSONArray().put(
                JSONObject().put("parts", JSONArray().put(
                    JSONObject().put("text", sb.toString())
                ))
            ))
            put("generationConfig", JSONObject().put("temperature", 0.2))
        }

        OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(body.toString()) }

        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val responseText = BufferedReader(InputStreamReader(stream, Charsets.UTF_8)).use { it.readText() }
        conn.disconnect()

        if (code !in 200..299) {
            throw RuntimeException("HTTP $code")
        }

        val root = JSONObject(responseText)
        val rawOutput = root.getJSONArray("candidates")
            .getJSONObject(0)
            .getJSONObject("content")
            .getJSONArray("parts")
            .getJSONObject(0)
            .getString("text")

        val result = mutableMapOf<Int, String>()
        val lineRegex = Regex("^\\[(\\d+)]\\s*(.+)$")
        rawOutput.lines().forEach { line ->
            val match = lineRegex.find(line.trim())
            if (match != null) {
                val index = match.groupValues[1].toIntOrNull()
                val translated = match.groupValues[2].trim()
                if (index != null && translated.isNotEmpty()) {
                    result[index] = translated
                }
            }
        }
        return result
    }

    private fun dp(value: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics)

    override fun onDestroy() {
        isRunning = false
        serviceScope.cancel()
        runCatching { windowManager.removeView(overlayView) }
        runCatching { windowManager.removeView(floatingPill) }
        runCatching { virtualDisplay?.release() }
        runCatching { imageReader?.close() }
        runCatching { mediaProjection?.stop() }
        runCatching { captureThread?.quitSafely() }
        super.onDestroy()
    }
}