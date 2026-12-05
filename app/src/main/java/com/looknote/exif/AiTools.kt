package com.looknote.exif

import ai.onnxruntime.OnnxTensor
import android.content.Context
import android.graphics.Bitmap
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** Một lần xóa vật thể: các nét cọ (toạ độ ảnh gốc 0..1). */
class EraseOp(val strokes: List<Stroke>) {
    fun toJson() = JSONObject().put("s", JSONArray().also { j -> strokes.forEach { j.put(it.toJson()) } })
    companion object {
        fun fromJson(o: JSONObject) = EraseOp(o.getJSONArray("s").let { j -> (0 until j.length()).map { Stroke.fromJson(j.getJSONObject(it)) } })
    }
}

/** Các bước AI trên ảnh: giảm nhiễu, xóa vật thể (đầu chuỗi); xóa phông (cuối chuỗi). */
data class AiOps(
    /** Giảm nhiễu AI 0..100 (trộn với ảnh gốc). */
    val denoise: Int = 0,
    val erases: List<EraseOp> = emptyList(),
    /** Xóa phông 0..100. */
    val bokeh: Int = 0,
    /** Điểm lấy nét cho xóa phông (0..1 ảnh gốc); null = theo chủ thể / người. */
    val focusX: Float = -1f, val focusY: Float = -1f,
    /** Relight: sáng chủ thể 0..100, tối nền 0..100, ấm / lạnh ánh sáng -100..100. */
    val relight: Int = 0, val relightBg: Int = 0, val relightWarm: Int = 0,
    /** Mặt & dáng: ánh sáng mặt, sáng mắt, trắng răng, thon gọn 0..100. */
    val faceLight: Int = 0, val eyes: Int = 0, val teeth: Int = 0, val slim: Int = 0,
    /** Răng: bớt ố vàng, đều màu 0..100 (trắng răng là [teeth]). */
    val teethYellow: Int = 0, val teethEven: Int = 0,
    /** Bóp mặt, thon bắp tay, eo, chân 0..100 (theo điểm khớp cơ thể). */
    val faceSlim: Int = 0, val arms: Int = 0, val waist: Int = 0, val legs: Int = 0,
    /** Mắt: to mắt, xóa quầng thâm, xóa bọng mắt; da: xóa nếp nhăn 0..100. */
    val eyeBig: Int = 0, val darkCircle: Int = 0, val eyeBag: Int = 0, val wrinkle: Int = 0,
    /** Trang điểm: son, má hồng, chân mày (mức 0..100 + chỉ số màu). */
    val lip: Int = 0, val lipColor: Int = 0, val blush: Int = 0, val blushColor: Int = 0, val brow: Int = 0, val browColor: Int = 0,
    /** Tóc: nhuộm (mức + màu), bóng tóc. */
    val hair: Int = 0, val hairColor: Int = 0, val hairShine: Int = 0,
    /** Dáng: kéo dài chân, nở hông, thu gọn vai 0..100. */
    val legLen: Int = 0, val hips: Int = 0, val shoulders: Int = 0,
    /** Vùng nền khóa (không bị nắn) do người dùng tô. */
    val lock: List<Stroke> = emptyList(),
    /** Áp cho: 0 = mọi người, 1 = người lớn nhất, 2 = người đã chạm chọn (tx, ty). */
    val target: Int = 0, val tx: Float = 0.5f, val ty: Float = 0.5f,
    /** Chống quầng sáng ở mép chủ thể khi Relight / thay trời 0..100. */
    val dehalo: Int = 60,
    /** Thay bầu trời: kiểu 0 = tắt; mức 0..100. */
    val sky: Int = 0, val skyAmt: Int = 80,
    /** Phục hồi ảnh cũ 0..100 (bụi, vết xước, màu phai). */
    val restore: Int = 0
) {
    val poseOn get() = arms > 0 || waist > 0 || legs > 0 || legLen > 0 || hips > 0 || shoulders > 0
    val beautyOn get() = eyeBig > 0 || darkCircle > 0 || eyeBag > 0 || wrinkle > 0 || lip > 0 || blush > 0 || brow > 0
    val postOn get() = relight > 0 || relightBg > 0 || faceLight > 0 || eyes > 0 || teeth > 0 || teethYellow > 0 || teethEven > 0 || slim > 0 || sky > 0 || faceSlim > 0 || poseOn || beautyOn || hair > 0 || hairShine > 0
    val teethOn get() = teeth > 0 || teethYellow > 0 || teethEven > 0
    val faceOn get() = faceLight > 0 || eyes > 0 || teethOn || slim > 0 || faceSlim > 0 || beautyOn || target != 0
    val preOn get() = denoise > 0 || erases.isNotEmpty() || restore > 0
    val on get() = preOn || bokeh > 0 || postOn
    fun key() = "$denoise-${erases.size}-${erases.hashCode()}-$bokeh-$focusX-$focusY-$restore"
    fun postKey() = "$relight-$relightBg-$relightWarm-$faceLight-$eyes-$teeth-$slim-$sky-$skyAmt-$faceSlim-$arms-$waist-$legs-$dehalo-$teethYellow-$teethEven-$eyeBig-$darkCircle-$eyeBag-$wrinkle-$lip-$lipColor-$blush-$blushColor-$brow-$browColor-$hair-$hairColor-$hairShine-$legLen-$hips-$shoulders-${lock.size}-${lock.hashCode()}-$target-$tx-$ty"
}

