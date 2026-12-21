package dev.inkrelay

import android.app.Activity
import android.content.Intent
import android.graphics.*
import android.nfc.NfcAdapter
import android.nfc.tech.NfcA
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private val worker = Executors.newSingleThreadExecutor()
    private val claimed = AtomicBoolean()
    private val adapter by lazy { NfcAdapter.getDefaultAdapter(this) }
    private lateinit var preview: ImageView
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var choose: Button
    private lateinit var send: Button
    private lateinit var fitBtn: Button
    private lateinit var fillBtn: Button
    private lateinit var centerBtn: Button
    private lateinit var zoomBar: SeekBar
    private lateinit var zoomLabel: TextView
    private var image: ByteArray? = null
    private var originalPhoto: Bitmap? = null
    private var zoom = 1f       // 1f = base cover/fill scale (or fit scale)
    private var panX = 0f       // offset in target 264x176 px
    private var panY = 0f
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isScaling = false
    private val renderVersion = AtomicInteger(0)
    private val minZoom = 0.2f
    private val maxZoom = 4.0f
    @Volatile private var session = 0
    @Volatile private var connected: NfcA? = null
    private var armed = false
    private val ink = Color.rgb(22, 43, 43)
    private val teal = Color.rgb(0, 106, 95)
    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(32), dp(24), dp(32))
        }
        val scroll = ScrollView(this).apply {
            setBackgroundColor(Color.rgb(244, 247, 244))
            addView(page)
        }
        scroll.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }
        setContentView(scroll)
        fun label(title: String, size: Float) = TextView(this).apply {
            text = title
            textSize = size
            setTextColor(ink)
            page.addView(this)
        }
        label("Ink Relay", 34f).setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        label("DV4310-EI   /   264 × 176", 15f).setTextColor(teal)
        val panel = FrameLayout(this).apply {
            setBackgroundColor(Color.WHITE)
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(0, dp(24), 0, dp(20))
            })
        }
        TextView(this).apply {
            text = "選擇相片以預覽黑白畫面"
            gravity = Gravity.CENTER
            setTextColor(ink)
            panel.addView(this, -1, -1)
        }
        preview = ImageView(this).apply {
            contentDescription = "電子紙預覽"
            adjustViewBounds = true
            setImageBitmap(Bitmap.createBitmap(264, 176, Bitmap.Config.ARGB_8888))
            panel.addView(this, -1, -2)
        }
        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val nextZoom = (zoom * detector.scaleFactor).coerceIn(minZoom, maxZoom)
                val factor = nextZoom / zoom
                zoom = nextZoom
                // Keep zoom anchored around center of preview
                panX *= factor
                panY *= factor
                syncZoomUi()
                scheduleRender()
                return true
            }

            override fun onScaleEnd(detector: ScaleGestureDetector) {
                isScaling = false
            }
        })
        preview.setOnTouchListener { view, event ->
            if (armed || originalPhoto == null) return@setOnTouchListener false
            scaleDetector.onTouchEvent(event)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    lastTouchX = event.x
                    lastTouchY = event.y
                }
                MotionEvent.ACTION_MOVE -> {
                    if (!isScaling && !scaleDetector.isInProgress && view.width > 0) {
                        val toPanel = Panel.WIDTH.toFloat() / view.width
                        panX += (event.x - lastTouchX) * toPanel
                        panY += (event.y - lastTouchY) * toPanel
                        lastTouchX = event.x
                        lastTouchY = event.y
                        scheduleRender()
                    }
                }
                MotionEvent.ACTION_POINTER_UP -> {
                    val remaining = if (event.actionIndex == 0) 1 else 0
                    if (remaining < event.pointerCount) {
                        lastTouchX = event.getX(remaining)
                        lastTouchY = event.getY(remaining)
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    view.parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            true
        }
        val modeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        fun smallButton(title: String, marginEnd: Int) = Button(this).apply {
            text = title
            setTextColor(ink)
            textSize = 13f
            minHeight = dp(40)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.rgb(200, 212, 208))
                cornerRadius = dp(10).toFloat()
            }
            modeRow.addView(this, LinearLayout.LayoutParams(0, dp(40), 1f).apply {
                this.marginEnd = dp(marginEnd)
            })
        }
        fitBtn = smallButton("完整適應", 8)
        fillBtn = smallButton("填滿裁切", 8)
        centerBtn = smallButton("置中", 0)
        fitBtn.setOnClickListener { applyFitMode() }
        fillBtn.setOnClickListener { applyFillMode() }
        centerBtn.setOnClickListener {
            panX = 0f
            panY = 0f
            scheduleRender()
        }
        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        zoomLabel = TextView(this).apply {
            text = "縮放 100%"
            textSize = 13f
            setTextColor(ink)
            zoomRow.addView(this, LinearLayout.LayoutParams(dp(78), -2))
        }
        zoomBar = SeekBar(this).apply {
            max = ((maxZoom - minZoom) * 100).toInt()
            progress = ((1f - minZoom) * 100).toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(teal)
            thumbTintList = android.content.res.ColorStateList.valueOf(teal)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser || originalPhoto == null || armed) return
                    val nextZoom = (minZoom + value / 100f).coerceIn(minZoom, maxZoom)
                    val factor = nextZoom / zoom
                    zoom = nextZoom
                    panX *= factor
                    panY *= factor
                    zoomLabel.text = "縮放 ${(zoom * 100).toInt()}%"
                    scheduleRender()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
            zoomRow.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
        }
        fun button(title: String, color: Int) = Button(this).apply {
            text = title
            setTextColor(Color.WHITE)
            textSize = 17f
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(color)
                cornerRadius = dp(12).toFloat()
            }
            page.addView(this, LinearLayout.LayoutParams(-1, dp(54)).apply { bottomMargin = dp(12) })
        }
        choose = button("從相簿選圖", ink)
        choose.setOnClickListener {
            startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                type = "image/*"
                addCategory(Intent.CATEGORY_OPENABLE)
            }, 1)
        }
        send = button("用 NFC 傳送", teal)
        send.setOnClickListener { if (armed) cancel() else startTransfer() }
        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = Panel.COUNT
            progressTintList = android.content.res.ColorStateList.valueOf(teal)
            page.addView(this, -1, dp(20))
        }
        status = label("選擇相片後，可拖曳或雙指縮放調整構圖。", 16f)
        controls(false)
    }

    private fun controls(active: Boolean) {
        armed = active
        val hasPhoto = originalPhoto != null
        choose.isEnabled = !active
        fitBtn.isEnabled = !active && hasPhoto
        fillBtn.isEnabled = !active && hasPhoto
        centerBtn.isEnabled = !active && hasPhoto
        zoomBar.isEnabled = !active && hasPhoto
        val editAlpha = if (!active && hasPhoto) 1f else 0.4f
        fitBtn.alpha = editAlpha
        fillBtn.alpha = editAlpha
        centerBtn.alpha = editAlpha
        zoomBar.alpha = editAlpha
        zoomLabel.alpha = editAlpha
        send.isEnabled = image != null
        send.alpha = if (send.isEnabled) 1f else 0.4f
        send.text = if (active) "取消傳送" else "用 NFC 傳送"
        window.decorView.keepScreenOn = active
    }

    private fun syncZoomUi() {
        val pct = (zoom * 100).toInt()
        zoomLabel.text = "縮放 $pct%"
        zoomBar.progress = ((zoom - minZoom) * 100).toInt().coerceIn(0, zoomBar.max)
    }

    private fun applyFitMode() {
        val photo = originalPhoto ?: return
        val cover = maxOf(Panel.WIDTH.toFloat() / photo.width, Panel.HEIGHT.toFloat() / photo.height)
        val fit = minOf(Panel.WIDTH.toFloat() / photo.width, Panel.HEIGHT.toFloat() / photo.height)
        zoom = (fit / cover).coerceIn(minZoom, maxZoom)
        panX = 0f
        panY = 0f
        syncZoomUi()
        scheduleRender()
    }

    private fun applyFillMode() {
        zoom = 1f
        panX = 0f
        panY = 0f
        syncZoomUi()
        scheduleRender()
    }

    private fun scheduleRender() {
        val photo = originalPhoto ?: return
        val currentZoom = zoom
        val currentPanX = panX
        val currentPanY = panY
        val version = renderVersion.incrementAndGet()
        worker.execute {
            if (renderVersion.get() != version || isDestroyed) return@execute
            val (bitmap, bytes) = render(photo, currentZoom, currentPanX, currentPanY)
            runOnUiThread {
                if (isDestroyed || renderVersion.get() != version) return@runOnUiThread
                preview.setImageBitmap(bitmap)
                image = bytes
                if (!armed) {
                    send.isEnabled = true
                    send.alpha = 1f
                }
            }
        }
    }

    override fun onActivityResult(request: Int, result: Int, data: Intent?) {
        super.onActivityResult(request, result, data)
        if (request != 1 || result != RESULT_OK) return
        val uri = data?.data ?: return
        image = null
        originalPhoto = null
        controls(false)
        choose.isEnabled = false
        status.text = "正在轉換圖片…"
        progress.progress = 0
        worker.execute {
            val loaded = runCatching {
                val source = ImageDecoder.createSource(contentResolver, uri)
                val photo = ImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                    decoder.setAllocator(ImageDecoder.ALLOCATOR_SOFTWARE)
                    decoder.setTargetSampleSize(maxOf(1, maxOf(info.size.width, info.size.height) / 1280))
                }
                photo to render(photo, 1f, 0f, 0f)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loaded.onSuccess { (photo, result) ->
                    val (bitmap, bytes) = result
                    originalPhoto = photo
                    zoom = 1f
                    panX = 0f
                    panY = 0f
                    syncZoomUi()
                    preview.setImageBitmap(bitmap)
                    image = bytes
                    status.text = "可拖曳、雙指縮放或切換「完整適應／填滿裁切」。就緒後按傳送並貼近 NFC 線圈。"
                }.onFailure { status.text = "圖片讀取失敗，請選另一張相片。" }
                controls(false)
            }
        }
    }

    private fun render(photo: Bitmap, zoomFactor: Float, offsetX: Float, offsetY: Float): Pair<Bitmap, ByteArray> {
        val w = Panel.WIDTH
        val h = Panel.HEIGHT
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val baseScale = maxOf(w.toFloat() / photo.width, h.toFloat() / photo.height)
        val scale = baseScale * zoomFactor
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        canvas.translate((w - photo.width * scale) / 2 + offsetX, (h - photo.height * scale) / 2 + offsetY)
        canvas.scale(scale, scale)
        canvas.drawBitmap(photo, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
        val gray = FloatArray(w * h) {
            val c = bitmap.getPixel(it % w, it / w)
            (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f
        }
        val bytes = ByteArray(Panel.SIZE)
        for (i in gray.indices) {
            val x = i % w
            val white = gray[i] >= 128
            bitmap.setPixel(x, i / w, if (white) Color.WHITE else Color.BLACK)
            if (white) bytes[i / 8] = (bytes[i / 8].toInt() or (128 shr (i % 8))).toByte()
            val error = (gray[i] - if (white) 255 else 0) / 16f
            if (x < w - 1) gray[i + 1] += error * 7
            if (i + w < gray.size) {
                if (x > 0) gray[i + w - 1] += error * 3
                gray[i + w] += error * 5
                if (x < w - 1) gray[i + w + 1] += error
            }
        }
        return bitmap to bytes
    }

    private fun startTransfer() {
        val bytes = image ?: return
        val nfc = adapter
        if (nfc == null || !nfc.isEnabled) {
            status.text = "請確認手機支援 NFC 並在設定開啟 NFC。"
            return
        }
        val token = ++session
        claimed.set(false)
        controls(true)
        progress.progress = 0
        status.text = "請將手機貼近 DV4310-EI 線圈，直到傳送完成。"
        nfc.enableReaderMode(this, { tag ->
            if (session != token || !claimed.compareAndSet(false, true)) return@enableReaderMode
            worker.execute {
                if (session != token) return@execute
                val outcome = runCatching {
                    val link = checkNotNull(NfcA.get(tag)) { "找不到 NFC-A" }
                    connected = link
                    link.use {
                        it.connect()
                        it.timeout = 1500
                        check(it.maxTransceiveLength >= 65) { "手機不支援 65-byte NFC 傳輸" }
                        Panel { frame ->
                            check(session == token)
                            link.transceive(frame)
                        }.send(bytes) { count, message ->
                            runOnUiThread {
                                if (token == session) {
                                    progress.progress = count
                                    status.text = "$message  ·  $count / ${Panel.COUNT}"
                                }
                            }
                        }
                    }
                }
                connected = null
                runOnUiThread {
                    if (session != token) return@runOnUiThread
                    nfc.disableReaderMode(this)
                    controls(false)
                    status.text = outcome.fold({ "97 包均經 MCU 確認，請確認面板畫面。" },
                        { "已送 ${progress.progress} 包 · ${it.message ?: it.javaClass.simpleName}。移開手機後重試。" })
                }
            }
        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
    }

    private fun cancel() {
        session++
        adapter?.disableReaderMode(this)
        runCatching { connected?.close() }
        controls(false)
        status.text = "已取消。請先移開手機再重試。"
    }

    override fun onPause() {
        if (armed) cancel()
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
