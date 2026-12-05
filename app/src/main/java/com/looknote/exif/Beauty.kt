package com.looknote.exif

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min

/**
 * Làm đẹp chân dung: nếp nhăn, quầng thâm / bọng mắt, chân mày, má hồng, son, nhuộm & bóng tóc.
 * Mọi phép chỉnh làm trong Lab trên khung nhỏ quanh từng khuôn mặt để nhanh và tiết kiệm bộ nhớ.
 */
object Beauty {

    /** Bảng màu (sRGB). */
    val LIP_COLORS = listOf("Đỏ" to 0xB3123A, "Hồng" to 0xD9507A, "Cam san hô" to 0xE0644F, "Mận" to 0x7E2443, "Nude" to 0xB86F68)
    val BLUSH_COLORS = listOf("Hồng" to 0xF08A9A, "Đào" to 0xF4A07A, "Hồng đất" to 0xD96C86)
    val BROW_COLORS = listOf("Đen nâu" to 0x2B2220, "Nâu đậm" to 0x4A3426, "Nâu nhạt" to 0x6E5140, "Xám" to 0x4B4846)
    val HAIR_COLORS = listOf("Đen tuyền" to 0x161212, "Nâu hạt dẻ" to 0x4E2E1E, "Nâu đỏ" to 0x6A2A1E, "Nâu khói" to 0x5A4E48, "Vàng mật ong" to 0x9A6A35)

    private fun lab(rgb: Int): FloatArray {
        val l = LabMath.toLab(((rgb shr 16) and 255) / 255.0, ((rgb shr 8) and 255) / 255.0, (rgb and 255) / 255.0)
        return floatArrayOf(l[0].toFloat(), l[1].toFloat(), l[2].toFloat())
    }

    private fun smooth(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    private fun inPoly(p: FloatArray, x: Float, y: Float): Boolean {
        var c = false; val n = p.size / 2; var j = n - 1
        for (i in 0 until n) {
            val xi = p[2 * i]; val yi = p[2 * i + 1]; val xj = p[2 * j]; val yj = p[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9f) + xi) c = !c
            j = i
        }
        return c
    }

    /** Khung làm việc: đọc Lab của vùng [x0..x1]×[y0..y1], chỉnh bằng [f], rồi ghi lại theo trọng số. */
    private class Patch(val px: IntArray, val w: Int, val h: Int, x0: Int, y0: Int, x1: Int, y1: Int) {
        val bx = x0.coerceIn(0, w - 1); val by = y0.coerceIn(0, h - 1)
        val bw = x1.coerceIn(0, w - 1) - bx + 1; val bh = y1.coerceIn(0, h - 1) - by + 1
        val n = max(0, bw) * max(0, bh)
        val L = FloatArray(n); val A = FloatArray(n); val B = FloatArray(n)
        init {
            for (y in 0 until bh) for (x in 0 until bw) {
                val i = y * bw + x; val c = px[(by + y) * w + bx + x]
                val l = LabMath.toLab(((c shr 16) and 255) / 255.0, ((c shr 8) and 255) / 255.0, (c and 255) / 255.0)
                L[i] = l[0].toFloat(); A[i] = l[1].toFloat(); B[i] = l[2].toFloat()
            }
        }
        val ok get() = bw > 4 && bh > 4
        /** Ghi lại các điểm có trọng số [wt] > 0 (giá trị L, A, B đã được sửa). */
        fun write(wt: FloatArray) {
            for (y in 0 until bh) for (x in 0 until bw) {
                val i = y * bw + x; val k = wt[i]
                if (k < 0.004f) continue
                val idx = (by + y) * w + bx + x; val c = px[idx]
                val rgb = LabMath.fromLab(L[i].toDouble(), A[i].toDouble(), B[i].toDouble())
                fun ch(v: Double, sh: Int) = (((c shr sh) and 255) + (v * 255.0 - ((c shr sh) and 255)) * min(1f, k)).toInt().coerceIn(0, 255)
                px[idx] = (c and -0x1000000) or (ch(rgb[0], 16) shl 16) or (ch(rgb[1], 8) shl 8) or ch(rgb[2], 0)
            }
        }
        fun polyMask(poly: FloatArray, feather: Int): FloatArray {
            val m = FloatArray(n)
            for (y in 0 until bh) for (x in 0 until bw) if (inPoly(poly, bx + x + 0.5f, by + y + 0.5f)) m[y * bw + x] = 1f
            if (feather > 0) SkinRetouch.blur(m, bw, bh, feather)
            return m
        }
        fun ellMask(cx: Float, cy: Float, rx: Float, ry: Float): FloatArray = FloatArray(n) { i ->
            val x = bx + i % bw + 0.5f; val y = by + i / bw + 0.5f
            val dx = (x - cx) / rx; val dy = (y - cy) / ry
            exp(-(dx * dx + dy * dy) * 2.2f).let { if (it < 0.01f) 0f else it }
        }
        fun blurred(a: FloatArray, r: Int): FloatArray = a.copyOf().also { SkinRetouch.blur(it, bw, bh, r) }
    }