/** Mask AI đã tính sẵn (chủ thể, SAM) ở độ phân giải bất kỳ. */
class AiMask(val w: Int, val h: Int, val m: FloatArray)

object AiTools {

    private fun rgbPlanes(px: IntArray, w: Int, h: Int, x0: Int, y0: Int, tw: Int, th: Int, out: FloatArray) {
        val n = tw * th
        for (y in 0 until th) for (x in 0 until tw) {
            val c = px[min(h - 1, y0 + y) * w + min(w - 1, x0 + x)]
            val i = y * tw + x
            out[i] = ((c shr 16) and 255) / 255f; out[n + i] = ((c shr 8) and 255) / 255f; out[2 * n + i] = (c and 255) / 255f
        }
    }

    // ------------------------------------------------------------ 1. Giảm nhiễu SCUNet (theo ô có chồng mép)

    /**
     * Giảm nhiễu cả ảnh theo ô 256 (chồng 16). [amount] 0..1 trộn với ảnh gốc.
     * [progress] nhận (ô xong, tổng ô); trả false để dừng.
     */
    fun denoise(c: Context, px: IntArray, w: Int, h: Int, amount: Float, progress: (Int, Int) -> Boolean = { _, _ -> true }): IntArray {
        val s = Ort.session(AiModel.DENOISE.file(c))
        val inName = s.inputNames.first()
        val T = 256; val O = 16; val step = T - 2 * O
        val nx = (w + step - 1) / step; val ny = (h + step - 1) / step
        val out = px.copyOf()
        val buf = FloatArray(3 * T * T)
        var done = 0
        for (ty in 0 until ny) for (tx in 0 until nx) {
            val cx0 = tx * step; val cy0 = ty * step
            // ô vào bắt đầu lùi O để có mép; kẹp trong ảnh
            val x0 = (cx0 - O).coerceIn(0, max(0, w - T)); val y0 = (cy0 - O).coerceIn(0, max(0, h - T))
            val tw = min(T, w); val th = min(T, h)
            // kích thước chia hết cho 8
            val iw = (tw + 7) / 8 * 8; val ih = (th + 7) / 8 * 8
            val inp = if (iw == T && ih == T) buf else FloatArray(3 * iw * ih)
            rgbPlanes(px, w, h, x0, y0, iw, ih, inp)
            val t = Ort.tensor(s, inName, inp, longArrayOf(1, 3, ih.toLong(), iw.toLong()))
            val res = s.run(mapOf(inName to t))
            val o = Ort.floats(res[0] as OnnxTensor)
            res.close(); t.close()
            val n = iw * ih
            // chỉ ghi phần lõi của ô
            val ex0 = cx0; val ey0 = cy0
            val ex1 = min(w, cx0 + step); val ey1 = min(h, cy0 + step)
            for (y in ey0 until ey1) for (x in ex0 until ex1) {
                val lx = x - x0; val ly = y - y0
                if (lx !in 0 until tw || ly !in 0 until th) continue
                val i = ly * iw + lx
                val k = y * w + x
                val c0 = px[k]
                fun mix(v: Float, sh: Int): Int {
                    val orig = ((c0 shr sh) and 255) / 255f
                    return ((orig + (v - orig) * amount) * 255f + 0.5f).toInt().coerceIn(0, 255)
                }
                out[k] = (c0 and -0x1000000) or (mix(o[i], 16) shl 16) or (mix(o[n + i], 8) shl 8) or mix(o[2 * n + i], 0)
            }
            done++
            if (!progress(done, nx * ny)) return out
        }
        return out
    }

