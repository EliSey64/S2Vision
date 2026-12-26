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
        override fun onBind(intent: Intent?): android.os.IBinder? = null
    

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
    
private fun processImage(image: Image) {
    val w = image.width
    val h = image.height
    if (w <= 0 || h <= 0) return
    if (w != screenW || h != screenH) return

    val now = SystemClock.uptimeMillis()
    if (now - lastAnalyze < 30L) return
    lastAnalyze = now
    lastImageW = w
    lastImageH = h

    val plane = image.planes[0]
    val buffer = plane.buffer
    val rowStride = plane.rowStride
    val pixelStride = plane.pixelStride
    if (pixelStride < 3 || rowStride <= 0) return

    val step = if (w * h > 1600000) 3 else 2
    val gw = w / step
    val gh = h / step
    if (gw < 8 || gh < 8) return

    if (gw != gridW || gh != gridH || step != stepUsed) {
        gridW = gw
        gridH = gh
        stepUsed = step
        val n = gw * gh
        redGrid = BooleanArray(n)
        workGrid = BooleanArray(n)
        queue = IntArray(n)
    }
    val red = redGrid
    val work = workGrid
    val q = queue
    java.util.Arrays.fill(red, false)

    if (rowBuf.size < rowStride) rowBuf = ByteArray(rowStride)
    val rowBytes = rowBuf
    var redCount = 0
    val diffMin = redDiff

    for (gy in 0 until gh) {
        val y = gy * step
        val pos = y * rowStride
        if (pos >= buffer.limit()) break
        buffer.position(pos)
        val len = min(rowStride, buffer.limit() - pos)
        buffer.get(rowBytes, 0, len)
        val rowBase = gy * gw
        for (gx in 0 until gw) {
            val x = gx * step
            val off = x * pixelStride
            if (off + 2 >= len) break
            val r = rowBytes[off].toInt() and 0xFF
            if (r < 120) continue
            val g = rowBytes[off + 1].toInt() and 0xFF
            val b = rowBytes[off + 2].toInt() and 0xFF
            if (g > 125 || b > 125) continue
            val diff = r - max(g, b)
            if (diff >= diffMin) {
                red[rowBase + gx] = true
                redCount++
            }
        }
    }
    totalRed = redCount

    java.util.Arrays.fill(work, false)
    if (redCount > 0) {
        for (y in 1 until gh - 1) {
            val rBase = y * gw
            for (x in 1 until gw - 1) {
                if (!red[rBase + x]) continue
                val d0 = (y - 1) * gw + x
                work[d0 - 1] = true
                work[d0] = true
                work[d0 + 1] = true
                val d1 = y * gw + x
                work[d1 - 1] = true
                work[d1] = true
                work[d1 + 1] = true
                val d2 = (y + 1) * gw + x
                work[d2 - 1] = true
                work[d2] = true
                work[d2 + 1] = true
            }
        }
    }

    val minCells = max(1, minAreaCells)
    val found = ArrayList<Box>(16)
    val maxBoxH = h * 0.55f
    val minBoxH = 10f
    val minMapW = w * 0.30f
    val minMapH = h * 0.28f

    for (y in 1 until gh - 1) {
        val rowBase = y * gw
        for (x in 1 until gw - 1) {
            val startIdx = rowBase + x
            if (!work[startIdx]) continue
            var head = 0
            var tail = 0
            q[tail++] = startIdx
            work[startIdx] = false
            var minX = x
            var maxX = x
            var minY = y
            var maxY = y
            var cells = 0

            while (head < tail) {
                val cur = q[head++]
                val cy = cur / gw
                val cx = cur - cy * gw
                cells++
                if (cx < minX) minX = cx
                if (cx > maxX) maxX = cx
                if (cy < minY) minY = cy
                if (cy > maxY) maxY = cy

                for (dy in -1..1) {
                    val ny = cy + dy
                    if (ny <= 0 || ny >= gh - 1) continue
                    val nBase = ny * gw
                    for (dx in -1..1) {
                        val nx = cx + dx
                        if (nx <= 0 || nx >= gw - 1) continue
                        val nIdx = nBase + nx
                        if (work[nIdx]) {
                            work[nIdx] = false
                            q[tail++] = nIdx
                        }
                    }
                }
            }

            if (cells < minCells) continue
            val left = (minX * step).toFloat()
            val right = ((maxX + 1) * step).toFloat()
            val top = (minY * step).toFloat()
            val bottom = ((maxY + 1) * step).toFloat()
            val bw = right - left
            val bh = bottom - top

            if (bh < minBoxH || bh > maxBoxH) continue
            if (bw < 5f) continue
            if (bh < bw * 0.40f || bw > bh * 2.4f) continue
            if (left < minMapW && top < minMapH) continue
            if (bottom < h * 0.09f) continue
            if (top > h * 0.88f) continue

            found.add(Box(left, top, right, bottom, cells))
        }
    }

    found.sortByDescending { it.cells }
    val finalList = if (found.size > 24) found.subList(0, 24) else found
    boxes = ArrayList(finalList)

    frameCount++
    if (fpsWindowStart == 0L) fpsWindowStart = now
    if (now - fpsWindowStart >= 500L) {
        fps = ((frameCount * 1000L) / (now - fpsWindowStart)).toInt()
        frameCount = 0
        fpsWindowStart = now
    }
    espView?.postInvalidate()
}

