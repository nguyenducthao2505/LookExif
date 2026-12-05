package com.looknote.exif

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Các công cụ AI sau bước màu: Relight (chiếu sáng lại theo độ sâu), mặt & dáng người,
 * thay bầu trời; và phục hồi ảnh cũ (chạy đầu chuỗi).
 */
object PostAi {

    /** Dữ liệu dùng chung: bản đồ độ sâu, mask chủ thể / người, khuôn mặt (toạ độ 0..1). */
    class Ctx(val depth: AiMask?, val subject: AiMask?, val person: AiMask?, val faces: List<FaceRegion>,
              /** Điểm khớp cơ thể (mỗi người 33 x 3, toạ độ 0..1). */
              val pose: List<FloatArray> = emptyList(),
              /** Ảnh trời thật đã chọn. */
              val skyImg: SkyImg? = null,
              /** Mask tóc và da (AI phân lớp) cho nhuộm tóc, xóa nếp nhăn. */
              val hair: AiMask? = null, val skin: AiMask? = null)

    class SkyImg(val w: Int, val h: Int, val px: IntArray)

    /** Đưa khuôn mặt về toạ độ 0..1 (để dùng ở mọi độ phân giải). */
    fun normFaces(f: List<FaceRegion>, w: Int, h: Int): List<FaceRegion> {
        val sx = 1f / w; val sy = 1f / h
        fun e(x: Ellipse) = Ellipse(x.cx * sx, x.cy * sy, x.rx * sx, x.ry * sy)
        return f.map { r ->
            fun pp(p: FloatArray) = FloatArray(p.size) { k -> p[k] * (if (k % 2 == 0) sx else sy) }
            FaceRegion(r.left * sx, r.top * sy, r.right * sx, r.bottom * sy, r.exclude.map(::e), r.eyes.map(::e), r.mouth?.let(::e),
                r.mouthPoly?.let(::pp), r.lips?.let(::pp), r.brows.map(::pp), r.eyePolys.map(::pp), r.cheeks?.let(::pp))
        }
    }

    // ---------- sRGB <-> tuyến tính ----------
    private val toLin = FloatArray(256) { i -> val v = i / 255f; if (v <= 0.04045f) v / 12.92f else ((v + 0.055f) / 1.055f).pow(2.4f) }
    private val toSrgb = FloatArray(4097) { i ->
        val v = i / 4096f
        (if (v <= 0.0031308f) v * 12.92f else 1.055f * v.pow(1f / 2.4f) - 0.055f) * 255f
    }
    private fun enc(v: Float): Int = toSrgb[(v.coerceIn(0f, 1f) * 4096f).toInt()].toInt().coerceIn(0, 255)
    private fun pack(a: Int, r: Float, g: Float, b: Float) = (a shl 24) or (enc(r) shl 16) or (enc(g) shl 8) or enc(b)
    /** Vai mềm cho vùng sáng: không cháy khi tăng sáng. */
    private fun shoulder(x: Float) = if (x < 0.8f) x else 0.8f + 0.2f * (1f - exp(-(x - 0.8f) / 0.2f))
    private fun smooth(t: Float) = t.coerceIn(0f, 1f).let { it * it * (3 - 2 * it) }

    private fun at(m: AiMask?, fx: Float, fy: Float): Float = if (m == null) 0f else AiTools.sample(m, fx, fy)

    fun apply(px: IntArray, w: Int, h: Int, o: AiOps, ctx0: Ctx) {
        val ctx = pick(ctx0, o)
        lockTl.set(if (o.lock.isNotEmpty()) lockMask(o.lock, w, h) else null)
        try {
            if (o.sky > 0) sky(px, w, h, o.sky, o.skyAmt / 100f, ctx)
            if (o.relight > 0 || o.relightBg > 0) relight(px, w, h, o, ctx)
            if (o.hair > 0 || o.hairShine > 0) Beauty.hair(px, w, h, o, ctx)
            if (o.wrinkle > 0) for (f in ctx.faces) Beauty.wrinkles(px, w, h, o.wrinkle / 100f, f, ctx.skin)
            if (o.darkCircle > 0 || o.eyeBag > 0) for (f in ctx.faces) Beauty.underEyes(px, w, h, o.darkCircle / 100f, o.eyeBag / 100f, f)
            if (o.faceLight > 0 || o.eyes > 0) face(px, w, h, o, ctx.faces)
            if (o.teethOn) for (f in ctx.faces) teeth(px, w, h, o, f)
            if (o.brow > 0) for (f in ctx.faces) Beauty.brows(px, w, h, o.brow / 100f, o.browColor, f)
            if (o.blush > 0) for (f in ctx.faces) Beauty.blush(px, w, h, o.blush / 100f, o.blushColor, f)
            if (o.lip > 0) for (f in ctx.faces) Beauty.lips(px, w, h, o.lip / 100f, o.lipColor, f)
            // nắn hình sau cùng
            if (o.slim > 0) slim(px, w, h, o.slim / 100f, ctx)
            if (o.faceSlim > 0) faceSlim(px, w, h, o.faceSlim / 100f, ctx.faces)
            if (o.eyeBig > 0) for (f in ctx.faces) eyesBig(px, w, h, o.eyeBig / 100f, f)
            if (o.poseOn) body(px, w, h, o, ctx)
            if (o.legLen > 0) for (p in ctx.pose) legLength(px, w, h, o.legLen / 100f, p, ctx.faces)
        } finally { lockTl.remove() }
    }

    // ---------- chọn người áp dụng & vùng khóa nền ----------
    private val lockTl = ThreadLocal<AiMask?>()

    private fun lockMask(strokes: List<Stroke>, w: Int, h: Int): AiMask {
        val sc = min(1f, 768f / max(w, h))
        val lw = max(8, (w * sc).toInt()); val lh = max(8, (h * sc).toInt())
        return AiMask(lw, lh, AiTools.strokesMask(strokes, lw, lh))
    }

    private fun poseCenter(p: FloatArray): FloatArray {
        var x = 0f; var y = 0f; var n = 0
        for (k in 0 until 33) if (p[k * 3 + 2] > 0.5f) { x += p[k * 3]; y += p[k * 3 + 1]; n++ }
        return if (n == 0) floatArrayOf(-9f, -9f) else floatArrayOf(x / n, y / n)
    }
    private fun poseSize(p: FloatArray): Float {
        var x0 = 9f; var x1 = -9f; var y0 = 9f; var y1 = -9f
        for (k in 0 until 33) if (p[k * 3 + 2] > 0.5f) { x0 = min(x0, p[k * 3]); x1 = max(x1, p[k * 3]); y0 = min(y0, p[k * 3 + 1]); y1 = max(y1, p[k * 3 + 1]) }
        return if (x1 < x0) 0f else (x1 - x0) * (y1 - y0)
    }