    // ------------------------------------------------------------ 2. Xóa vật thể MI-GAN

    /** Vẽ nét cọ ra mask 0..1 ở kích thước w×h. */
    fun strokesMask(strokes: List<Stroke>, w: Int, h: Int): FloatArray =
        MaskRender.render(MaskSpec("brush", strokes = strokes.map { Stroke(it.pts, it.r, max(it.hard, 0.6f), it.erase, 1f) }), w, h, null, null)

    /**
     * Xóa vật thể trong [mask] (1 = xóa). Cắt vùng quanh mask (gấp ~2,5 lần), thu nhỏ nếu quá lớn,
     * chạy MI-GAN rồi dán lại phần trong mask với mép mềm.
     */
    fun inpaint(c: Context, px: IntArray, w: Int, h: Int, mask: FloatArray) {
        var x0 = w; var y0 = h; var x1 = -1; var y1 = -1
        for (y in 0 until h) for (x in 0 until w) if (mask[y * w + x] > 0.3f) {
            if (x < x0) x0 = x; if (x > x1) x1 = x; if (y < y0) y0 = y; if (y > y1) y1 = y
        }
        if (x1 < 0) return
        val bw = x1 - x0 + 1; val bh = y1 - y0 + 1
        // vùng lớn (hoặc chưa có MI-GAN): dùng LaMa (Fourier convolution, lấp vùng rộng tốt hơn)
        val big = max(bw, bh) > min(w, h) * 0.15f
        val lama = AiModel.LAMA.ready(c) && (big || !AiModel.INPAINT.ready(c))
        val pad = max(32, (max(bw, bh) * (if (lama) 1.0f else 0.75f)).toInt())
        val cx0 = (x0 - pad).coerceAtLeast(0); val cy0 = (y0 - pad).coerceAtLeast(0)
        val cx1 = (x1 + pad).coerceAtMost(w - 1); val cy1 = (y1 + pad).coerceAtMost(h - 1)
        val cw = cx1 - cx0 + 1; val ch = cy1 - cy0 + 1
        // vùng làm việc tối đa 1024 cạnh dài (mô hình tự thu về 512 bên trong)
        val sc0 = min(1f, 1024f / max(cw, ch))
        // LaMa cần đúng 512x512: co giãn riêng từng chiều
        val iw = if (lama) 512 else max(8, (cw * sc0).roundToInt()); val ih = if (lama) 512 else max(8, (ch * sc0).roundToInt())
        val scx = iw.toFloat() / cw; val scy = ih.toFloat() / ch
        val img = FloatArray(3 * iw * ih); val msk = FloatArray(iw * ih)
        val n = iw * ih
        for (y in 0 until ih) for (x in 0 until iw) {
            val sx = cx0 + ((x + 0.5f) / scx).toInt().coerceIn(0, cw - 1); val sy = cy0 + ((y + 0.5f) / scy).toInt().coerceIn(0, ch - 1)
            val p = px[sy * w + sx]; val i = y * iw + x
            val hole = mask[sy * w + sx] > 0.3f
            if (lama) {
                // LaMa: ảnh 0..1, mask 1 = vùng cần vẽ lại
                img[i] = ((p shr 16) and 255) / 255f; img[n + i] = ((p shr 8) and 255) / 255f; img[2 * n + i] = (p and 255) / 255f
                msk[i] = if (hole) 1f else 0f
            } else {
                img[i] = ((p shr 16) and 255).toFloat(); img[n + i] = ((p shr 8) and 255).toFloat(); img[2 * n + i] = (p and 255).toFloat()
                // MI-GAN: 255 = giữ, 0 = vùng cần vẽ lại
                msk[i] = if (hole) 0f else 255f
            }
        }
        if (lama) {
            // nới mask vài điểm ảnh để không còn viền vật cũ
            val m2 = msk.copyOf()
            for (y in 0 until ih) for (x in 0 until iw) if (msk[y * iw + x] > 0f)
                for (dy in -3..3) for (dx in -3..3) { val xx = x + dx; val yy = y + dy; if (xx in 0 until iw && yy in 0 until ih) m2[yy * iw + xx] = 1f }
            System.arraycopy(m2, 0, msk, 0, msk.size)
        }
        val s = Ort.session((if (lama) AiModel.LAMA else AiModel.INPAINT).file(c))
        val names = s.inputNames.toList()
        val imName = names.firstOrNull { it.contains("image") } ?: names[0]
        val mkName = names.firstOrNull { it.contains("mask") } ?: names[1]
        val ti = Ort.tensor(s, imName, img, longArrayOf(1, 3, ih.toLong(), iw.toLong()))
        val tm = Ort.tensor(s, mkName, msk, longArrayOf(1, 1, ih.toLong(), iw.toLong()))
        val res = s.run(mapOf(imName to ti, mkName to tm))
        val o = Ort.floats(res[0] as OnnxTensor)
        res.close(); ti.close(); tm.close()
        val isUnit = o.size > 0 && (o.maxOrNull() ?: 0f) <= 1.5f
        val k = if (isUnit) 255f else 1f
        // dán lại: nội suy song tuyến từ kết quả, trộn theo mask đã làm mềm
        val soft = mask.copyOf()
        SkinRetouch.blur(soft, w, h, max(1, (max(bw, bh) * 0.02f).toInt()))
        for (y in cy0..cy1) for (x in cx0..cx1) {
            val i = y * w + x
            val a = max(mask[i], soft[i]).coerceIn(0f, 1f)
            if (a <= 0.01f) continue
            val fx = ((x - cx0 + 0.5f) * scx - 0.5f).coerceIn(0f, iw - 1f); val fy = ((y - cy0 + 0.5f) * scy - 0.5f).coerceIn(0f, ih - 1f)
            val ix = fx.toInt(); val iy = fy.toInt(); val ix2 = min(iw - 1, ix + 1); val iy2 = min(ih - 1, iy + 1)
            val tx = fx - ix; val ty = fy - iy
            fun at(pl: Int): Float {
                val b = pl * n
                val t0 = o[b + iy * iw + ix] + (o[b + iy * iw + ix2] - o[b + iy * iw + ix]) * tx
                val t1 = o[b + iy2 * iw + ix] + (o[b + iy2 * iw + ix2] - o[b + iy2 * iw + ix]) * tx
                return (t0 + (t1 - t0) * ty) * k
            }
            val p = px[i]
            fun mix(v: Float, sh: Int) = ((((p shr sh) and 255) + (v - ((p shr sh) and 255)) * a) + 0.5f).toInt().coerceIn(0, 255)
            px[i] = (p and -0x1000000) or (mix(at(0), 16) shl 16) or (mix(at(1), 8) shl 8) or mix(at(2), 0)
        }
    }