private fun setupOverlayViews() {
    val dp = resources.displayMetrics.density
    val espParams = WindowManager.LayoutParams(
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.MATCH_PARENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT
    )
    espView = EspView(this)
    wm.addView(espView, espParams)

    val fabSize = (54 * dp).toInt()
    fabView = TextView(this).apply {
        text = "S2"
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTextColor(Color.rgb(0, 230, 118))
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(Color.argb(235, 12, 16, 22))
            setStroke((2 * dp).toInt(), Color.rgb(0, 230, 118))
        }
    }
    val fabParams = WindowManager.LayoutParams(
        fabSize,
        fabSize,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = (50 * dp).toInt()
        y = (180 * dp).toInt()
    }
    var downRawX = 0f
    var downRawY = 0f
    var startX = 0
    var startY = 0
    var moved = false
    fabView?.setOnTouchListener { _, ev ->
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRawX = ev.rawX
                downRawY = ev.rawY
                startX = fabParams.x
                startY = fabParams.y
                moved = false
                true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.rawX - downRawX
                val dy = ev.rawY - downRawY
                if (abs(dx) > 12f || abs(dy) > 12f) moved = true
                fabParams.x = startX + dx.toInt()
                fabParams.y = startY + dy.toInt()
                try {
                    fabView?.let { wm.updateViewLayout(it, fabParams) }
                } catch (_: Exception) {
                }
                true
            }
            MotionEvent.ACTION_UP -> {
                if (!moved) togglePanel()
                true
            }
            else -> false
        }
    }
    wm.addView(fabView, fabParams)

    panelView = buildPanelWindow()
    val panelW = min((320 * dp).toInt(), (screenW * 0.85f).toInt())
    val panelH = (screenH * 0.80f).toInt()
    panelWindowParams = WindowManager.LayoutParams(
        panelW,
        panelH,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply {
        gravity = Gravity.CENTER
    }
}

private fun togglePanel() {
    val pv = panelView ?: return
    val pp = panelWindowParams ?: return
    if (panelAttached) {
        try {
            wm.removeView(pv)
        } catch (_: Exception) {
        }
        panelAttached = false
    } else {
        try {
            wm.addView(pv, pp)
        } catch (_: Exception) {
        }
        panelAttached = true
        updateStatusText()
    }
}