    /** Lọc khuôn mặt / dáng theo lựa chọn "Áp cho". */
    private fun pick(c: Ctx, o: AiOps): Ctx {
        if (o.target == 0) return c
        val face: FaceRegion?; val pose: FloatArray?
        if (o.target == 1) {
            face = c.faces.maxByOrNull { it.width * it.height }
            pose = face?.let { f -> c.pose.minByOrNull { p -> val q = poseCenter(p); val d = (q[0] - (f.left + f.right) / 2); d * d } }
                ?: c.pose.maxByOrNull { poseSize(it) }
        } else {
            fun dist(f: FaceRegion): Float {
                val inside = o.tx in f.left..f.right && o.ty in f.top..f.bottom
                val dx = o.tx - (f.left + f.right) / 2; val dy = o.ty - (f.top + f.bottom) / 2
                return if (inside) -1f else dx * dx + dy * dy
            }
            pose = c.pose.minByOrNull { p ->
                // điểm chạm gần khớp nào nhất
                var best = 9f
                for (k in 0 until 33) if (p[k * 3 + 2] > 0.5f) { val dx = p[k * 3] - o.tx; val dy = p[k * 3 + 1] - o.ty; best = min(best, dx * dx + dy * dy) }
                best
            }
            face = pose?.let { p -> val q = floatArrayOf(p[0], p[1])   // điểm 0 = mũi
                c.faces.minByOrNull { f -> val dx = q[0] - (f.left + f.right) / 2; val dy = q[1] - (f.top + f.bottom) / 2; dx * dx + dy * dy } }
                ?: c.faces.minByOrNull(::dist)
        }
        return Ctx(c.depth, c.subject, c.person, listOfNotNull(face), listOfNotNull(pose), c.skyImg, c.hair, c.skin)
    }

    // ================= Relight =================
    /** Trọng số chủ thể 0..1 theo mask chủ thể / người và độ sâu. */
    private fun subjectWeight(ctx: Ctx, o: AiOps): (Float, Float) -> Float {
        val sub = ctx.subject ?: ctx.person
        val d = ctx.depth
        val focus = if (d != null) AiTools.focusDepth(d, o, sub) else 0f
        return { fx, fy ->
            val s = at(sub, fx, fy)
            if (d == null) s
            else {
                // vật càng gần (giá trị độ sâu càng lớn) càng được chiếu sáng; nền xa tối dần
                val near = smooth((at(d, fx, fy) - (focus - 0.18f)) / 0.22f)
                if (sub != null) max(s, near * 0.6f) else near
            }
        }
    }

    /**
     * Chống quầng sáng: bản đồ trọng số (chủ thể / độ sâu) vốn mờ ở độ phân giải thấp nên ánh sáng "tràn" qua mép.
     * Lọc dẫn hướng theo độ sáng của chính ảnh để mép trọng số bám đúng mép vật.
     */
    private fun refineWeight(px: IntArray, w: Int, h: Int, f: (Float, Float) -> Float, k: Float): (Float, Float) -> Float {
        val sc = min(1f, 900f / max(w, h))
        val gw = max(8, (w * sc).toInt()); val gh = max(8, (h * sc).toInt())
        val I = FloatArray(gw * gh); val p = FloatArray(gw * gh)
        for (y in 0 until gh) for (x in 0 until gw) {
            val fx = (x + 0.5f) / gw; val fy = (y + 0.5f) / gh
            val c = Lens.bilinear(px, w, h, fx * w - 0.5f, fy * h - 0.5f)
            I[y * gw + x] = (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f
            p[y * gw + x] = f(fx, fy)
        }
        val r = max(2, (max(gw, gh) / 90f * (0.5f + k)).toInt())
        val q = DevelopGuide.guided(p, gw, gh, r, 1e-3f * (1.5f - k), I)
        for (i in q.indices) q[i] = (p[i] + (q[i] - p[i]) * k).coerceIn(0f, 1f)
        val m = AiMask(gw, gh, q)
        return { fx, fy -> AiTools.sample(m, fx, fy) }
    }

    fun relight(px: IntArray, w: Int, h: Int, o: AiOps, ctx: Ctx) {
        if (ctx.depth == null && ctx.subject == null && ctx.person == null) return
        val wf0 = subjectWeight(ctx, o)
        val wf = if (o.dehalo > 0) refineWeight(px, w, h, wf0, o.dehalo / 100f) else wf0
        val gS = 2f.pow(o.relight / 100f * 1.1f)        // tối đa ~ +1,1 EV cho chủ thể
        val gB = 2f.pow(-o.relightBg / 100f * 1.3f)     // tối đa ~ -1,3 EV cho nền
        val warm = o.relightWarm / 100f
        for (y in 0 until h) {
            val fy = (y + 0.5f) / h
            for (x in 0 until w) {
                val i = y * w + x; val c = px[i]
                val wt = wf((x + 0.5f) / w, fy)
                val g = gB + (gS - gB) * wt
                if (abs(g - 1f) < 0.003f && abs(warm) < 0.01f) continue
                var r = toLin[(c shr 16) and 255]; var gg = toLin[(c shr 8) and 255]; var b = toLin[c and 255]
                val l = 0.2126f * r + 0.7152f * gg + 0.0722f * b
                val nl = shoulder(l * g)
                val k = if (l > 1e-5f) nl / l else g
                r *= k; gg *= k; b *= k
                if (warm != 0f) { val t = warm * wt * 0.10f; r *= 1f + t; b *= 1f - t }
                px[i] = pack(c ushr 24, r, gg, b)
            }
        }
    }

    // ================= Mặt =================
    private fun ell(e: Ellipse, x: Float, y: Float): Float {
        val dx = (x - e.cx) / max(1e-4f, e.rx); val dy = (y - e.cy) / max(1e-4f, e.ry)
        val d = dx * dx + dy * dy
        return if (d >= 1f) 0f else (1f - d).let { it * it }
    }

    fun face(px: IntArray, w: Int, h: Int, o: AiOps, faces: List<FaceRegion>) {
        if (faces.isEmpty()) return
        val fl = o.faceLight / 100f; val ey = o.eyes / 100f
        for (f in faces) {
            // vùng làm việc: khung mặt nới rộng
            val x0 = ((f.left - f.width * 0.15f) * w).toInt().coerceIn(0, w - 1)
            val x1 = ((f.right + f.width * 0.15f) * w).toInt().coerceIn(0, w - 1)
            val y0 = ((f.top - f.height * 0.15f) * h).toInt().coerceIn(0, h - 1)
            val y1 = ((f.bottom + f.height * 0.1f) * h).toInt().coerceIn(0, h - 1)
            val faceE = Ellipse((f.left + f.right) / 2, (f.top + f.bottom) / 2 + f.height * 0.05f, f.width * 0.62f, f.height * 0.66f)
            val eyes = f.eyes.map { Ellipse(it.cx, it.cy, it.rx * 1.1f, it.ry * 1.3f) }
            for (y in y0..y1) {
                val fy = (y + 0.5f) / h
                for (x in x0..x1) {
                    val fx = (x + 0.5f) / w
                    val i = y * w + x; val c = px[i]
                    var r = toLin[(c shr 16) and 255]; var g = toLin[(c shr 8) and 255]; var b = toLin[c and 255]
                    var changed = false
                    if (fl > 0f) {
                        val wt = ell(faceE, fx, fy)
                        if (wt > 0f) {
                            // ánh sáng mềm chiếu vào mặt: tăng sáng tầng giữa, giữ vùng sáng
                            val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                            val k = 1f + fl * 0.55f * wt
                            val nl = shoulder(l * k); val m = if (l > 1e-5f) nl / l else k
                            r *= m; g *= m; b *= m; changed = true
                        }
                    }
                    if (ey > 0f) for (e in eyes) {
                        val wt = ell(e, fx, fy)
                        if (wt <= 0f) continue
                        val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                        // lòng trắng: bớt đỏ, sáng hơn; tròng mắt: tăng sáng nhẹ và độ tương phản
                        if (l > 0.18f && r > g) { val t = ey * wt * 0.6f; r -= (r - g) * t }
                        val k = 1f + ey * wt * (if (l > 0.25f) 0.30f else 0.45f)
                        r *= k; g *= k; b *= k; changed = true
                    }
                    if (changed) px[i] = pack(c ushr 24, r, g, b)
                }
            }
        }
    }

    // ================= Răng =================
    private fun inPoly(p: FloatArray, x: Float, y: Float): Boolean {
        var c = false; val n = p.size / 2; var j = n - 1
        for (i in 0 until n) {
            val xi = p[2 * i]; val yi = p[2 * i + 1]; val xj = p[2 * j]; val yj = p[2 * j + 1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi + 1e-9f) + xi) c = !c
            j = i
        }
        return c
    }

