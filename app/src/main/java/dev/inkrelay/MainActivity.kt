package dev.inkrelay

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.nfc.NfcAdapter
import android.nfc.tech.NfcA
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.widget.*
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : Activity() {
    private enum class Page(val title: String, val subtitle: String) {
        HOME("Ink Relay", "DV4310-EI · 264 × 176"),
        TEXT("文字輸入", "排版並傳送文字至電子紙"),
        IMAGE("圖片輸入", "選取相片、縮放與裁切"),
        DEBUG("除錯與紀錄", "電源測試、圖表、EEPROM 與 Log"),
    }

    private val worker = Executors.newSingleThreadExecutor()
    private val claimed = AtomicBoolean()
    private val adapter by lazy { NfcAdapter.getDefaultAdapter(this) }

    // Palette
    private val bgColor = Color.rgb(242, 246, 244)
    private val surfaceColor = Color.WHITE
    private val borderColor = Color.rgb(212, 224, 219)
    private val ink = Color.rgb(22, 43, 43)
    private val muted = Color.rgb(92, 114, 110)
    private val teal = Color.rgb(0, 106, 95)
    private val tealSoft = Color.rgb(220, 238, 234)
    private val warn = Color.rgb(181, 71, 8)
    private val codeBg = Color.rgb(246, 248, 247)

    // Navigation & chrome
    private var currentPage = Page.HOME
    private lateinit var backBtn: View
    private lateinit var topTitle: TextView
    private lateinit var topSubtitle: TextView
    private lateinit var menuBtn: View
    private lateinit var drawerOverlay: FrameLayout
    private lateinit var drawerPanel: LinearLayout
    private val drawerItems = mutableMapOf<Page, TextView>()
    private val pageContainers = mutableMapOf<Page, ScrollView>()
    private var drawerOpen = false

    // Shared synced UI widgets
    private val sendButtons = mutableListOf<Button>()
    private val progressBars = mutableListOf<ProgressBar>()
    private val statusLabels = mutableListOf<TextView>()
    private var currentProgress = 0
    private var currentStatus = "選擇相片或輸入文字，準備就緒後用 NFC 傳送。"

    // Home widgets
    private lateinit var homePreviewThumb: ImageView
    private lateinit var homeSummaryTitle: TextView
    private lateinit var homeSummaryDetail: TextView
    private lateinit var homeSummaryCard: LinearLayout

    // Text page widgets
    private lateinit var textPreview: ImageView
    private lateinit var textPlaceholder: TextView
    private lateinit var textInput: EditText
    private lateinit var clearTextBtn: Button
    private lateinit var textOverlayHint: TextView
    private lateinit var textSizeBar: SeekBar
    private lateinit var textSizeLabel: TextView
    private lateinit var checkInInput: EditText
    private lateinit var checkInCountLabel: TextView
    private lateinit var checkInBtn: Button
    private val posButtons = mutableListOf<Button>()
    private val styleButtons = mutableListOf<Button>()

    // Image page widgets
    private lateinit var imagePreview: ImageView
    private lateinit var imagePlaceholder: TextView
    private lateinit var chooseBtn: Button
    private lateinit var removeImageBtn: Button
    private lateinit var fitBtn: Button
    private lateinit var fillBtn: Button
    private lateinit var centerBtn: Button
    private lateinit var zoomBar: SeekBar
    private lateinit var zoomLabel: TextView
    private lateinit var imageTextHint: TextView

    // Debug page widgets
    private lateinit var powerTestBtn: Button
    private lateinit var eepromBtn: Button
    private lateinit var powerPlotContainer: FrameLayout
    private lateinit var logTextView: TextView
    private lateinit var logScrollView: ScrollView
    private val logLines = ArrayDeque<String>()
    private val maxLogLines = 250

    // App state
    private var image: ByteArray? = null
    private var originalPhoto: Bitmap? = null
    private var latestPreviewBitmap: Bitmap? = null
    private var overlayText = ""
    private var textSizePx = 20f
    private var textPosition = 2 // 0 = top, 1 = center, 2 = bottom
    private var textStyle = 0    // 0 = 黑字白邊, 1 = 白字黑邊
    private var zoom = 1f
    private var panX = 0f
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
    private var holdingPower = false

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()
    private fun dpf(n: Float) = n * resources.displayMetrics.density

    private fun roundedBg(fill: Int, stroke: Int? = null, radiusDp: Int = 14) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = dpf(radiusDp.toFloat())
            if (stroke != null) setStroke(dp(1), stroke)
        }

    private fun makeCard(parent: LinearLayout, marginBottomDp: Int = 14, padDp: Int = 16) =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = roundedBg(surfaceColor, borderColor, 16)
            setPadding(dp(padDp), dp(padDp), dp(padDp), dp(padDp))
            elevation = dpf(1f)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(marginBottomDp)
            })
        }

    private fun sectionTitle(parent: LinearLayout, text: String, marginBottomDp: Int = 10) =
        TextView(this).apply {
            this.text = text
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(marginBottomDp)
            })
        }

    private fun helperText(parent: LinearLayout, text: String, marginBottomDp: Int = 0) =
        TextView(this).apply {
            this.text = text
            textSize = 13f
            setTextColor(muted)
            parent.addView(this, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(marginBottomDp)
            })
        }

    private fun primaryButton(parent: LinearLayout, label: String, color: Int, marginBottomDp: Int = 0) =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(color, null, 12)
            stateListAnimator = null
            parent.addView(this, LinearLayout.LayoutParams(-1, dp(48)).apply {
                bottomMargin = dp(marginBottomDp)
            })
        }

    private fun outlinedButton(label: String, textColor: Int = ink) =
        Button(this).apply {
            text = label
            isAllCaps = false
            setTextColor(textColor)
            textSize = 13f
            minHeight = dp(40)
            setPadding(dp(10), 0, dp(10), 0)
            background = roundedBg(surfaceColor, borderColor, 10)
            stateListAnimator = null
        }

    private fun addTransferCard(parent: LinearLayout) {
        val card = makeCard(parent, marginBottomDp = 12, padDp = 14)
        val send = primaryButton(card, "用 NFC 傳送", teal, marginBottomDp = 10)
        send.setOnClickListener { if (armed) cancel() else startTransfer() }
        sendButtons.add(send)

        val bar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = Panel.COUNT
            progress = currentProgress
            progressTintList = ColorStateList.valueOf(teal)
            progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(225, 233, 230))
        }
        card.addView(bar, LinearLayout.LayoutParams(-1, dp(14)).apply {
            bottomMargin = dp(8)
        })
        progressBars.add(bar)

        val statusView = TextView(this).apply {
            text = currentStatus
            textSize = 13f
            setTextColor(muted)
        }
        card.addView(statusView, LinearLayout.LayoutParams(-1, -2))
        statusLabels.add(statusView)
    }

    private fun buildPreviewFrame(parent: LinearLayout, placeholderText: String): Pair<ImageView, TextView> {
        val frame = FrameLayout(this).apply {
            background = roundedBg(Color.WHITE, borderColor, 12)
            clipToOutline = true
            setPadding(dp(1), dp(1), dp(1), dp(1))
            parent.addView(this, LinearLayout.LayoutParams(-1, -2))
        }
        val placeholder = TextView(this).apply {
            text = placeholderText
            textSize = 14f
            gravity = Gravity.CENTER
            setTextColor(muted)
            frame.addView(this, FrameLayout.LayoutParams(-1, -1))
        }
        val preview = ImageView(this).apply {
            adjustViewBounds = true
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(latestPreviewBitmap ?: blankBitmap())
            frame.addView(this, FrameLayout.LayoutParams(-1, -2))
        }
        return preview to placeholder
    }

    private fun blankBitmap() =
        Bitmap.createBitmap(Panel.WIDTH, Panel.HEIGHT, Bitmap.Config.ARGB_8888)

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)

        val root = FrameLayout(this).apply {
            setBackgroundColor(bgColor)
        }
        root.setOnApplyWindowInsetsListener { view, insets ->
            view.setPadding(0, insets.systemWindowInsetTop, 0, insets.systemWindowInsetBottom)
            insets
        }

        val shell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        root.addView(shell, FrameLayout.LayoutParams(-1, -1))

        // Top Bar
        shell.addView(buildTopBar(), LinearLayout.LayoutParams(-1, dp(64)))
        shell.addView(View(this).apply { setBackgroundColor(borderColor) },
            LinearLayout.LayoutParams(-1, dp(1)))

        // Page Host
        val contentHost = FrameLayout(this)
        shell.addView(contentHost, LinearLayout.LayoutParams(-1, 0, 1f))

        buildHomePage(contentHost)
        buildTextPage(contentHost)
        buildImagePage(contentHost)
        buildDebugPage(contentHost)

        // Slide-out Navigation Drawer Overlay
        buildDrawer(root)

        setContentView(root)
        showPage(Page.HOME)
        refreshTextOptionButtons()
        updatePreviewsPlaceholder()
        controls(false)
    }

    private fun buildTopBar(): LinearLayout {
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(surfaceColor)
            setPadding(dp(12), dp(8), dp(10), dp(8))
        }

        backBtn = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                strokeWidth = dpf(2.2f)
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                style = Paint.Style.STROKE
            }
            override fun onDraw(canvas: Canvas) {
                val cx = width / 2f
                val cy = height / 2f
                val s = dpf(7f)
                canvas.drawLine(cx + s, cy, cx - s, cy, p)
                canvas.drawLine(cx - s, cy, cx - s + dpf(6f), cy - dpf(6f), p)
                canvas.drawLine(cx - s, cy, cx - s + dpf(6f), cy + dpf(6f), p)
            }
        }.apply {
            contentDescription = "返回首頁"
            background = roundedBg(Color.TRANSPARENT, null, 22)
            setOnClickListener {
                if (armed) cancel() else showPage(Page.HOME)
            }
        }
        bar.addView(backBtn, LinearLayout.LayoutParams(dp(42), dp(42)).apply {
            marginEnd = dp(4)
        })

        val titleStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), 0, dp(8), 0)
        }
        topTitle = TextView(this).apply {
            text = Page.HOME.title
            textSize = 21f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }
        topSubtitle = TextView(this).apply {
            text = Page.HOME.subtitle
            textSize = 12f
            setTextColor(teal)
        }
        titleStack.addView(topTitle)
        titleStack.addView(topSubtitle)
        bar.addView(titleStack, LinearLayout.LayoutParams(0, -2, 1f))

        menuBtn = object : View(this) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = ink
                strokeWidth = dpf(2.4f)
                strokeCap = Paint.Cap.ROUND
            }
            override fun onDraw(canvas: Canvas) {
                val left = width * 0.25f
                val right = width * 0.75f
                val cy = height / 2f
                val gap = dpf(6.5f)
                canvas.drawLine(left, cy - gap, right, cy - gap, p)
                canvas.drawLine(left, cy, right, cy, p)
                canvas.drawLine(left, cy + gap, right, cy + gap, p)
            }
        }.apply {
            contentDescription = "開啟選單"
            setOnClickListener { toggleDrawer(true) }
        }
        bar.addView(menuBtn, LinearLayout.LayoutParams(dp(44), dp(44)))

        return bar
    }

    private fun buildDrawer(root: FrameLayout) {
        drawerOverlay = FrameLayout(this).apply {
            visibility = View.GONE
            setBackgroundColor(Color.argb(95, 16, 28, 28))
            setOnClickListener { toggleDrawer(false) }
        }
        drawerPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(surfaceColor)
            setPadding(dp(18), dp(24), dp(18), dp(24))
            elevation = dpf(8f)
            isClickable = true
        }
        val header = TextView(this).apply {
            text = "Ink Relay"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }
        drawerPanel.addView(header)
        val sub = TextView(this).apply {
            text = "DV4310-EI · 264 × 176"
            textSize = 12f
            setTextColor(teal)
        }
        drawerPanel.addView(sub, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(20)
        })
        drawerPanel.addView(View(this).apply { setBackgroundColor(borderColor) },
            LinearLayout.LayoutParams(-1, dp(1)).apply { bottomMargin = dp(12) })

        val navEntries = listOf(
            Page.HOME to "首頁",
            Page.TEXT to "文字輸入",
            Page.IMAGE to "圖片輸入",
            Page.DEBUG to "除錯與紀錄",
        )
        navEntries.forEach { (page, label) ->
            val item = TextView(this).apply {
                text = label
                textSize = 16f
                setTextColor(ink)
                gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setOnClickListener {
                    toggleDrawer(false)
                    if (!armed || page == currentPage) {
                        showPage(page)
                    } else {
                        Toast.makeText(this@MainActivity, "NFC 操作進行中，請先取消或等待完成。", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            drawerPanel.addView(item, LinearLayout.LayoutParams(-1, dp(48)).apply {
                bottomMargin = dp(6)
            })
            drawerItems[page] = item
        }

        drawerPanel.addView(View(this), LinearLayout.LayoutParams(-1, 0, 1f))
        drawerPanel.addView(TextView(this).apply {
            text = "v0.1 · NFC e-Paper Controller"
            textSize = 11f
            setTextColor(muted)
        })

        drawerOverlay.addView(drawerPanel, FrameLayout.LayoutParams(dp(256), -1, Gravity.END))
        root.addView(drawerOverlay, FrameLayout.LayoutParams(-1, -1))
    }

    private fun toggleDrawer(open: Boolean) {
        if (drawerOpen == open) return
        drawerOpen = open
        val panelWidth = dp(256).toFloat()
        if (open) {
            drawerOverlay.visibility = View.VISIBLE
            drawerOverlay.alpha = 0f
            drawerPanel.translationX = panelWidth
            drawerOverlay.animate().alpha(1f).setDuration(160).start()
            drawerPanel.animate().translationX(0f).setDuration(180).start()
        } else {
            drawerOverlay.animate().alpha(0f).setDuration(140).start()
            drawerPanel.animate().translationX(panelWidth).setDuration(160)
                .withEndAction {
                    if (!drawerOpen) drawerOverlay.visibility = View.GONE
                }.start()
        }
    }

    private fun makePageScroll(host: FrameLayout, page: Page): LinearLayout {
        val inner = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(20), dp(18), dp(28))
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(inner)
        }
        pageContainers[page] = scroll
        host.addView(scroll, FrameLayout.LayoutParams(-1, -1))
        return inner
    }

    private fun buildHomePage(host: FrameLayout) {
        val page = makePageScroll(host, Page.HOME)

        fun menuCard(
            badge: String,
            badgeBg: Int,
            badgeColor: Int,
            title: String,
            desc: String,
            target: Page
        ) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = roundedBg(surfaceColor, borderColor, 18)
                setPadding(dp(16), dp(18), dp(16), dp(18))
                elevation = dpf(1.5f)
                isClickable = true
                isFocusable = true
                setOnClickListener { showPage(target) }
            }
            val icon = TextView(this).apply {
                text = badge
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(badgeColor)
                gravity = Gravity.CENTER
                background = roundedBg(badgeBg, null, 14)
            }
            row.addView(icon, LinearLayout.LayoutParams(dp(48), dp(48)).apply {
                marginEnd = dp(14)
            })
            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
            }
            textCol.addView(TextView(this).apply {
                text = title
                textSize = 18f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(ink)
            })
            textCol.addView(TextView(this).apply {
                text = desc
                textSize = 13f
                setTextColor(muted)
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
            row.addView(textCol, LinearLayout.LayoutParams(0, -2, 1f))
            row.addView(TextView(this).apply {
                text = "›"
                textSize = 24f
                setTextColor(muted)
                setPadding(dp(8), 0, dp(2), 0)
            })
            page.addView(row, LinearLayout.LayoutParams(-1, -2).apply {
                bottomMargin = dp(14)
            })
        }

        menuCard(
            badge = "T",
            badgeBg = tealSoft,
            badgeColor = teal,
            title = "文字輸入",
            desc = "輸入文字、調整位置字級並傳送至電子紙",
            target = Page.TEXT
        )
        menuCard(
            badge = "圖",
            badgeBg = Color.rgb(227, 236, 245),
            badgeColor = Color.rgb(29, 78, 120),
            title = "圖片輸入",
            desc = "選取相片、拖曳縮放裁切與黑白抖動預覽",
            target = Page.IMAGE
        )
        menuCard(
            badge = ">_",
            badgeBg = Color.rgb(245, 235, 224),
            badgeColor = warn,
            title = "除錯與紀錄",
            desc = "上電門檻測試、電源狀態圖表、EEPROM 與 Log",
            target = Page.DEBUG
        )

        // Subtle live status summary card
        homeSummaryCard = makeCard(page, marginBottomDp = 0, padDp = 14)
        val summaryRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        homePreviewThumb = ImageView(this).apply {
            background = roundedBg(bgColor, borderColor, 8)
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageBitmap(blankBitmap())
        }
        summaryRow.addView(homePreviewThumb, LinearLayout.LayoutParams(dp(72), dp(48)).apply {
            marginEnd = dp(12)
        })
        val infoCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        homeSummaryTitle = TextView(this).apply {
            text = "尚未準備好畫面"
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }
        homeSummaryDetail = TextView(this).apply {
            text = "請選擇「文字輸入」或「圖片輸入」開始製作。"
            textSize = 12f
            setTextColor(muted)
        }
        infoCol.addView(homeSummaryTitle)
        infoCol.addView(homeSummaryDetail, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(2) })
        summaryRow.addView(infoCol, LinearLayout.LayoutParams(0, -2, 1f))
        homeSummaryCard.addView(summaryRow)
    }

    private fun buildTextPage(host: FrameLayout) {
        val page = makePageScroll(host, Page.TEXT)

        // Preview card
        val previewCard = makeCard(page)
        sectionTitle(previewCard, "電子紙預覽", 8)
        val (p, ph) = buildPreviewFrame(previewCard, "輸入文字以預覽黑白畫面")
        textPreview = p
        textPlaceholder = ph

        // Text input card
        val inputCard = makeCard(page)
        sectionTitle(inputCard, "文字內容", 8)
        textInput = EditText(this).apply {
            hint = "輸入要顯示的文字（可換行）"
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(muted)
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg(codeBg, borderColor, 10)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    if (armed) return
                    overlayText = s?.toString() ?: ""
                    updateHints()
                    scheduleRender()
                }
            })
        }
        inputCard.addView(textInput, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
        val inputFooter = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textOverlayHint = TextView(this).apply {
            text = "僅顯示純文字畫面"
            textSize = 12f
            setTextColor(muted)
        }
        inputFooter.addView(textOverlayHint, LinearLayout.LayoutParams(0, -2, 1f))
        clearTextBtn = outlinedButton("清除文字", warn).apply {
            setOnClickListener {
                if (armed) return@setOnClickListener
                textInput.setText("")
            }
        }
        inputFooter.addView(clearTextBtn, LinearLayout.LayoutParams(-2, dp(36)))
        inputCard.addView(inputFooter)

        // Typography / layout card
        val styleCard = makeCard(page)
        sectionTitle(styleCard, "排版設定", 8)

        helperText(styleCard, "垂直位置", 6)
        val posRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("上", "中", "下").forEachIndexed { idx, label ->
            val btn = outlinedButton(label).apply {
                setOnClickListener {
                    textPosition = idx
                    refreshTextOptionButtons()
                    scheduleRender()
                }
            }
            posButtons.add(btn)
            posRow.addView(btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (idx < 2) marginEnd = dp(8)
            })
        }
        styleCard.addView(posRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        helperText(styleCard, "文字樣式", 6)
        val styleRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("黑字白邊", "白字黑邊").forEachIndexed { idx, label ->
            val btn = outlinedButton(label).apply {
                setOnClickListener {
                    textStyle = idx
                    refreshTextOptionButtons()
                    scheduleRender()
                }
            }
            styleButtons.add(btn)
            styleRow.addView(btn, LinearLayout.LayoutParams(0, dp(38), 1f).apply {
                if (idx < 1) marginEnd = dp(8)
            })
        }
        styleCard.addView(styleRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        val sizeRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        textSizeLabel = TextView(this).apply {
            text = "字級 ${textSizePx.toInt()}px"
            textSize = 13f
            setTextColor(ink)
        }
        sizeRow.addView(textSizeLabel, LinearLayout.LayoutParams(dp(78), -2))
        textSizeBar = SeekBar(this).apply {
            max = 38 // 10..48
            progress = (textSizePx - 10f).toInt()
            progressTintList = ColorStateList.valueOf(teal)
            thumbTintList = ColorStateList.valueOf(teal)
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
        }
        sizeRow.addView(textSizeBar, LinearLayout.LayoutParams(0, -2, 1f))
        styleCard.addView(sizeRow)

        // Check-in card (CMD_CHECKIN_MODE = 0x30 -> STM8 -> UART CHECKIN,<name>\n -> STM32)
        val checkInCard = makeCard(page)
        sectionTitle(checkInCard, "簽到 / 名稱回報 (Check-in)", 4)
        helperText(checkInCard, "透過 NFC 送出 CMD 0x30，STM8 會以 UART 傳送 CHECKIN,名稱 給 STM32。", 8)
        checkInInput = EditText(this).apply {
            hint = "輸入名稱（例如 Alice）"
            textSize = 15f
            setTextColor(ink)
            setHintTextColor(muted)
            isSingleLine = true
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = roundedBg(codeBg, borderColor, 10)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    updateCheckInCounter()
                }
            })
        }
        checkInCard.addView(checkInInput, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(6)
        })
        checkInCountLabel = TextView(this).apply {
            text = "0 / ${Panel.MAX_CHECKIN_BYTES} bytes"
            textSize = 12f
            setTextColor(muted)
        }
        checkInCard.addView(checkInCountLabel, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(10)
        })
        checkInBtn = primaryButton(checkInCard, "傳送簽到 (NFC)", ink, marginBottomDp = 0)
        checkInBtn.setOnClickListener {
            if (armed) return@setOnClickListener
            val clean = checkInInput.text.toString().replace(",", " ").replace("\n", " ").replace("\r", " ").trim()
            val payload = clean.toByteArray(Charsets.UTF_8)
            if (payload.isEmpty()) {
                setStatus("請先輸入簽到名稱。")
                return@setOnClickListener
            }
            if (payload.size > Panel.MAX_CHECKIN_BYTES) {
                setStatus("名稱太長（${payload.size} / ${Panel.MAX_CHECKIN_BYTES} bytes），請縮短後再試。")
                return@setOnClickListener
            }
            startCheckIn(clean, payload)
        }

        addTransferCard(page)
    }

    private fun buildImagePage(host: FrameLayout) {
        val page = makePageScroll(host, Page.IMAGE)

        // Preview card
        val previewCard = makeCard(page)
        sectionTitle(previewCard, "電子紙預覽（可拖曳與雙指縮放）", 8)
        val (p, ph) = buildPreviewFrame(previewCard, "選擇相片以預覽黑白畫面")
        imagePreview = p
        imagePlaceholder = ph

        val scaleDetector = ScaleGestureDetector(this, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
                isScaling = true
                return true
            }

            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val nextZoom = (zoom * detector.scaleFactor).coerceIn(minZoom, maxZoom)
                val factor = nextZoom / zoom
                zoom = nextZoom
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
        imagePreview.setOnTouchListener { view, event ->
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

        // Image source & framing card
        val editCard = makeCard(page)
        sectionTitle(editCard, "相片與構圖", 10)

        val pickRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        chooseBtn = Button(this).apply {
            text = "從相簿選圖"
            isAllCaps = false
            setTextColor(Color.WHITE)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            background = roundedBg(ink, null, 12)
            stateListAnimator = null
            setOnClickListener {
                startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                    type = "image/*"
                    addCategory(Intent.CATEGORY_OPENABLE)
                }, 1)
            }
        }
        pickRow.addView(chooseBtn, LinearLayout.LayoutParams(0, dp(46), 1f).apply {
            marginEnd = dp(8)
        })
        removeImageBtn = outlinedButton("移除圖片", warn).apply {
            setOnClickListener {
                if (armed) return@setOnClickListener
                originalPhoto = null
                zoom = 1f
                panX = 0f
                panY = 0f
                syncZoomUi()
                updateHints()
                scheduleRender()
                controls(false)
                setStatus("已移除圖片。")
            }
        }
        pickRow.addView(removeImageBtn, LinearLayout.LayoutParams(-2, dp(46)))
        editCard.addView(pickRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        fitBtn = outlinedButton("完整適應").apply { setOnClickListener { applyFitMode() } }
        fillBtn = outlinedButton("填滿裁切").apply { setOnClickListener { applyFillMode() } }
        centerBtn = outlinedButton("置中").apply {
            setOnClickListener {
                panX = 0f
                panY = 0f
                scheduleRender()
            }
        }
        modeRow.addView(fitBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
        modeRow.addView(fillBtn, LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) })
        modeRow.addView(centerBtn, LinearLayout.LayoutParams(0, dp(40), 1f))
        editCard.addView(modeRow, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        val zoomRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        zoomLabel = TextView(this).apply {
            text = "縮放 100%"
            textSize = 13f
            setTextColor(ink)
        }
        zoomRow.addView(zoomLabel, LinearLayout.LayoutParams(dp(78), -2))
        zoomBar = SeekBar(this).apply {
            max = ((maxZoom - minZoom) * 100).toInt()
            progress = ((1f - minZoom) * 100).toInt()
            progressTintList = ColorStateList.valueOf(teal)
            thumbTintList = ColorStateList.valueOf(teal)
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
        }
        zoomRow.addView(zoomBar, LinearLayout.LayoutParams(0, -2, 1f))
        editCard.addView(zoomRow)

        imageTextHint = TextView(this).apply {
            textSize = 12f
            setTextColor(teal)
            visibility = View.GONE
            setOnClickListener { showPage(Page.TEXT) }
        }
        editCard.addView(imageTextHint, LinearLayout.LayoutParams(-1, -2).apply {
            topMargin = dp(8)
        })

        addTransferCard(page)
    }

    private fun buildDebugPage(host: FrameLayout) {
        val page = makePageScroll(host, Page.DEBUG)

        // Power threshold test card
        val powerCard = makeCard(page)
        sectionTitle(powerCard, "NFC 上電門檻測試", 4)
        helperText(powerCard, "選擇 SIC4310 PW_LV 門檻並執行一次測試傳送。", 10)
        powerTestBtn = primaryButton(powerCard, "測試 NFC 上電門檻", ink, marginBottomDp = 0)
        powerTestBtn.setOnClickListener {
            if (armed) return@setOnClickListener
            if (image == null) {
                setStatus("請先到「文字輸入」或「圖片輸入」準備測試畫面。")
                return@setOnClickListener
            }
            val levels = Panel.POWER_THRESHOLDS_UA.map { "$it µA" }.toTypedArray()
            AlertDialog.Builder(this)
                .setTitle("選擇 PW_LV 測試門檻")
                .setItems(levels) { _, level -> startTransfer(level) }
                .setNegativeButton("取消", null)
                .show()
        }

        // Power status inline chart card
        val chartCard = makeCard(page)
        val chartHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chartHeader.addView(TextView(this).apply {
            text = "NFC 電源狀態圖表"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val refreshPlotBtn = outlinedButton("重新整理").apply {
            setOnClickListener { refreshPowerPlot() }
        }
        chartHeader.addView(refreshPlotBtn, LinearLayout.LayoutParams(-2, dp(34)))
        chartCard.addView(chartHeader, LinearLayout.LayoutParams(-1, -2).apply {
            bottomMargin = dp(6)
        })
        helperText(chartCard, "SCAP / XVDD / UART / RSPW（備用功率）。每個點是一次讀取，1 為就緒。", 8)
        powerPlotContainer = FrameLayout(this)
        chartCard.addView(powerPlotContainer, LinearLayout.LayoutParams(-1, -2))

        // EEPROM card
        val eepromCard = makeCard(page)
        sectionTitle(eepromCard, "板上 EEPROM", 4)
        helperText(eepromCard, "讀取頁面 00–33（hex）；若未格式化可將電源紀錄寫入第 33 頁。", 10)
        eepromBtn = primaryButton(eepromCard, "讀取板上 EEPROM", ink)
        eepromBtn.setOnClickListener {
            if (!armed) scanEeprom()
        }

        // Live Log card
        val logCard = makeCard(page)
        val logHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        logHeader.addView(TextView(this).apply {
            text = "即時傳輸紀錄 (Log)"
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(ink)
        }, LinearLayout.LayoutParams(0, -2, 1f))
        val copyLogBtn = outlinedButton("複製").apply {
            setOnClickListener {
                val content = logLines.joinToString("\n")
                if (content.isBlank()) return@setOnClickListener
                val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                clipboard.setPrimaryClip(ClipData.newPlainText("InkRelayNfc", content))
                Toast.makeText(this@MainActivity, "已複製紀錄到剪貼簿", Toast.LENGTH_SHORT).show()
            }
        }
        logHeader.addView(copyLogBtn, LinearLayout.LayoutParams(-2, dp(34)).apply {
            marginEnd = dp(6)
        })
        val clearLogBtn = outlinedButton("清除", warn).apply {
            setOnClickListener {
                logLines.clear()
                renderLogText()
            }
        }
        logHeader.addView(clearLogBtn, LinearLayout.LayoutParams(-2, dp(34)))
        logCard.addView(logHeader, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        logScrollView = object : ScrollView(this) {
            override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
                val canScroll = canScrollVertically(1) || canScrollVertically(-1)
                when (ev.actionMasked) {
                    MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                        if (canScroll) parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                return super.dispatchTouchEvent(ev)
            }
        }.apply {
            background = roundedBg(codeBg, borderColor, 10)
            setPadding(dp(10), dp(8), dp(10), dp(8))
            isNestedScrollingEnabled = true
        }
        logTextView = TextView(this).apply {
            textSize = 11.5f
            typeface = Typeface.MONOSPACE
            setTextColor(ink)
            setTextIsSelectable(true)
            text = "開始 NFC 傳送後，這裡會即時顯示封包與電源紀錄。"
        }
        logScrollView.addView(logTextView)
        logCard.addView(logScrollView, LinearLayout.LayoutParams(-1, dp(180)))

        // Status / cancel card for debug operations
        addTransferCard(page)
    }

    private fun showPage(page: Page) {
        currentPage = page
        pageContainers.forEach { (p, view) ->
            view.visibility = if (p == page) View.VISIBLE else View.GONE
        }
        topTitle.text = page.title
        topSubtitle.text = page.subtitle
        backBtn.visibility = if (page == Page.HOME) View.GONE else View.VISIBLE

        drawerItems.forEach { (p, view) ->
            val active = p == page
            view.setTextColor(if (active) teal else ink)
            view.setTypeface(Typeface.DEFAULT, if (active) Typeface.BOLD else Typeface.NORMAL)
            view.background = if (active) roundedBg(tealSoft, null, 10) else null
        }

        updateHints()
        if (page == Page.DEBUG) {
            refreshPowerPlot()
            renderLogText()
        }
    }

    private fun refreshPowerPlot() {
        powerPlotContainer.removeAllViews()
        val trace = getPreferences(MODE_PRIVATE).getString("power_status_trace", "").orEmpty()
        val samples = trace.lineSequence().mapNotNull { line ->
            val time = line.substringBefore(',').toLongOrNull()
            val flags = line.substringAfter(',', "").toIntOrNull()
            if (time == null || flags == null) null else PowerStatusSample(time, flags)
        }.toList()
        if (samples.isEmpty()) {
            powerPlotContainer.addView(TextView(this).apply {
                text = "傳送圖片或文字後，這裡會顯示讀到的電源狀態。"
                textSize = 13f
                setTextColor(muted)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(24), dp(12), dp(24))
                background = roundedBg(codeBg, borderColor, 10)
            }, FrameLayout.LayoutParams(-1, -2))
        } else {
            powerPlotContainer.addView(PowerStatusPlot(this, samples).apply {
                background = roundedBg(codeBg, borderColor, 10)
            }, FrameLayout.LayoutParams(-1, -2))
        }
    }

    private fun appendLog(line: String) {
        logLines.addLast(line)
        while (logLines.size > maxLogLines) logLines.removeFirst()
        if (currentPage == Page.DEBUG) renderLogText()
    }

    private fun renderLogText() {
        val wasAtBottom = !logScrollView.canScrollVertically(1)
        logTextView.text = if (logLines.isEmpty()) {
            "開始 NFC 傳送後，這裡會即時顯示封包與電源紀錄。"
        } else {
            logLines.joinToString("\n")
        }
        if (wasAtBottom) {
            logScrollView.post { logScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private fun setStatus(message: String) {
        currentStatus = message
        statusLabels.forEach { it.text = message }
    }

    private fun updateProgress(count: Int) {
        currentProgress = count
        progressBars.forEach { it.progress = count }
    }

    private fun refreshTextOptionButtons() {
        posButtons.forEachIndexed { idx, btn ->
            val active = idx == textPosition
            btn.background = roundedBg(if (active) tealSoft else surfaceColor, if (active) teal else borderColor, 10)
            btn.setTextColor(if (active) teal else ink)
        }
        styleButtons.forEachIndexed { idx, btn ->
            val active = idx == textStyle
            btn.background = roundedBg(if (active) tealSoft else surfaceColor, if (active) teal else borderColor, 10)
            btn.setTextColor(if (active) teal else ink)
        }
    }

    private fun updatePreviewsPlaceholder() {
        val hasContent = originalPhoto != null || overlayText.isNotBlank()
        textPlaceholder.visibility = if (hasContent) View.GONE else View.VISIBLE
        imagePlaceholder.visibility = if (hasContent) View.GONE else View.VISIBLE

        val parts = mutableListOf<String>()
        if (originalPhoto != null) parts.add("圖片：已載入")
        if (overlayText.isNotBlank()) parts.add("文字：已輸入")
        if (parts.isEmpty()) {
            homeSummaryTitle.text = "尚未準備好畫面"
            homeSummaryDetail.text = "請選擇「文字輸入」或「圖片輸入」開始製作。"
        } else {
            homeSummaryTitle.text = "已準備好畫面 · 264 × 176"
            homeSummaryDetail.text = parts.joinToString("  ·  ")
        }
    }

    private fun updateHints() {
        val hasPhoto = originalPhoto != null
        val hasText = overlayText.isNotBlank()
        textOverlayHint.text = if (hasPhoto) "目前會疊加於已選取的圖片上" else "僅顯示純文字畫面"
        if (hasText) {
            imageTextHint.text = "已套用文字疊加，點此前往「文字輸入」調整 ›"
            imageTextHint.visibility = View.VISIBLE
        } else {
            imageTextHint.visibility = View.GONE
        }
    }

    private fun controls(active: Boolean) {
        armed = active
        val hasPhoto = originalPhoto != null
        val hasText = overlayText.isNotBlank()
        val editEnabled = !active && hasPhoto
        val editAlpha = if (editEnabled) 1f else 0.4f

        chooseBtn.isEnabled = !active
        chooseBtn.alpha = if (!active) 1f else 0.4f
        removeImageBtn.isEnabled = editEnabled
        removeImageBtn.alpha = editAlpha
        fitBtn.isEnabled = editEnabled
        fillBtn.isEnabled = editEnabled
        centerBtn.isEnabled = editEnabled
        zoomBar.isEnabled = editEnabled
        fitBtn.alpha = editAlpha
        fillBtn.alpha = editAlpha
        centerBtn.alpha = editAlpha
        zoomBar.alpha = editAlpha
        zoomLabel.alpha = editAlpha

        val textEnabled = !active
        val textAlpha = if (textEnabled) 1f else 0.4f
        textInput.isEnabled = textEnabled
        textInput.alpha = textAlpha
        clearTextBtn.isEnabled = textEnabled && hasText
        clearTextBtn.alpha = if (clearTextBtn.isEnabled) 1f else 0.4f
        textSizeBar.isEnabled = textEnabled
        textSizeBar.alpha = textAlpha
        textSizeLabel.alpha = textAlpha
        checkInInput.isEnabled = textEnabled
        checkInInput.alpha = textAlpha
        checkInBtn.isEnabled = textEnabled && isCheckInInputValid()
        checkInBtn.alpha = if (checkInBtn.isEnabled) 1f else 0.4f
        posButtons.forEach { it.isEnabled = textEnabled; it.alpha = textAlpha }
        styleButtons.forEach { it.isEnabled = textEnabled; it.alpha = textAlpha }

        powerTestBtn.isEnabled = !active
        powerTestBtn.alpha = if (!active) 1f else 0.4f
        eepromBtn.isEnabled = !active
        eepromBtn.alpha = if (!active) 1f else 0.4f

        val sendEnabled = active || image != null
        sendButtons.forEach { btn ->
            btn.isEnabled = sendEnabled
            btn.alpha = if (sendEnabled) 1f else 0.4f
            btn.text = when {
                holdingPower -> "結束 NFC 供電"
                active -> "取消 NFC 操作"
                else -> "用 NFC 傳送"
            }
            btn.background = roundedBg(if (active) warn else teal, null, 12)
        }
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

    private fun updatePreviewBitmaps(bitmap: Bitmap) {
        latestPreviewBitmap = bitmap
        textPreview.setImageBitmap(bitmap)
        imagePreview.setImageBitmap(bitmap)
        homePreviewThumb.setImageBitmap(bitmap)
        updatePreviewsPlaceholder()
    }

    private fun scheduleRender() {
        val photo = originalPhoto
        val text = overlayText
        if (photo == null && text.isBlank()) {
            renderVersion.incrementAndGet()
            image = null
            updatePreviewBitmaps(blankBitmap())
            if (!armed) controls(false)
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
            val (bitmap, bytes) = render(
                photo, currentZoom, currentPanX, currentPanY,
                text, currentTextSize, currentTextPos, currentTextStyle
            )
            runOnUiThread {
                if (isDestroyed || renderVersion.get() != version) return@runOnUiThread
                image = bytes
                updatePreviewBitmaps(bitmap)
                if (!armed) controls(false)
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
        chooseBtn.isEnabled = false
        setStatus("正在轉換圖片…")
        updateProgress(0)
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
                loaded.onSuccess { (photo, resultPair) ->
                    val (bitmap, bytes) = resultPair
                    originalPhoto = photo
                    zoom = 1f
                    panX = 0f
                    panY = 0f
                    syncZoomUi()
                    image = bytes
                    updatePreviewBitmaps(bitmap)
                    updateHints()
                    setStatus("可拖曳、雙指縮放或切換「完整適應／填滿裁切」。就緒後按傳送並貼近 NFC 線圈。")
                }.onFailure { setStatus("圖片讀取失敗，請選另一張相片。") }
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
            val strokePaint = Paint(textPaint).apply {
                this.style = Paint.Style.STROKE
                strokeWidth = maxOf(2f, textSize / 5f)
                strokeJoin = Paint.Join.ROUND
                color = if (style == 0) Color.WHITE else Color.BLACK
            }
            lines.forEachIndexed { idx, line ->
                val y = blockTop + idx * lineHeight - fm.ascent
                oc.drawText(line, w / 2f, y, strokePaint)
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
            setStatus("請確認手機支援 NFC 並在設定開啟 NFC。")
            return
        }
        val flags = getPreferences(MODE_PRIVATE).getString("power_status_trace", "").orEmpty()
            .lineSequence().mapNotNull { it.substringAfter(',', "").toIntOrNull() }.toList()
        val token = ++session
        claimed.set(false)
        controls(true)
        setStatus(
            if (expectedId == null) "請將手機貼近 DV4310-EI 以讀取 EEPROM。"
            else "請再次貼近剛才的 DV4310-EI，以寫入電源紀錄。"
        )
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
                    controls(false)
                    scanWhileIdle()
                    val memory = result.getOrElse {
                        val msg = it.message ?: "EEPROM 操作失敗。"
                        appendLog("EEPROM error: $msg")
                        setStatus(msg)
                        return@runOnUiThread
                    }
                    val okMsg = if (expectedMemory == null) "已讀取 EEPROM。" else "已寫入並驗證 EEPROM 紀錄。"
                    appendLog("EEPROM ok: $okMsg")
                    setStatus(okMsg)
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
            setStatus("請確認手機支援 NFC 並在設定開啟 NFC。")
            return
        }
        val token = ++session
        claimed.set(false)
        controls(true)
        updateProgress(0)
        setStatus("請將手機貼近 DV4310-EI 線圈。若已貼住，請移開再貼一次。")
        nfc.enableReaderMode(this, { tag ->
            if (session != token || !claimed.compareAndSet(false, true)) return@enableReaderMode
            worker.execute {
                if (session != token) return@execute
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val powerTrace = StringBuilder()
                val log: (String) -> Unit = { message ->
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                    val formatted = "session=$token +${elapsed}ms $message"
                    android.util.Log.d("InkRelayNfc", formatted)
                    runOnUiThread {
                        if (!isDestroyed) appendLog(formatted)
                    }
                }
                log("transfer started")
                val outcome = runCatching {
                    val link = checkNotNull(NfcA.get(tag)) { "找不到 NFC-A" }
                    connected = link
                    var keepConnected = false
                    try {
                        check(session == token)
                        link.connect()
                        link.timeout = 1500
                        check(link.maxTransceiveLength >= 65) { "手機不支援 65-byte NFC 傳輸" }
                        Panel(log, onPowerStatus = { flags ->
                            val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                            powerTrace.append(elapsed).append(',').append(flags).append('\n')
                        }) { frame ->
                            check(session == token)
                            link.transceive(frame)
                        }.send(bytes, powerLevel) { count, message ->
                            runOnUiThread {
                                if (token == session) {
                                    updateProgress(count)
                                    setStatus("$message  ·  $count / ${Panel.COUNT}")
                                }
                            }
                        }
                        check(session == token)
                        keepConnected = true
                    } finally {
                        if (!keepConnected) {
                            runCatching { link.close() }
                            connected = null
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
                runOnUiThread {
                    if (session != token) return@runOnUiThread
                    outcome.onSuccess {
                        holdingPower = true
                        controls(true)
                        setStatus("傳圖完成。請繼續貼住，最長 30 秒，或按「結束 NFC 供電」。")
                        window.decorView.postDelayed({
                            if (session == token && holdingPower) cancel()
                        }, 30_000L)
                    }.onFailure {
                        controls(false)
                        scanWhileIdle()
                        setStatus("已送 $currentProgress 包 · ${it.message ?: it.javaClass.simpleName}。移開手機後重試。")
                    }
                    if (currentPage == Page.DEBUG) refreshPowerPlot()
                }
            }
        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
    }

    private fun isCheckInInputValid(): Boolean {
        val clean = checkInInput.text.toString().replace(",", " ").replace("\n", " ").replace("\r", " ").trim()
        val size = clean.toByteArray(Charsets.UTF_8).size
        return size in 1..Panel.MAX_CHECKIN_BYTES
    }

    private fun updateCheckInCounter() {
        val clean = checkInInput.text.toString().replace(",", " ").replace("\n", " ").replace("\r", " ").trim()
        val size = clean.toByteArray(Charsets.UTF_8).size
        checkInCountLabel.text = "$size / ${Panel.MAX_CHECKIN_BYTES} bytes"
        checkInCountLabel.setTextColor(if (size > Panel.MAX_CHECKIN_BYTES) warn else muted)
        if (!armed) {
            checkInBtn.isEnabled = size in 1..Panel.MAX_CHECKIN_BYTES
            checkInBtn.alpha = if (checkInBtn.isEnabled) 1f else 0.4f
        }
    }

    private fun startCheckIn(displayName: String, payload: ByteArray, type: Int = 0x01) {
        val nfc = adapter
        if (nfc == null || !nfc.isEnabled) {
            setStatus("請確認手機支援 NFC 並在設定開啟 NFC。")
            return
        }
        val token = ++session
        claimed.set(false)
        controls(true)
        updateProgress(0)
        setStatus("請將手機貼近 DV4310-EI 以傳送簽到「$displayName」。若已貼住，請移開再貼一次。")
        nfc.enableReaderMode(this, { tag ->
            if (session != token || !claimed.compareAndSet(false, true)) return@enableReaderMode
            worker.execute {
                if (session != token) return@execute
                val startedAt = android.os.SystemClock.elapsedRealtime()
                val log: (String) -> Unit = { message ->
                    val elapsed = android.os.SystemClock.elapsedRealtime() - startedAt
                    val formatted = "session=$token +${elapsed}ms $message"
                    android.util.Log.d("InkRelayNfc", formatted)
                    runOnUiThread {
                        if (!isDestroyed) appendLog(formatted)
                    }
                }
                log("check-in started: name='$displayName' (${payload.size} bytes)")
                val outcome = runCatching {
                    val link = checkNotNull(NfcA.get(tag)) { "找不到 NFC-A" }
                    connected = link
                    var keepConnected = false
                    try {
                        check(session == token)
                        link.connect()
                        link.timeout = 1500
                        check(link.maxTransceiveLength >= payload.size + 5) { "手機不支援此長度 NFC 傳輸" }
                        Panel(log) { frame ->
                            check(session == token)
                            link.transceive(frame)
                        }.sendCheckIn(payload, type) { message ->
                            runOnUiThread {
                                if (token == session) setStatus(message)
                            }
                        }
                        check(session == token)
                        keepConnected = true
                    } finally {
                        if (!keepConnected) {
                            runCatching { link.close() }
                            connected = null
                        }
                    }
                }
                outcome.fold(
                    { log("check-in complete") },
                    { log("check-in stopped: ${it.javaClass.simpleName}: ${it.message}") },
                )
                runOnUiThread {
                    if (session != token) return@runOnUiThread
                    outcome.onSuccess {
                        holdingPower = true
                        controls(true)
                        setStatus("簽到「$displayName」已確認！請繼續貼住最長 30 秒，或按「結束 NFC 供電」。")
                        window.decorView.postDelayed({
                            if (session == token && holdingPower) cancel()
                        }, 30_000L)
                    }.onFailure {
                        controls(false)
                        scanWhileIdle()
                        setStatus("簽到失敗 · ${it.message ?: it.javaClass.simpleName}。移開手機後重試。")
                    }
                }
            }
        }, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null)
    }

    private fun scanWhileIdle() {
        adapter?.takeIf { it.isEnabled }?.enableReaderMode(
            this, { /* Writing requires an explicit action in the app. */ },
            NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK, null,
        )
    }

    private fun cancel(resumeScanning: Boolean = true) {
        val wasHoldingPower = holdingPower
        session++
        holdingPower = false
        adapter?.disableReaderMode(this)
        runCatching { connected?.close() }
        connected = null
        controls(false)
        if (resumeScanning) scanWhileIdle()
        setStatus(if (wasHoldingPower) "已結束 NFC 供電等待，現在可以移開手機。"
            else "已取消。請先移開手機再重試。")
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            drawerOpen -> toggleDrawer(false)
            armed -> cancel()
            currentPage != Page.HOME -> showPage(Page.HOME)
            else -> super.onBackPressed()
        }
    }

    override fun onResume() {
        super.onResume()
        scanWhileIdle()
    }

    override fun onPause() {
        if (armed) cancel(resumeScanning = false) else adapter?.disableReaderMode(this)
        super.onPause()
    }

    override fun onDestroy() {
        worker.shutdownNow()
        super.onDestroy()
    }
}