    // ------------------------------------------------------------ 3. Tách chủ thể BiRefNet

    private val MEAN = floatArrayOf(0.485f, 0.456f, 0.406f)
    private val STD = floatArrayOf(0.229f, 0.224f, 0.225f)

    private fun normalized(px: IntArray, w: Int, h: Int, iw: Int, ih: Int): FloatArray {
        val n = iw * ih
        val out = FloatArray(3 * n)
        for (y in 0 until ih) for (x in 0 until iw) {
            val c = Lens.bilinear(px, w, h, (x + 0.5f) * w / iw - 0.5f, (y + 0.5f) * h / ih - 0.5f)
            val i = y * iw + x
            out[i] = (((c shr 16) and 255) / 255f - MEAN[0]) / STD[0]
            out[n + i] = (((c shr 8) and 255) / 255f - MEAN[1]) / STD[1]
            out[2 * n + i] = ((c and 255) / 255f - MEAN[2]) / STD[2]
        }
        return out
    }

    /** Mask chủ thể 0..1 ở 1024×1024 (kéo giãn theo ảnh). */
    fun matte(c: Context, px: IntArray, w: Int, h: Int): AiMask {
        val s = Ort.session(AiModel.MATTE.file(c))
        val name = s.inputNames.first()
        val S = 1024
        val t = Ort.tensor(s, name, normalized(px, w, h, S, S), longArrayOf(1, 3, S.toLong(), S.toLong()))
        val res = s.run(mapOf(name to t))
        val o = Ort.floats(res[res.size() - 1] as OnnxTensor)
        res.close(); t.close()
        val m = FloatArray(S * S)
        val logits = o.any { it < -0.01f || it > 1.01f }
        for (i in m.indices) m[i] = if (logits) (1f / (1f + exp(-o[i]))) else o[i].coerceIn(0f, 1f)
        return AiMask(S, S, m)
    }

