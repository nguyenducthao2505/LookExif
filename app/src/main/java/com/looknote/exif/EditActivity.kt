package com.looknote.exif

import android.app.Activity
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import java.util.concurrent.Executors
import kotlin.math.max

/**
 * Màn chỉnh ảnh: xóa viền tím, làm mịn da, xóa mụn, đổi công thức màu,
 * so sánh chia đôi, histogram, vùng cháy; lưu thành ảnh mới và chia sẻ.
 */
class EditActivity : Activity(), DevelopHost, AiHost {

    private lateinit var uri: Uri
    private lateinit var zoom: ZoomView
    private lateinit var body: LinearLayout
    private lateinit var root: LinearLayout
    private lateinit var panelScroll: ScrollView
    private lateinit var histView: HistogramView
    private lateinit var summary: TextView
    private lateinit var faceInfo: TextView
    private lateinit var srcInfo: TextView
    private lateinit var invertBox: CheckBox
    private lateinit var strengthLabel: TextView
    private lateinit var evLabel: TextView
    private lateinit var smoothLabel: TextView
    private lateinit var fringeLabel: TextView
    private lateinit var evBar: SeekBar
    private lateinit var saveBtn: Button
    private lateinit var compareBtn: Button
    private lateinit var clipBtn: Button
    private var histBig = false
    private lateinit var lookGrid: LookGrid
    private lateinit var expandBtn: Button
    private var panelBig = false
    private var thumbKey = ""
    private val skinChips = ArrayList<Button>()
    private lateinit var invLabel: TextView
    private var invAmount = 100
    private var invWb = false
    private lateinit var smoothBar: SeekBar
    private lateinit var skinShot: TextView
    private lateinit var cropInfo: TextView
    private var crop = CropSpec()
    private var shownBmp: Bitmap? = null
    private var baseCropKey: CropSpec? = null
    private var baseCropped: Bitmap? = null

    private var base: Bitmap? = null
    private var processed: Bitmap? = null
    private var orientation = 1
    private var faces: List<FaceRegion>? = null
    private var srcPreset: Preset? = null
    private var selected = -1          // -1 = không áp màu mới
    private var strength = 100
    private var ev = 0.0
    private var smooth = 0
    private var blemish = false
    private var invert = false
    private var defringe = 0
    private var compareOn = false
    private var clipOn = false
    private var token = 0
    private var saving = false
    private var deltaKey = ""
    private var delta: SkinRetouch.Delta? = null
    private val worker = Executors.newSingleThreadExecutor()

    // ----- tự động (AI) -----
    private var light = 0
    private var skinTone = 0
    private var refAmount = 0
    private var ref: ColorStats? = null
    private var taste: ColorStats? = null
    private var hints = SonyHints.NONE
    private var backlight = true
    private lateinit var tasteInfo: TextView
    private var skinMap: SkinMap? = null
    private var skinMapOn = false
    private var gradeKey = ""
    private var grade: AutoGrade? = null
    private lateinit var autoInfo: TextView
    private lateinit var lightLabel: TextView
    private lateinit var toneLabel: TextView
    private lateinit var refLabel: TextView
    private lateinit var refInfo: TextView
    private lateinit var lightBar: SeekBar
    private lateinit var toneBar: SeekBar
    private lateinit var refBar: SeekBar
    private lateinit var mapBtn: Button

    // ----- Develop (công cụ kiểu Capture One) -----
    private lateinit var dev: DevelopPanel
    private lateinit var strengthBar: SeekBar
    private lateinit var fringeBar: SeekBar
    private lateinit var blemishBox: CheckBox
    private val tabBoxes = ArrayList<LinearLayout>()
    private val tabBtns = ArrayList<Button>()
    private val navItems = ArrayList<LinearLayout>()
    private lateinit var wbBox: CheckBox
    private lateinit var invBar: SeekBar
    private lateinit var undoBtn: Button
    private lateinit var redoBtn: Button
    private lateinit var navBar: HorizontalScrollView
    private lateinit var navCol: android.widget.ScrollView
    private lateinit var navRow: LinearLayout
    private var tab = 0
    /** Ảnh xem trước trước bước Develop (để ống hút đọc màu). */
    private var preDev: IntArray? = null
    private var preDevW = 0; private var preDevH = 0
    private var devGuide: DevelopGuide? = null
    private var devGuideKey = ""
    private var lastHist: Analysis.Hist? = null
    private var maskShow = -1
    private var pickCb: ((DoubleArray) -> Unit)? = null

