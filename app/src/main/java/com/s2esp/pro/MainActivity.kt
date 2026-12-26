package com.s2esp.pro

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : Activity() {

    private lateinit var statusView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val dp = resources.displayMetrics.density
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.rgb(10, 14, 20))
            setPadding((20 * dp).toInt(), (36 * dp).toInt(), (20 * dp).toInt(), (20 * dp).toInt())
        }

        root.addView(TextView(this).apply {
            text = "S2 ESP PRO"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 26f)
            setTextColor(Color.rgb(0, 230, 118))
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        })

        statusView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, (14 * dp).toInt(), 0, (20 * dp).toInt())
        }
        root.addView(statusView)

        fun addButton(text: String, bg: Int, onClick: () -> Unit) {
            val b = Button(this).apply {
                this.text = text
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.DEFAULT_BOLD
                background = GradientDrawable().apply {
                    cornerRadius = 10 * dp
                    setColor(bg)
                }
                setOnClickListener { onClick() }
            }
            root.addView(b, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (54 * dp).toInt()
            ).apply { setMargins(0, (6 * dp).toInt(), 0, (6 * dp).toInt()) })
        }

        addButton("1 · РАЗРЕШИТЬ ОВЕРЛЕЙ", Color.rgb(45, 55, 72)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
        }
        addButton("2 · ЗАПУСТИТЬ ESP", Color.rgb(0, 140, 80)) { startCapture() }
        addButton("3 · ОСТАНОВИТЬ", Color.rgb(150, 40, 45)) {
            stopService(Intent(this@MainActivity, OverlayService::class.java))
            refreshStatus()
        }

        root.addView(TextView(this).apply {
            text = "Запусти ESP в горизонтальном положении игры.\nВ Standoff 2 включи «Улучшение видимости персонажей → Обводка» на максимум.\nПлавающая кнопка S2 открывает меню."
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(Color.rgb(170, 185, 200))
            setPadding(0, (18 * dp).toInt(), 0, 0)
        })

        setContentView(root)

        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 77)
        }
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    private fun refreshStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        statusView.text = "Оверлей: ${if (overlayOk) "ДА" else "НЕТ"}\n" +
                "Сервис: ${if (OverlayService.isRunning) "ЗАПУЩЕН" else "ОСТАНОВЛЕН"}"
    }

    private fun startCapture() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Сначала разреши оверлей (кнопка 1)", Toast.LENGTH_LONG).show()
            return
        }
        val pm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        startActivityForResult(pm.createScreenCaptureIntent(), 1001)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1001) {
            if (resultCode == RESULT_OK && data != null) {
                OverlayService.start(this, resultCode, data)
                Toast.makeText(this, "ESP запущен", Toast.LENGTH_LONG).show()
                refreshStatus()
            } else {
                Toast.makeText(this, "Захват экрана отклонён", Toast.LENGTH_SHORT).show()
            }
        }
    }
}

class OverlayService : Service() {

    data class Box(
        val left: Float,
        val top: Float,
        val right: Float,
        val bottom: Float,
        val cells: Int
    )