    // ------------------------------------------------------------ 4. SAM 2.1: chạm chọn vật thể

    class SamEmbed(val feats: Map<String, OnnxTensor>)
    private var samKey = ""
    private var samEmbed: SamEmbed? = null

    /** Mã hóa ảnh (một lần cho mỗi ảnh). */
    @Synchronized
    fun samEncode(c: Context, px: IntArray, w: Int, h: Int, key: String): SamEmbed {
        samEmbed?.let { if (key == samKey) return it }
        samEmbed?.feats?.values?.forEach { it.close() }
        val enc = Ort.session(AiModel.SAM.file(c))
        val name = enc.inputNames.first()
        val S = 1024
        val t = Ort.tensor(enc, name, normalized(px, w, h, S, S), longArrayOf(1, 3, S.toLong(), S.toLong()))
        val res = enc.run(mapOf(name to t))
        t.close()
        val feats = HashMap<String, OnnxTensor>()
        // sao chép đầu ra ra tensor riêng (kết quả gốc sẽ đóng)
        for (e in res) {
            val v = e.value as OnnxTensor
            val shape = v.info.shape
            feats[e.key] = OnnxTensor.createTensor(Ort.env, java.nio.FloatBuffer.wrap(Ort.floats(v)), shape)
        }
        res.close()
        return SamEmbed(feats).also { samEmbed = it; samKey = key }
    }

    /**
     * Mask theo các điểm chạm (x, y theo 0..1; nhãn 1 = thêm, 0 = bớt). Trả mask 256×256 (kéo giãn theo ảnh).
     */
    fun samMask(c: Context, e: SamEmbed, points: List<Triple<Float, Float, Int>>): AiMask {
        val dec = Ort.session(AiModel.SAM.file(c, "sam2.1-tiny-decoder.onnx"))
        val n = points.size
        val inputs = HashMap<String, OnnxTensor>()
        val own = ArrayList<OnnxTensor>()
        for (name in dec.inputNames) {
            val t: OnnxTensor = when {
                e.feats.containsKey(name) -> e.feats[name]!!
                name.contains("coord") -> Ort.tensor(dec, name, FloatArray(n * 2) { i -> (if (i % 2 == 0) points[i / 2].first else points[i / 2].second) * 1024f }, longArrayOf(1, n.toLong(), 2)).also { own += it }
                name.contains("label") -> Ort.tensor(dec, name, FloatArray(n) { points[it].third.toFloat() }, longArrayOf(1, n.toLong())).also { own += it }
                name.contains("has_mask") -> Ort.tensor(dec, name, floatArrayOf(0f), longArrayOf(1)).also { own += it }
                name.contains("mask_input") -> Ort.tensor(dec, name, FloatArray(256 * 256), longArrayOf(1, 1, 256, 256)).also { own += it }
                name.contains("orig") || name.contains("size") -> Ort.tensor(dec, name, floatArrayOf(1024f, 1024f), longArrayOf(2)).also { own += it }
                else -> {
                    // đặc trưng có tên khác: lấy theo thứ tự còn lại
                    val left = e.feats.entries.firstOrNull { f -> !inputs.containsValue(f.value) }?.value ?: throw IllegalStateException("SAM: thiếu đầu vào $name")
                    left
                }
            }
            inputs[name] = t
        }
        val res = dec.run(inputs)
        own.forEach { it.close() }
        // đầu ra: masks [1,3,H,W] (logit) và điểm tin cậy [1,3]
        var masks: OnnxTensor? = null; var scores: FloatArray? = null
        for (r in res) {
            val v = r.value as OnnxTensor
            if (v.info.shape.size == 4) masks = v else if (v.info.shape.size == 2) scores = Ort.floats(v)
        }
        val shp = masks!!.info.shape
        val k = shp[1].toInt(); val mh = shp[2].toInt(); val mw = shp[3].toInt()
        val all = Ort.floats(masks)
        val best = scores?.let { sc -> (0 until min(k, sc.size)).maxByOrNull { sc[it] } } ?: 0
        val m = FloatArray(mw * mh) { i -> 1f / (1f + exp(-all[best * mw * mh + i])) }
        res.close()
        return AiMask(mw, mh, m)
    }

