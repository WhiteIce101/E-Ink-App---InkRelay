package dev.inkrelay

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.*
import android.nfc.NfcAdapter
import android.nfc.tech.NfcA
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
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
    private lateinit var textInput: EditText
    private lateinit var textSizeBar: SeekBar
    private lateinit var textSizeLabel: TextView
    private lateinit var posTopBtn: Button
    private lateinit var posMidBtn: Button
    private lateinit var posBotBtn: Button
    private lateinit var textStyleBtn: Button
    private var image: ByteArray? = null
    private var originalPhoto: Bitmap? = null
    private var overlayText = ""
    private var textSizePx = 20f
    private var textPosition = 2 // 0 = top, 1 = center, 2 = bottom
    private var textStyle = 0    // 0 = 黑字白邊, 1 = 白字黑邊, 2 = 白底黑字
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
        textInput = EditText(this).apply {
            hint = "加上文字（選填，可換行）"
            textSize = 14f
            setTextColor(ink)
            setHintTextColor(Color.rgb(120, 140, 136))
            minLines = 1
            maxLines = 3
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.rgb(200, 212, 208))
                cornerRadius = dp(10).toFloat()
            }
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (armed) return
                    overlayText = s?.toString() ?: ""
                    scheduleRender()
                }
            })
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        val textOptRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
        fun textOptButton(title: String, weight: Float, marginEnd: Int) = Button(this).apply {
            text = title
            setTextColor(ink)
            textSize = 13f
            minHeight = dp(38)
            setPadding(0, 0, 0, 0)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.WHITE)
                setStroke(dp(1), Color.rgb(200, 212, 208))
                cornerRadius = dp(10).toFloat()
            }
            textOptRow.addView(this, LinearLayout.LayoutParams(0, dp(38), weight).apply {
                this.marginEnd = dp(marginEnd)
            })
        }
        posTopBtn = textOptButton("上", 1f, 6)
        posMidBtn = textOptButton("中", 1f, 6)
        posBotBtn = textOptButton("下", 1f, 8)
        textStyleBtn = textOptButton("黑字白邊", 1.8f, 0)
        fun refreshTextButtons() {
            val activeBg = Color.rgb(218, 236, 232)
            listOf(posTopBtn, posMidBtn, posBotBtn).forEachIndexed { idx, btn ->
                btn.background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(if (idx == textPosition) activeBg else Color.WHITE)
                    setStroke(dp(1), if (idx == textPosition) teal else Color.rgb(200, 212, 208))
                    cornerRadius = dp(10).toFloat()
                }
            }
            textStyleBtn.text = when (textStyle) {
                0 -> "黑字白邊"
                1 -> "白字黑邊"
                else -> "白底黑字"
            }
        }
        posTopBtn.setOnClickListener { textPosition = 0; refreshTextButtons(); scheduleRender() }
        posMidBtn.setOnClickListener { textPosition = 1; refreshTextButtons(); scheduleRender() }
        posBotBtn.setOnClickListener { textPosition = 2; refreshTextButtons(); scheduleRender() }
        textStyleBtn.setOnClickListener {
            textStyle = (textStyle + 1) % 3
            refreshTextButtons()
            scheduleRender()
        }
        refreshTextButtons()
        val textSizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            page.addView(this, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })
        }
        textSizeLabel = TextView(this).apply {
            text = "字級 ${textSizePx.toInt()}px"
            textSize = 13f
            setTextColor(ink)
            textSizeRow.addView(this, LinearLayout.LayoutParams(dp(78), -2))
        }
        textSizeBar = SeekBar(this).apply {
            max = 38 // 10..48
            progress = (textSizePx - 10f).toInt()
            progressTintList = android.content.res.ColorStateList.valueOf(teal)
            thumbTintList = android.content.res.ColorStateList.valueOf(teal)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                    if (!fromUser || armed) return
                    textSizePx = (10 + value).toFloat()
                    textSizeLabel.text = "字級 ${textSizePx.toInt()}px"
                    scheduleRender()
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                override fun onStopTrackingTouch(seekBar: SeekBar?) {}
            })
            textSizeRow.addView(this, LinearLayout.LayoutParams(0, -2, 1f))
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
        button("測試 NFC 上電門檻", ink).setOnClickListener {
            if (armed) return@setOnClickListener
            if (image == null) {
                status.text = "請先選擇測試圖片。"
                return@setOnClickListener
            }
            val levels = Panel.POWER_THRESHOLDS_UA.map { "$it µA" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("選擇 PW_LV 測試門檻")
                .setItems(levels) { _, level -> startTransfer(level) }
                .setNegativeButton("取消", null)
                .show()
        }
        button("查看上次 NFC 電源狀態", ink).setOnClickListener {
            val trace = getPreferences(MODE_PRIVATE).getString("power_status_trace", "").orEmpty()
            val samples = trace.lineSequence().mapNotNull { line ->
                val time = line.substringBefore(',').toLongOrNull()
                val flags = line.substringAfter(',', "").toIntOrNull()
                if (time == null || flags == null) null else PowerStatusSample(time, flags)
            }.toList()
            val dialog = AlertDialog.Builder(this)
                .setTitle("NFC 電源狀態")
                .setPositiveButton("關閉", null)
            if (samples.isEmpty()) {
                dialog.setMessage("傳送圖片後，這裡會顯示讀到的電源狀態。")
            } else {
                dialog.setMessage("每個點代表一次讀取。1 = 就緒，0 = 未就緒。時間從開始傳送計算。")
                dialog.setView(PowerStatusPlot(this, samples))
            }
            dialog.show()
        }
        button("讀取板上 EEPROM", ink).setOnClickListener {
            if (!armed) scanEeprom()
        }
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
        val textEnabled = !active
        textInput.isEnabled = textEnabled
        textSizeBar.isEnabled = textEnabled
        posTopBtn.isEnabled = textEnabled
        posMidBtn.isEnabled = textEnabled
        posBotBtn.isEnabled = textEnabled
        textStyleBtn.isEnabled = textEnabled
        val textAlpha = if (textEnabled) 1f else 0.4f
        textInput.alpha = textAlpha
        textSizeBar.alpha = textAlpha
        textSizeLabel.alpha = textAlpha
        posTopBtn.alpha = textAlpha
        posMidBtn.alpha = textAlpha
        posBotBtn.alpha = textAlpha
        textStyleBtn.alpha = textAlpha
        send.isEnabled = active || image != null
        send.alpha = if (send.isEnabled) 1f else 0.4f
        send.text = if (active) "取消 NFC 操作" else "用 NFC 傳送"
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
        val photo = originalPhoto
        val text = overlayText
        if (photo == null && text.isBlank()) {
            renderVersion.incrementAndGet()
            image = null
            preview.setImageBitmap(Bitmap.createBitmap(Panel.WIDTH, Panel.HEIGHT, Bitmap.Config.ARGB_8888))
            if (!armed) {
                send.isEnabled = false
                send.alpha = 0.4f
            }
            return
        }
        val currentZoom = zoom
        val currentPanX = panX
        val currentPanY = panY
        val currentTextSize = textSizePx
        val currentTextPos = textPosition
        val currentTextStyle = textStyle
        val version = renderVersion.incrementAndGet()
        worker.execute {
            if (renderVersion.get() != version || isDestroyed) return@execute
            val (bitmap, bytes) = render(photo, currentZoom, currentPanX, currentPanY, text, currentTextSize, currentTextPos, currentTextStyle)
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
                photo to render(photo, 1f, 0f, 0f, overlayText, textSizePx, textPosition, textStyle)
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

    private fun render(
        photo: Bitmap?,
        zoomFactor: Float,
        offsetX: Float,
        offsetY: Float,
        text: String,
        textSize: Float,
        position: Int,
        style: Int
    ): Pair<Bitmap, ByteArray> {
        val w = Panel.WIDTH
        val h = Panel.HEIGHT
        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        val bytes = ByteArray(Panel.SIZE)
        if (photo != null) {
            val baseScale = maxOf(w.toFloat() / photo.width, h.toFloat() / photo.height)
            val scale = baseScale * zoomFactor
            canvas.save()
            canvas.translate((w - photo.width * scale) / 2 + offsetX, (h - photo.height * scale) / 2 + offsetY)
            canvas.scale(scale, scale)
            canvas.drawBitmap(photo, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
            val gray = FloatArray(w * h) {
                val c = bitmap.getPixel(it % w, it / w)
                (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f
            }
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
        } else {
            bytes.fill(0xFF.toByte())
        }
        if (text.isNotBlank()) {
            val overlay = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            val oc = Canvas(overlay)
            val lines = text.trimEnd().split("\n")
            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.textSize = textSize
                typeface = Typeface.DEFAULT_BOLD
                textAlign = Paint.Align.CENTER
                color = if (style == 1) Color.WHITE else Color.BLACK
            }
            val fm = textPaint.fontMetrics
            val lineHeight = fm.descent - fm.ascent
            val totalHeight = lineHeight * lines.size
            val margin = 8f
            val blockTop = when (position) {
                0 -> margin
                1 -> (h - totalHeight) / 2f
                else -> h - totalHeight - margin
            }
            if (style == 2) {
                val maxLineWidth = lines.maxOfOrNull { textPaint.measureText(it) } ?: 0f
                val bgPaint = Paint().apply { color = Color.WHITE }
                val padX = 8f
                val padY = 4f
                val left = (w - maxLineWidth) / 2f - padX
                val right = (w + maxLineWidth) / 2f + padX
                oc.drawRect(left.coerceAtLeast(0f), (blockTop - padY).coerceAtLeast(0f),
                    right.coerceAtMost(w.toFloat()), (blockTop + totalHeight + padY).coerceAtMost(h.toFloat()), bgPaint)
            }
            val strokePaint = if (style == 0 || style == 1) {
                Paint(textPaint).apply {
                    this.style = Paint.Style.STROKE
                    strokeWidth = maxOf(2f, textSize / 5f)
                    strokeJoin = Paint.Join.ROUND
                    color = if (style == 0) Color.WHITE else Color.BLACK
                }
            } else null
            lines.forEachIndexed { idx, line ->
                val y = blockTop + idx * lineHeight - fm.ascent
                strokePaint?.let { oc.drawText(line, w / 2f, y, it) }
                oc.drawText(line, w / 2f, y, textPaint)
            }
            for (i in 0 until w * h) {
                val x = i % w
                val y = i / w
                val c = overlay.getPixel(x, y)
                if (Color.alpha(c) >= 128) {
                    val white = (Color.red(c) + Color.green(c) + Color.blue(c)) / 3f >= 128f
                    bitmap.setPixel(x, y, if (white) Color.WHITE else Color.BLACK)
                    val byteIdx = i / 8
                    val mask = 128 shr (i % 8)
                    bytes[byteIdx] = if (white) {
                        (bytes[byteIdx].toInt() or mask).toByte()
                    } else {
                        (bytes[byteIdx].toInt() and mask.inv()).toByte()
                    }
                }
            }
        }
        return bitmap to bytes
    }

    private fun scanEeprom(expectedId: ByteArray? = null, expectedMemory: ByteArray? = null) {
        val nfc = adapter
        if (nfc == null || !nfc.isEnabled) {
            status.text = "請確認手機支援 NFC 並在設定開啟 NFC。"
            return
        }
        val flags = getPreferences(MODE_PRIVATE).getString("power_status_trace", "").orEmpty()
            .lineSequence().mapNotNull { it.substringAfter(',', "").toIntOrNull() }.toList()
        val token = ++session
        claimed.set(false)
        controls(true)
        status.text = if (expectedId == null) "請將手機貼近 DV4310-EI 以讀取 EEPROM。"
            else "請再次貼近剛才的 DV4310-EI，以寫入電源紀錄。"
        nfc.enableReaderMode(this, { tag ->
            if (session != token || !claimed.compareAndSet(false, true)) return@enableReaderMode
            worker.execute {
                if (session != token) return@execute
                val result = runCatching {
                    check(expectedId == null || expectedId.contentEquals(tag.id)) { "請使用剛才讀取的板子。" }
                    val link = checkNotNull(NfcA.get(tag)) { "找不到 NFC-A" }
                    connected = link
                    link.use {
                        it.connect()
                        val memory = PanelEeprom.read(it)
                        if (expectedMemory == null) memory else {
                            check(session == token && expectedMemory.contentEquals(memory)) {
                                "EEPROM 已變更，請重新讀取。"
                            }
                            PanelEeprom.save(it, memory, flags.first(), flags.last())
                        }
                    }
                }
                connected = null
                runOnUiThread {
                    if (session != token) return@runOnUiThread
                    nfc.disableReaderMode(this)
                    controls(false)
                    val memory = result.getOrElse {
                        status.text = it.message ?: "EEPROM 操作失敗。"
                        return@runOnUiThread
                    }
                    status.text = if (expectedMemory == null) "已讀取 EEPROM。" else "已寫入並驗證 EEPROM 紀錄。"
                    val dialog = AlertDialog.Builder(this)
                        .setTitle("板上 EEPROM")
                        .setMessage(PanelEeprom.describe(memory))
                        .setPositiveButton("關閉", null)
                    if (expectedMemory == null && flags.isNotEmpty() && PanelEeprom.canSave(memory)) {
                        dialog.setNeutralButton("寫入電源紀錄") { _, _ -> scanEeprom(tag.id, memory) }
                    }
                    dialog.show()
                }
            }
        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
    }

    private fun startTransfer(powerLevel: Int? = null) {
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
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val powerTrace = StringBuilder()
                val log: (String) -> Unit = { message ->
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                    android.util.Log.d("InkRelayNfc", "session=$token +${elapsed}ms $message")
                }
                log("transfer started")
                val outcome = runCatching {
                    val link = checkNotNull(NfcA.get(tag)) { "找不到 NFC-A" }
                    connected = link
                    link.use {
                        it.connect()
                        it.timeout = 1500
                        check(it.maxTransceiveLength >= 65) { "手機不支援 65-byte NFC 傳輸" }
                        Panel(log, onPowerStatus = { flags ->
                            val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                            powerTrace.append(elapsed).append(',').append(flags).append('\n')
                        }) { frame ->
                            check(session == token)
                            link.transceive(frame)
                        }.send(bytes, powerLevel) { count, message ->
                            runOnUiThread {
                                if (token == session) {
                                    progress.progress = count
                                    status.text = "$message  ·  $count / ${Panel.COUNT}"
                                }
                            }
                        }
                    }
                }
                outcome.fold(
                    { log("transfer complete") },
                    { log("transfer stopped: ${it.javaClass.simpleName}: ${it.message}") },
                )
                if (powerTrace.isNotEmpty()) {
                    getPreferences(MODE_PRIVATE).edit()
                        .putString("power_status_trace", powerTrace.toString())
                        .apply()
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