private fun updateStatusText() {
    val st = statusText ?: return
    st.text = "Целей: ${boxes.size} | Красных: ${totalRed} | FPS: $fps"
    if (panelAttached) {
        mainHandler.postDelayed({
            if (panelAttached) updateStatusText()
        }, 400L)
    }
}

    private fun buildPanelWindow(): ScrollView {
        val dp = resources.displayMetrics.density
        val scroll = ScrollView(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 16 * dp
                setColor(Color.argb(245, 10, 14, 20))
                setStroke((2 * dp).toInt(), Color.rgb(0, 230, 118))
            }
            isFillViewport = true
        }
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (14 * dp).toInt())
        }
        scroll.addView(root)

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val title = TextView(this).apply {
            text = "S2 ESP PRO"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(Color.rgb(0, 230, 118))
            typeface = Typeface.DEFAULT_BOLD
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val closeBtn = TextView(this).apply {
            text = "✕"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(Color.WHITE)
            setPadding((12 * dp).toInt(), (4 * dp).toInt(), (12 * dp).toInt(), (4 * dp).toInt())
            setOnClickListener { togglePanel() }
        }
        header.addView(title)
        header.addView(closeBtn)
        root.addView(header)

        fun addSwitch(label: String, initial: Boolean, onChange: (Boolean) -> Unit) {
            val sw = Switch(this).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(Color.WHITE)
                isChecked = initial
                setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
            }
            root.addView(sw)
        }

        addSwitch("ESP включён", espEnabled) { espEnabled = it }
        addSwitch("Линии к центру", drawLines) { drawLines = it }
        addSwitch("Коробки (Box)", drawBoxes) { drawBoxes = it }

        fun addSlider(label: String, maxVal: Int, initProgress: Int, fmt: (Int) -> String, onChange: (Int) -> Unit) {
            val tv = TextView(this).apply {
                text = "$label: ${fmt(initProgress)}"
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setTextColor(Color.rgb(200, 230, 210))
                setPadding(0, (6 * dp).toInt(), 0, 0)
            }
            val sb = SeekBar(this).apply {
                this.max = maxVal
                progress = initProgress.coerceIn(0, maxVal)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        tv.text = "$label: ${fmt(progress)}"
                        onChange(progress)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {}
                })
            }
            root.addView(tv)
            root.addView(sb)
        }

        addSlider("Порог красного (R-G/B)", 100, redDiff - 25, { (it + 25).toString() }) {
        redDiff = it + 25
        }
        addSlider("Мин. размер", 40, minAreaCells, { it.toString() }) {
            minAreaCells = max(1, it)
        }
        addSlider("Толщина линий", 12, thickness.toInt() - 2, { (it + 2).toString() }) {
            thickness = (it + 2).toFloat()
        }
        statusText = TextView(this).apply {
            text = "Целей: 0 | Красных: 0 | FPS: 0"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setTextColor(Color.rgb(160, 255, 200))
            setPadding(0, (10 * dp).toInt(), 0, (6 * dp).toInt())
        }
        root.addView(statusText)

        val stopBtn = Button(this).apply {
            text = "ОСТАНОВИТЬ ESP"
            setTextColor(Color.WHITE)
            background = GradientDrawable().apply {
                cornerRadius = 8 * dp
                setColor(Color.rgb(180, 30, 40))
            }
            setOnClickListener { stopSelf() }
        }
        root.addView(stopBtn)

        return scroll
    }

    inner class EspView(context: Context) : View(context) {
        private val paintBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val paintLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(190, 255, 230, 0)
            strokeWidth = 2.5f
        }
        private val paintText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 26f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        private val paintHud = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(0, 230, 118)
            textSize = 30f
            typeface = Typeface.DEFAULT_BOLD
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
        }
        private val paintCross = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(200, 0, 230, 118)
            strokeWidth = 2f
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val vw = width.toFloat()
            val vh = height.toFloat()
            if (vw <= 0f || vh <= 0f) return

            val iw = lastImageW.toFloat()
            val ih = lastImageH.toFloat()
            val sx = if (iw > 0f) vw / iw else 1f
            val sy = if (ih > 0f) vh / ih else 1f

            val cx = vw * 0.5f
            val cy = vh * 0.5f

            canvas.drawCircle(cx, cy, 6f, paintCross)
            canvas.drawLine(cx - 14f, cy, cx + 14f, cy, paintCross)
            canvas.drawLine(cx, cy - 14f, cx, cy + 14f, paintCross)

            val hud = "FPS: $fps | Целей: ${boxes.size} | Красных: $totalRed"
            canvas.drawText(hud, 24f, 42f, paintHud)

            if (!espEnabled) return

            val boxesNow = boxes
            for (b in boxesNow) {
                val left = b.left * sx
                val top = b.top * sy
                val right = b.right * sx
                val bottom = b.bottom * sy
                val bw = right - left
                val bh = bottom - top
                if (bw < 4f || bh < 8f) continue

                if (drawLines) {
                    canvas.drawLine(cx, vh, (left + right) * 0.5f, top, paintLine)
                }

                if (drawBoxes) {
                    paintBox.strokeWidth = thickness
                    paintBox.color = Color.rgb(0, 230, 118)
                    val cl = min(min(bw, bh) * 0.28f, 32f).coerceAtLeast(8f)

                    canvas.drawLine(left, top, left + cl, top, paintBox)
                    canvas.drawLine(left, top, left, top + cl, paintBox)

                    canvas.drawLine(right, top, right - cl, top, paintBox)
                    canvas.drawLine(right, top, right, top + cl, paintBox)

                    canvas.drawLine(left, bottom, left + cl, bottom, paintBox)
                    canvas.drawLine(left, bottom, left, bottom - cl, paintBox)

                    canvas.drawLine(right, bottom, right - cl, bottom, paintBox)
                    canvas.drawLine(right, bottom, right, bottom - cl, paintBox)

                    paintBox.color = Color.argb(90, 0, 230, 118)
                    paintBox.strokeWidth = 1.5f
                    canvas.drawRect(left, top, right, bottom, paintBox)
                }

                val estDist = (1.45f * vh / bh).toInt().coerceIn(1, 999)
                val label = "~${estDist}м"
                val tw = paintText.measureText(label)
                canvas.drawText(label, (left + right) * 0.5f - tw * 0.5f, bottom + 28f, paintText)
            }
        }
    }

    override fun onDestroy() {
        isRunning = false
        panelAttached = false
        try {
            if (panelView != null) wm.removeView(panelView)
        } catch (_: Exception) {
        }
        try {
            if (fabView != null) wm.removeView(fabView)
        } catch (_: Exception) {
        }
        try {
            if (espView != null) wm.removeView(espView)
        } catch (_: Exception) {
        }
        try {
            virtualDisplay?.release()
            imageReader?.setOnImageAvailableListener(null, null)
            imageReader?.close()
        } catch (_: Exception) {
        }
        try {
            if (projectionCallback != null) projection?.unregisterCallback(projectionCallback!!)
            projection?.stop()
        } catch (_: Exception) {
        }
        try {
            analyzeThread?.quitSafely()
        } catch (_: Exception) {
        }
        super.onDestroy()
    }
}
    