    // ------------------------------------------------------------ 5. Độ sâu + xóa phông

    /** Bản đồ độ sâu tương đối (lớn = gần), chuẩn hóa 0..1, cạnh ngắn 518. */
    fun depth(c: Context, px: IntArray, w: Int, h: Int): AiMask {
        val s = Ort.session(AiModel.DEPTH.file(c))
        val name = s.inputNames.first()
        val short = 518f
        val sc = short / min(w, h)
        val iw = max(14, ((w * sc) / 14).roundToInt() * 14); val ih = max(14, ((h * sc) / 14).roundToInt() * 14)
        val t = Ort.tensor(s, name, normalized(px, w, h, iw, ih), longArrayOf(1, 3, ih.toLong(), iw.toLong()))
        val res = s.run(mapOf(name to t))
        val v = res[0] as OnnxTensor
        val shp = v.info.shape
        val oh = shp[shp.size - 2].toInt(); val ow = shp[shp.size - 1].toInt()
        val o = Ort.floats(v)
        res.close(); t.close()
        var lo = Float.MAX_VALUE; var hi = -Float.MAX_VALUE
        for (x in o) { lo = min(lo, x); hi = max(hi, x) }
        val m = FloatArray(ow * oh) { ((o[it] - lo) / max(1e-6f, hi - lo)) }
        return AiMask(ow, oh, m)
    }

    fun sample(a: AiMask, fx: Float, fy: Float): Float {
        val x = (fx * a.w - 0.5f).coerceIn(0f, a.w - 1f); val y = (fy * a.h - 0.5f).coerceIn(0f, a.h - 1f)
        val x0 = x.toInt(); val y0 = y.toInt(); val x1 = min(a.w - 1, x0 + 1); val y1 = min(a.h - 1, y0 + 1)
        val tx = x - x0; val ty = y - y0
        val t0 = a.m[y0 * a.w + x0] + (a.m[y0 * a.w + x1] - a.m[y0 * a.w + x0]) * tx
        val t1 = a.m[y1 * a.w + x0] + (a.m[y1 * a.w + x1] - a.m[y1 * a.w + x0]) * tx
        return t0 + (t1 - t0) * ty
    }

    /** Độ sâu tại vùng lấy nét: điểm chạm, hoặc trung vị độ sâu trong chủ thể / người, hoặc giữa ảnh. */
    fun focusDepth(d: AiMask, ops: AiOps, subject: AiMask?): Float {
        if (ops.focusX >= 0f) {
            // lấy giá trị lớn nhất quanh điểm chạm (ưu tiên vật gần)
            var best = 0f
            for (dy in -2..2) for (dx in -2..2) best = max(best, sample(d, ops.focusX + dx * 0.01f, ops.focusY + dy * 0.01f))
            return best
        }
        if (subject != null) {
            val vals = ArrayList<Float>()
            for (y in 0 until d.h step 2) for (x in 0 until d.w step 2) {
                if (sample(subject, (x + 0.5f) / d.w, (y + 0.5f) / d.h) > 0.6f) vals += d.m[y * d.w + x]
            }
            if (vals.size > 20) { vals.sort(); return vals[vals.size / 2] }
        }
        return sample(d, 0.5f, 0.45f)
    }