    companion object {
        @Volatile
        var isRunning = false
        const val ACTION_START = "com.s2esp.pro.START"
        const val EXTRA_CODE = "code"
        const val EXTRA_DATA = "data"

        fun start(ctx: Context, code: Int, data: Intent) {
            val i = Intent(ctx, OverlayService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_CODE, code)
                putExtra(EXTRA_DATA, data)
            }
            if (Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i)
            } else {
                ctx.startService(i)
            }
        }
    }

    private lateinit var wm: WindowManager
    private lateinit var mainHandler: Handler
    private var analyzeThread: HandlerThread? = null
    private var analyzeHandler: Handler? = null

    private var projection: MediaProjection? = null
    private var projectionCallback: MediaProjection.Callback? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var imageReader: ImageReader? = null

    private var espView: EspView? = null
    private var fabView: TextView? = null
    private var panelView: ScrollView? = null
    private var panelWindowParams: WindowManager.LayoutParams? = null
    private var panelAttached = false
    private var statusText: TextView? = null

    private var screenW = 0
    private var screenH = 0

    @Volatile private var fps = 0
    @Volatile private var totalRed = 0
    @Volatile private var boxes: List<Box> = emptyList()
    @Volatile private var lastImageW = 0
    @Volatile private var lastImageH = 0

    @Volatile var espEnabled = true
    @Volatile var drawLines = true
    @Volatile var drawBoxes = true
    @Volatile var redDiff = 50
    @Volatile var minAreaCells = 4
    @Volatile var thickness = 5f

    private var frameCount = 0
    private var fpsWindowStart = 0L
    private var lastAnalyze = 0L

    private var gridW = 0
    private var gridH = 0
    private var stepUsed = 2
    private var redGrid = BooleanArray(0)
    private var workGrid = BooleanArray(0)
    private var queue = IntArray(0)
    private var rowBuf = ByteArray(0)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null || intent.action != ACTION_START) {
            stopSelf()
            return START_NOT_STICKY
        }
        val code = intent.getIntExtra(EXTRA_CODE, -1)
        @Suppress("DEPRECATION")
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33)
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        else
            intent.getParcelableExtra(EXTRA_DATA)
        if (code == -1 || data == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (isRunning) return START_STICKY

        startAsForeground()
        wm = getSystemService(Context.WINDOW_SERVICE) as WindowManager
        mainHandler = Handler(Looper.getMainLooper())
        analyzeThread = HandlerThread("s2-analyze").also { it.start() }
        analyzeHandler = Handler(analyzeThread!!.looper)

        val mpm = getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
        projection = mpm.getMediaProjection(code, data)
        if (projection == null) {
            stopSelf()
            return START_NOT_STICKY
        }

        updateScreenMetrics()
        setupOverlayViews()

        projectionCallback = object : MediaProjection.Callback() {
            override fun onStop() {
                mainHandler.post { stopSelf() }
            }
        }
        projection?.registerCallback(projectionCallback!!, mainHandler)

        isRunning = true
        createVirtualDisplay()
        return START_STICKY
    }

    private fun startAsForeground() {
        val chId = "s2esp_channel"
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            val ch = NotificationChannel(chId, "S2 ESP Service", NotificationManager.IMPORTANCE_LOW)
            nm.createNotificationChannel(ch)
        }
        val notif = Notification.Builder(this, chId)
            .setContentTitle("S2 ESP Pro")
            .setContentText("ESP и детект запущены")
            .setSmallIcon(android.R.drawable.ic_menu_view)
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
        } else {
            startForeground(1, notif)
        }
    }

    private fun updateScreenMetrics() {
        val b = if (Build.VERSION.SDK_INT >= 30) {
            wm.currentWindowMetrics.bounds
        } else {
            val dm = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            wm.defaultDisplay.getRealMetrics(dm)
            Rect(0, 0, dm.widthPixels, dm.heightPixels)
        }
        screenW = b.width()
        screenH = b.height()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        mainHandler.postDelayed({
            if (!isRunning) return@postDelayed
            updateScreenMetrics()
            val dp = resources.displayMetrics.density
            if (panelAttached && panelView != null && panelWindowParams != null) {
                panelWindowParams!!.width = min((320 * dp).toInt(), (screenW * 0.85f).toInt())
                panelWindowParams!!.height = (screenH * 0.80f).toInt()
                try {
                    wm.updateViewLayout(panelView, panelWindowParams)
                } catch (_: Exception) {}
            }
            recreateVirtualDisplay()
        }, 180L)
    }

    private fun createVirtualDisplay() {
        val proj = projection ?: return
        val ah = analyzeHandler ?: return
        if (screenW <= 0 || screenH <= 0) return
        lastImageW = screenW
        lastImageH = screenH
        val reader = ImageReader.newInstance(screenW, screenH, PixelFormat.RGBA_8888, 2)
        imageReader = reader
        reader.setOnImageAvailableListener({ r ->
            val img = try {
                r.acquireLatestImage()
            } catch (_: Exception) {
                null
            } ?: return@setOnImageAvailableListener
            try {
                processImage(img)
            } catch (_: Exception) {
            } finally {
                img.close()
            }
        }, ah)
        virtualDisplay = proj.createVirtualDisplay(
            "S2ESP",
            screenW,
            screenH,
            resources.displayMetrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
            reader.surface,
            null,
            mainHandler
        )
    }

    private fun recreateVirtualDisplay() {
        try {
            virtualDisplay?.release()
            virtualDisplay = null
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
            imageReader = null
        } catch (_: Exception) {
        }
        createVirtualDisplay()
    }
