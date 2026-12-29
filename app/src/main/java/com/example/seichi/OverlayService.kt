// SPDX-License-Identifier: GPL-3.0-or-later
package com.example.seichi

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.ImageDecoder
import android.graphics.PixelFormat
import android.graphics.Point
import android.hardware.display.DisplayManager
import android.hardware.input.InputManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.view.*
import android.widget.*
import kotlin.math.max
import kotlin.math.min

class OverlayService : Service() {
    private lateinit var wm: WindowManager
    private var frame: FrameLayout? = null
    private var panel: LinearLayout? = null
    private lateinit var image: ImageView
    private lateinit var stretch: FrameLayout   // 幅−/＋で長辺方向だけ伸縮する
    private lateinit var imageParams: WindowManager.LayoutParams
    private var uris: List<Uri> = emptyList()
    private var index = 0
    private var turns = 0
    private var shownTurn = 0
    private var held = 0   // 端末の持ち方 0=縦 1=上が左 3=上が右
    private var side = 1   // 最後に横に構えた向き
    private var lastRotation = 0
    private var shownSide = -1
    private var pending = 0
    private var cached: Bitmap? = null
    private var cachedUri: Uri? = null
    private var landscapeImage = false
    private val handler = Handler(Looper.getMainLooper())
    private var sensor: OrientationEventListener? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private val buttons = ArrayList<Button>()
    private var opacity = 0.5f
    private var adjusting = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel("overlay", "オーバーレイ", NotificationManager.IMPORTANCE_LOW))
        startForeground(1, Notification.Builder(this, "overlay")
            .setSmallIcon(resources.getIdentifier("ic_stat", "drawable", packageName))
            .setContentTitle("画像を重ねて表示中").build())

        @Suppress("DEPRECATION")
        val list = intent?.getParcelableArrayListExtra<Uri>("uris")
        if (list.isNullOrEmpty()) { stopSelf(); return START_NOT_STICKY }
        uris = list
        index = 0
        if (frame == null) { opacity = prefs.getFloat("opacity", 0.5f); lastRotation = rotation; createViews() }
        showImage()
        return START_NOT_STICKY
    }

    // Android 12以降は、不透明度がこの値を超える窓の下へはタッチが届かない
    private val maxAlpha: Float
        get() = if (Build.VERSION.SDK_INT >= 31)
            getSystemService(InputManager::class.java).maximumObscuringOpacityForTouch else 0.8f

    private fun params(w: Int, h: Int, flags: Int) = WindowManager.LayoutParams(
        w, h, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.TRANSLUCENT)

    @SuppressLint("ClickableViewAccessibility")
    private fun createViews() {
        wm = getSystemService(WindowManager::class.java)
        image = ImageView(this).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        stretch = FrameLayout(this).apply { clipChildren = false; addView(image) }
        frame = FrameLayout(this).apply { clipChildren = false; addView(stretch) }
        imageParams = params(0, 0, 0).apply {
            gravity = Gravity.TOP or Gravity.START
            // ステータスバーやノッチを避けず、画面の一番上を0にする
            layoutInDisplayCutoutMode =
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            if (Build.VERSION.SDK_INT >= 30) setFitInsetsTypes(0)
        }
        applyMode()

        // 調整モード: ドラッグで移動、ピンチで拡大縮小
        var lastX = 0f
        var lastY = 0f
        val scaler = ScaleGestureDetector(this,
            object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
                override fun onScale(d: ScaleGestureDetector): Boolean {
                    val s = max(0.2f, min(6f, image.scaleX * d.scaleFactor))
                    image.scaleX = s
                    image.scaleY = s
                    return true
                }
            })
        frame!!.setOnTouchListener { _, e ->
            scaler.onTouchEvent(e)
            if (e.actionMasked == MotionEvent.ACTION_MOVE && e.pointerCount == 1 && !scaler.isInProgress && !lastX.isNaN()) {
                image.translationX += e.rawX - lastX
                image.translationY += e.rawY - lastY
            }
            // 指を離した直後に画像が飛ばないようにする
            if (e.actionMasked == MotionEvent.ACTION_POINTER_UP) {
                lastX = Float.NaN
            } else {
                lastX = e.rawX
                lastY = e.rawY
            }
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL)
                saveAdjust()
            true
        }
        layoutFrame()
        wm.addView(frame, imageParams)
        createPanel()
        prefs.registerOnSharedPreferenceChangeListener(modeListener)
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, null)
        sensor = object : OrientationEventListener(this) {
            override fun onOrientationChanged(o: Int) {
                val q = when (o) { in 250..290 -> 1; in 70..110 -> 3; in 0..20, in 340..359 -> 0; else -> return }
                if (q == pending) return
                pending = q
                handler.removeCallbacks(applyHeld)
                // 画面の回転が先に終わるのを待ち、向きが落ち着いてから反映する
                handler.postDelayed(applyHeld, 500)
            }
        }.also { it.enable() }
    }

    private val applyHeld = Runnable {
        if (pending != held) {
            held = pending
            if (held != 0) side = held
            onTurned()
        }
    }

    private fun fadeIn(delay: Long) {
        image.animate().cancel()
        image.alpha = 0f
        image.animate().alpha(1f).setStartDelay(delay).setDuration(180).start()
    }

    private fun applyMode() {
        var f = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
        if (!adjusting) f = f or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        imageParams.flags = f
        imageParams.alpha = min(opacity, maxAlpha)
        if (frame?.isAttachedToWindow == true) wm.updateViewLayout(frame, imageParams)
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun createPanel() {
        val dp = resources.displayMetrics.density
        val p = params(-2, -2, WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE).apply {
            gravity = Gravity.TOP or Gravity.START
            y = (80 * dp).toInt()
        }
        val m = M3(this)
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = m.round(m.surfaceContainer and 0x00FFFFFF or (0xE6 shl 24), 28)
            setPadding(m.dp(6), m.dp(6), m.dp(6), m.dp(6))
        }
        var row = LinearLayout(this)
        val firstRow = row
        val secondRow = LinearLayout(this)
        val slider = SeekBar(this).apply {
            max = 80
            progress = (opacity * 100).toInt()
            progressTintList = ColorStateList.valueOf(m.primary)
            progressBackgroundTintList = ColorStateList.valueOf(m.container)
            thumbTintList = ColorStateList.valueOf(m.primary)
            minHeight = m.dp(8); maxHeight = m.dp(8)
            setPadding(m.dp(16), m.dp(12), m.dp(16), m.dp(12))
        }
        // 枠なしのボタン。当たり判定は正方形なので、回転しても文字だけが回る
        fun button(label: String, action: (Button) -> Unit) = m.style(Button(this), Color.TRANSPARENT, m.onSurface).apply {
            text = label
            textSize = 13f
            setOnClickListener { action(this) }
            buttons.add(this)
            row.addView(this, LinearLayout.LayoutParams(m.dp(48), m.dp(48)).apply {
                setMargins(m.dp(2), m.dp(2), m.dp(2), m.dp(2))
            })
        }

        // ≡ はドラッグでパネル移動、タップで折りたたみ
        val handle = button("≡") {}
        // 閉じている時は開いた時の約0.7倍(34dp)
        fun setExpanded(open: Boolean) {
            val v = if (open) View.VISIBLE else View.GONE
            slider.visibility = v
            secondRow.visibility = v
            for (i in 1 until firstRow.childCount) firstRow.getChildAt(i).visibility = v
            val size = m.dp(if (open) 48 else 34)
            val margin = m.dp(if (open) 2 else 1)
            handle.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                setMargins(margin, margin, margin, margin)
            }
            handle.textSize = if (open) 13f else 12f
            val pad = m.dp(if (open) 6 else 4)
            box.setPadding(pad, pad, pad, pad)
        }
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var moved = false
        handle.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (moved || dx * dx + dy * dy > 100 * dp) {
                        moved = true
                        p.x = startX + dx.toInt()
                        p.y = startY + dy.toInt()
                        wm.updateViewLayout(box, p)
                    }
                }
                MotionEvent.ACTION_UP -> if (moved) savePanel(p) else setExpanded(slider.visibility != View.VISIBLE)
            }
            true
        }
        button("調整") {
            adjusting = !adjusting
            it.text = if (adjusting) "固定" else "調整"
            applyMode()
        }
        button("次") { index = (index + 1) % uris.size; showImage() }
        button("表示") {
            frame?.visibility = if (frame?.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        button("✕") { stopSelf() }

        // 2段目: 画像の回転と、枠の上下位置の微調整
        row = secondRow
        button("回転") { prefs.edit().putInt("turns:${uris[index]}", (turns + 1) % 4).apply(); showImage() }
        button("枠−") { moveFrame(-2) }
        button("枠＋") { moveFrame(2) }
        button("幅−") { resizeFrame(1) }.setOnLongClickListener { resizeFrame(10); true }
        button("幅＋") { resizeFrame(-1) }.setOnLongClickListener { resizeFrame(-10); true }
        slider.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar, value: Int, fromUser: Boolean) {
                opacity = value / 100f
                prefs.edit().putFloat("opacity", opacity).apply()
                applyMode()
            }
            override fun onStartTrackingTouch(s: SeekBar) {}
            override fun onStopTrackingTouch(s: SeekBar) {}
        })
        box.addView(firstRow)
        box.addView(secondRow)
        box.addView(slider, LinearLayout.LayoutParams((260 * dp).toInt(), -2))
        setExpanded(false)
        restorePanel(p)
        panel = box
        panelParams = p
        wm.addView(box, p)
    }

    private val prefs get() = getSharedPreferences("overlay", MODE_PRIVATE)

    private val rotation: Int
        get() = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).rotation

    // カメラのプレビュー(端末の短辺 × 16:9)の位置を、画面の向きに合わせて決める
    private fun layoutFrame() {
        val size = Point()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size)
        val short = min(size.x, size.y)
        val long = max(size.x, size.y)
        // はみ出さないよう両端を詰める(幅−/幅＋で調整)
        val inset = inset()
        val base = if (is43) short * 4 / 3 else short * 16 / 9
        val length = base - inset * 2
        val top = prefs.getInt(topKey, defaultTop(short)) + inset
        val r = rotation
        val landscape = r == Surface.ROTATION_90 || r == Surface.ROTATION_270
        // 画像は16:9の基準サイズに置き、長辺方向だけを引き伸ばす(高さは変えない)
        val factor = length.toFloat() / base
        stretch.scaleX = if (landscape) factor else 1f
        stretch.scaleY = if (landscape) 1f else factor
        val boxX = when (r) {
            Surface.ROTATION_90 -> top
            Surface.ROTATION_270 -> long - top - length
            else -> 0
        }
        val boxY = when (r) {
            Surface.ROTATION_0 -> top
            Surface.ROTATION_180 -> long - top - length
            else -> 0
        }
        // 窓は画面全体にして、移動・拡大した画像が枠の端で切れないようにする
        imageParams.width = size.x
        imageParams.height = size.y
        imageParams.x = 0
        imageParams.y = 0
        val w = if (landscape) base else short
        val h = if (landscape) short else base
        stretch.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.TOP or Gravity.START).apply {
            leftMargin = boxX + ((if (landscape) length else short) - w) / 2
            topMargin = boxY + ((if (landscape) short else length) - h) / 2
        }
    }

    // 枠の位置と幅は16:9と4:3で別々に保存する
    private val is43 get() = prefs.getBoolean("mode43", false)
    private val topKey get() = if (is43) "top43_v2" else "top169_v2"
    private val insetKey get() = if (is43) "inset43_v2" else "inset169_v2"
    private fun inset() = prefs.getInt(insetKey, 0)
    // Google Pixel(折りたたみ・タブレットを除く)は16:9プレビューの位置が違う
    private val isPixel = Build.MANUFACTURER.equals("Google", true) && Build.MODEL.startsWith("Pixel") &&
            !Build.MODEL.contains("Fold") && !Build.MODEL.contains("Tablet")

    // 上端の初期値。実機の画面・写真から測った値(横幅1080pxに対してPixelは178px)
    private fun defaultTop(short: Int) =
        if (isPixel && !is43) short * 178 / 1080 else (short * 85 + 378) / 756

    // ≡パネルの位置は、画面の縦・横それぞれで記憶する
    private val orientationKey: String
        get() = if (rotation == Surface.ROTATION_90 || rotation == Surface.ROTATION_270) "L" else "P"

    private fun savePanel(p: WindowManager.LayoutParams) {
        prefs.edit().putInt("panelX$orientationKey", p.x).putInt("panelY$orientationKey", p.y).apply()
    }

    private fun restorePanel(p: WindowManager.LayoutParams) {
        val size = Point()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size)
        val d = resources.displayMetrics.density
        val keep = (48 * d).toInt()   // 画面外に出ないように残す幅
        p.x = prefs.getInt("panelX$orientationKey", 0).coerceIn(0, size.x - keep)
        p.y = prefs.getInt("panelY$orientationKey", (80 * d).toInt()).coerceIn(0, size.y - keep)
    }

    private val modeListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "mode43" && frame != null) {
            layoutFrame()
            wm.updateViewLayout(frame, imageParams)
            showImage()
        }
    }

    private fun moveFrame(d: Int) {
        val size = Point()
        @Suppress("DEPRECATION")
        getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY).getRealSize(size)
        prefs.edit().putInt(topKey, prefs.getInt(topKey, defaultTop(min(size.x, size.y))) + d).apply()
        layoutFrame()
        wm.updateViewLayout(frame, imageParams)
    }

    private fun resizeFrame(d: Int) {
        prefs.edit().putInt(insetKey, (inset() + d).coerceIn(-300, 200)).apply()
        layoutFrame()
        wm.updateViewLayout(frame, imageParams)
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            val r = rotation
            if (id != Display.DEFAULT_DISPLAY || r == lastRotation) return
            lastRotation = r
            // 枠と画像の切り替え途中が見えないように一旦消す
            image.alpha = 0f
            layoutFrame()
            wm.updateViewLayout(frame, imageParams)
            // この向きで記憶した位置にパネルを戻す
            panelParams?.let {
                restorePanel(it)
                wm.updateViewLayout(panel, it)
            }
            onTurned()
            fadeIn(250)
        }
    }

    // ボタンの文字と画像を、持ち方に合わせて回す
    private fun onTurned() {
        val angle = 90f * ((held - rotation + 4) % 4)
        buttons.forEach { it.rotation = angle }
        // 画像の向きが変わるときだけ描き直す(拡大・移動の調整を保つ)
        if (landscapeImage && (side - rotation + 4) % 4 != shownSide) { fadeIn(0); showImage() }
    }

    // 移動量は画像の向きを基準に保存する(持ち方が変わっても同じ位置になる)
    private val adjustKey get() = "adj:${if (is43) 43 else 169}:${uris[index]}"

    private fun rotate(x: Float, y: Float, quarter: Int): Pair<Float, Float> = when (quarter % 4) {
        1 -> -y to x
        2 -> -x to -y
        3 -> y to -x
        else -> x to y
    }

    private fun saveAdjust() {
        val (x, y) = rotate(image.translationX, image.translationY, 4 - shownTurn)
        prefs.edit().putString(adjustKey, "${image.scaleX},$x,$y").apply()
    }

    private fun loadAdjust() {
        val v = prefs.getString(adjustKey, null)?.split(",")?.map { it.toFloat() } ?: listOf(1f, 0f, 0f)
        val (x, y) = rotate(v[1], v[2], shownTurn)
        image.scaleX = v[0]; image.scaleY = v[0]
        image.translationX = x; image.translationY = y
    }

    private fun showImage() {
        try {
            val uri = uris[index]
            val bitmap = cached?.takeIf { cachedUri == uri } ?: ImageDecoder.decodeBitmap(
                ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val long = max(info.size.width, info.size.height)
                if (long > 2048) d.setTargetSize(
                    info.size.width * 2048 / long, info.size.height * 2048 / long)
            }
            cached = bitmap
            cachedUri = uri
            landscapeImage = bitmap.width > bitmap.height
            // 横長の画像はスマホを横に構える向き(時計回り90°)に自動で回す
            shownSide = (side - rotation + 4) % 4
            val auto = if (bitmap.width > bitmap.height) (side - rotation + 4) % 4 else 0
            turns = prefs.getInt("turns:$uri", 0)
            shownTurn = (auto + turns) % 4
            val m = Matrix().apply { postRotate(90f * shownTurn) }
            image.setImageBitmap(
                Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true))
            loadAdjust()
        } catch (e: Exception) {
            Toast.makeText(this, "画像を読み込めません。選び直してください", Toast.LENGTH_LONG).show()
        }
    }

    override fun onDestroy() {
        sensor?.disable()
        prefs.unregisterOnSharedPreferenceChangeListener(modeListener)
        handler.removeCallbacks(applyHeld)
        getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener)
        frame?.let { wm.removeView(it) }
        panel?.let { wm.removeView(it) }
        super.onDestroy()
    }
}