    /**
     * Xóa phông: mỗi điểm mờ theo độ chênh sâu so với vùng nét. Dựng 3 mức mờ (hộp lặp ~ Gauss)
     * rồi nội suy theo bán kính cần; chủ thể (nếu có) được giữ nét.
     */
    fun bokeh(px: IntArray, w: Int, h: Int, depth: AiMask, focus: Float, amount: Float, subject: AiMask?) {
        val maxR = max(2f, max(w, h) * 0.012f * amount * 1.6f)
        val radii = floatArrayOf(maxR * 0.25f, maxR * 0.5f, maxR)
        // các mức mờ tính trên ảnh thu nhỏ (mờ lớn không cần đủ điểm ảnh) để tiết kiệm bộ nhớ
        val f = max(1, kotlin.math.ceil(sqrt(w * h / 2.5e6)).toInt())
        val sw = max(1, w / f); val sh = max(1, h / f)
        val small = if (f == 1) px else IntArray(sw * sh) { i ->
            val x = i % sw; val y = i / sw
            var r = 0; var g = 0; var b = 0; var n = 0
            for (yy in y * f until min(h, y * f + f)) for (xx in x * f until min(w, x * f + f)) {
                val c = px[yy * w + xx]; r += (c shr 16) and 255; g += (c shr 8) and 255; b += c and 255; n++
            }
            n = max(1, n)
            (0xFF shl 24) or ((r / n) shl 16) or ((g / n) shl 8) or (b / n)
        }
        val levels = radii.map { r -> blurRgb(small, sw, sh, max(1, (r / f).roundToInt())) }
        fun lv(k: Int, x: Int, y: Int): Int =
            if (f == 1) levels[k][y * w + x] else Lens.bilinear(levels[k], sw, sh, (x + 0.5f) / f - 0.5f, (y + 0.5f) / f - 0.5f)
        for (y in 0 until h) {
            val fy = (y + 0.5f) / h
            for (x in 0 until w) {
                val fx = (x + 0.5f) / w
                var dd = abs(sample(depth, fx, fy) - focus)
                dd = ((dd - 0.04f) / 0.35f).coerceIn(0f, 1f)
                if (subject != null) dd *= (1f - sample(subject, fx, fy)).coerceIn(0f, 1f)
                val r = dd * maxR
                if (r < radii[0] * 0.3f) continue
                val i = y * w + x
                val a: Int; val b: Int; val t: Float
                when {
                    r <= radii[0] -> { a = px[i]; b = lv(0, x, y); t = r / radii[0] }
                    r <= radii[1] -> { a = lv(0, x, y); b = lv(1, x, y); t = (r - radii[0]) / (radii[1] - radii[0]) }
                    else -> { a = lv(1, x, y); b = lv(2, x, y); t = ((r - radii[1]) / (radii[2] - radii[1])).coerceIn(0f, 1f) }
                }
                fun mix(s: Int) = ((((a shr s) and 255) + ((((b shr s) and 255) - ((a shr s) and 255)) * t)) + 0.5f).toInt().coerceIn(0, 255)
                px[i] = (px[i] and -0x1000000) or (mix(16) shl 16) or (mix(8) shl 8) or mix(0)
            }
        }
    }

    /** Làm mờ 3 lần hộp (gần Gauss), trên ánh sáng tuyến tính gần đúng (bình phương) để đốm sáng tròn hơn. */
    private fun blurRgb(px: IntArray, w: Int, h: Int, r: Int): IntArray {
        val n = w * h
        val ch = Array(3) { k -> FloatArray(n) { i -> val v = ((px[i] shr (16 - 8 * k)) and 255) / 255f; v * v } }
        val rr = max(1, (r / sqrt(3f)).roundToInt())
        for (k in 0 until 3) {
            var a = ch[k]
            repeat(3) { a = DevelopGuide.boxMean(a, w, h, rr) }
            ch[k] = a
        }
        return IntArray(n) { i ->
            fun g(k: Int) = (sqrt(ch[k][i].coerceAtLeast(0f)) * 255f + 0.5f).toInt().coerceIn(0, 255)
            (0xFF shl 24) or (g(0) shl 16) or (g(1) shl 8) or g(2)
        }
    }

    /** Áp các bước AI đầu chuỗi (giảm nhiễu, xóa vật thể) lên ảnh [px]. */
    fun applyPre(c: Context, px: IntArray, w: Int, h: Int, ops: AiOps, progress: (String) -> Unit = {}): IntArray {
        var out = px
        if (ops.denoise > 0 && AiModel.DENOISE.ready(c)) {
            out = denoise(c, out, w, h, ops.denoise / 100f) { d, t -> progress("Giảm nhiễu AI $d/$t"); true }
        }
        if (ops.restore > 0) { progress("Phục hồi ảnh cũ"); PostAi.restore(out, w, h, ops.restore / 100f) }
        if (ops.erases.isNotEmpty() && (AiModel.INPAINT.ready(c) || AiModel.LAMA.ready(c))) {
            for ((i, e) in ops.erases.withIndex()) {
                progress("Xóa vật thể ${i + 1}/${ops.erases.size}")
                inpaint(c, out, w, h, strokesMask(e.strokes, w, h))
            }
        }
        return out
    }
}