    /**
     * Chỉnh răng: tách răng trong vùng hở miệng (viền trong môi của ML Kit, hoặc elip miệng) theo màu Lab —
     * sáng, ít đỏ (loại lợi, môi, lưỡi), không quá đậm màu; rồi làm trắng, bớt ố vàng và làm đều màu.
     */
    fun teeth(px: IntArray, w: Int, h: Int, o: AiOps, f: FaceRegion) {
        val fw = f.width * w
        val poly = f.mouthPoly?.let { p -> FloatArray(p.size) { k -> p[k] * (if (k % 2 == 0) w else h) } }
            ?: f.mouth?.let { m ->
                FloatArray(32) { k -> val t = (k / 2) / 16f * 2f * Math.PI.toFloat()
                    if (k % 2 == 0) (m.cx + m.rx * 0.85f * kotlin.math.cos(t)) * w else (m.cy + m.ry * 0.9f * kotlin.math.sin(t)) * h }
            } ?: return
        var x0 = Float.MAX_VALUE; var x1 = -1f; var y0 = Float.MAX_VALUE; var y1 = -1f
        for (k in poly.indices step 2) { x0 = min(x0, poly[k]); x1 = max(x1, poly[k]); y0 = min(y0, poly[k + 1]); y1 = max(y1, poly[k + 1]) }
        val pad = fw * 0.04f
        val bx0 = (x0 - pad).toInt().coerceIn(0, w - 1); val bx1 = (x1 + pad).toInt().coerceIn(0, w - 1)
        val by0 = (y0 - pad).toInt().coerceIn(0, h - 1); val by1 = (y1 + pad).toInt().coerceIn(0, h - 1)
        val bw = bx1 - bx0 + 1; val bh = by1 - by0 + 1
        if (bw < 6 || bh < 4) return
        val n = bw * bh
        val L = FloatArray(n); val A = FloatArray(n); val B = FloatArray(n)
        val inside = FloatArray(n)
        for (y in 0 until bh) for (x in 0 until bw) {
            val i = y * bw + x; val c = px[(by0 + y) * w + bx0 + x]
            val lab = LabMath.toLab(((c shr 16) and 255) / 255.0, ((c shr 8) and 255) / 255.0, (c and 255) / 255.0)
            L[i] = lab[0].toFloat(); A[i] = lab[1].toFloat(); B[i] = lab[2].toFloat()
            inside[i] = if (inPoly(poly, bx0 + x + 0.5f, by0 + y + 0.5f)) 1f else 0f
        }
        // nới vùng một chút (viền môi của ML Kit hơi sát) rồi làm mềm
        val grow = max(1, (fw * 0.012f).toInt())
        SkinRetouch.blur(inside, bw, bh, grow)
        for (i in 0 until n) inside[i] = smooth(inside[i] / 0.35f)
        // ngưỡng sáng theo chính ảnh: răng sáng hơn khoang miệng tối
        val ls = ArrayList<Float>()
        for (i in 0 until n) if (inside[i] > 0.5f && A[i] < 18f) ls += L[i]
        if (ls.size < 20) return
        ls.sort()
        val lHi = ls[(ls.size * 0.8f).toInt().coerceAtMost(ls.size - 1)]
        val lt = max(30f, lHi - 28f)
        val m = FloatArray(n) { i ->
            val chroma = kotlin.math.sqrt(A[i] * A[i] + B[i] * B[i])
            inside[i] * smooth((L[i] - lt) / 12f) * smooth((20f - A[i]) / 9f) * smooth((45f - chroma) / 15f)
        }
        SkinRetouch.blur(m, bw, bh, 1)
        val white = o.teeth / 100f; val yel = o.teethYellow / 100f; val even = o.teethEven / 100f
        // trung bình có trọng số trong vùng răng (để làm đều màu)
        var Lb: FloatArray? = null; var Ab: FloatArray? = null; var Bb: FloatArray? = null
        if (even > 0f) {
            val r = max(2, (fw * 0.025f).toInt())
            val wl = FloatArray(n) { L[it] * m[it] }; val wa = FloatArray(n) { A[it] * m[it] }; val wb = FloatArray(n) { B[it] * m[it] }
            val mw = m.copyOf()
            SkinRetouch.blur(wl, bw, bh, r); SkinRetouch.blur(wa, bw, bh, r); SkinRetouch.blur(wb, bw, bh, r); SkinRetouch.blur(mw, bw, bh, r)
            Lb = FloatArray(n) { if (mw[it] > 1e-3f) wl[it] / mw[it] else L[it] }
            Ab = FloatArray(n) { if (mw[it] > 1e-3f) wa[it] / mw[it] else A[it] }
            Bb = FloatArray(n) { if (mw[it] > 1e-3f) wb[it] / mw[it] else B[it] }
        }
        for (y in 0 until bh) for (x in 0 until bw) {
            val i = y * bw + x
            val k = m[i]
            if (k < 0.01f) continue
            var l = L[i]; var a = A[i]; var b = B[i]
            if (Lb != null && Ab != null && Bb != null) {
                // chỉ san phẳng vết ố, giữ khe giữa các răng (chênh sáng lớn)
                val keep = smooth((abs(l - Lb[i]) - 6f) / 10f)
                val t = even * 0.75f * (1f - keep)
                l += (Lb[i] - l) * t; a += (Ab[i] - a) * even * 0.8f; b += (Bb[i] - b) * even * 0.8f
            }
            if (yel > 0f) {
                // răng tự nhiên vẫn hơi ngà (b* ~ 4); bớt vàng và bớt đỏ nhẹ
                if (b > 4f) b -= (b - 4f) * yel * 0.85f
                if (a > 1f) a -= (a - 1f) * yel * 0.4f
            }
            if (white > 0f) {
                // tăng sáng, giảm dần khi đã sáng để không thành trắng bệch
                l += white * 16f * (1f - smooth((l - 78f) / 16f))
                b -= white * 3f
                l = min(l, 95f)
            }
            val rgb = LabMath.fromLab(l.toDouble(), a.toDouble(), b.toDouble())
            val idx = (by0 + y) * w + bx0 + x; val c = px[idx]
            fun ch(v: Double, sh: Int) = (((c shr sh) and 255) + (v * 255.0 - ((c shr sh) and 255)) * k).toInt().coerceIn(0, 255)
            px[idx] = (c and -0x1000000) or (ch(rgb[0], 16) shl 16) or (ch(rgb[1], 8) shl 8) or ch(rgb[2], 0)
        }
    }