    private fun toPx(p: FloatArray, w: Int, h: Int) = FloatArray(p.size) { k -> p[k] * (if (k % 2 == 0) w else h) }

    // ---------------- Nếp nhăn ----------------
    /**
     * Xóa nếp nhăn: nếp nhăn là các đường mảnh TỐI hơn vùng da quanh nó. Tách lớp tần số trung (độ sáng trừ bản làm mờ)
     * và chỉ làm đầy phần âm (tối) trên da, tránh mắt, chân mày, môi; giữ lỗ chân lông (tần số cao) nên da không bị bệt.
     */
    fun wrinkles(px: IntArray, w: Int, h: Int, k: Float, f: FaceRegion, skin: AiMask?) {
        val fw = f.width * w; val fh = f.height * h
        val p = Patch(px, w, h, (f.left * w - fw * 0.1f).toInt(), (f.top * h - fh * 0.15f).toInt(), (f.right * w + fw * 0.1f).toInt(), (f.bottom * h + fh * 0.05f).toInt())
        if (!p.ok) return
        val r = max(2, (fw * 0.018f).toInt()); val rf = max(1, (fw * 0.004f).toInt())
        val base = p.blurred(p.L, r)
        val fine = p.blurred(p.L, rf)
        val wt = FloatArray(p.n)
        val faceE = Ellipse((f.left + f.right) / 2 * w, (f.top + f.bottom) / 2 * h, fw * 0.62f, fh * 0.72f)
        for (i in 0 until p.n) {
            val x = p.bx + i % p.bw + 0.5f; val y = p.by + i / p.bw + 0.5f
            val dx = (x - faceE.cx) / faceE.rx; val dy = (y - faceE.cy) / faceE.ry
            var m = if (dx * dx + dy * dy < 1f) 1f - smooth((dx * dx + dy * dy - 0.75f) / 0.25f) else 0f
            if (m <= 0f) continue
            if (skin != null) m *= smooth(AiTools.sample(skin, x / w, y / h) / 0.6f)
            for (e in f.exclude) {
                val ex = (x / w - e.cx) / e.rx; val ey = (y / h - e.cy) / e.ry
                val d = ex * ex + ey * ey
                if (d < 1.3f) m *= smooth((d - 0.8f) / 0.5f)
            }
            if (m <= 0.01f) continue
            val mid = fine[i] - base[i]                  // tần số trung: < 0 là rãnh tối
            if (mid < -0.3f) {
                val lift = -mid * k * smooth((-mid - 0.3f) / 1.2f)
                p.L[i] += lift
                wt[i] = m
            }
        }
        p.write(wt)
    }

