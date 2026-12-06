package com.looknote.exif

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ClipDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.LayerDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView

/**
 * Giao diện kiểu phần mềm chỉnh ảnh chuyên nghiệp (bố cục giống Luminar):
 * nhóm công cụ dạng hàng gập / mở, thanh trượt mảnh, thanh danh mục ở đáy màn hình.
 */
object Lum {
    private const val TAG = "lum-sec:"

    /** Hàng tiêu đề nhóm công cụ: "Tên nhóm ……… ⌄", chạm để gập / mở. */
    fun header(c: Context, title: String, chevron: Boolean = true): View {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(Ui.dp(c, 4), Ui.dp(c, 14), Ui.dp(c, 4), Ui.dp(c, 12))
            if (chevron) { isClickable = true; isFocusable = true; tag = TAG + title }
        }
        row.addView(TextView(c).apply {
            text = title
            textSize = 15f; typeface = Film.display; setTextColor(Ui.ink)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (chevron) {
            // 👁 tắt / bật tạm cả nhóm để so sánh, ↺ đặt lại nhóm (chỉ hiện khi nhóm có thanh trượt)
            for ((icon, tg) in listOf("👁" to "eye", "↺" to "reset")) row.addView(TextView(c).apply {
                text = icon; textSize = 15f; setTextColor(Ui.mute); tag = tg; visibility = View.GONE
                setPadding(Ui.dp(c, 10), Ui.dp(c, 2), Ui.dp(c, 10), Ui.dp(c, 2))
            })
            row.addView(TextView(c).apply { text = "▸"; textSize = 16f; setTextColor(Ui.mute); tag = "chev"; setPadding(Ui.dp(c, 6), 0, 0, 0) })
        }
        return row
    }

    // ---------------- thanh trượt: giá trị mặc định & thao tác đặt lại ----------------
    class Binding(val def: Int, val apply: (Int) -> Unit)
    private const val BIND_TAG = 0x4c756d02

    /** Ghi giá trị mặc định cho thanh trượt: chạm đúp để về mặc định; dùng cho ↺ và 👁 của nhóm. */
    fun bind(sb: SeekBar, def: Int, apply: (Int) -> Unit) { sb.setTag(BIND_TAG, Binding(def, apply)) }
    private fun binding(sb: SeekBar) = sb.getTag(BIND_TAG) as? Binding

    private fun seeks(v: View, out: MutableList<SeekBar>) {
        when (v) {
            is SeekBar -> out += v
            is ViewGroup -> for (i in 0 until v.childCount) seeks(v.getChildAt(i), out)
        }
    }

    /** Giá trị đã lưu khi tạm tắt nhóm bằng 👁. */
    private val hidden = HashMap<String, List<Pair<Binding, Int>>>()

    private val open = HashMap<String, Boolean>()
    private val openAll = HashSet<String>()

    /** Gắn hành vi gập / mở cho mọi hàng tiêu đề trong [box]; tự áp lại khi nội dung dựng lại. */
    fun attach(box: LinearLayout, id: String, allOpen: Boolean = false) {
        if (allOpen) openAll.add(id)
        var pending = false
        fun schedule() {
            if (pending) return
            pending = true
            box.post { pending = false; refresh(box, id) }
        }
        box.setOnHierarchyChangeListener(object : ViewGroup.OnHierarchyChangeListener {
            override fun onChildViewAdded(parent: View?, child: View?) = schedule()
            override fun onChildViewRemoved(parent: View?, child: View?) {}
        })
        refresh(box, id)
    }

    fun refresh(box: LinearLayout, id: String) {
        var cur: String? = null
        var first = true
        // các thanh trượt theo từng nhóm
        val sectionSeeks = HashMap<String, MutableList<SeekBar>>()
        run {
            var k: String? = null
            for (i in 0 until box.childCount) {
                val v = box.getChildAt(i); val t = v.tag as? String
                if (t != null && t.startsWith(TAG)) { k = id + "/" + t.removePrefix(TAG); continue }
                k?.let { kk -> seeks(v, sectionSeeks.getOrPut(kk) { ArrayList() }) }
            }
        }
        for (i in 0 until box.childCount) {
            val v = box.getChildAt(i)
            val t = v.tag as? String
            if (t != null && t.startsWith(TAG)) {
                val key = id + "/" + t.removePrefix(TAG)
                if (!open.containsKey(key)) open[key] = first || id in openAll
                first = false
                cur = key
                val isOpen = open[key] == true
                val bound = (sectionSeeks[key] ?: emptyList<SeekBar>()).mapNotNull { sb -> binding(sb)?.let { sb to it } }
                val off = hidden.containsKey(key)
                (v as? ViewGroup)?.let { g ->
                    for (k in 0 until g.childCount) {
                        val tv = g.getChildAt(k) as? TextView ?: continue
                        when (tv.tag) {
                            "chev" -> tv.text = if (isOpen) "▾" else "▸"
                            "reset" -> {
                                tv.visibility = if (bound.isNotEmpty()) View.VISIBLE else View.GONE
                                tv.setOnClickListener {
                                    hidden.remove(key)
                                    for ((sb, b) in bound) if (sb.progress != b.def) b.apply(b.def)
                                    refresh(box, id)
                                }
                            }
                            "eye" -> {
                                tv.visibility = if (bound.isNotEmpty()) View.VISIBLE else View.GONE
                                tv.text = if (off) "🚫" else "👁"
                                tv.setOnClickListener {
                                    val saved = hidden.remove(key)
                                    if (saved != null) {
                                        // bật lại: trả các giá trị đã lưu
                                        for ((b, p) in saved) b.apply(p)
                                    } else {
                                        val keep = bound.filter { (sb, b) -> sb.progress != b.def }.map { (sb, b) -> b to sb.progress }
                                        if (keep.isNotEmpty()) { hidden[key] = keep; for ((b, _) in keep) b.apply(b.def) }
                                    }
                                    refresh(box, id)
                                }
                            }
                        }
                    }
                }
                (v.getChildAt0() as? TextView)?.alpha = if (off) 0.5f else 1f
                v.setOnClickListener { open[key] = !(open[key] ?: false); refresh(box, id) }
                continue
            }
            styleTree(v)
            if (cur != null) v.visibility = if (open[cur] == true) View.VISIBLE else View.GONE
        }
    }

    /** Làm mảnh các thanh trượt trong cây giao diện. */
    fun styleTree(v: View) {
        when (v) {
            is SeekBar -> styleSeek(v)
            is ViewGroup -> for (i in 0 until v.childCount) styleTree(v.getChildAt(i))
        }
    }

    private fun View.getChildAt0(): View? = (this as? ViewGroup)?.takeIf { it.childCount > 0 }?.getChildAt(0)

    fun styleSeek(s: SeekBar) {
        if (s.getTag(R_TAG) == true) return
        // chạm đúp lên thanh trượt: về giá trị mặc định
        val gd = android.view.GestureDetector(s.context, object : android.view.GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: android.view.MotionEvent): Boolean {
                val b = binding(s) ?: return false
                b.apply(b.def)
                return true
            }
        })
        s.setOnTouchListener { _, e -> gd.onTouchEvent(e); false }
        val c = s.context
        val h = Ui.dp(c, 3)
        val bg = GradientDrawable().apply { setColor(Color.parseColor("#3A3D44")); setCornerRadius(h.toFloat()); setSize(0, h) }
        val fg = GradientDrawable().apply { setColor(Ui.accent); setCornerRadius(h.toFloat()); setSize(0, h) }
        val layer = LayerDrawable(arrayOf(bg, ClipDrawable(fg, Gravity.START, ClipDrawable.HORIZONTAL)))
        layer.setId(0, android.R.id.background); layer.setId(1, android.R.id.progress)
        s.progressDrawable = layer
        s.thumb = GradientDrawable().apply {
            shape = GradientDrawable.OVAL; setColor(Color.WHITE)
            val d = Ui.dp(c, 16); setSize(d, d)
        }
        s.splitTrack = false
        s.setPadding(Ui.dp(c, 10), Ui.dp(c, 8), Ui.dp(c, 10), Ui.dp(c, 8))
        s.setTag(R_TAG, true)
    }

    private val R_TAG = 0x4c756d01

    /** Nút danh mục ở thanh đáy: ký hiệu lớn + nhãn nhỏ. */
    fun navItem(c: Context, icon: String, label: String, onClick: () -> Unit): LinearLayout =
        LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER
            setPadding(Ui.dp(c, 10), Ui.dp(c, 6), Ui.dp(c, 10), Ui.dp(c, 6))
            isClickable = true; isFocusable = true
            setOnClickListener { onClick() }
            addView(TextView(c).apply { text = icon; textSize = 19f; gravity = Gravity.CENTER; tag = "icon" })
            addView(TextView(c).apply { text = label; textSize = 10.5f; gravity = Gravity.CENTER; typeface = Film.display; tag = "label" })
            addView(TextView(c).apply { text = "●"; textSize = 7f; gravity = Gravity.CENTER; tag = "dot"; visibility = View.INVISIBLE })
        }

    /** Chấm báo tab đã có chỉnh sửa. */
    fun setDot(item: LinearLayout, on: Boolean) {
        for (i in 0 until item.childCount) (item.getChildAt(i) as? TextView)?.takeIf { it.tag == "dot" }?.visibility = if (on) View.VISIBLE else View.INVISIBLE
    }

    fun paintNav(item: LinearLayout, on: Boolean) {
        for (i in 0 until item.childCount) (item.getChildAt(i) as? TextView)?.let { t -> t.setTextColor(if (on || t.tag == "dot") Ui.accent else Ui.mute) }
        item.background = if (on) GradientDrawable().apply { setColor(Ui.accentSoft); setCornerRadius(Ui.dp(item.context, 12).toFloat()) } else null
    }
}