    // ================= Thon gọn dáng người =================
    fun slim(px: IntArray, w: Int, h: Int, amount: Float, ctx: Ctx) {
        val m = ctx.subject ?: ctx.person ?: return
        val s = amount * 0.08f
        // tâm và nửa bề ngang người theo từng hàng (đo trên mask)
        val cx = FloatArray(h) { -1f }; val hw = FloatArray(h)
        val steps = min(w, 400)
        for (y in 0 until h) {
            val fy = (y + 0.5f) / h
            var lo = -1; var hi = -1
            for (k in 0 until steps) if (at(m, (k + 0.5f) / steps, fy) > 0.5f) { if (lo < 0) lo = k; hi = k }
            if (lo >= 0) { cx[y] = (lo + hi + 1) / 2f / steps * w; hw[y] = max(4f, (hi - lo + 1) / 2f / steps * w) }
        }
        // làm mượt theo chiều dọc để mép không răng cưa
        val win = max(2, h / 60)
        val scx = FloatArray(h); val shw = FloatArray(h); val has = BooleanArray(h)
        for (y in 0 until h) {
            var a = 0f; var b = 0f; var n = 0
            for (yy in max(0, y - win)..min(h - 1, y + win)) if (cx[yy] >= 0f) { a += cx[yy]; b += hw[yy]; n++ }
            if (n > win / 2) { scx[y] = a / n; shw[y] = b / n; has[y] = true }
        }
        // mặt: thu nhẹ hơn để không méo
        val row = IntArray(w)
        for (y in 0 until h) {
            if (!has[y]) continue
            val fy = (y + 0.5f) / h
            val onFace = ctx.faces.any { fy in it.top..it.bottom }
            val ss = if (onFace) s * 0.3f else s
            val c0 = scx[y]; val half = shw[y]
            System.arraycopy(px, y * w, row, 0, w)
            val xa = max(0, (c0 - half * 2.2f).toInt()); val xb = min(w - 1, (c0 + half * 2.2f).toInt())
            for (x in xa..xb) {
                val d = (x - c0) / half
                val ad = abs(d)
                // trong thân: lấy điểm xa tâm hơn (co vào); ngoài thân giảm dần về 0 ở 2 lần bề ngang
                val bump = if (ad <= 1f) 1f else 1f - smooth((ad - 1f) / 1.1f)
                val sx = (x + ss * (x - c0) * bump).coerceIn(0f, w - 1f)
                val i0 = sx.toInt(); val i1 = min(w - 1, i0 + 1); val t = sx - i0
                val p0 = row[i0]; val p1 = row[i1]
                fun mix(sh: Int) = ((((p0 shr sh) and 255) * (1 - t) + ((p1 shr sh) and 255) * t) + 0.5f).toInt().coerceIn(0, 255)
                px[y * w + x] = (p0 and -0x1000000) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
    }

    // ================= Nắn hình cục bộ (bóp mặt, tay, eo, chân) =================
    /**
     * Nắn ngược trong một khung: với mỗi điểm đích, [map] cho điểm nguồn (toạ độ điểm ảnh) hoặc false nếu giữ nguyên.
     * Chỉ chép phần khung (không chép cả ảnh) để tiết kiệm bộ nhớ ở ảnh 33MP.
     */
    private fun warpRegion(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, x1: Int, y1: Int, map: (Int, Int, FloatArray) -> Boolean) {
        val ax = x0.coerceIn(0, w - 1); val bx = x1.coerceIn(0, w - 1); val ay = y0.coerceIn(0, h - 1); val by = y1.coerceIn(0, h - 1)
        if (bx <= ax || by <= ay) return
        // nguồn có thể nằm ngoài khung một chút: chép rộng thêm lề
        val pad = max(8, ((bx - ax) + (by - ay)) / 16)
        val sx0 = max(0, ax - pad); val sy0 = max(0, ay - pad); val sx1 = min(w - 1, bx + pad); val sy1 = min(h - 1, by + pad)
        val cw = sx1 - sx0 + 1; val ch = sy1 - sy0 + 1
        val src = IntArray(cw * ch)
        for (y in 0 until ch) System.arraycopy(px, (sy0 + y) * w + sx0, src, y * cw, cw)
        val q = FloatArray(2)
        val lock = lockTl.get()
        for (y in ay..by) for (x in ax..bx) {
            if (!map(x, y, q)) continue
            if (lock != null) {
                val l = AiTools.sample(lock, (x + 0.5f) / w, (y + 0.5f) / h)
                if (l > 0.001f) { q[0] += (x - q[0]) * l; q[1] += (y - q[1]) * l }
            }
            val fx = (q[0] - sx0).coerceIn(0f, cw - 1f); val fy = (q[1] - sy0).coerceIn(0f, ch - 1f)
            px[y * w + x] = Lens.bilinear(src, cw, ch, fx, fy)
        }
    }

    /** Hàm giảm dần: 1 trong thân (|d| ≤ 1), về 0 khi |d| = 2,1. */
    private fun bump(ad: Float) = if (ad <= 1f) 1f else 1f - smooth((ad - 1f) / 1.1f)

    /**
     * Thu nhỏ bề ngang một đoạn chi (từ A tới B, nửa bề rộng [rad] điểm ảnh) về phía trục: lấy mẫu ở điểm xa trục hơn.
     * [along] cho trọng số theo vị trí t trên đoạn (0 = A, 1 = B).
     */
    private fun thinSegment(px: IntArray, w: Int, h: Int, ax: Float, ay: Float, bx: Float, by: Float, rad: Float, s: Float,
                            along: (Float) -> Float, tMin: Float = -0.1f, tMax: Float = 1.1f) {
        val dx = bx - ax; val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 < 16f || rad < 2f || s <= 0f) return
        val len = kotlin.math.sqrt(len2)
        val nx = -dy / len; val ny = dx / len
        val ext = rad * 2.2f
        val x0 = (min(ax, bx) - ext).toInt(); val x1 = (max(ax, bx) + ext).toInt()
        val y0 = (min(ay, by) - ext).toInt(); val y1 = (max(ay, by) + ext).toInt()
        warpRegion(px, w, h, x0, y0, x1, y1) { x, y, q ->
            val px0 = x - ax; val py0 = y - ay
            val t = (px0 * dx + py0 * dy) / len2
            if (t < tMin || t > tMax) return@warpRegion false
            val wa = along(t.coerceIn(0f, 1f)) * (if (t < 0f) smooth((t - tMin) / -tMin) else if (t > 1f) smooth((tMax - t) / (tMax - 1f)) else 1f)
            if (wa <= 0.001f) return@warpRegion false
            val d = px0 * nx + py0 * ny
            val ad = abs(d) / rad
            if (ad >= 2.1f) return@warpRegion false
            val k = s * wa * bump(ad)
            q[0] = x + nx * d * k; q[1] = y + ny * d * k
            true
        }
    }

    /** Đo nửa bề ngang của người theo hướng pháp tuyến tại một điểm (theo mask); null nếu không có mask. */
    private fun halfWidth(m: AiMask?, cx: Float, cy: Float, nx: Float, ny: Float, w: Int, h: Int, maxR: Float): Float? {
        if (m == null || at(m, cx / w, cy / h) < 0.5f) return null
        val step = max(1f, maxR / 40f)
        fun march(sg: Float): Float {
            var r = 0f
            while (r < maxR) { r += step; if (at(m, (cx + nx * r * sg) / w, (cy + ny * r * sg) / h) < 0.5f) break }
            return r
        }
        return (march(1f) + march(-1f)) / 2f
    }

    /** Bóp mặt: thu hai bên má và cằm về trục giữa mặt, mạnh dần từ ngang mắt xuống cằm. */
    fun faceSlim(px: IntArray, w: Int, h: Int, amount: Float, faces: List<FaceRegion>) {
        for (f in faces) {
            val fl = f.left * w; val fr = f.right * w; val ft = f.top * h; val fb = f.bottom * h
            val cx = (fl + fr) / 2f; val half = (fr - fl) / 2f
            val eyeY = if (f.eyes.isNotEmpty()) f.eyes.map { it.cy * h }.average().toFloat() else ft + (fb - ft) * 0.42f
            val chin = fb + (fb - ft) * 0.05f
            val s = amount * 0.10f
            warpRegion(px, w, h, (cx - half * 2.1f).toInt(), eyeY.toInt(), (cx + half * 2.1f).toInt(), (chin + (fb - ft) * 0.18f).toInt()) { x, y, q ->
                val ty = (y - eyeY) / max(1f, chin - eyeY)
                // 0 ở ngang mắt, mạnh nhất ở hàm, giảm nhanh dưới cằm (cổ)
                val wy = if (ty <= 1f) smooth(ty / 0.75f) else 1f - smooth((ty - 1f) / 0.35f)
                if (wy <= 0.001f) return@warpRegion false
                val d = x - cx
                val k = s * wy * bump(abs(d) / (half * 0.95f))
                if (k <= 0f) return@warpRegion false
                q[0] = x + d * k; q[1] = y.toFloat()
                true
            }
        }
    }

    /** Thon bắp tay, eo, chân theo điểm khớp (MediaPipe Pose). */
    fun body(px: IntArray, w: Int, h: Int, o: AiOps, ctx: Ctx) {
        val m = ctx.subject ?: ctx.person
        for (pts in ctx.pose) {
            fun ok(i: Int) = pts[i * 3 + 2] > 0.5f
            fun X(i: Int) = pts[i * 3] * w
            fun Y(i: Int) = pts[i * 3 + 1] * h
            fun seg(a: Int, b: Int, s: Float, ratio: Float, along: (Float) -> Float) {
                if (!ok(a) || !ok(b) || s <= 0f) return
                val ax = X(a); val ay = Y(a); val bx = X(b); val by = Y(b)
                val len = kotlin.math.hypot(bx - ax, by - ay)
                val nx = -(by - ay) / max(1f, len); val ny = (bx - ax) / max(1f, len)
                val est = len * ratio
                val meas = halfWidth(m, (ax + bx) / 2f, (ay + by) / 2f, nx, ny, w, h, len * 0.8f)
                val rad = (meas ?: est).coerceIn(len * 0.12f, len * 0.6f)
                thinSegment(px, w, h, ax, ay, bx, by, rad, s, along)
            }
            val arm = o.arms / 100f * 0.16f
            val leg = o.legs / 100f * 0.12f
            // bắp tay mạnh ở giữa, cẳng tay nhẹ hơn
            val mid: (Float) -> Float = { t -> 0.35f + 0.65f * kotlin.math.sin(Math.PI.toFloat() * t) }
            seg(PoseFinder.L_SHOULDER, PoseFinder.L_ELBOW, arm, 0.22f, mid); seg(PoseFinder.R_SHOULDER, PoseFinder.R_ELBOW, arm, 0.22f, mid)
            seg(PoseFinder.L_ELBOW, PoseFinder.L_WRIST, arm * 0.5f, 0.16f, mid); seg(PoseFinder.R_ELBOW, PoseFinder.R_WRIST, arm * 0.5f, 0.16f, mid)
            seg(PoseFinder.L_HIP, PoseFinder.L_KNEE, leg, 0.20f, mid); seg(PoseFinder.R_HIP, PoseFinder.R_KNEE, leg, 0.20f, mid)
            seg(PoseFinder.L_KNEE, PoseFinder.L_ANKLE, leg * 0.8f, 0.13f, mid); seg(PoseFinder.R_KNEE, PoseFinder.R_ANKLE, leg * 0.8f, 0.13f, mid)
            // hông (nở ra) và vai (thu vào) theo trục thân
            if ((o.hips > 0 || o.shoulders > 0) && ok(PoseFinder.L_SHOULDER) && ok(PoseFinder.R_SHOULDER) && ok(PoseFinder.L_HIP) && ok(PoseFinder.R_HIP)) {
                val sx = (X(PoseFinder.L_SHOULDER) + X(PoseFinder.R_SHOULDER)) / 2f; val sy = (Y(PoseFinder.L_SHOULDER) + Y(PoseFinder.R_SHOULDER)) / 2f
                val hx = (X(PoseFinder.L_HIP) + X(PoseFinder.R_HIP)) / 2f; val hy = (Y(PoseFinder.L_HIP) + Y(PoseFinder.R_HIP)) / 2f
                val hipHalf = kotlin.math.hypot(X(PoseFinder.L_HIP) - X(PoseFinder.R_HIP), Y(PoseFinder.L_HIP) - Y(PoseFinder.R_HIP)) / 2f
                val shHalf = kotlin.math.hypot(X(PoseFinder.L_SHOULDER) - X(PoseFinder.R_SHOULDER), Y(PoseFinder.L_SHOULDER) - Y(PoseFinder.R_SHOULDER)) / 2f
                if (o.hips > 0) thinSegment(px, w, h, sx, sy, hx, hy, hipHalf * 1.35f, -o.hips / 100f * 0.10f,
                    { t -> kotlin.math.exp(-((t - 1.05f) / 0.18f).let { it * it }) }, 0.6f, 1.35f)
                if (o.shoulders > 0) thinSegment(px, w, h, sx, sy, hx, hy, shHalf * 1.15f, o.shoulders / 100f * 0.09f,
                    { t -> kotlin.math.exp(-((t - 0.02f) / 0.16f).let { it * it }) }, -0.3f, 0.4f)
            }
            // eo: trục thân từ giữa hai vai tới giữa hai hông, mạnh nhất ở khoảng 65% (eo)
            if (o.waist > 0 && ok(PoseFinder.L_SHOULDER) && ok(PoseFinder.R_SHOULDER) && ok(PoseFinder.L_HIP) && ok(PoseFinder.R_HIP)) {
                val sx = (X(PoseFinder.L_SHOULDER) + X(PoseFinder.R_SHOULDER)) / 2f; val sy = (Y(PoseFinder.L_SHOULDER) + Y(PoseFinder.R_SHOULDER)) / 2f
                val hx = (X(PoseFinder.L_HIP) + X(PoseFinder.R_HIP)) / 2f; val hy = (Y(PoseFinder.L_HIP) + Y(PoseFinder.R_HIP)) / 2f
                val hipHalf = kotlin.math.hypot(X(PoseFinder.L_HIP) - X(PoseFinder.R_HIP), Y(PoseFinder.L_HIP) - Y(PoseFinder.R_HIP)) / 2f
                val len = kotlin.math.hypot(hx - sx, hy - sy)
                val nx = -(hy - sy) / max(1f, len); val ny = (hx - sx) / max(1f, len)
                val wx = sx + (hx - sx) * 0.65f; val wy = sy + (hy - sy) * 0.65f
                val rad = (halfWidth(m, wx, wy, nx, ny, w, h, hipHalf * 3f) ?: hipHalf * 1.25f).coerceIn(hipHalf * 0.7f, hipHalf * 2.2f)
                thinSegment(px, w, h, sx, sy, hx, hy, rad, o.waist / 100f * 0.14f,
                    { t -> kotlin.math.exp(-((t - 0.65f) / 0.2f).let { it * it }) }, 0.15f, 1.15f)
            }
        }
    }

    /** To mắt: phóng nhẹ quanh tâm mỗi mắt (hàm lồi, giảm dần ra mép). */
    fun eyesBig(px: IntArray, w: Int, h: Int, amount: Float, f: FaceRegion) {
        val s = amount * 0.22f
        for (e in f.eyes) {
            val cx = e.cx * w; val cy = e.cy * h
            val R = max(4f, e.rx * w * 1.7f)
            warpRegion(px, w, h, (cx - R).toInt(), (cy - R).toInt(), (cx + R).toInt(), (cy + R).toInt()) { x, y, q ->
                val dx = x - cx; val dy = y - cy
                val r2 = (dx * dx + dy * dy) / (R * R)
                if (r2 >= 1f) return@warpRegion false
                val k = 1f - s * (1f - r2) * (1f - r2)
                q[0] = cx + dx * k; q[1] = cy + dy * k
                true
            }
        }
    }

    /**
     * Kéo dài chân: giãn dải từ hông tới cổ chân theo chiều dọc; để không mất chân ở mép dưới,
     * phần trời / nền phía trên đầu được nén lại đúng bằng phần giãn thêm (nên đầu hơi dịch lên).
     */
    fun legLength(px: IntArray, w: Int, h: Int, amount: Float, p: FloatArray, faces: List<FaceRegion>) {
        fun ok(i: Int) = p[i * 3 + 2] > 0.5f
        if (!ok(PoseFinder.L_HIP) && !ok(PoseFinder.R_HIP)) return
        val yh = max(if (ok(PoseFinder.L_HIP)) p[PoseFinder.L_HIP * 3 + 1] else 0f, if (ok(PoseFinder.R_HIP)) p[PoseFinder.R_HIP * 3 + 1] else 0f) * h
        val ankles = listOf(PoseFinder.L_ANKLE, PoseFinder.R_ANKLE).filter(::ok).map { p[it * 3 + 1] * h }
        val ya = (ankles.maxOrNull() ?: (h - 1f)).coerceAtMost(h - 1f)
        if (ya - yh < h * 0.08f) return
        val nose = if (p[2] > 0.5f) p[1] * h else yh * 0.2f
        val faceTop = faces.minOfOrNull { it.top * h } ?: (nose - (yh - nose) * 0.25f)
        val headTop = max(0f, faceTop - (yh - faceTop) * 0.05f)
        var extra = (ya - yh) * amount * 0.12f
        extra = min(extra, headTop * 0.85f)
        if (extra < 2f) return
        val lock = lockTl.get()
        val row = IntArray(w); val row2 = IntArray(w)
        fun src(y: Float): Float = when {
            y < headTop - extra -> y * headTop / (headTop - extra)
            y < yh - extra -> y + extra
            y < ya -> yh + (y - (yh - extra)) * (ya - yh) / (ya - yh + extra)
            else -> y
        }
        // src(y) >= y: đi từ trên xuống, chỉ đọc các hàng chưa bị ghi
        for (y in 0 until ya.toInt().coerceAtMost(h - 1)) {
            val sy = src(y + 0.5f) - 0.5f
            val y0 = sy.toInt().coerceIn(y, h - 1); val y1 = min(h - 1, y0 + 1); val t = (sy - y0).coerceIn(0f, 1f)
            System.arraycopy(px, y0 * w, row, 0, w); System.arraycopy(px, y1 * w, row2, 0, w)
            for (x in 0 until w) {
                var tt = t; var a = row[x]; var b = row2[x]
                if (lock != null) {
                    val l = AiTools.sample(lock, (x + 0.5f) / w, (y + 0.5f) / h)
                    if (l > 0.5f) continue
                }
                fun mix(sh: Int) = ((((a shr sh) and 255) * (1 - tt) + ((b shr sh) and 255) * tt) + 0.5f).toInt()
                px[y * w + x] = (a and -0x1000000) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
    }

    // ================= Thay bầu trời =================
    /** 1..5: trời tự tạo; 6..11: ảnh trời thật (CC0, đóng gói trong app); 12: ảnh trời của bạn. */
    val SKIES = listOf("Tắt", "Trời xanh", "Mây trắng", "Hoàng hôn", "Pastel", "Xanh đêm",
        "📷 Mây trắng", "📷 Hoàng hôn rực", "📷 Hồng nhạt", "📷 Mây giông", "📷 Hoàng hôn cam", "📷 Mây nắng", "📷 Trời của bạn")
    const val SKY_PHOTO0 = 6
    const val SKY_CUSTOM = 12
    fun isPhotoSky(i: Int) = i >= SKY_PHOTO0

    private var skyCache: Pair<String, SkyImg>? = null

    /** Đọc ảnh trời (thu nhỏ còn cạnh dài 1600) từ app hoặc ảnh người dùng đã chọn. */
    @Synchronized
    fun loadSky(c: android.content.Context, i: Int): SkyImg? {
        if (!isPhotoSky(i)) return null
        val f = java.io.File(c.filesDir, "sky_custom.jpg")
        val key = if (i == SKY_CUSTOM) "custom-${f.lastModified()}" else "a$i"
        skyCache?.let { if (it.first == key) return it.second }
        val opts = android.graphics.BitmapFactory.Options().apply { inSampleSize = 1 }
        fun open() = if (i == SKY_CUSTOM) (if (f.exists()) f.inputStream() else null) else c.assets.open("skies/sky${i - SKY_PHOTO0 + 1}.jpg")
        val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val ins = open() ?: return null
        ins.use { android.graphics.BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0) return null
        while (max(bounds.outWidth, bounds.outHeight) / (opts.inSampleSize * 2) >= 1600) opts.inSampleSize *= 2
        val b = open()?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val px = IntArray(b.width * b.height); b.getPixels(px, 0, b.width, 0, 0, b.width, b.height)
        val s = SkyImg(b.width, b.height, px); b.recycle()
        skyCache = key to s
        return s
    }

    private fun skyColor(style: Int, t: Float, fx: Float, fy: Float): FloatArray {
        // t: 0 = đỉnh trời, 1 = đường chân trời (giá trị tuyến tính)
        fun c(hex: Int) = floatArrayOf(toLin[(hex shr 16) and 255], toLin[(hex shr 8) and 255], toLin[hex and 255])
        fun lerp(a: FloatArray, b: FloatArray, k: Float) = FloatArray(3) { a[it] + (b[it] - a[it]) * k }
        val tt = t.coerceIn(0f, 1f)
        val base = when (style) {
            1, 2 -> lerp(c(0x2F6FC4), c(0xBFD9F2), tt.pow(1.3f))
            3 -> if (tt < 0.55f) lerp(c(0x2E2A63), c(0xD9735A), tt / 0.55f) else lerp(c(0xD9735A), c(0xF7C77E), (tt - 0.55f) / 0.45f)
            4 -> lerp(c(0x8FAEDD), c(0xF3D6DF), tt)
            else -> lerp(c(0x0B1633), c(0x3B4F7A), tt)
        }
        if (style == 2) {
            // mây: nhiễu nhiều tầng, kéo dài theo chiều ngang
            var n = 0f; var amp = 0.55f; var f = 3f
            for (o in 0 until 5) { n += amp * noise(fx * f * 2.2f, fy * f * 6f, o); amp *= 0.5f; f *= 2f }
            val cl = smooth((n - 0.52f) / 0.22f) * (1f - tt * 0.4f)
            val white = c(0xF4F6F8)
            return lerp(base, white, cl * 0.9f)
        }
        return base
    }

    private fun noise(x: Float, y: Float, seed: Int): Float {
        val xi = kotlin.math.floor(x).toInt(); val yi = kotlin.math.floor(y).toInt()
        val tx = x - xi; val ty = y - yi
        fun hv(a: Int, b: Int) = Detail.hash(a * 73856093 + seed * 19349663, b * 83492791)
        val u = tx * tx * (3 - 2 * tx); val v = ty * ty * (3 - 2 * ty)
        val a = hv(xi, yi) + (hv(xi + 1, yi) - hv(xi, yi)) * u
        val b = hv(xi, yi + 1) + (hv(xi + 1, yi + 1) - hv(xi, yi + 1)) * u
        return a + (b - a) * v
    }

    fun sky(px: IntArray, w: Int, h: Int, style: Int, amount: Float, ctx: Ctx) {
        // mask trời tính ở ảnh thu nhỏ rồi nội suy
        val sc = min(1f, 640f / max(w, h))
        val sw = max(8, (w * sc).toInt()); val sh = max(8, (h * sc).toInt())
        val small = IntArray(sw * sh) { i -> Lens.bilinear(px, w, h, (i % sw + 0.5f) / sc - 0.5f, (i / sw + 0.5f) / sc - 0.5f) }
        var m = MaskRender.render(MaskSpec("sky"), sw, sh, small, null)
        val person = ctx.subject ?: ctx.person
        if (person != null) for (i in m.indices) m[i] *= 1f - at(person, (i % sw + 0.5f) / sw, (i / sw + 0.5f) / sh)
        // mép trời bám theo mép cây / nhà (lọc dẫn hướng theo độ sáng) để không có viền sáng
        run {
            val I = FloatArray(sw * sh) { i -> val c = small[i]; (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f }
            val q = DevelopGuide.guided(m, sw, sh, max(2, sw / 120), 4e-4f, I)
            m = FloatArray(m.size) { smooth((q[it] - 0.15f) / 0.7f) }
        }
        val cover = m.sum() / m.size
        if (cover < 0.02f) return
        val mask = AiMask(sw, sh, m)
        // đường chân trời ≈ hàng thấp nhất còn nhiều trời; độ sáng trung bình của trời cũ
        var horizon = 0.2f; var sumL = 0f; var nL = 0f
        for (y in 0 until sh) {
            var r = 0f
            for (x in 0 until sw) { val v = m[y * sw + x]; r += v
                if (v > 0.5f) { val c = small[y * sw + x]; sumL += 0.2126f * toLin[(c shr 16) and 255] + 0.7152f * toLin[(c shr 8) and 255] + 0.0722f * toLin[c and 255]; nL++ } }
            if (r / sw > 0.15f) horizon = (y + 1f) / sh
        }
        val meanL = if (nL > 0) sumL / nL else 0.5f
        val photo = if (isPhotoSky(style)) ctx.skyImg else null
        if (isPhotoSky(style) && photo == null) return
        // ảnh trời: phủ kín vùng trời (từ mép trên tới đường chân trời), chỉ dùng 78% phía trên của ảnh trời
        val useH = (photo?.h ?: 1) * 0.78f
        val regionH = max(0.25f, horizon) * h
        val pScale = if (photo != null) max(w / photo.w.toFloat(), regionH / useH) else 1f
        val pOffX = if (photo != null) (photo.w * pScale - w) / 2f else 0f
        var pMean = 0.5f
        val hz = if (photo != null) {
            // màu chân trời của ảnh trời = trung bình dải dưới của phần dùng; độ sáng trung bình để cân phơi sáng
            var r = 0f; var g = 0f; var b = 0f; var n = 0; var sl = 0f; var sn = 0
            val y0 = (useH * 0.8f).toInt(); val y1 = useH.toInt().coerceAtMost(photo.h - 1)
            for (y in 0 until y1 step 4) for (x in 0 until photo.w step 4) {
                val c = photo.px[y * photo.w + x]
                val lr = toLin[(c shr 16) and 255]; val lg = toLin[(c shr 8) and 255]; val lb = toLin[c and 255]
                sl += 0.2126f * lr + 0.7152f * lg + 0.0722f * lb; sn++
                if (y >= y0) { r += lr; g += lg; b += lb; n++ }
            }
            pMean = if (sn > 0) sl / sn else 0.5f
            if (n > 0) floatArrayOf(r / n, g / n, b / n) else skyColor(1, 1f, 0.5f, 0.99f)
        } else skyColor(style, 1f, 0.5f, 0.99f)
        // giữ phơi sáng trời mới gần với trời cũ (một phần) để hợp ánh sáng cảnh
        val pGain = if (photo != null) (meanL / max(0.02f, pMean)).pow(0.35f).coerceIn(0.6f, 1.6f) else 1f
        val tint = when (style) { 3 -> 0.10f; 5 -> 0.12f; in SKY_PHOTO0..SKY_CUSTOM -> 0.08f; else -> 0.05f } * amount
        for (y in 0 until h) {
            val fy = (y + 0.5f) / h
            val t = fy / max(0.05f, horizon)
            for (x in 0 until w) {
                val fx = (x + 0.5f) / w
                val a = AiTools.sample(mask, fx, fy) * amount
                val i = y * w + x; val c = px[i]
                var r = toLin[(c shr 16) and 255]; var g = toLin[(c shr 8) and 255]; var b = toLin[c and 255]
                if (a > 0.01f && photo != null) {
                    val sxp = ((x + 0.5f + pOffX) / pScale - 0.5f).coerceIn(0f, photo.w - 1f)
                    val syp = ((y + 0.5f) / pScale - 0.5f).coerceIn(0f, photo.h - 1f)
                    val pc = Lens.bilinear(photo.px, photo.w, photo.h, sxp, syp)
                    val nr = toLin[(pc shr 16) and 255] * pGain; val ng = toLin[(pc shr 8) and 255] * pGain; val nb = toLin[pc and 255] * pGain
                    r += (nr - r) * a; g += (ng - g) * a; b += (nb - b) * a
                } else if (a > 0.01f) {
                    val sc2 = skyColor(style, t, fx, fy)
                    // giữ chút chi tiết mây cũ theo độ sáng
                    val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val k = (1f + (l - meanL) * 0.6f).coerceIn(0.7f, 1.3f)
                    r += (sc2[0] * k - r) * a; g += (sc2[1] * k - g) * a; b += (sc2[2] * k - b) * a
                } else if (tint > 0f) {
                    // hoà màu tiền cảnh theo ánh sáng của trời mới
                    val l = 0.2126f * r + 0.7152f * g + 0.0722f * b
                    val hl = 0.2126f * hz[0] + 0.7152f * hz[1] + 0.0722f * hz[2]
                    if (hl > 1e-4f) {
                        r += (hz[0] / hl * l - r) * tint; g += (hz[1] / hl * l - g) * tint; b += (hz[2] / hl * l - b) * tint
                    }
                    if (style == 5) { r *= 1f - 0.35f * amount; g *= 1f - 0.35f * amount; b *= 1f - 0.3f * amount }
                } else continue
                px[i] = pack(c ushr 24, r, g, b)
            }
        }
    }

    // ================= Phục hồi ảnh cũ =================
    /** Xóa bụi, vết xước nhỏ; kéo lại màu phai và ám màu do thời gian. */
    fun restore(px: IntArray, w: Int, h: Int, amount: Float) {
        val n = w * h
        val Y = FloatArray(n) { i -> val c = px[i]; (0.299f * ((c shr 16) and 255) + 0.587f * ((c shr 8) and 255) + 0.114f * (c and 255)) / 255f }
        val R = max(2, w / 700)
        val B = Y.copyOf(); SkinRetouch.blur(B, w, h, R)
        val dev = FloatArray(n) { abs(Y[it] - B[it]) }
        val avg = dev.copyOf(); SkinRetouch.blur(avg, w, h, R * 3)
        // điểm lạ: lệch mạnh so với xung quanh và so với mức chi tiết chung của vùng đó
        val bad = FloatArray(n) { i -> if (dev[i] > 0.10f && dev[i] > avg[i] * 3.2f) 1f else 0f }
        SkinRetouch.blur(bad, w, h, 1)
        for (i in 0 until n) bad[i] = if (bad[i] > 0.05f) 1f else 0f
        val good = FloatArray(n) { 1f - bad[it] }
        val wr = FloatArray(n); val wg = FloatArray(n); val wb = FloatArray(n)
        for (i in 0 until n) { val c = px[i]; val k = good[i]; wr[i] = ((c shr 16) and 255) * k; wg[i] = ((c shr 8) and 255) * k; wb[i] = (c and 255) * k }
        val gw = good.copyOf()
        SkinRetouch.blur(wr, w, h, R * 2); SkinRetouch.blur(wg, w, h, R * 2); SkinRetouch.blur(wb, w, h, R * 2); SkinRetouch.blur(gw, w, h, R * 2)
        for (i in 0 until n) if (bad[i] > 0f && gw[i] > 0.05f) {
            val c = px[i]; val a = amount.coerceAtMost(1f)
            fun mix(v: Float, sh: Int) = (((c shr sh) and 255) + (v / gw[i] - ((c shr sh) and 255)) * a).toInt().coerceIn(0, 255)
            px[i] = (c and -0x1000000) or (mix(wr[i], 16) shl 16) or (mix(wg[i], 8) shl 8) or mix(wb[i], 0)
        }
        // màu phai: kéo dãn từng kênh theo phân vị 0,5% / 99,5% (cũng gỡ ám vàng / đỏ do thời gian)
        val hist = Array(3) { IntArray(256) }
        for (i in 0 until n step 3) { val c = px[i]; hist[0][(c shr 16) and 255]++; hist[1][(c shr 8) and 255]++; hist[2][c and 255]++ }
        val tot = (n + 2) / 3
        val lo = IntArray(3); val hi = IntArray(3)
        for (ch in 0 until 3) {
            var acc = 0; lo[ch] = 0; while (lo[ch] < 254 && acc + hist[ch][lo[ch]] < tot * 0.005f) { acc += hist[ch][lo[ch]]; lo[ch]++ }
            acc = 0; hi[ch] = 255; while (hi[ch] > lo[ch] + 1 && acc + hist[ch][hi[ch]] < tot * 0.005f) { acc += hist[ch][hi[ch]]; hi[ch]-- }
        }
        val maps = Array(3) { ch -> IntArray(256) { v ->
            val s = 6f + ((v - lo[ch]).toFloat() / max(16, hi[ch] - lo[ch])).coerceIn(0f, 1f) * 243f
            (v + (s - v) * amount).toInt().coerceIn(0, 255)
        } }
        for (i in 0 until n) {
            val c = px[i]
            px[i] = (c and -0x1000000) or (maps[0][(c shr 16) and 255] shl 16) or (maps[1][(c shr 8) and 255] shl 8) or maps[2][c and 255]
        }
    }
}
