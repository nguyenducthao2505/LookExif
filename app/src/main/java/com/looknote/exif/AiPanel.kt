package com.looknote.exif

import android.app.Activity
import android.app.AlertDialog
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.roundToInt

/** Màn chỉnh ảnh cung cấp cho tab AI. */
interface AiHost {
    val activity: Activity
    fun aiOps(): AiOps
    /** Đổi thông số AI; [rebuild] = cần dựng lại ảnh gốc (giảm nhiễu, xóa vật thể). */
    fun setAiOps(o: AiOps, rebuild: Boolean)
    /** Bật / tắt tô vùng cần xóa; khi tắt trả về các nét đã tô. */
    fun eraseMode(on: Boolean, size: Float): List<Stroke>
    fun pickPoint(onPicked: (Float, Float) -> Unit)
    fun computeAiMask(spec: MaskSpec)
    fun runBg(label: String, job: () -> Unit)
    /** Chọn ảnh bầu trời của bạn từ thư viện. */
    fun pickSky()
}

/** Tab AI: tải mô hình, giảm nhiễu AI, xóa vật thể, tách chủ thể, xóa phông. */
class AiPanel(private val host: AiHost) {
    private val c = host.activity
    val box = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    /** Tab Chân dung: làm đẹp mặt, mắt, trang điểm, răng, tóc, dáng người. */
    val portrait = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    private var cur: LinearLayout = box
    private fun dp(v: Int) = Ui.dp(c, v)
    private var erasing = false
    private var locking = false
    private var brush = 0.04f
    var status: TextView? = null

    private fun title(t: String) = Lum.header(c, t)
    private fun note(t: String) = TextView(c).apply { text = t; textSize = 11.5f; setTextColor(Ui.mute); setPadding(dp(2), dp(2), 0, dp(4)) }

    private fun buttons(vararg items: Pair<String, () -> Unit>) {
        val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        items.forEachIndexed { i, (t, f) ->
            row.addView(Ui.button(c, t, false, f), LinearLayout.LayoutParams(0, dp(38), 1f).apply { if (i < items.size - 1) rightMargin = dp(6) })
        }
        cur.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
    }