    // ---------------- Quầng thâm & bọng mắt ----------------
    fun underEyes(px: IntArray, w: Int, h: Int, dark: Float, bag: Float, f: FaceRegion) {
        val fw = f.width * w
        for (e in f.eyes) {
            val cx = e.cx * w; val cy = e.cy * h + e.ry * h * 2.3f
            val rx = e.rx * w * 1.25f; val ry = max(e.ry * h * 1.6f, fw * 0.035f)
            val p = Patch(px, w, h, (cx - rx * 1.6f).toInt(), (cy - ry * 1.8f).toInt(), (cx + rx * 1.6f).toInt(), (cy + ry * 2.6f).toInt())
            if (!p.ok) continue
            val m = p.ellMask(cx, cy, rx, ry)
            // tránh chính con mắt
            val eye = p.ellMask(e.cx * w, e.cy * h, e.rx * w * 1.1f, e.ry * h * 1.25f)
            for (i in m.indices) m[i] *= 1f - min(1f, eye[i] * 1.6f)
            // màu da tham chiếu: vùng má ngay bên dưới
            val ref = p.ellMask(cx, cy + ry * 1.7f, rx, ry * 0.7f)
            var rl = 0f; var ra = 0f; var rb = 0f; var rw = 0f
            for (i in 0 until p.n) { val k = ref[i] * (1f - m[i]); rl += p.L[i] * k; ra += p.A[i] * k; rb += p.B[i] * k; rw += k }
            if (rw < 1f) continue
            rl /= rw; ra /= rw; rb /= rw
            val sm = if (bag > 0f) p.blurred(p.L, max(2, (ry * 0.6f).toInt())) else null
            for (i in 0 until p.n) {
                val k = m[i]; if (k < 0.01f) continue
                if (dark > 0f) {
                    // sáng lên và bớt ám tím / nâu về màu da má
                    if (p.L[i] < rl) p.L[i] += (rl - p.L[i]) * dark * 0.75f
                    p.A[i] += (ra - p.A[i]) * dark * 0.6f; p.B[i] += (rb - p.B[i]) * dark * 0.6f
                }
                if (bag > 0f && sm != null) {
                    // bọng mắt: san phẳng gờ sáng - tối và nâng phần bóng phía dưới
                    p.L[i] += (sm[i] - p.L[i]) * bag * 0.7f
                    if (p.L[i] < rl) p.L[i] += (rl - p.L[i]) * bag * 0.4f
                }
            }
            p.write(m)
        }
    }

    // ---------------- Chân mày ----------------
    fun brows(px: IntArray, w: Int, h: Int, k: Float, colorIdx: Int, f: FaceRegion) {
        val target = lab(BROW_COLORS[colorIdx.coerceIn(0, BROW_COLORS.size - 1)].second)
        val fw = f.width * w
        val polys = if (f.brows.isNotEmpty()) f.brows.map { toPx(it, w, h) } else f.eyes.map { e ->
            val cx = e.cx * w; val cy = e.cy * h - fw * 0.13f; val rx = fw * 0.16f; val ry = fw * 0.035f
            FloatArray(24) { j -> val t = (j / 2) / 12f * 2f * Math.PI.toFloat(); if (j % 2 == 0) cx + rx * kotlin.math.cos(t) else cy + ry * kotlin.math.sin(t) }
        }
        for (poly in polys) {
            var x0 = Float.MAX_VALUE; var x1 = -1f; var y0 = Float.MAX_VALUE; var y1 = -1f
            for (j in poly.indices step 2) { x0 = min(x0, poly[j]); x1 = max(x1, poly[j]); y0 = min(y0, poly[j + 1]); y1 = max(y1, poly[j + 1]) }
            val pad = fw * 0.03f
            val p = Patch(px, w, h, (x0 - pad).toInt(), (y0 - pad).toInt(), (x1 + pad).toInt(), (y1 + pad).toInt())
            if (!p.ok) continue
            val m = p.polyMask(poly, max(1, (fw * 0.006f).toInt()))
            // độ sáng da quanh chân mày để biết điểm nào là sợi lông
            var sl = 0f; var sn = 0f
            for (i in 0 until p.n) if (m[i] < 0.05f) { sl += p.L[i]; sn++ }
            val skinL = if (sn > 0) sl / sn else 60f
            for (i in 0 until p.n) {
                if (m[i] < 0.01f) continue
                val hairness = smooth((skinL - p.L[i]) / 18f)                 // sợi lông tối hơn da
                // làm đậm: lông đậm hơn, kẽ hở được phủ nhẹ (đều dáng mày)
                val dark = k * (6f + 10f * hairness)
                p.L[i] = max(target[0], p.L[i] - dark)
                p.A[i] += (target[1] - p.A[i]) * k * (0.3f + 0.5f * hairness)
                p.B[i] += (target[2] - p.B[i]) * k * (0.3f + 0.5f * hairness)
            }
            p.write(m)
        }
    }