    // ----- AI và RAW -----
    /** Ảnh vừa giải mã (kể cả RAW), trước các bước AI. */
    private var srcBase: Bitmap? = null
    private var ai = AiOps()
    private var denoised: IntArray? = null
    private var denoisedKey = 0
    private val aiMasks = java.util.concurrent.ConcurrentHashMap<String, AiMask>()
    private var depthMap: AiMask? = null
    private var depthKey = 0
    private lateinit var aiPanel: AiPanel
    private var isRaw = false
    private var rawParams = RawParams()
    private lateinit var rawBox: LinearLayout
    private val eraseStrokes = ArrayList<Stroke>()
    private var erasePts = ArrayList<Float>()
    private var eraseSize = 0.04f
    private var thumbSrc: Triple<IntArray, Int, Int>? = null
    private var thumbSrcFrom: IntArray? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Ui.darkBars(this)
        PresetStore.load(this)
        val u = intent.data
        if (u == null) { finish(); return }
        uri = u

        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Ui.bg)
        }

        // ----- Thanh trên -----
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(10), dp(10), dp(6))
        }
        bar.addView(Film.iconButton(this, IconDrawable.Kind.BACK, null) { finish() },
            LinearLayout.LayoutParams(dp(44), dp(40)).apply { rightMargin = dp(10) })
        bar.addView(TextView(this).apply {
            text = try { Ui.displayName(this@EditActivity, u) } catch (t: Throwable) { "Chỉnh ảnh" }
            textSize = 14f; typeface = Film.display; setTextColor(Ui.mute); maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val narrow = resources.configuration.screenWidthDp < 600
        val autoTop = Ui.button(this, if (narrow) "✨" else "✨ Tự động", false) { autoOneTap() }
        autoTop.setTextColor(Ui.accent)
        bar.addView(autoTop, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(8) })
        undoBtn = Ui.button(this, "↶", false) { undo() }
        redoBtn = Ui.button(this, "↷", false) { redo() }
        for (bt in listOf(undoBtn, redoBtn)) {
            bt.textSize = 18f; bt.setPadding(0, 0, 0, 0); bt.alpha = 0.35f
            bar.addView(bt, LinearLayout.LayoutParams(dp(42), dp(38)).apply { rightMargin = dp(6) })
        }
        undoBtn.setOnLongClickListener { Ui.toast(this, "Hoàn tác (còn ${undoStack.size + (if (pendingChange()) 1 else 0)} bước)"); true }
        compareBtn = Ui.button(this, if (narrow) "◐" else "◐ Trước/sau", false) { toggleCompare() }
        bar.addView(compareBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { rightMargin = dp(8) })
        saveBtn = Ui.button(this, "Xuất ảnh", true) { save() }
        saveBtn.background = Ui.rounded(this, Ui.accent, 20)
        bar.addView(saveBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)))
        root.addView(bar)

        body = LinearLayout(this)
        root.addView(body, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        zoom = ZoomView(this).apply { setBackgroundColor(Color.parseColor("#0B0C0D")) }

        // ----- Bảng điều khiển -----
        panelScroll = ScrollView(this)
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(6), dp(12), dp(16))
        }
        panelScroll.addView(panel)

        // công cụ xem
        // biểu đồ sáng thu gọn (chạm để mở to) + nút cảnh báo vùng cháy dạng biểu tượng
        val viewRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        histView = HistogramView(this)
        histView.setOnClickListener {
            histBig = !histBig
            histView.layoutParams = (histView.layoutParams as LinearLayout.LayoutParams).apply { height = dp(if (histBig) 96 else 44) }
            histView.requestLayout()
        }
        viewRow.addView(histView, LinearLayout.LayoutParams(0, dp(44), 1f).apply { rightMargin = dp(6) })
        clipBtn = Ui.button(this, "⚠", false) { toggleClip() }
        clipBtn.textSize = 16f; clipBtn.setPadding(0, 0, 0, 0)
        clipBtn.setOnLongClickListener { Ui.toast(this, "Hiện vùng cháy sáng / mất chi tiết tối trên ảnh"); true }
        viewRow.addView(clipBtn, LinearLayout.LayoutParams(dp(44), dp(44)))
        panel.addView(viewRow)
        val firstBasic = panel.childCount
        rawBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; visibility = android.view.View.GONE }
        panel.addView(rawBox)

        // --- Khung ảnh ---
        panel.addView(sectionTitle("Khung ảnh"))
        val cropRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        cropRow.addView(Ui.button(this, "✂ Cắt & xoay", false) { openCrop() }, LinearLayout.LayoutParams(0, dp(38), 1.4f).apply { rightMargin = dp(6) })
        cropRow.addView(Ui.button(this, "Bỏ cắt", false) { crop = CropSpec(); cropChanged() }, LinearLayout.LayoutParams(0, dp(38), 1f))
        panel.addView(cropRow)
        cropInfo = small("Chưa cắt / xoay")
        panel.addView(cropInfo)

        // --- Tự động (AI) ---
        panel.addView(sectionTitle("Tự động AI"))
        autoInfo = small("Đang dựng bản đồ da...")
        panel.addView(autoInfo)
        val autoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        autoRow.addView(Ui.button(this, "✦ Tự động", true) { autoOneTap() }, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(6) })
        mapBtn = Ui.button(this, "Bản đồ da: Tắt", false) { toggleSkinMap() }
        autoRow.addView(mapBtn, LinearLayout.LayoutParams(0, dp(38), 1f).apply { rightMargin = dp(6) })
        autoRow.addView(Ui.button(this, "Đặt lại", false) { setAuto(0, 0); render() }, LinearLayout.LayoutParams(0, dp(38), 0.8f))
        panel.addView(autoRow)
        lightLabel = label(); panel.addView(lightLabel)
        lightBar = slider(100, 0, onChange = { light = it; updateLabels() }); panel.addView(lightBar)
        panel.addView(small("Cân sáng theo da mặt: ảnh thiếu/thừa sáng về cùng một mức, da ngăm giữ độ sâu, vùng sáng không bị cháy."))
        toneLabel = label(); panel.addView(toneLabel)
        toneBar = slider(100, 0, onChange = { skinTone = it; updateLabels() }); panel.addView(toneBar)
        panel.addView(small("Chỉ chỉnh trong bản đồ da: bớt ửng đỏ / vàng xỉn, đều màu da; da sáng không bị hồng quá, da ngăm không bị bệch. Áo, tóc, nền giữ nguyên."))
        val refRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        refRow.addView(Ui.button(this, "🖼 Chọn ảnh mẫu", false) { pickRef() }, LinearLayout.LayoutParams(0, dp(38), 1.4f).apply { rightMargin = dp(6) })
        refRow.addView(Ui.button(this, "Bỏ ảnh mẫu", false) { clearRef() }, LinearLayout.LayoutParams(0, dp(38), 1f))
        panel.addView(refRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        refInfo = small(""); panel.addView(refInfo)
        refLabel = label(); panel.addView(refLabel)
        refBar = slider(100, 0, onChange = { refAmount = it; updateLabels() }); panel.addView(refBar)
        ref = RefStore.load(this)
        showRef()
        panel.addView(CheckBox(this).apply {
            text = "Ngược sáng: nâng riêng người, giữ trời/nền"; setTextColor(Ui.ink); isChecked = true
            setOnCheckedChangeListener { _, on -> backlight = on; render() }
        })
        val tasteRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tasteRow.addView(Ui.button(this, "★ Học gu từ ảnh đẹp", false) { pickTaste() }, LinearLayout.LayoutParams(0, dp(38), 1.4f).apply { rightMargin = dp(6) })
        tasteRow.addView(Ui.button(this, "Xóa gu", false) { taste = null; RefStore.saveTaste(this, null); showTaste(); render() }, LinearLayout.LayoutParams(0, dp(38), 1f))
        panel.addView(tasteRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        tasteInfo = small(""); panel.addView(tasteInfo)
        taste = RefStore.loadTaste(this)
        showTaste()

        // --- Ống kính ---
        panel.addView(sectionTitle("Ống kính"))
        fringeLabel = label()
        panel.addView(fringeLabel)
        fringeBar = slider(100, 0, onChange = { defringe = it; updateLabels() })
        panel.addView(fringeBar)

        // --- Da ---
        val daStart = panel.childCount
        panel.addView(sectionTitle("Da (mịn da, xóa mụn)"))
        faceInfo = small("Đang tìm khuôn mặt...")
        panel.addView(faceInfo)
        val skinRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        blemishBox = CheckBox(this).apply {
            text = "Xóa mụn"; setTextColor(Ui.ink)
            setOnCheckedChangeListener { _, on -> blemish = on; render() }
        }
        skinRow.addView(blemishBox)
        smoothLabel = label().apply { setPadding(dp(16), 0, 0, 0) }
        skinRow.addView(smoothLabel)
        panel.addView(skinRow)
        smoothBar = slider(SoftSkin.MAX, 0, onChange = { smooth = it; updateLabels(); styleSkinChips() })
        panel.addView(smoothBar)
        // chọn nhanh theo các mức Soft Skin Effect của máy Sony
        val skinChipRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        SoftSkin.names.forEachIndexed { i, n ->
            val b = Ui.button(this, if (i == 0) "Tắt" else n, false) {
                smooth = SoftSkin.appValue[i]; smoothBar.progress = smooth
                updateLabels(); styleSkinChips(); render()
            }
            skinChips += b
            skinChipRow.addView(b, LinearLayout.LayoutParams(0, dp(36), 1f).apply { if (i < 3) rightMargin = dp(6) })
        }
        panel.addView(skinChipRow)
        skinShot = small("")
        panel.addView(skinShot)

        // --- Màu ---
        val daEnd = panel.childCount
        val colorStart = panel.childCount
        panel.addView(sectionTitle("Gỡ màu lúc chụp"))
        invertBox = CheckBox(this).apply {
            text = "Đổi công thức (gỡ màu lúc chụp)"; setTextColor(Ui.ink); isEnabled = false
            setOnCheckedChangeListener { _, on -> invert = on; render() }
        }
        panel.addView(invertBox)
        wbBox = CheckBox(this).apply {
            text = "Gỡ cả WB Shift lúc chụp (về ST tuyệt đối)"; setTextColor(Ui.ink); isChecked = false
            setOnCheckedChangeListener { _, on -> invWb = on; render() }
        }
        panel.addView(wbBox)
        panel.addView(small("Mặc định giữ WB Shift đã chỉnh trên máy (vd M2) vì đó là phần bù ánh sáng; gỡ đi ảnh có thể ám xanh lá hoặc ám theo đèn."))
        invLabel = label().apply { text = "Mức gỡ màu cũ: 100%" }
        panel.addView(invLabel)
        invBar = slider(150, 100, onChange = { invAmount = it; invLabel.text = "Mức gỡ màu cũ: $it%" })
        panel.addView(invBar)
        srcInfo = small("Đang đọc thông số lúc chụp...")
        panel.addView(srcInfo)
        val recipeStart = panel.childCount
        panel.addView(sectionTitle("Công thức màu"))
        // lưới ảnh xem trước: nhìn nhiều look cùng lúc
        expandBtn = Ui.button(this, "⤢ Mở rộng bảng chọn màu", false) { togglePanel() }
        panel.addView(expandBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(36)).apply { topMargin = dp(6) })
        lookGrid = LookGrid(this) { select(it) }
        panel.addView(lookGrid, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        summary = small("")
        panel.addView(summary)
        strengthLabel = label(); panel.addView(strengthLabel)
        strengthBar = slider(100, 100, onChange = { strength = it; updateLabels() })
        panel.addView(strengthBar)
        evLabel = label(); panel.addView(evLabel)
        evBar = slider(20, 10, onChange = { ev = (it - 10) / 10.0; updateLabels() })
        panel.addView(evBar)
        val colorEnd = panel.childCount

        panel.addView(small("Lưu: " + (if (AppSettings.fullRes(this)) "đủ độ phân giải" else "khoảng 8MP") +
            ", JPEG ${AppSettings.quality(this)}. Đổi trong Cài đặt. Ảnh gốc luôn giữ nguyên.").apply { setPadding(dp(2), dp(12), 0, 0) })

        // ----- tab công cụ: Cơ bản (các mục trên) + Màu, Tông, Chi tiết, Ống kính, Layer, Style -----
        // tách: Công thức màu (lưới + mức) lên trước rồi đến Gỡ màu lúc chụp; Da sang tab Chân dung
        val lookBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val colorViews = (colorStart until colorEnd).map { panel.getChildAt(it) }
        val recipeViews = colorViews.drop(recipeStart - colorStart)
        val undoViews = colorViews.take(recipeStart - colorStart)
        val daViews = (daStart until daEnd).map { panel.getChildAt(it) }
        for (vw in colorViews + daViews) panel.removeView(vw)
        for (vw in recipeViews + undoViews) lookBox.addView(vw)
        val daBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        for (vw in daViews) daBox.addView(vw)
        val basicBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        while (panel.childCount > firstBasic) {
            val ch = panel.getChildAt(firstBasic)
            panel.removeViewAt(firstBasic)
            basicBox.addView(ch)
        }
        dev = DevelopPanel(this)
        aiPanel = AiPanel(this)
        aiPanel.build()
        // danh mục công cụ ở đáy màn hình (Ống kính gộp vào Chi tiết)
        val names = listOf("◆" to "Công thức", "✦" to "Bộ lọc", "◎" to "Cơ bản", "◑" to "Màu", "◐" to "Tông", "✧" to "Chi tiết",
            "▤" to "Layer", "✺" to "AI", "☺" to "Chân dung", "★" to "Style")
        val lensWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(dev.detail); addView(dev.lens) }
        val portraitWrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; addView(daBox); addView(aiPanel.portrait) }
        tabBoxes += lookBox; tabBoxes += dev.filters; tabBoxes += basicBox; tabBoxes += dev.color; tabBoxes += dev.tone; tabBoxes += lensWrap
        tabBoxes += dev.layers; tabBoxes += aiPanel.box; tabBoxes += portraitWrap; tabBoxes += dev.styles
        Lum.attach(lookBox, "look", true); Lum.attach(daBox, "da", true); Lum.attach(aiPanel.portrait, "portrait")
        Lum.attach(basicBox, "basic"); Lum.attach(dev.color, "color"); Lum.attach(dev.tone, "tone")
        Lum.attach(dev.detail, "detail"); Lum.attach(dev.lens, "lens"); Lum.attach(dev.layers, "layers", true)
        Lum.attach(aiPanel.box, "ai"); Lum.attach(dev.styles, "styles", true); Lum.attach(dev.filters, "filters", true)
        Lum.attach(rawBox, "raw", true)
        navRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_HORIZONTAL }
        navBar = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false; isFillViewport = true
            setBackgroundColor(Ui.card); setPadding(dp(4), dp(4), dp(4), dp(6))
        }
        navCol = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false; isFillViewport = true
            setBackgroundColor(Ui.card); setPadding(dp(2), dp(6), dp(2), dp(6))
        }
        names.forEachIndexed { i, (ic, n) ->
            val item = Lum.navItem(this, ic, n) { selectTab(i) }
            navItems += item
            navRow.addView(item)
        }
        for (bx in tabBoxes) panel.addView(bx)
        selectTab(0)

        applyLayout()
        setContentView(root)
        updateLabels()
        styleChips()
        styleSkinChips()
        loadBase()
    }

    private fun slider(max: Int, start: Int, onChange: (Int) -> Unit, onStop: (() -> Unit)? = null) = SeekBar(this).apply {
        this.max = max; progress = start
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { onChange(p) }
            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) { if (onStop != null) onStop() else render() }
        })
        val sb = this
        Lum.bind(this, start) { p -> sb.progress = p; if (onStop != null) onStop() else render() }
    }

    /** Thanh danh mục: màn ngang = cột dọc sát bảng công cụ; màn dọc = hàng ngang ở đáy. */
    private fun placeNav(landscape: Boolean) {
        (navRow.parent as? ViewGroup)?.removeView(navRow)
        (navBar.parent as? ViewGroup)?.removeView(navBar)
        (navCol.parent as? ViewGroup)?.removeView(navCol)
        navRow.orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
        navRow.gravity = if (landscape) Gravity.CENTER_HORIZONTAL else Gravity.CENTER_HORIZONTAL
        for (it in navItems) it.layoutParams = LinearLayout.LayoutParams(
            if (landscape) dp(76) else ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            if (landscape) bottomMargin = dp(2) else rightMargin = dp(2)
        }
        if (landscape) navCol.addView(navRow) else { navBar.addView(navRow); root.addView(navBar) }
    }

    private fun applyLayout() {
        body.removeAllViews()
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        if (::navRow.isInitialized) placeNav(landscape)
        if (landscape) {
            body.orientation = LinearLayout.HORIZONTAL
            body.addView(zoom, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply {
                leftMargin = dp(8); bottomMargin = dp(8)
            })
            if (::navCol.isInitialized) body.addView(navCol, LinearLayout.LayoutParams(dp(80), ViewGroup.LayoutParams.MATCH_PARENT).apply { leftMargin = dp(6) })
            val wide = resources.configuration.screenWidthDp >= 900
            if (panelBig) body.addView(panelScroll, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f))
            else body.addView(panelScroll, LinearLayout.LayoutParams(dp(if (wide) 420 else 340), ViewGroup.LayoutParams.MATCH_PARENT))
        } else {
            body.orientation = LinearLayout.VERTICAL
            val tall = resources.configuration.screenHeightDp >= 900
            if (!panelBig && previewAspect > 0f) {
                // khung xem vừa đúng tỉ lệ ảnh: ảnh ngang không còn dải đen thừa, bảng điều khiển rộng hơn
                val dm = resources.displayMetrics
                val h = ((dm.widthPixels - dp(16)) * previewAspect).toInt().coerceIn(dp(200), (dm.heightPixels * 0.55f).toInt())
                body.addView(zoom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, h).apply {
                    leftMargin = dp(8); rightMargin = dp(8)
                })
                body.addView(panelScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
                return
            }
            body.addView(zoom, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                leftMargin = dp(8); rightMargin = dp(8)
            })
            if (panelBig) body.addView(panelScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))
            else body.addView(panelScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(if (tall) 400 else 310)))
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyLayout()
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
        if (::lookGrid.isInitialized) lookGrid.release()
        if (::zoom.isInitialized) zoom.release()
    }

    private var sectionNo = 0
    private fun sectionTitle(t: String) = Lum.header(this, t)

    private fun label() = TextView(this).apply {
        textSize = 13f; setTextColor(Ui.ink); setPadding(dp(2), dp(8), 0, 0)
    }

    private fun small(t: String) = TextView(this).apply {
        text = t; textSize = 12f; setTextColor(Ui.mute); setPadding(dp(2), dp(2), 0, dp(4))
    }

    private fun updateLabels() {
        strengthLabel.text = "Độ mạnh màu: $strength%"
        val e = if (ev > 0) "+" + PhotoInfoBuilder.fmt(ev, 1) else PhotoInfoBuilder.fmt(ev, 1)
        evLabel.text = "Độ sáng: $e EV"
        smoothLabel.text = "Mịn da: $smooth" + (if (smooth > 0) " (≈ máy: ${SoftSkin.names[SoftSkin.levelOf(smooth)]})" else "")
        fringeLabel.text = "Xóa viền tím / xanh lá: $defringe%"
        lightLabel.text = "Chuẩn hóa ánh sáng: $light%"
        toneLabel.text = "Màu da tự động: $skinTone%"
        refLabel.text = if (ref == null) "Match màu ảnh mẫu: chưa chọn ảnh" else "Mức giống ảnh mẫu: $refAmount%"
        summary.text = if (selected < 0) "Chưa áp màu mới. Chạm vào một ô màu ở trên."
        else Presets.all[selected].summary()
    }

    private fun styleChips() {
        lookGrid.setSelected(selected)
    }

    /** Phóng to / thu nhỏ bảng điều khiển để xem được nhiều ô màu hơn. */
    private fun togglePanel() {
        panelBig = !panelBig
        expandBtn.text = if (panelBig) "⤡ Thu nhỏ bảng chọn màu" else "⤢ Mở rộng bảng chọn màu"
        applyLayout()
        if (panelBig) panelScroll.post { panelScroll.smoothScrollTo(0, expandBtn.top) }
    }

    /** Dựng lại ảnh xem trước trong lưới khi ảnh nguồn hoặc mức gỡ màu đổi. */
    private fun refreshThumbs() {
        val b = base ?: return
        val inv = if (invertOn) srcPreset else null
        val amount = invAmount / 100f
        val keepWb = !invWb
        val key = "${System.identityHashCode(b)}-${inv != null}-$invAmount-$invWb"
        if (key == thumbKey) return
        thumbKey = key
        worker.execute {
            val s = try { LookGrid.small(b) } catch (t: Throwable) { return@execute }
            val out = if (inv != null) {
                val w = s.width; val h = s.height
                val px = IntArray(w * h); s.getPixels(px, 0, w, 0, 0, w, h)
                LookInverter(inv, amount, keepWb).process(px)
                Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            } else s
            runOnUiThread { lookGrid.setSource(out) }
        }
    }

    private fun styleSkinChips() {
        skinChips.forEachIndexed { i, b ->
            val on = smooth == SoftSkin.appValue[i]
            Film.paintChip(this, b, on)
        }
    }

    private fun select(i: Int) {
        selected = i
        ev = if (i >= 0) Presets.all[i].ev else 0.0
        evBar.progress = (ev * 10 + 10).toInt().coerceIn(0, 20)
        updateLabels(); styleChips(); render()
    }

    private fun toggleCompare() {
        compareOn = !compareOn
        Film.paintChip(this, compareBtn, compareOn)
        zoom.setCompare(if (compareOn && processed != null) croppedBase() else null)
    }

    private fun toggleClip() {
        clipOn = !clipOn
        if (clipOn && skinMapOn) { skinMapOn = false; mapBtn.text = "Bản đồ da: Tắt" }
        Film.paintChip(this, clipBtn, clipOn)
        refreshClip(shownBmp ?: base)
    }

    private fun refreshClip(b: Bitmap?) {
        if (b == null) return
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        val hist = Analysis.histogram(px)
        lastHist = hist
        histView.setData(hist)
        val sm = skinMap
        val mk = maskOverlay()
        zoom.setOverlay(when {
            mk != null -> mk
            clipOn -> Bitmap.createBitmap(Analysis.clipMask(px), w, h, Bitmap.Config.ARGB_8888)
            skinMapOn && sm != null -> try { Crop.apply(sm.overlay(), crop) } catch (t: Throwable) { sm.overlay() }
            else -> null
        }, blinking = mk == null)
    }

    private val skinOn get() = smooth > 0 || blemish
    private val invertOn get() = invert && srcPreset != null
    private val autoParams get() = AutoParams(light, skinTone, if (ref != null) refAmount else 0, ref,
        taste = taste, hints = hints, backlight = backlight)
    private val colorEdit get() = skinOn || selected >= 0 || invertOn || defringe > 0 || autoParams.on || (::dev.isInitialized && dev.p.on) || ai.bokeh > 0 || ai.postOn
    private val anyEdit get() = colorEdit || !crop.isIdentity || ai.on || isRaw

    private fun loadBase() {
        summary.text = "Đang mở ảnh..."
        worker.execute {
            val head = try { Ui.readHead(this, uri, 512 * 1024) } catch (e: Exception) { ByteArray(0) }
            orientation = PhotoInfoBuilder.build("", head).orientation
            hints = try { SonyHints.read(head, orientation) } catch (t: Throwable) { SonyHints.NONE }
            val chk = SourceCheck.check(head)
            val src = PhotoInfoBuilder.sourcePreset(head)?.takeIf { !chk.builtColor }
            val shotSkin = ExifParser.softSkin(head)
            isRaw = RawDecoder.isRaw(this, uri)
            val b0 = try { Ui.decodeMax(this, uri, 1800, orientation, rawParams) } catch (e: Throwable) { null }
            srcBase = b0
            val b = if (b0 != null && ai.preOn) try { aiBase(b0) } catch (t: Throwable) { b0 } else b0
            runOnUiThread {
                if (isRaw) buildRawBox()
                skinShot.text = when (shotSkin) {
                    null -> "Mức Off / Low / Mid / High làm mịn gần giống Soft Skin Effect của máy."
                    0 -> "Lúc chụp: Soft Skin Effect Off. Chọn mức để làm mịn giống máy."
                    else -> "Lúc chụp: Soft Skin Effect ${SoftSkin.names[shotSkin]} (máy đã làm mịn sẵn). Chọn thêm sẽ mịn chồng lên."
                }
                when {
                    chk.builtColor -> srcInfo.text = "Ảnh đã áp màu dựng sẵn bằng app: không gỡ màu lần nữa."
                    src == null -> srcInfo.text = "Ảnh không có thông số Creative Look của Sony: màu mới sẽ áp chồng lên màu sẵn có."
                    src.look == "BW" || src.look == "SE" -> srcInfo.text = "Ảnh chụp đen trắng/sepia: không gỡ lại được màu."
                    else -> {
                        srcPreset = src
                        val m = Presets.match(src)
                        val neutral = src.look == "ST" && src.contrast == 0 && src.highlights == 0 && src.shadows == 0 &&
                            src.fade == 0 && src.saturation == 0 && kotlin.math.abs(src.ab) < 0.3 && kotlin.math.abs(src.gm) < 0.3
                        srcInfo.text = "Lúc chụp: " + src.summary() + when {
                            neutral -> " (ảnh ST 0 — nguồn tốt nhất để đổi màu)"
                            m?.calibInv != null -> " (gỡ màu bằng bảng 3D đã hiệu chỉnh theo máy)"
                            m != null -> " (dùng màu đã hiệu chỉnh theo máy)"
                            else -> " (gỡ màu theo mô hình ước lượng — hiệu chỉnh khe này trong Công thức màu để chính xác hơn, hoặc chụp ST 0)"
                        }
                        invertBox.isEnabled = true
                        invertBox.isChecked = true
                    }
                }
                if (chk.warnings.isNotEmpty()) {
                    // cảnh báo nổi bật: nền hổ phách nhạt, chữ sáng
                    srcInfo.text = srcInfo.text.toString() + "\n\n⚠ " + chk.warnings.joinToString("\n⚠ ")
                    srcInfo.setTextColor(Ui.ink)
                    srcInfo.background = Ui.rounded(this, Ui.accentSoft, 10)
                    srcInfo.setPadding(dp(12), dp(10), dp(12), dp(10))
                } else {
                    srcInfo.background = null
                    srcInfo.setTextColor(Ui.mute)
                }
                if (b == null) {
                    summary.text = "Không mở được ảnh này (định dạng RAW chưa hỗ trợ chỉnh)."
                    saveBtn.isEnabled = false
                } else {
                    base = b
                    show(b)
                    refreshThumbs()
                    updateLabels()
                    if (colorEdit) render()
                }
            }
            if (b != null) {
                val f = try { FaceFinder.detect(b) } catch (e: Throwable) { emptyList() }
                faces = f
                val sm = try { SkinMap.build(this, b, f) } catch (e: Throwable) { null }
                skinMap = sm?.takeIf { f.isNotEmpty() || it.usedPerson }
                runOnUiThread {
                    val m = skinMap
                    val hs = hints.describe()
                    autoInfo.text = (if (m == null) "Không thấy người trong ảnh: chuẩn hóa sáng theo cả ảnh, không chỉnh da." else m.describe()) +
                        (if (hs.isNotBlank()) "\nThông số Sony: $hs." else "")
                    faceInfo.text = if (f.isEmpty()) "Không thấy khuôn mặt: chỉ làm mịn nhẹ theo màu da, không xóa mụn."
                    else "Tìm thấy ${f.size} khuôn mặt. Mắt, lông mày, môi và sợi tóc được giữ nguyên nét."
                    if (skinOn || autoParams.on) render()
                }
            }
        }
    }

    private fun skinDelta(b: Bitmap, px: IntArray): SkinRetouch.Delta? {
        if (!skinOn) return null
        val f = faces ?: return null
        val key = "$smooth-$blemish-${f.size}"
        if (key == deltaKey && delta != null) return delta
        val d = SkinRetouch.compute(px, b.width, b.height, f, smooth / 100f, blemish)
        delta = d; deltaKey = key
        return d
    }

    // ================================================================ Develop

    private fun selectTab(i: Int) {
        if (tab == 6 && i != 6) { dev.stopDrawing(); showMask(-1) }
        if ((tab == 7 || tab == 8) && i != 7 && i != 8 && zoom.penMode) { eraseMode(false, eraseSize); aiPanel.build() }
        tab = i
        tabBoxes.forEachIndexed { k, v -> v.visibility = if (k == i) android.view.View.VISIBLE else android.view.View.GONE }
        navItems.forEachIndexed { k, b -> Lum.paintNav(b, k == i) }
        if (i == 9) dev.buildStyles()
        if (i == 1) dev.buildFilters()
        panelScroll.scrollTo(0, 0)
    }

    override val activity: Activity get() = this

    override fun developChanged() { render() }

    /** Bản đồ hướng dẫn (ảnh nhỏ) cho bước Develop, lưu đệm theo các bước phía trước. */
    private fun guideFor(px: IntArray, w: Int, h: Int, o: EditOptions): DevelopGuide {
        val key = "${o.preset?.slot}-${o.preset?.name}-${o.strength}-${o.ev}-${o.invert}-${o.invertStrength}-${o.invertWb}-" +
            "${o.smooth}-${o.blemish}-${o.defringe}-${o.auto.key()}-${System.identityHashCode(skinMap)}-$w"
        devGuide?.let { if (key == devGuideKey) { it.ai = aiMasks; return it } }
        return DevelopGuide.of(px, w, h, skinMap).also { it.ai = aiMasks; devGuide = it; devGuideKey = key }
    }

    /** Toạ độ trên ảnh đang hiện (0..1) → toạ độ ảnh gốc (0..1), tính cả cắt / xoay và nắn ống kính. */
    private fun toBase(nx: Float, ny: Float): FloatArray {
        val w = (base?.width ?: 1).toFloat(); val h = (base?.height ?: 1).toFloat()
        val q = crop.q
        val fw = CropGeom.frameW(w, h, q); val fh = CropGeom.frameH(w, h, q)
        val fx = (crop.l + nx * (crop.r - crop.l)) * fw; val fy = (crop.t + ny * (crop.b - crop.t)) * fh
        val o = FloatArray(2)
        CropGeom.map(CropGeom.invert(CropGeom.forward(w, h, crop)), fx, fy, o)
        if (dev.p.lensOn) { val wp = Lens.Warp(w.toInt(), h.toInt(), dev.p); val o2 = FloatArray(2); wp.map(o[0], o[1], o2); o[0] = o2[0]; o[1] = o2[1] }
        return floatArrayOf((o[0] / w).coerceIn(0f, 1f), (o[1] / h).coerceIn(0f, 1f))
    }

    /** Toạ độ ảnh gốc (0..1) → ảnh đang hiện (0..1), bỏ qua nắn ống kính (chỉ để vẽ đường dẫn). */
    private fun fromBase(bx: Float, by: Float): FloatArray {
        val w = (base?.width ?: 1).toFloat(); val h = (base?.height ?: 1).toFloat()
        val q = crop.q
        val fw = CropGeom.frameW(w, h, q); val fh = CropGeom.frameH(w, h, q)
        val o = FloatArray(2)
        CropGeom.map(CropGeom.forward(w, h, crop), bx * w, by * h, o)
        return floatArrayOf((o[0] / fw - crop.l) / (crop.r - crop.l), (o[1] / fh - crop.t) / (crop.b - crop.t))
    }

    /** Đổi đường dẫn từ toạ độ ảnh gốc sang toạ độ ảnh đang hiện. */
    private fun guidesToShown(g: FloatArray?): FloatArray? {
        if (g == null) return null
        val w = (base?.width ?: 1).toFloat(); val h = (base?.height ?: 1).toFloat()
        val fw = CropGeom.frameW(w, h, crop.q)
        val fh = CropGeom.frameH(w, h, crop.q)
        val sx = w / ((crop.r - crop.l) * fw)   // tỉ lệ bề rộng ảnh gốc / bề rộng khung hiện
        val sy = h / ((crop.b - crop.t) * fh)
        val out = g.copyOf()
        var i = 0
        while (i < g.size) {
            when (g[i].toInt()) {
                1 -> { val a = fromBase(g[i + 1], g[i + 2]); val b = fromBase(g[i + 3], g[i + 4]); out[i + 1] = a[0]; out[i + 2] = a[1]; out[i + 3] = b[0]; out[i + 4] = b[1]; i += 5 }
                2 -> { val a = fromBase(g[i + 1], g[i + 2]); out[i + 1] = a[0]; out[i + 2] = a[1]; out[i + 3] = g[i + 3] * sx; out[i + 4] = g[i + 4] * sy; i += 5 }
                3 -> { val a = fromBase(g[i + 1], g[i + 2]); out[i + 1] = a[0]; out[i + 2] = a[1]; out[i + 3] = g[i + 3] * sx; i += 4 }
                else -> i = g.size
            }
        }
        return out
    }

    override fun pickColor(onPicked: (DoubleArray) -> Unit) {
        pickCb = onPicked
        Ui.toast(this, "Chạm lên ảnh để chọn màu")
        zoom.onTap = { nx, ny ->
            val px = preDev
            val cb = pickCb
            if (px != null && cb != null) {
                val b = toBase(nx, ny)
                val w = preDevW; val h = preDevH
                val cx = (b[0] * w).toInt().coerceIn(0, w - 1); val cy = (b[1] * h).toInt().coerceIn(0, h - 1)
                var r = 0.0; var g = 0.0; var bl = 0.0; var n = 0
                for (y in (cy - 3).coerceAtLeast(0)..(cy + 3).coerceAtMost(h - 1)) for (x in (cx - 3).coerceAtLeast(0)..(cx + 3).coerceAtMost(w - 1)) {
                    val c = px[y * w + x]; r += (c shr 16) and 255; g += (c shr 8) and 255; bl += c and 255; n++
                }
                cb(LabMath.toLab(r / n / 255.0, g / n / 255.0, bl / n / 255.0))
            } else Ui.toast(this, "Chưa có ảnh xem trước, thử lại sau giây lát")
            pickCb = null
            zoom.onTap = null
        }
    }

    override fun skinLab(): FloatArray? {
        val px = preDev ?: return null
        val m = skinMap ?: return null
        if (m.w != preDevW || m.h != preDevH) return null
        return ColorStats.measure(px, preDevW, preDevH, m).skin
    }

    override fun histogram(): Analysis.Hist? = lastHist

    override fun editMask(index: Int, kind: String) {
        if (index < 0) {
            zoom.penMode = false; zoom.onPen = null; zoom.guides = null
            return
        }
        zoom.penMode = true
        val L = dev.p.layers.getOrNull(index)
        zoom.guides = L?.let { guidesToShown(dev.guideFor(it.mask.kind, it.mask.p)) }
        zoom.onPen = { a, nx, ny ->
            val b = toBase(nx, ny)
            val g = dev.pen(a, b[0], b[1])
            zoom.guides = guidesToShown(g)
            if (a == 2 && kind == "brush") zoom.guides = null
        }
        Ui.toast(this, when (kind) {
            "brush" -> "Một ngón vẽ lên ảnh; hai ngón để phóng to"
            "linear" -> "Kéo từ chỗ chỉnh mạnh nhất tới chỗ hết tác dụng"
            else -> "Kéo từ tâm ra để đặt vùng tròn"
        })
    }

    override fun showMask(index: Int) {
        maskShow = index
        refreshClip(shownBmp ?: base)
    }

    /** Lớp phủ đỏ của mask layer đang xem (theo khung đang cắt). */
    private fun maskOverlay(): Bitmap? {
        if (maskShow < 0 || !::dev.isInitialized) return null
        val L = dev.p.layers.getOrNull(maskShow) ?: return null
        val g = devGuide ?: run {
            val px = preDev ?: return null
            DevelopGuide.of(px, preDevW, preDevH, skinMap).also { devGuide = it }
        }
        val m = g.mask(L.mask)
        val px = IntArray(g.w * g.h) { i -> ((m[i] * 150f).toInt().coerceIn(0, 150) shl 24) or 0xFF2A2A }
        val bmp = Bitmap.createBitmap(px, g.w, g.h, Bitmap.Config.ARGB_8888)
        return try { Crop.apply(bmp, crop) } catch (t: Throwable) { bmp }
    }

    override fun currentStyle(name: String) = StyleData(
        name, dev.p.copy(layers = dev.p.layers.filter { it.mask.kind != "brush" }),
        if (selected >= 0) Presets.all[selected].slot else null, if (selected >= 0) Presets.all[selected].name else null,
        strength, ev, smooth, blemish, defringe, light, skinTone)

    override fun applyStyle(s: StyleData) {
        // giữ các layer vẽ tay của ảnh này, thêm layer của Style
        val keep = dev.p.layers.filter { it.mask.kind == "brush" }
        dev.setParams(s.dev.copy(layers = keep + s.dev.layers))
        val pi = s.presetIndex()
        selected = pi
        ev = s.ev; evBar.progress = (ev * 10 + 10).toInt().coerceIn(0, 20)
        strength = s.strength; strengthBar.progress = strength
        smooth = s.smooth; smoothBar.progress = smooth
        blemish = s.blemish; blemishBox.isChecked = blemish
        defringe = s.defringe; fringeBar.progress = defringe
        setAuto(s.light, s.skinTone)
        updateLabels(); styleChips(); styleSkinChips()
        render()
    }

    // ================================================================ AI & RAW

    override fun aiOps() = ai

    override fun setAiOps(o: AiOps, rebuild: Boolean) {
        ai = o
        aiPanel.build()
        if (rebuild) rebuildBase() else render()
    }

    override fun runBg(label: String, job: () -> Unit) { Thread { job() }.start() }

    /** Áp giảm nhiễu / xóa vật thể lên ảnh xem trước. */
    private fun aiBase(src: Bitmap): Bitmap {
        val w = src.width; val h = src.height
        val px = IntArray(w * h); src.getPixels(px, 0, w, 0, 0, w, h)
        var out = px
        if (ai.denoise > 0 && AiModel.DENOISE.ready(this)) {
            val key = System.identityHashCode(src)
            val dn = denoised?.takeIf { denoisedKey == key } ?: AiTools.denoise(this, px, w, h, 1f) { d, t ->
                runOnUiThread { aiPanel.status?.text = "Đang giảm nhiễu AI: $d/$t ô" }; true
            }.also { denoised = it; denoisedKey = key }
            val k = ai.denoise / 100f
            out = IntArray(w * h) { i ->
                val a = px[i]; val b = dn[i]
                fun m(s: Int) = ((((a shr s) and 255) + ((((b shr s) and 255) - ((a shr s) and 255)) * k)) + 0.5f).toInt()
                (a and -0x1000000) or (m(16) shl 16) or (m(8) shl 8) or m(0)
            }
        }
        if (ai.erases.isNotEmpty() && AiModel.INPAINT.ready(this)) {
            if (out === px) out = px.copyOf()
            for ((i, e) in ai.erases.withIndex()) {
                runOnUiThread { aiPanel.status?.text = "Đang xóa vật thể ${i + 1}/${ai.erases.size}..." }
                AiTools.inpaint(this, out, w, h, AiTools.strokesMask(e.strokes, w, h))
            }
        }
        runOnUiThread { aiPanel.status?.text = "Xong." }
        return Bitmap.createBitmap(out, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
    }

    /** Dựng lại ảnh xem trước từ ảnh gốc khi đổi bước AI / thông số RAW. */
    private fun rebuildBase() {
        val src = srcBase ?: return
        aiPanel.status?.text = "Đang xử lý..."
        worker.execute {
            val nb = try { if (ai.preOn) aiBase(src) else src } catch (t: Throwable) {
                runOnUiThread { aiPanel.status?.text = "Lỗi AI: ${t.message}" }; src
            }
            runOnUiThread {
                base = nb
                delta = null; deltaKey = ""; grade = null; gradeKey = ""
                devGuide = null; devGuideKey = ""; depthMap = null; thumbKey = ""
                show(nb); refreshThumbs(); render()
            }
        }
    }

    /** Dữ liệu cho Relight / mặt / bầu trời (độ sâu, chủ thể, người, khuôn mặt). */
    private fun postCtx(b: Bitmap, o: AiOps): PostAi.Ctx {
        val needDepth = (o.relight > 0 || o.relightBg > 0) && AiModel.DEPTH.ready(this)
        val d = if (needDepth) try { depthFor(b) } catch (t: Throwable) { null } else null
        val sm = skinMap
        val pose = if (o.poseOn) poseFor(b) else emptyList()
        val sky = if (PostAi.isPhotoSky(o.sky)) try { PostAi.loadSky(this, o.sky) } catch (t: Throwable) { null } else null
        return PostAi.Ctx(d, aiMasks["subject"], sm?.person?.let { AiMask(sm.w, sm.h, it) },
            PostAi.normFaces(faces ?: emptyList(), b.width, b.height), pose, sky,
            sm?.hair?.let { AiMask(sm.w, sm.h, it) }, sm?.let { AiMask(it.w, it.h, it.m) })
    }

    private var poseCache: Pair<Int, List<FloatArray>>? = null
    private fun poseFor(b: Bitmap): List<FloatArray> {
        val key = System.identityHashCode(b)
        poseCache?.let { if (it.first == key) return it.second }
        val r = try { PoseFinder.detect(this, b) } catch (t: Throwable) { emptyList() }
        poseCache = key to r
        return r
    }

    override fun pickSky() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(Intent.createChooser(i, "Chọn ảnh bầu trời"), REQ_SKY) }
        catch (t: Throwable) { Ui.toast(this, "Không mở được thư viện ảnh") }
    }

    private fun depthFor(b: Bitmap): AiMask {
        val key = System.identityHashCode(b)
        depthMap?.let { if (depthKey == key) return it }
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        return AiTools.depth(this, px, b.width, b.height).also { depthMap = it; depthKey = key }
    }

    override fun pickPoint(onPicked: (Float, Float) -> Unit) {
        Ui.toast(this, "Chạm lên ảnh để chọn điểm")
        zoom.onTap = { nx, ny ->
            val b = toBase(nx, ny)
            zoom.onTap = null
            onPicked(b[0], b[1])
        }
    }

    override fun computeAiMask(spec: MaskSpec) {
        val b = base ?: return
        val model = if (spec.kind == "subject") AiModel.MATTE else AiModel.SAM
        if (!model.ready(this)) { Ui.toast(this, "Chưa tải mô hình: vào tab AI để tải ${model.title}"); return }
        if (spec.kind == "sam" && spec.strokes.isEmpty()) return
        Ui.toast(this, if (spec.kind == "subject") "Đang tách chủ thể AI..." else "Đang chọn vùng bằng SAM...")
        worker.execute {
            try {
                val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
                val m = if (spec.kind == "subject") AiTools.matte(this, px, b.width, b.height)
                else {
                    val e = AiTools.samEncode(this, px, b.width, b.height, System.identityHashCode(b).toString())
                    AiTools.samMask(this, e, spec.strokes.map { Triple(it.pts[0], it.pts[1], if (it.erase) 0 else 1) })
                }
                aiMasks[MaskRender.aiKey(spec)] = m
                devGuide?.clearMasks()
                runOnUiThread { render(); if (maskShow >= 0) refreshClip(shownBmp ?: base) }
            } catch (t: Throwable) {
                runOnUiThread { Ui.toast(this, "Lỗi AI: ${t.message}") }
            }
        }
    }

    override fun eraseMode(on: Boolean, size: Float): List<Stroke> {
        eraseSize = size
        if (on) {
            zoom.penMode = true
            zoom.onPen = { a, nx, ny ->
                val b = toBase(nx, ny)
                when (a) {
                    0 -> erasePts = arrayListOf(b[0], b[1])
                    1 -> { erasePts += b[0]; erasePts += b[1] }
                    2 -> {
                        erasePts += b[0]; erasePts += b[1]
                        eraseStrokes += Stroke(erasePts.toFloatArray(), eraseSize, 0.7f, false)
                        erasePts = ArrayList()
                        showEraseOverlay()
                    }
                    3 -> erasePts = ArrayList()
                }
                zoom.guides = guidesToShown(floatArrayOf(3f, b[0], b[1], eraseSize))
            }
            return emptyList()
        }
        zoom.penMode = false; zoom.onPen = null; zoom.guides = null
        val out = ArrayList(eraseStrokes)
        eraseStrokes.clear()
        refreshClip(shownBmp ?: base)
        return out
    }

    private fun showEraseOverlay() {
        val b = base ?: return
        val w = max(1, b.width / 2); val h = max(1, b.height / 2)
        val m = AiTools.strokesMask(eraseStrokes, w, h)
        val px = IntArray(w * h) { i -> ((m[i] * 160f).toInt().coerceIn(0, 160) shl 24) or 0xFF3030 }
        val bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        zoom.setOverlay(try { Crop.apply(bmp, crop) } catch (t: Throwable) { bmp }, blinking = false)
    }

    private fun buildRawBox() {
        val v = rawBox; v.removeAllViews(); v.visibility = android.view.View.VISIBLE
        v.addView(sectionTitle("RAW"))
        v.addView(small("Ảnh RAW được giải mã bằng LibRaw (cân bằng trắng của máy, màu sRGB). Phơi sáng và cứu vùng sáng làm trên dữ liệu RAW nên giữ được chi tiết vùng cháy hơn JPEG."))
        val evLab = label(); v.addView(evLab)
        fun showEv() { evLab.text = "Phơi sáng RAW: " + (if (rawParams.ev > 0) "+" else "") + PhotoInfoBuilder.fmt(rawParams.ev.toDouble(), 1) + " EV" }
        showEv()
        v.addView(slider(50, ((rawParams.ev + 2f) * 10).toInt(), onChange = { rawParams = rawParams.copy(ev = it / 10f - 2f); showEv() }, onStop = { reloadRaw() }))
        val recLab = label(); v.addView(recLab)
        recLab.text = "Cứu vùng sáng: ${rawParams.recovery}%"
        v.addView(slider(100, rawParams.recovery, onChange = { rawParams = rawParams.copy(recovery = it); recLab.text = "Cứu vùng sáng: $it%" }, onStop = { reloadRaw() }))
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val modes = listOf(0 to "Vùng cháy: Cắt", 2 to "Trộn", 5 to "Dựng lại")
        val btns = ArrayList<Button>()
        modes.forEachIndexed { i, (m, t) ->
            val b = Ui.button(this, t, false) {
                rawParams = rawParams.copy(hlMode = m)
                btns.forEachIndexed { k, bb -> Film.paintChip(this, bb, modes[k].first == m) }
                reloadRaw()
            }
            Film.paintChip(this, b, rawParams.hlMode == m); btns += b
            row.addView(b, LinearLayout.LayoutParams(0, dp(36), if (i == 0) 1.4f else 1f).apply { rightMargin = dp(6) })
        }
        v.addView(row)
    }

    private fun reloadRaw() {
        summary.text = "Đang giải mã lại RAW..."
        worker.execute {
            val b0 = try { Ui.decodeMax(this, uri, 1800, orientation, rawParams) } catch (e: Throwable) { null }
            runOnUiThread {
                if (b0 != null) { srcBase = b0; denoised = null; rebuildBase() }
                updateLabels()
            }
        }
    }

    override fun thumbSource(): Triple<IntArray, Int, Int>? {
        val px = preDev ?: base?.let { b -> IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) } } ?: return null
        thumbSrc?.let { if (thumbSrcFrom === px || (preDev == null && thumbSrcFrom != null)) return it }
        val w = if (preDev != null) preDevW else base!!.width; val h = if (preDev != null) preDevH else base!!.height
        val tw = 180; val th = max(1, h * tw / w)
        val out = IntArray(tw * th) { i -> Lens.bilinear(px, w, h, (i % tw + 0.5f) * w / tw - 0.5f, (i / tw + 0.5f) * h / th - 0.5f) }
        return Triple(out, tw, th).also { thumbSrc = it; thumbSrcFrom = px }
    }

    private fun options() = EditOptions(
        preset = if (selected >= 0) Presets.all[selected] else null,
        strength = strength / 100f, ev = ev, invert = invertOn, invertStrength = invAmount / 100f, invertWb = invWb,
        smooth = smooth, blemish = blemish, defringe = defringe,
        crop = crop.takeIf { !it.isIdentity },
        auto = autoParams,
        develop = dev.p,
        ai = ai,
        raw = rawParams
    )

    /** Chạy đúng các bước chỉnh trên ảnh xem trước; trả về ảnh đã chỉnh (chưa áp tự động) và bảng tự động. */
    private fun gradeFor(b: Bitmap, px: IntArray, o: EditOptions): AutoGrade? {
        if (!o.auto.on) return null
        val m = skinMap
        val key = "${o.preset?.slot}-${o.preset?.name}-${o.strength}-${o.ev}-${o.invert}-${o.invertStrength}-${o.invertWb}-" +
            "${o.smooth}-${o.blemish}-${o.defringe}-${o.auto.key()}-${System.identityHashCode(m)}-${System.identityHashCode(b)}"
        if (key == gradeKey && grade != null) return grade
        val g = AutoGrade.compute(px, b.width, b.height, m, o.auto, faces ?: emptyList())
        grade = g; gradeKey = key
        runOnUiThread { if (g.note.isNotBlank()) autoInfo.text = "Tự động: " + g.note }
        return g
    }

    /** Ảnh xem trước qua các bước trước bước tự động. */
    private fun upstream(b: Bitmap, o: EditOptions, inv: Preset?): IntArray {
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        if (o.defringe > 0) Defringe.process(px, w, 0, h, 0, Defringe.radiusFor(w), o.defringe / 100f, true)
        val d = skinDelta(b, px.copyOf())
        if (d != null) SkinRetouch.apply(d, px, w, h, 0, h)
        if (inv != null) LookInverter(inv, o.invertStrength, !o.invertWb).process(px)
        o.preset?.let { ColorEngine(it, o.ev, o.strength).process(px) }
        return px
    }

    private fun setAuto(l: Int, t: Int) {
        light = l; skinTone = t
        lightBar.progress = l; toneBar.progress = t
        updateLabels()
    }

    /** Một chạm: cân sáng + chỉnh da; nếu có ảnh mẫu thì giống mẫu 80%. */
    private fun autoOneTap() {
        setAuto(70, 75)
        if (ref != null && refAmount == 0) { refAmount = 80; refBar.progress = 80; updateLabels() }
        render()
    }

    private fun toggleSkinMap() {
        val m = skinMap
        if (m == null) { Ui.toast(this, "Chưa có bản đồ da (không thấy người hoặc đang dựng)"); return }
        skinMapOn = !skinMapOn
        mapBtn.text = if (skinMapOn) "Bản đồ da: Bật" else "Bản đồ da: Tắt"
        if (skinMapOn && clipOn) { clipOn = false; Film.paintChip(this, clipBtn, false) }
        refreshClip(shownBmp ?: base)
    }

    private fun pickRef() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE) }
        try { startActivityForResult(Intent.createChooser(i, "Chọn ảnh mẫu"), REQ_REF) }
        catch (e: Exception) { Ui.toast(this, "Không mở được thư viện ảnh") }
    }

    private fun pickTaste() {
        val i = Intent(Intent.ACTION_GET_CONTENT).apply {
            type = "image/*"; addCategory(Intent.CATEGORY_OPENABLE); putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true)
        }
        try { startActivityForResult(Intent.createChooser(i, "Chọn 10–20 ảnh đẹp nhất của bạn"), REQ_TASTE) }
        catch (e: Exception) { Ui.toast(this, "Không mở được thư viện ảnh") }
    }

    private fun showTaste() {
        val t = taste
        tasteInfo.text = if (t == null) "Chọn 10–20 ảnh bạn thấy đẹp nhất (đã chỉnh xong). App học độ sáng da, tông da, độ đậm và độ sáng cảnh bạn hay chọn, rồi nút Tự động sẽ chỉnh theo gu đó thay cho mục tiêu chuẩn."
        else "Đang dùng gu: ${t.name}" + (t.skin?.let { s ->
            val hue = Math.toDegrees(kotlin.math.atan2(s[2].toDouble(), s[1].toDouble())).toInt()
            " · da sáng L*=${s[0].toInt()}, tông ${hue}°, độ đậm ${kotlin.math.hypot(s[1].toDouble(), s[2].toDouble()).toInt()}"
        } ?: " · (các ảnh không có người: chỉ học độ sáng cảnh)") + ". Dùng cho cả chỉnh hàng loạt."
    }

    private fun clearRef() {
        ref = null; refAmount = 0; refBar.progress = 0
        RefStore.save(this, null)
        showRef(); updateLabels(); render()
    }

    private fun showRef() {
        val r = ref
        refInfo.text = if (r == null) "Chọn một ảnh có màu bạn thích (ảnh của mình hoặc ảnh tham khảo). App học tông sáng, màu nền và màu da của ảnh đó rồi áp sang ảnh này; da được xử lý riêng nên không bị nhuộm màu nền."
        else "Ảnh mẫu: ${r.name.ifBlank { "(không tên)" }}" + (if (r.skin != null) " · có da người, da sẽ theo da ảnh mẫu" else " · không có người, da giữ màu riêng") +
            ". Ảnh mẫu được nhớ cho cả chỉnh hàng loạt."
        refBar.isEnabled = r != null
    }

    // ================================================================ Hoàn tác / làm lại

    /** Toàn bộ thông số chỉnh của ảnh tại một thời điểm (các đối tượng bên trong đều bất biến). */
    private data class Snap(
        val selected: Int, val strength: Int, val ev: Double, val smooth: Int, val blemish: Boolean,
        val invert: Boolean, val invAmount: Int, val invWb: Boolean, val defringe: Int,
        val light: Int, val skinTone: Int, val refAmount: Int,
        val dev: DevelopParams, val ai: AiOps, val crop: CropSpec
    )

    private fun snap() = Snap(selected, strength, ev, smooth, blemish, invert, invAmount, invWb, defringe,
        light, skinTone, refAmount, dev.p, ai, crop)

    private val undoStack = ArrayList<Snap>()
    private val redoStack = ArrayList<Snap>()
    private var committed: Snap? = null
    private var restoring = false
    private val histHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val commitRun = Runnable { commitHistory() }

    private fun pendingChange() = committed?.let { ::dev.isInitialized && snap() != it } ?: false

    /** Gọi mỗi lần ảnh vẽ lại: gom các thay đổi liên tiếp (kéo thanh trượt) thành một bước sau 0,7 giây. */
    private fun noteChange() {
        if (restoring || !::dev.isInitialized) return
        val c = committed
        if (c == null) { committed = snap(); return }
        if (snap() != c) { histHandler.removeCallbacks(commitRun); histHandler.postDelayed(commitRun, 700) }
        updateUndoButtons()
    }

    private fun commitHistory() {
        histHandler.removeCallbacks(commitRun)
        if (!::dev.isInitialized) return
        val now = snap(); val c = committed
        if (c != null && now != c) {
            undoStack += c
            if (undoStack.size > 80) undoStack.removeAt(0)
            redoStack.clear()
        }
        committed = now
        updateUndoButtons()
    }

    private fun undo() {
        commitHistory()
        if (undoStack.isEmpty()) { Ui.toast(this, "Không còn bước nào để hoàn tác"); return }
        val prev = undoStack.removeAt(undoStack.size - 1)
        committed?.let { redoStack += it }
        restore(prev)
    }

    private fun redo() {
        commitHistory()
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.size - 1)
        committed?.let { undoStack += it }
        restore(next)
    }

    /** Chấm báo trên thanh danh mục: tab nào đã có chỉnh sửa. */
    private fun updateTabDots() {
        if (navItems.size < 10 || !::dev.isInitialized) return
        val p = dev.p; val o = ai
        fun id(c: FloatArray) = c.contentEquals(Curves.ID)
        val on = booleanArrayOf(
            selected >= 0 || invert || strength != 100 || ev != 0.0,
            p.filterId.isNotEmpty(),
            !crop.isIdentity || light > 0 || skinTone > 0 || refAmount > 0 || defringe > 0,
            p.cb.any { it != 0f } || p.colors.isNotEmpty() || p.skin != null || p.saturation != 0 || p.vibrance != 0 || p.temp != 0 || p.tint != 0,
            p.exposure != 0f || p.contrast != 0 || p.brightness != 0 || p.highlight != 0 || p.shadow != 0 || p.white != 0 || p.black != 0 ||
                p.lvIn0 != 0 || p.lvIn1 != 255 || p.lvGamma != 1f || p.lvOut0 != 0 || p.lvOut1 != 255 ||
                !id(p.curveRgb) || !id(p.curveLuma) || !id(p.curveR) || !id(p.curveG) || !id(p.curveB) ||
                p.clarity != 0 || p.structure != 0 || p.dehaze != 0,
            p.sharpen != 0 || p.nrLuma != 0 || p.nrColor != 0 || p.grain != 0 || p.vignette != 0 || p.distortion != 0 || p.keystoneV != 0 || p.keystoneH != 0,
            p.layers.isNotEmpty(),
            o.denoise > 0 || o.erases.isNotEmpty() || o.bokeh > 0 || o.relight > 0 || o.relightBg > 0 || o.sky > 0 || o.restore > 0,
            smooth > 0 || blemish || o.faceOn || o.poseOn || o.hair > 0 || o.hairShine > 0,
            false)
        navItems.forEachIndexed { i, it -> Lum.setDot(it, on.getOrElse(i) { false }) }
    }

    private fun updateUndoButtons() {
        updateTabDots()
        if (!::undoBtn.isInitialized) return
        undoBtn.alpha = if (undoStack.isNotEmpty() || pendingChange()) 1f else 0.35f
        redoBtn.alpha = if (redoStack.isNotEmpty()) 1f else 0.35f
    }

    /** Trả mọi thông số và điều khiển về trạng thái [s]. */
    private fun restore(s: Snap) {
        restoring = true
        val rebuild = s.ai.key() != ai.key()
        val cropMoved = s.crop != crop
        try {
            selected = s.selected
            strength = s.strength; strengthBar.progress = strength
            ev = s.ev; evBar.progress = (ev * 10 + 10).toInt().coerceIn(0, 20)
            smooth = s.smooth; smoothBar.progress = smooth
            blemish = s.blemish; blemishBox.isChecked = blemish
            defringe = s.defringe; fringeBar.progress = defringe
            invert = s.invert; invertBox.isChecked = invert
            invAmount = s.invAmount; invBar.progress = invAmount
            invWb = s.invWb; wbBox.isChecked = invWb
            setAuto(s.light, s.skinTone)
            refAmount = s.refAmount; refBar.progress = refAmount
            crop = s.crop
            dev.setParams(s.dev)
            ai = s.ai; aiPanel.build()
            updateLabels(); styleChips(); styleSkinChips()
        } finally {
            committed = s
            restoring = false
        }
        updateUndoButtons()
        when {
            rebuild -> rebuildBase()
            cropMoved -> { cropChanged(); render() }
            else -> render()
        }
    }

    private fun render() {
        noteChange()
        val b = base ?: return
        refreshThumbs()
        if (!colorEdit) {
            processed = null; show(b); return
        }
        val my = ++token
        val o = options()
        val inv = if (invertOn) srcPreset else null
        worker.execute {
            if (my != token) return@execute
            val w = b.width; val h = b.height
            val px = upstream(b, o, inv)
            gradeFor(b, px, o)?.apply(px, w, h, 0, h)
            preDev = px.copyOf(); preDevW = w; preDevH = h
            val dp0 = o.develop
            var out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
            if (dp0.on || o.ai.bokeh > 0 || o.ai.postOn) {
                if (dp0.on) DevelopEngine.applyAll(px, w, h, dp0, guideFor(px, w, h, o))
                if (o.ai.postOn) try { PostAi.apply(px, w, h, o.ai, postCtx(b, o.ai)) } catch (t: Throwable) { }
                if (o.ai.bokeh > 0 && AiModel.DEPTH.ready(this)) try {
                    val d = depthFor(b)
                    AiTools.bokeh(px, w, h, d, AiTools.focusDepth(d, o.ai, aiMasks["subject"] ?: skinMap?.person?.let { AiMask(skinMap!!.w, skinMap!!.h, it) }),
                        o.ai.bokeh / 100f, aiMasks["subject"])
                } catch (t: Throwable) { }
                out = Lens.apply(Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888), dp0)
            }
            runOnUiThread {
                if (my != token) return@runOnUiThread
                processed = out
                show(out)
            }
        }
    }

    private fun save() {
        if (!anyEdit) { Ui.toast(this, "Chưa có chỉnh sửa nào"); return }
        if (saving) return
        val b = base ?: return
        saving = true
        saveBtn.text = "Đang lưu..."
        val o = options()
        worker.execute {
            var saved: Processor.Saved? = null
            val msg = try {
                val bpx = IntArray(b.width * b.height)
                b.getPixels(bpx, 0, b.width, 0, 0, b.width, b.height)
                val d = skinDelta(b, bpx)
                val g = if (o.auto.on) gradeFor(b, upstream(b, o, if (invertOn) srcPreset else null), o) else null
                val gd = if (o.develop.on) {
                    val pre = upstream(b, o, if (invertOn) srcPreset else null)
                    g?.apply(pre, b.width, b.height, 0, b.height)
                    guideFor(pre, b.width, b.height, o)
                } else null
                saved = Processor.processAndSave(this, uri, o, d, g, gd, aiMasks["subject"],
                    if ((o.ai.bokeh > 0 || o.ai.relight > 0 || o.ai.relightBg > 0) && AiModel.DEPTH.ready(this)) try { depthFor(b) } catch (t: Throwable) { null } else null,
                    if (o.ai.postOn) postCtx(b, o.ai) else null)
                "Đã lưu: Pictures/LookExif/${saved!!.name}"
            } catch (t: Throwable) {
                if (t is OutOfMemoryError) "Không đủ bộ nhớ để lưu đủ độ phân giải. Chọn lưu 8MP trong Cài đặt."
                else "Lỗi khi lưu: ${t.message}"
            }
            runOnUiThread {
                saving = false
                saveBtn.text = "Lưu ảnh"
                Ui.toast(this, msg)
                saved?.let { Share.prompt(this, it.uri, it.name) }
            }
        }
    }

    /** Tỉ lệ cao/rộng của ảnh đang xem (0 = chưa biết). */
    private var previewAspect = 0f

    /** Hiện ảnh (đã cắt / xoay theo khung đang chọn). */
    private fun show(out: Bitmap) {
        var shown = try { Crop.apply(out, crop) } catch (t: Throwable) { out }
        if (::dev.isInitialized && dev.p.totalVignette != 0 && out !== base) shown = Lens.vignette(if (shown === out) shown.copy(Bitmap.Config.ARGB_8888, true) else shown, dev.p.totalVignette)
        val asp = shown.height.toFloat() / shown.width.coerceAtLeast(1)
        if (kotlin.math.abs(asp - previewAspect) > 0.01f) { previewAspect = asp; applyLayout() }
        val cur = shownBmp
        if (cur == null || cur.width != shown.width || cur.height != shown.height) zoom.setImage(shown) else zoom.swapBitmap(shown)
        shownBmp = shown
        zoom.setCompare(if (compareOn && processed != null) croppedBase() else null)
        refreshClip(shown)
    }

    private fun croppedBase(): Bitmap? {
        val b = base ?: return null
        if (crop.isIdentity) return b
        if (baseCropKey != crop || baseCropped == null) {
            baseCropped = try { Crop.apply(b, crop) } catch (t: Throwable) { b }
            baseCropKey = crop
        }
        return baseCropped
    }

    private fun openCrop() {
        val b = base ?: run { Ui.toast(this, "Ảnh chưa mở xong"); return }
        CropBridge.preview = processed ?: b
        CropBridge.faces = faces ?: emptyList()
        CropBridge.spec = crop
        CropBridge.result = null
        startActivityForResult(Intent(this, CropActivity::class.java), REQ_CROP)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_TASTE && resultCode == RESULT_OK) {
            val list = ArrayList<Uri>()
            data?.clipData?.let { cd -> for (k in 0 until cd.itemCount) list += cd.getItemAt(k).uri }
            if (list.isEmpty()) data?.data?.let { list += it }
            if (list.isEmpty()) return
            tasteInfo.text = "Đang học gu từ ${list.size} ảnh..."
            worker.execute {
                val stats = list.take(40).mapNotNull { u -> try { RefStore.measure(this, u) } catch (t: Throwable) { null } }
                runOnUiThread {
                    if (stats.isEmpty()) { Ui.toast(this, "Không đọc được ảnh nào"); showTaste(); return@runOnUiThread }
                    val t = ColorStats.merge(stats, "${stats.size} ảnh (${stats.count { it.skin != null }} ảnh có người)")
                    taste = t; RefStore.saveTaste(this, t)
                    showTaste()
                    if (light == 0 && skinTone == 0) setAuto(70, 75)
                    render()
                }
            }
            return
        }
        if (requestCode == REQ_SKY && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            worker.execute {
                val ok = try {
                    contentResolver.openInputStream(u)?.use { inp -> java.io.File(filesDir, "sky_custom.jpg").outputStream().use { inp.copyTo(it) } } != null
                } catch (t: Throwable) { false }
                runOnUiThread {
                    if (!ok) { Ui.toast(this, "Không đọc được ảnh trời"); return@runOnUiThread }
                    setAiOps(ai.copy(sky = PostAi.SKY_CUSTOM), false)
                }
            }
            return
        }
        if (requestCode == REQ_REF && resultCode == RESULT_OK) {
            val u = data?.data ?: return
            refInfo.text = "Đang đọc ảnh mẫu..."
            worker.execute {
                val st = try { RefStore.measure(this, u) } catch (t: Throwable) { null }
                runOnUiThread {
                    if (st == null) { Ui.toast(this, "Không đọc được ảnh mẫu"); showRef(); return@runOnUiThread }
                    ref = st; RefStore.save(this, st)
                    refAmount = 80; refBar.progress = 80
                    showRef(); updateLabels(); render()
                }
            }
            return
        }
        if (requestCode == REQ_CROP) {
            if (resultCode == RESULT_OK) CropBridge.result?.let { crop = it }
            CropBridge.preview = null; CropBridge.result = null
            cropChanged()
        }
    }

    private fun cropChanged() {
        val b = base
        cropInfo.text = if (b == null) "Chưa cắt / xoay" else {
            var (fw, fh) = Ui.pixelSize(this, uri, orientation)
            if (fw <= 0 || fh <= 0) { fw = b.width; fh = b.height }
            val maxSide = if (AppSettings.fullRes(this)) 12000 else 4000
            if (maxOf(fw, fh) > maxSide) { val k = maxSide.toFloat() / maxOf(fw, fh); fw = (fw * k).toInt(); fh = (fh * k).toInt() }
            val (ow, oh) = CropGeom.outSize(fw, fh, crop)
            if (crop.isIdentity) "Chưa cắt / xoay" else crop.describe(b.width, b.height).substringAfter(" · ", "").let { d ->
                "Ảnh lưu ${ow}×${oh}" + (if (d.isNotBlank()) " · $d" else "")
            }
        }
        (processed ?: b)?.let { show(it) }
    }

    private fun dp(v: Int) = Ui.dp(this, v)

    companion object { private const val REQ_CROP = 71; private const val REQ_REF = 72; private const val REQ_TASTE = 73; private const val REQ_SKY = 74 }
}
