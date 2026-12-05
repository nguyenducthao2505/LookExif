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
        if (chevron) row.addView(TextView(c).apply { text = "▸"; textSize = 16f; setTextColor(Ui.mute); tag = "chev" })
        return row
    }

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
        for (i in 0 until box.childCount) {
            val v = box.getChildAt(i)
            val t = v.tag as? String
            if (t != null && t.startsWith(TAG)) {
                val key = id + "/" + t.removePrefix(TAG)
                if (!open.containsKey(key)) open[key] = first || id in openAll
                first = false
                cur = key
                val isOpen = open[key] == true
                (v as? ViewGroup)?.let { g ->
                    for (k in 0 until g.childCount) (g.getChildAt(k) as? TextView)?.takeIf { it.tag == "chev" }?.text = if (isOpen) "▾" else "▸"
                }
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

    fun styleSeek(s: SeekBar) {
        if (s.getTag(R_TAG) == true) return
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
        }

    fun paintNav(item: LinearLayout, on: Boolean) {
        for (i in 0 until item.childCount) (item.getChildAt(i) as? TextView)?.setTextColor(if (on) Ui.accent else Ui.mute)
        item.background = if (on) GradientDrawable().apply { setColor(Ui.accentSoft); setCornerRadius(Ui.dp(item.context, 12).toFloat()) } else null
    }
}