    // ---------------- Má hồng ----------------
    fun blush(px: IntArray, w: Int, h: Int, k: Float, colorIdx: Int, f: FaceRegion) {
        val target = lab(BLUSH_COLORS[colorIdx.coerceIn(0, BLUSH_COLORS.size - 1)].second)
        val fw = f.width * w
        val pts = f.cheeks?.let { c -> listOf(c[0] * w to c[1] * h, c[2] * w to c[3] * h) }
            ?: f.eyes.map { e ->
                val cxF = (f.left + f.right) / 2
                val dir = if (e.cx < cxF) -1f else 1f
                (e.cx * w + dir * fw * 0.04f) to (e.cy * h + fw * 0.2f)
            }
        for ((cx, cy) in pts) {
            val rx = fw * 0.15f; val ry = fw * 0.11f
            val p = Patch(px, w, h, (cx - rx * 1.6f).toInt(), (cy - ry * 1.6f).toInt(), (cx + rx * 1.6f).toInt(), (cy + ry * 1.6f).toInt())
            if (!p.ok) continue
            val m = p.ellMask(cx, cy, rx, ry)
            for (i in 0 until p.n) {
                val t = m[i] * k * 0.55f
                if (t < 0.003f) continue
                p.A[i] += (target[1] - p.A[i]) * t
                p.B[i] += (target[2] - p.B[i]) * t * 0.7f
                p.L[i] -= 2.5f * m[i] * k
            }
            p.write(FloatArray(p.n) { if (m[it] > 0.01f) 1f else 0f })
        }
    }

    // ---------------- Son môi ----------------
    fun lips(px: IntArray, w: Int, h: Int, k: Float, colorIdx: Int, f: FaceRegion) {
        val target = lab(LIP_COLORS[colorIdx.coerceIn(0, LIP_COLORS.size - 1)].second)
        val fw = f.width * w
        val outer = f.lips?.let { toPx(it, w, h) } ?: f.mouth?.let { m ->
            FloatArray(40) { j -> val t = (j / 2) / 20f * 2f * Math.PI.toFloat()
                if (j % 2 == 0) (m.cx + m.rx * 1.05f * kotlin.math.cos(t)) * w else (m.cy + m.ry * 1.9f * kotlin.math.sin(t)) * h }
        } ?: return
        val inner = f.mouthPoly?.let { toPx(it, w, h) }
        var x0 = Float.MAX_VALUE; var x1 = -1f; var y0 = Float.MAX_VALUE; var y1 = -1f
        for (j in outer.indices step 2) { x0 = min(x0, outer[j]); x1 = max(x1, outer[j]); y0 = min(y0, outer[j + 1]); y1 = max(y1, outer[j + 1]) }
        val pad = fw * 0.03f
        val p = Patch(px, w, h, (x0 - pad).toInt(), (y0 - pad).toInt(), (x1 + pad).toInt(), (y1 + pad).toInt())
        if (!p.ok) return
        val feather = max(1, (fw * 0.005f).toInt())
        val m = p.polyMask(outer, feather)
        if (inner != null) { val im = p.polyMask(inner, feather); for (i in m.indices) m[i] *= 1f - im[i] }
        // độ sáng trung bình của môi để giữ vân & bóng môi
        var ml = 0f; var mn = 0f
        for (i in 0 until p.n) if (m[i] > 0.5f) { ml += p.L[i]; mn++ }
        val meanL = if (mn > 0) ml / mn else 50f
        for (i in 0 until p.n) {
            val t = m[i] * k
            if (t < 0.003f) continue
            p.A[i] += (target[1] - p.A[i]) * t * 0.85f
            p.B[i] += (target[2] - p.B[i]) * t * 0.85f
            // dịch độ sáng về màu son nhưng giữ chênh lệch (vân môi, điểm bóng)
            p.L[i] += (target[0] - meanL) * t * 0.6f
        }
        p.write(FloatArray(p.n) { if (m[it] > 0.004f) 1f else 0f })
    }