    private fun slider(name: String, value: Int, fmt: (Int) -> String = { "$it%" }, def: Int = 0, onSet: (Int) -> Unit) {
        val lab = TextView(c).apply { textSize = 13f; setTextColor(Ui.ink); setPadding(dp(2), dp(6), 0, 0); text = "$name: ${fmt(value)}" }
        val sb = SeekBar(c).apply {
            max = 100; progress = value
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) { lab.text = "$name: ${fmt(p)}" }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) { onSet(s?.progress ?: 0) }
            })
        }
        Lum.bind(sb, def) { p -> sb.progress = p; onSet(p) }
        cur.addView(lab); cur.addView(sb)
    }

    /** Cần mô hình: chưa tải thì hỏi tải. */
    private fun need(m: AiModel, then: () -> Unit) {
        if (m.ready(c)) { then(); return }
        AlertDialog.Builder(c).setTitle(m.title)
            .setMessage("Cần tải mô hình khoảng ${m.sizeMb} MB (một lần, nên dùng Wi-Fi). Giấy phép: ${m.license}.")
            .setPositiveButton("Tải") { _, _ -> download(m, then) }
            .setNegativeButton("Hủy", null).show()
    }

    private fun download(m: AiModel, then: (() -> Unit)? = null) {
        host.runBg("Đang tải ${m.title}") {
            try {
                ModelStore.download(c, m) { d, t -> c.runOnUiThread { status?.text = "Đang tải ${m.title}: $d / $t MB" } }
                c.runOnUiThread { status?.text = "Đã tải ${m.title}."; build(); then?.invoke() }
            } catch (t: Throwable) {
                c.runOnUiThread { status?.text = "Tải lỗi: ${t.message}. Kiểm tra mạng rồi thử lại." }
            }
        }
    }

    fun build() {
        var v = box; cur = box; v.removeAllViews(); portrait.removeAllViews()
        val ai = host.aiOps()
        val st = note("Mô hình AI mã nguồn mở, chạy ngay trên điện thoại (không gửi ảnh đi đâu).")
        status = st; v.addView(st)

        v.addView(title("Giảm nhiễu AI"))
        v.addView(note("SCUNet khử nhiễu ảnh ISO cao mà vẫn giữ chi tiết. Khi lưu, ảnh lớn có thể mất vài phút."))
        slider("Mức giảm nhiễu", ai.denoise) { x -> need(AiModel.DENOISE) { host.setAiOps(host.aiOps().copy(denoise = x), true) } }

        v.addView(title("Xóa vật thể"))
        v.addView(note("Tô lên vật cần xóa (người qua đường, rác, dây điện...), rồi bấm Xóa. MI-GAN vẽ lại nền cho vùng nhỏ; " +
            "nếu đã tải LaMa, vùng lớn (người, xe, cả mảng) tự dùng LaMa để lấp liền mạch hơn."))
        buttons((if (erasing) "✓ Xóa vùng đã tô" else "✎ Tô vật cần xóa") to {
            need(if (AiModel.LAMA.ready(c)) AiModel.LAMA else AiModel.INPAINT) {
                if (!erasing) { erasing = true; host.eraseMode(true, brush) }
                else {
                    erasing = false
                    val st = host.eraseMode(false, brush)
                    if (st.isNotEmpty()) host.setAiOps(host.aiOps().let { it.copy(erases = it.erases + EraseOp(st)) }, true)
                }
                build()
            }
        }, "Hoàn tác" to {
            val o = host.aiOps()
            if (erasing) { erasing = false; host.eraseMode(false, brush); build() }
            else if (o.erases.isNotEmpty()) host.setAiOps(o.copy(erases = o.erases.dropLast(1)), true)
        })
        slider("Cỡ cọ", (brush * 1000).roundToInt().coerceIn(5, 100), { "${it / 10f}%" }) { x -> brush = x.coerceAtLeast(5) / 1000f; if (erasing) host.eraseMode(true, brush) }
        if (ai.erases.isNotEmpty()) v.addView(note("Đã xóa ${ai.erases.size} vùng."))

        v.addView(title("Tách chủ thể"))
        v.addView(note("BiRefNet tách người / vật chính với mép tóc chi tiết; dùng cho mask \"AI: Chủ thể\" ở tab Layer và để giữ nét khi xóa phông."))
        buttons("Tách chủ thể AI" to { need(AiModel.MATTE) { host.computeAiMask(MaskSpec("subject")) } })

        v.addView(title("Xóa phông"))
        v.addView(note("Depth Anything ước lượng độ sâu, làm mờ nền theo khoảng cách như ống kính khẩu lớn. Mặc định lấy nét theo chủ thể / người; có thể chạm chọn điểm nét."))
        slider("Độ mờ nền", ai.bokeh) { x -> need(AiModel.DEPTH) { host.setAiOps(host.aiOps().copy(bokeh = x), false) } }
        buttons("Chạm chọn điểm nét" to {
            host.pickPoint { x, y -> host.setAiOps(host.aiOps().copy(focusX = x, focusY = y), false) }
        }, "Nét theo chủ thể" to { host.setAiOps(host.aiOps().copy(focusX = -1f, focusY = -1f), false) })

        v.addView(title("Relight AI"))
        v.addView(note("Chiếu sáng lại theo bản đồ độ sâu: làm sáng chủ thể ở gần, tối dần nền phía xa, đổi màu ánh sáng. " +
            "Bấm \"Tách chủ thể AI\" trước để mép người chính xác hơn."))
        slider("Sáng chủ thể", ai.relight) { x -> need(AiModel.DEPTH) { host.setAiOps(host.aiOps().copy(relight = x), false) } }
        slider("Tối nền", ai.relightBg) { x -> need(AiModel.DEPTH) { host.setAiOps(host.aiOps().copy(relightBg = x), false) } }
        slider("Màu ánh sáng", (ai.relightWarm + 100) / 2, { val k = it * 2 - 100; if (k > 0) "ấm +$k" else if (k < 0) "lạnh $k" else "trung tính" }, 50) { x ->
            host.setAiOps(host.aiOps().copy(relightWarm = x * 2 - 100), false) }
        slider("Chống quầng sáng", ai.dehalo, def = 60) { x -> host.setAiOps(host.aiOps().copy(dehalo = x), false) }

        fun set(f: (AiOps) -> AiOps) = host.setAiOps(f(host.aiOps()), false)
        fun chips(names: List<String>, sel: Int, onPick: (Int) -> Unit) {
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
            val sc = android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(row) }
            names.forEachIndexed { i, n ->
                val bt = Ui.button(c, n, false) { onPick(i) }
                Film.paintChip(c, bt, sel == i)
                row.addView(bt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { rightMargin = dp(6) })
            }
            v.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        }

        v = portrait; cur = portrait
        v.addView(title("Áp cho ai"))
        v.addView(note("Ảnh nhiều người: chọn người được làm đẹp / chỉnh dáng."))
        chips(listOf("Mọi người", "Người lớn nhất", "☝ Chạm chọn người"), ai.target) { i ->
            if (i == 2) host.pickPoint { x, y -> set { it.copy(target = 2, tx = x, ty = y) } }
            else set { it.copy(target = i) }
        }

        v.addView(title("Mặt"))
        v.addView(note("Làm mịn da và xóa mụn nằm ở tab Cơ bản → Da."))
        slider("Ánh sáng mặt", ai.faceLight) { x -> set { it.copy(faceLight = x) } }
        slider("Bóp mặt (V-line)", ai.faceSlim) { x -> set { it.copy(faceSlim = x) } }
        slider("Xóa nếp nhăn", ai.wrinkle) { x -> set { it.copy(wrinkle = x) } }

        v.addView(title("Mắt"))
        slider("To mắt", ai.eyeBig) { x -> set { it.copy(eyeBig = x) } }
        slider("Sáng mắt", ai.eyes) { x -> set { it.copy(eyes = x) } }
        slider("Xóa quầng thâm", ai.darkCircle) { x -> set { it.copy(darkCircle = x) } }
        slider("Xóa bọng mắt", ai.eyeBag) { x -> set { it.copy(eyeBag = x) } }

        v.addView(title("Trang điểm"))
        v.addView(note("Son"))
        chips(Beauty.LIP_COLORS.map { it.first }, ai.lipColor) { i -> set { it.copy(lipColor = i, lip = if (it.lip == 0) 50 else it.lip) } }
        slider("Đậm son", ai.lip) { x -> set { it.copy(lip = x) } }
        v.addView(note("Má hồng"))
        chips(Beauty.BLUSH_COLORS.map { it.first }, ai.blushColor) { i -> set { it.copy(blushColor = i, blush = if (it.blush == 0) 40 else it.blush) } }
        slider("Má hồng", ai.blush) { x -> set { it.copy(blush = x) } }
        v.addView(note("Chân mày"))
        chips(Beauty.BROW_COLORS.map { it.first }, ai.browColor) { i -> set { it.copy(browColor = i, brow = if (it.brow == 0) 40 else it.brow) } }
        slider("Đậm chân mày", ai.brow) { x -> set { it.copy(brow = x) } }

        v.addView(title("Răng"))
        v.addView(note("Tự tách răng theo viền trong của môi và màu (loại lợi, môi, lưỡi). Chỉnh nhẹ 30–50% cho tự nhiên."))
        slider("Trắng răng", ai.teeth) { x -> set { it.copy(teeth = x) } }
        slider("Bớt ố vàng", ai.teethYellow) { x -> set { it.copy(teethYellow = x) } }
        slider("Đều màu răng", ai.teethEven) { x -> set { it.copy(teethEven = x) } }

        v.addView(title("Tóc"))
        v.addView(note("Theo mask tóc của AI phân lớp (cần ảnh có người)."))
        chips(Beauty.HAIR_COLORS.map { it.first }, ai.hairColor) { i -> set { it.copy(hairColor = i, hair = if (it.hair == 0) 50 else it.hair) } }
        slider("Nhuộm tóc", ai.hair) { x -> set { it.copy(hair = x) } }
        slider("Bóng tóc", ai.hairShine) { x -> set { it.copy(hairShine = x) } }

        v.addView(title("Dáng người"))
        slider("Kéo dài chân", ai.legLen) { x -> set { it.copy(legLen = x) } }
        slider("Thon chân", ai.legs) { x -> set { it.copy(legs = x) } }
        slider("Thon eo", ai.waist) { x -> set { it.copy(waist = x) } }
        slider("Nở hông", ai.hips) { x -> set { it.copy(hips = x) } }
        slider("Thu gọn vai", ai.shoulders) { x -> set { it.copy(shoulders = x) } }
        slider("Thon bắp tay", ai.arms) { x -> set { it.copy(arms = x) } }
        slider("Thon gọn toàn thân", ai.slim) { x -> set { it.copy(slim = x) } }
        v.addView(note("Dò theo 33 điểm khớp cơ thể. Kéo dài chân giãn đoạn hông → cổ chân và nén phần nền phía trên đầu " +
            "nên ảnh giữ nguyên khung. Nền sát người bị cong thì tô \"Khóa nền\" lên chỗ đó (cột, cửa, đường chân trời)."))
        buttons((if (locking) "✓ Xong khóa nền" else "🔒 Tô khóa nền") to {
            if (!locking) { locking = true; host.eraseMode(true, brush) }
            else {
                locking = false
                val st = host.eraseMode(false, brush)
                if (st.isNotEmpty()) set { it.copy(lock = it.lock + st) }
            }
            build()
        }, "Bỏ khóa" to {
            if (locking) { locking = false; host.eraseMode(false, brush); build() }
            else set { it.copy(lock = emptyList()) }
        })

        v = box; cur = box
        v.addView(title("Thay bầu trời"))
        v.addView(note("Tự nhận vùng trời (nối với mép trên ảnh), thay bằng trời mới và hoà màu tiền cảnh theo."))
        val skyRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val skyScroll = android.widget.HorizontalScrollView(c).apply { isHorizontalScrollBarEnabled = false; addView(skyRow) }
        PostAi.SKIES.forEachIndexed { i, n ->
            val b = Ui.button(c, n, false) { host.setAiOps(host.aiOps().copy(sky = i), false) }
            Film.paintChip(c, b, ai.sky == i)
            skyRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { rightMargin = dp(6) })
        }
        v.addView(skyScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(4) })
        buttons("🖼 Chọn ảnh trời của bạn" to { host.pickSky() })
        v.addView(note("📷 = ảnh trời chụp thật (giấy phép CC0, kèm sẵn trong app). Ảnh trời của bạn nên là ảnh chỉ có trời, không lẫn cây / nhà."))
        slider("Mức thay trời", ai.skyAmt, def = 80) { x -> host.setAiOps(host.aiOps().copy(skyAmt = x), false) }

        v.addView(title("Phục hồi ảnh cũ"))
        v.addView(note("Dành cho ảnh scan / chụp lại ảnh giấy: xóa bụi, vết xước nhỏ, kéo lại màu phai và ám vàng. " +
            "Kết hợp Giảm nhiễu AI ở trên để bớt hạt."))
        slider("Mức phục hồi", ai.restore) { x -> host.setAiOps(host.aiOps().copy(restore = x), true) }

        v.addView(title("Mô hình đã tải"))
        for (m in AiModel.values()) {
            val ok = m.ready(c)
            val row = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = android.view.Gravity.CENTER_VERTICAL }
            row.addView(TextView(c).apply {
                text = "${m.title}\n${if (ok) "Đã tải" else "Chưa tải"} · ~${m.sizeMb} MB · ${m.license}"
                textSize = 11.5f; setTextColor(if (ok) Ui.ink else Ui.mute)
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            row.addView(Ui.button(c, if (ok) "Xóa" else "Tải", false) {
                if (ok) { ModelStore.delete(c, m); Ort.release(); build() } else download(m)
            }, LinearLayout.LayoutParams(dp(64), dp(34)))
            v.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        }
    }
}