    // ---------------- Tóc ----------------
    /** Nhuộm tóc và tăng bóng tóc theo mask tóc (AI phân lớp). */
    fun hair(px: IntArray, w: Int, h: Int, o: AiOps, ctx: PostAi.Ctx) {
        val hm = ctx.hair ?: return
        val k = o.hair / 100f; val shine = o.hairShine / 100f
        val target = lab(HAIR_COLORS[o.hairColor.coerceIn(0, HAIR_COLORS.size - 1)].second)
        // độ sáng trung bình cục bộ của tóc (ở ảnh nhỏ) cho hiệu ứng bóng
        val sc = min(1f, 900f / max(w, h))
        val sw = max(8, (w * sc).toInt()); val sh = max(8, (h * sc).toInt())
        val small = FloatArray(sw * sh) { i ->
            val c = Lens.bilinear(px, w, h, (i % sw + 0.5f) / sc - 0.5f, (i / sw + 0.5f) / sc - 0.5f)
            (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f
        }
        SkinRetouch.blur(small, sw, sh, max(2, sw / 120))
        val loc = AiMask(sw, sh, small)
        // vùng tóc thường chỉ chiếm một phần ảnh: duyệt theo khung bao của mask
        var fx0 = 1f; var fx1 = 0f; var fy0 = 1f; var fy1 = 0f
        for (y in 0 until hm.h) for (x in 0 until hm.w) if (hm.m[y * hm.w + x] > 0.3f) {
            val fx = (x + 0.5f) / hm.w; val fy = (y + 0.5f) / hm.h
            fx0 = min(fx0, fx); fx1 = max(fx1, fx); fy0 = min(fy0, fy); fy1 = max(fy1, fy)
        }
        if (fx1 < fx0) return
        val x0 = ((fx0 - 0.02f) * w).toInt().coerceIn(0, w - 1); val x1 = ((fx1 + 0.02f) * w).toInt().coerceIn(0, w - 1)
        val y0 = ((fy0 - 0.02f) * h).toInt().coerceIn(0, h - 1); val y1 = ((fy1 + 0.02f) * h).toInt().coerceIn(0, h - 1)
        for (y in y0..y1) {
            val fy = (y + 0.5f) / h
            for (x in x0..x1) {
                val fx = (x + 0.5f) / w
                val m = AiTools.sample(hm, fx, fy)
                if (m < 0.05f) continue
                val i = y * w + x; val c = px[i]
                val lb = LabMath.toLab(((c shr 16) and 255) / 255.0, ((c shr 8) and 255) / 255.0, (c and 255) / 255.0)
                var L = lb[0].toFloat(); var A = lb[1].toFloat(); var B = lb[2].toFloat()
                if (k > 0f) {
                    // giữ sáng tối của sợi tóc, đổi sắc; tóc rất sáng (ánh đèn) đổi ít hơn
                    val t = m * k * (1f - smooth((L - 75f) / 20f) * 0.6f)
                    A += (target[1] - A) * t; B += (target[2] - B) * t
                    L += (target[0] - L) * t * 0.25f
                }
                if (shine > 0f) {
                    val lo = AiTools.sample(loc, fx, fy) * 100f
                    val d = L - lo
                    if (d > 0f) L += d * shine * 1.1f * m        // làm nổi dải sáng trên tóc
                    else L += d * shine * 0.25f * m              // tăng chiều sâu
                }
                val rgb = LabMath.fromLab(L.toDouble(), A.toDouble(), B.toDouble())
                fun ch(v: Double, sh: Int) = (((c shr sh) and 255) + (v * 255.0 - ((c shr sh) and 255)) * min(1f, m * 1.2f)).toInt().coerceIn(0, 255)
                px[i] = (c and -0x1000000) or (ch(rgb[0], 16) shl 16) or (ch(rgb[1], 8) shl 8) or ch(rgb[2], 0)
            }
        }
    }

}
