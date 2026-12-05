package com.looknote.exif

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream

/**
 * Các mức Soft Skin Effect của máy, quy ra mức "Mịn da" của app (0..150).
 * Đo trên bộ 4 ảnh A7C II (Off / Low / Mid / High) cùng khuôn mặt: so độ còn lại của vân da.
 */
object SoftSkin {
    val names = listOf("Off", "Low", "Mid", "High")
    val appValue = intArrayOf(0, 50, 75, 120)
    const val MAX = 150
    /** Mức máy gần nhất với giá trị mịn da của app. */
    fun levelOf(smooth: Int): Int = when {
        smooth <= 0 -> 0
        smooth < 63 -> 1
        smooth < 98 -> 2
        else -> 3
    }
}

/** Cài đặt của app. */
object AppSettings {
    private fun sp(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)
    fun fullRes(c: Context) = sp(c).getBoolean("fullRes", false)
    fun quality(c: Context) = sp(c).getInt("quality", 95)
    fun watermark(c: Context) = sp(c).getBoolean("watermark", false)
    fun watermarkText(c: Context) = sp(c).getString("watermarkText", "") ?: ""
    fun set(c: Context, key: String, v: Any) {
        val e = sp(c).edit()
        when (v) {
            is Boolean -> e.putBoolean(key, v)
            is Int -> e.putInt(key, v)
            is String -> e.putString(key, v)
        }
        e.apply()
    }
}

/** Thiết lập chỉnh ảnh (dùng cho cả chỉnh một ảnh và chỉnh hàng loạt). */
data class EditOptions(
    val preset: Preset?,
    val strength: Float = 1f,
    val ev: Double = preset?.ev ?: 0.0,
    val invert: Boolean = false,
    /** Mức gỡ màu cũ 0..1,5. */
    val invertStrength: Float = 1f,
    /** Gỡ cả WB Shift lúc chụp (mặc định giữ lại). */
    val invertWb: Boolean = false,
    val smooth: Int = 0,
    val blemish: Boolean = false,
    /** Xóa viền tím 0..100. */
    val defringe: Int = 0,
    /** Cắt / xoay khi lưu (null = giữ nguyên khung). */
    val crop: CropSpec? = null,
    /** Chuẩn hóa sáng, màu da tự động, match ảnh mẫu. */
    val auto: AutoParams = AutoParams(),
    /** Công cụ kiểu Capture One: màu, tông, chi tiết, ống kính, layer. */
    val develop: DevelopParams = DevelopParams(),
    /** Giảm nhiễu AI, xóa vật thể, xóa phông. */
    val ai: AiOps = AiOps(),
    /** Giải mã RAW. */
    val raw: RawParams = RawParams()
) {
    val skin get() = smooth > 0 || blemish
}

/** Xử lý toàn bộ ảnh ở độ phân giải lưu và ghi vào Pictures/LookExif. */
object Processor {

    class Saved(val uri: Uri, val name: String)

    /**
     * @param delta0 độ lệch làm da đã tính sẵn (từ màn chỉnh); null thì tự tính khi cần
     * @param grade0 bảng chỉnh tự động đã tính sẵn; null thì tự tính khi cần (chỉnh hàng loạt: mỗi ảnh tính riêng)
     */
    fun processAndSave(c: Context, uri: Uri, o: EditOptions, delta0: SkinRetouch.Delta? = null, grade0: AutoGrade? = null,
                       guide0: DevelopGuide? = null, subject0: AiMask? = null, depth0: AiMask? = null,
                       post0: PostAi.Ctx? = null): Saved {
        val head = Ui.readHead(c, uri, 512 * 1024)
        val orient = PhotoInfoBuilder.build("", head).orientation
        val src = if (o.invert && !SourceCheck.check(head).builtColor) PhotoInfoBuilder.sourcePreset(head)?.takeIf { it.look != "BW" && it.look != "SE" } else null

        var delta = delta0
        if (delta == null && o.skin) {
            val prev = Ui.decodeMax(c, uri, 1800, orient, o.raw) ?: throw IllegalStateException("không mở được ảnh")
            val faces = FaceFinder.detect(prev)
            val px = IntArray(prev.width * prev.height)
            prev.getPixels(px, 0, prev.width, 0, 0, prev.width, prev.height)
            delta = SkinRetouch.compute(px, prev.width, prev.height, faces, o.smooth / 100f, o.blemish)
            prev.recycle()
        }

        val grade = grade0 ?: if (o.auto.on) previewGrade(c, uri, o.copy(auto = o.auto.copy(hints = SonyHints.read(head, orient))), orient, src, delta) else null

        val maxW = if (AppSettings.fullRes(c)) 12000 else 4000
        val full = Ui.decodeMax(c, uri, maxW, orient, o.raw) ?: throw IllegalStateException("không giải mã được ảnh")
        val work = if (full.isMutable) full else full.copy(Bitmap.Config.ARGB_8888, true)
        val w = work.width; val h = work.height
        // lượt 0: AI đầu chuỗi (giảm nhiễu, xóa vật thể) ở độ phân giải đầy đủ
        if (o.ai.preOn) {
            val px = IntArray(w * h); work.getPixels(px, 0, w, 0, 0, w, h)
            val out = AiTools.applyPre(c, px, w, h, o.ai)
            work.setPixels(out, 0, w, 0, 0, w, h)
        }
        val rows = 256
        val buf = IntArray(w * rows)
        val engine = o.preset?.let { ColorEngine(it, o.ev, o.strength) }
        val inverter = src?.let { LookInverter(it, o.invertStrength, !o.invertWb) }
        // lượt 1: xóa viền tím ở độ phân giải đầy đủ (cần đọc thêm vài dòng đệm trên/dưới)
        if (o.defringe > 0) {
            val r = Defringe.radiusFor(w)
            val margin = r + 1
            val band = IntArray(w * (rows + 2 * margin))
            var yy = 0
            while (yy < h) {
                val hh = minOf(rows, h - yy)
                val t = minOf(margin, yy); val b = minOf(margin, h - (yy + hh))
                work.getPixels(band, 0, w, 0, yy - t, w, t + hh + b)
                Defringe.process(band, w, t, hh, b, r, o.defringe / 100f, true)
                work.setPixels(band, t * w, w, 0, yy, w, hh)
                yy += hh
            }
        }
        // lượt 2: làm da, gỡ màu cũ, áp màu mới
        var y = 0
        while (y < h) {
            val hh = minOf(rows, h - y)
            work.getPixels(buf, 0, w, 0, y, w, hh)
            if (delta != null) SkinRetouch.apply(delta, buf, w, h, y, hh)
            inverter?.process(buf, 0, w * hh)
            engine?.process(buf, 0, w * hh)
            grade?.apply(buf, w, h, y, hh)
            work.setPixels(buf, 0, w, 0, y, w, hh)
            y += hh
        }
        // lượt 2b: công cụ Develop (màu, tông, chi tiết, layer) theo dải có dòng đệm
        val dv = o.develop
        if (dv.lutOn || dv.localOn || dv.detailOn || dv.layersOn) {
            val guide = guide0 ?: if (dv.localOn || dv.layersOn) guideFromWork(c, work, dv) else null
            val engine2 = DevelopEngine(dv, guide)
            val margin = engine2.margin(w)
            val band = IntArray(w * (rows + 2 * margin))
            // dòng đệm phía trên phải là ảnh chưa xử lý: giữ lại đuôi chưa xử lý của dải trước
            val tail = IntArray(w * margin)
            var tailRows = 0
            var yy = 0
            while (yy < h) {
                val hh = minOf(rows, h - yy)
                val t = minOf(margin, yy, tailRows); val b = minOf(margin, h - (yy + hh))
                if (t > 0) System.arraycopy(tail, (tailRows - t) * w, band, 0, t * w)
                work.getPixels(band, t * w, w, 0, yy, w, hh + b)
                val keep = minOf(margin, hh)
                System.arraycopy(band, (t + hh - keep) * w, tail, 0, keep * w)
                tailRows = keep
                engine2.process(band, w, h, t, hh, b, yy)
                work.setPixels(band, t * w, w, 0, yy, w, hh)
                yy += hh
            }
        }
        // Relight, mặt & dáng, thay bầu trời (sau màu)
        if (o.ai.postOn) try {
            val px = IntArray(w * h); work.getPixels(px, 0, w, 0, 0, w, h)
            val ctx = post0 ?: run {
                val prev = Ui.decodeMax(c, uri, 1600, orient, o.raw)
                val faces = if (prev != null && o.ai.faceOn) try { FaceFinder.detect(prev) } catch (t: Throwable) { emptyList() } else emptyList()
                val smap = if (prev != null) try { SkinMap.build(c, prev, faces) } catch (t: Throwable) { null } else null
                val person = smap?.person?.let { p -> AiMask(smap.w, smap.h, p) }
                val d = if ((o.ai.relight > 0 || o.ai.relightBg > 0) && AiModel.DEPTH.ready(c) && prev != null) try {
                    val pp = IntArray(prev.width * prev.height); prev.getPixels(pp, 0, prev.width, 0, 0, prev.width, prev.height)
                    AiTools.depth(c, pp, prev.width, prev.height)
                } catch (t: Throwable) { null } else null
                val pose = if (prev != null && o.ai.poseOn) try { PoseFinder.detect(c, prev) } catch (t: Throwable) { emptyList() } else emptyList()
                val sky = if (PostAi.isPhotoSky(o.ai.sky)) try { PostAi.loadSky(c, o.ai.sky) } catch (t: Throwable) { null } else null
                val pw = prev?.width ?: 1; val ph = prev?.height ?: 1
                prev?.recycle()
                PostAi.Ctx(d, subject0, person, PostAi.normFaces(faces, pw, ph), pose, sky,
                    smap?.hair?.let { AiMask(smap.w, smap.h, it) }, smap?.let { AiMask(it.w, it.h, it.m) })
            }
            PostAi.apply(px, w, h, o.ai, ctx)
            work.setPixels(px, 0, w, 0, 0, w, h)
        } catch (t: Throwable) { }
        // xóa phông (sau màu, trước nắn ống kính)
        if (o.ai.bokeh > 0 && AiModel.DEPTH.ready(c)) try {
            val px = IntArray(w * h); work.getPixels(px, 0, w, 0, 0, w, h)
            val d = depth0 ?: run {
                val s = 640f / maxOf(w, h)
                val sw = maxOf(14, (w * s).toInt()); val sh = maxOf(14, (h * s).toInt())
                val small = IntArray(sw * sh) { i -> Lens.bilinear(px, w, h, (i % sw + 0.5f) / s - 0.5f, (i / sw + 0.5f) / s - 0.5f) }
                AiTools.depth(c, small, sw, sh)
            }
            AiTools.bokeh(px, w, h, d, AiTools.focusDepth(d, o.ai, subject0), o.ai.bokeh / 100f, subject0)
            work.setPixels(px, 0, w, 0, 0, w, h)
        } catch (t: Throwable) { }
        var geo = work
        if (dv.lensOn) {
            geo = Lens.apply(work, dv)
            if (geo !== work) work.recycle()
        }
        // lượt 3: cắt / xoay
        var outBmp = geo
        if (o.crop != null && !o.crop.isIdentity) {
            outBmp = Crop.apply(geo, o.crop)
            if (outBmp !== geo) geo.recycle()
        }
        if (dv.totalVignette != 0) outBmp = Lens.vignette(outBmp, dv.totalVignette)
        val ow = outBmp.width; val oh = outBmp.height
        val bos = ByteArrayOutputStream()
        outBmp.compress(Bitmap.CompressFormat.JPEG, AppSettings.quality(c), bos)
        outBmp.recycle()
        var jpg = bos.toByteArray()
        ExifParser.exifSegmentForEdit(head)?.let { seg ->
            // ghi lại thông số mới để app (và phần mềm đọc EXIF Sony) thấy đúng màu, độ mịn da, kích thước
            val newLook = when {
                o.preset != null && o.preset.lutFile != null && o.strength >= 0.5f ->
                    Preset("", "", "ST", 0, 0, 0, 0, 0, 0.0, 0.0, 0.0, "")  // LUT: không gỡ lại màu này lần sau
                o.preset != null && o.strength >= 0.5f -> o.preset
                src != null -> Preset("", "", "ST", 0, 0, 0, 0, 0, 0.0, 0.0, 0.0, "")
                else -> null
            }
            val oldSkin = ExifParser.softSkin(head) ?: 0
            val skin = if (delta != null && o.smooth > 0) maxOf(oldSkin, SoftSkin.levelOf(o.smooth)) else null
            // màu dựng sẵn / LUT: đánh dấu để lần chỉnh sau không gỡ nhầm và cảnh báo màu chồng màu
            val built = (o.preset != null && o.preset.lutFile != null && o.strength >= 0.5f) ||
                (src == null && SourceCheck.check(head).builtColor)
            ExifParser.rewrite(seg, ExifParser.Rewrite(newLook, skin, ow, oh,
                (if (built) SourceCheck.BUILT_MARK else "Sony look ") + appVersion(c)))
            jpg = ExifParser.insertExif(jpg, seg)
        }

        val baseName = Ui.displayName(c, uri).substringBeforeLast('.')
        val tag = listOfNotNull(if (src != null) "doi" else null, o.preset?.slot?.ifBlank { null },
            if (delta != null) "da" else null, if (grade != null && !grade.isIdentity) "auto" else null,
            if (o.defringe > 0) "vien" else null, if (dv.on) "c1" else null, if (o.ai.on) "ai" else null,
            if (o.crop != null && !o.crop.isIdentity) "cat" else null).joinToString("-").ifBlank { "chinh" }
        val outName = "${baseName}_LX-$tag.jpg"
        return Saved(saveJpeg(c, jpg, outName, "LookExif"), outName)
    }

    /**
     * Tính bảng chỉnh tự động trên ảnh xem trước ~1800px đã qua đúng các bước trước đó,
     * để mỗi ảnh (kể cả khi chỉnh hàng loạt) được cân sáng và chỉnh da theo chính nó.
     */
    fun previewGrade(c: Context, uri: Uri, o: EditOptions, orient: Int, src: Preset?, delta: SkinRetouch.Delta?): AutoGrade {
        val pv = preview(c, uri, o, orient, src, delta)
        return AutoGrade.compute(pv.px, pv.w, pv.h, pv.map, o.auto, pv.faces)
    }

    class Preview(val px: IntArray, val w: Int, val h: Int, val map: SkinMap?, val faces: List<FaceRegion>)

    /** Ảnh xem trước ~1800px đã qua các bước trước bước tự động (dùng để đo và tính bảng tự động). */
    fun preview(c: Context, uri: Uri, o: EditOptions, orient: Int, src: Preset?, delta: SkinRetouch.Delta?): Preview {
        val prev = Ui.decodeMax(c, uri, 1800, orient, o.raw) ?: throw IllegalStateException("không mở được ảnh")
        val faces = try { FaceFinder.detect(prev) } catch (t: Throwable) { emptyList() }
        val map = SkinMap.build(c, prev, faces)
        val w = prev.width; val h = prev.height
        val px = IntArray(w * h)
        prev.getPixels(px, 0, w, 0, 0, w, h)
        prev.recycle()
        if (o.defringe > 0) Defringe.process(px, w, 0, h, 0, Defringe.radiusFor(w), o.defringe / 100f, true)
        val d = delta ?: if (o.skin) SkinRetouch.compute(px.copyOf(), w, h, faces, o.smooth / 100f, o.blemish) else null
        if (d != null) SkinRetouch.apply(d, px, w, h, 0, h)
        src?.let { LookInverter(it, o.invertStrength, !o.invertWb).process(px) }
        o.preset?.let { ColorEngine(it, o.ev, o.strength).process(px) }
        return Preview(px, w, h, map.takeIf { faces.isNotEmpty() || it.usedPerson }, faces)
    }

    /** Bản đồ hướng dẫn cho Develop khi không có sẵn (chỉnh hàng loạt): thu nhỏ ảnh đã qua các bước trước. */
    private fun guideFromWork(c: Context, work: Bitmap, dv: DevelopParams): DevelopGuide {
        val s = 640f / maxOf(work.width, work.height)
        val small = Bitmap.createScaledBitmap(work, maxOf(1, (work.width * s).toInt()), maxOf(1, (work.height * s).toInt()), true)
        val needAi = dv.layers.any { it.on && it.mask.kind in setOf("skin", "person", "hair", "clothes", "background", "sky") }
        val map = if (needAi) {
            val f = try { FaceFinder.detect(small) } catch (t: Throwable) { emptyList() }
            try { SkinMap.build(c, small, f) } catch (t: Throwable) { null }
        } else null
        val px = IntArray(small.width * small.height)
        small.getPixels(px, 0, small.width, 0, 0, small.width, small.height)
        val g = DevelopGuide.of(px, small.width, small.height, map)
        small.recycle()
        return g
    }

    /** 2. Đo một ảnh trong lô (sau các bước chỉnh màu) để tính mục tiêu chung của cả bộ. */
    fun measureForSet(c: Context, uri: Uri, o: EditOptions): ColorStats {
        val head = Ui.readHead(c, uri, 512 * 1024)
        val orient = PhotoInfoBuilder.build("", head).orientation
        val src = if (o.invert && !SourceCheck.check(head).builtColor) PhotoInfoBuilder.sourcePreset(head)?.takeIf { it.look != "BW" && it.look != "SE" } else null
        val pv = preview(c, uri, o, orient, src, null)
        val main = AutoGrade.mainFace(pv.faces, pv.w, pv.h, SonyHints.read(head, orient))
        return ColorStats.measure(pv.px, pv.w, pv.h, pv.map, main = main)
    }

    fun appVersion(c: Context): String =
        try { c.packageManager.getPackageInfo(c.packageName, 0).versionName ?: "" } catch (e: Exception) { "" }

    /** Ghi JPEG vào Pictures/[dir] qua MediaStore. */
    fun saveJpeg(c: Context, jpg: ByteArray, name: String, dir: String): Uri {
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/" + dir)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }
        }
        val out = c.contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: throw IllegalStateException("không tạo được file")
        c.contentResolver.openOutputStream(out)?.use { it.write(jpg) }
            ?: throw IllegalStateException("không ghi được file")
        if (Build.VERSION.SDK_INT >= 29) {
            values.clear()
            values.put(MediaStore.Images.Media.IS_PENDING, 0)
            c.contentResolver.update(out, values, null, null)
        }
        return out
    }
}

/** Chia sẻ nhanh: chọn kích thước cho Zalo / Facebook, thêm chữ ký nếu bật. */
object Share {

    fun prompt(a: Activity, uri: Uri, name: String) {
        val options = arrayOf("Zalo (2560px)", "Facebook (2048px)", "Ảnh đầy đủ", "Không chia sẻ")
        AlertDialog.Builder(a, android.R.style.Theme_Material_Dialog_Alert)
            .setTitle("Chia sẻ ảnh")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> share(a, uri, name, 2560)
                    1 -> share(a, uri, name, 2048)
                    2 -> share(a, uri, name, 0)
                }
            }
            .show()
    }

    /** @param size cạnh dài tối đa; 0 = giữ nguyên */
    fun share(a: Activity, uri: Uri, name: String, size: Int) {
        val wm = AppSettings.watermark(a) && AppSettings.watermarkText(a).isNotBlank()
        if (size == 0 && !wm) { send(a, uri); return }
        Ui.toast(a, "Đang chuẩn bị ảnh...")
        Thread {
            try {
                val head = Ui.readHead(a, uri, 512 * 1024)
                val orient = PhotoInfoBuilder.build("", head).orientation
                var b = Ui.decodeMax(a, uri, if (size == 0) 12000 else size * 2, orient)
                    ?: throw IllegalStateException("không mở được ảnh")
                if (size > 0 && maxOf(b.width, b.height) > size) {
                    val s = size.toFloat() / maxOf(b.width, b.height)
                    b = Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true)
                }
                if (!b.isMutable) b = b.copy(Bitmap.Config.ARGB_8888, true)
                if (wm) drawSignature(b, AppSettings.watermarkText(a))
                val bos = ByteArrayOutputStream()
                b.compress(Bitmap.CompressFormat.JPEG, 92, bos)
                val out = Processor.saveJpeg(a, bos.toByteArray(),
                    name.substringBeforeLast('.') + "_share.jpg", "LookExif/Chia se")
                a.runOnUiThread { send(a, out) }
            } catch (t: Throwable) {
                a.runOnUiThread { Ui.toast(a, "Lỗi chia sẻ: ${t.message}") }
            }
        }.start()
    }

    private fun send(a: Activity, uri: Uri) {
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "image/jpeg"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        a.startActivity(Intent.createChooser(i, "Chia sẻ qua"))
    }

    /** Chữ ký nhỏ góc dưới bên phải. */
    fun drawSignature(b: Bitmap, text: String) {
        val cv = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            alpha = 210
            textSize = maxOf(b.width, b.height) * 0.022f
            typeface = Typeface.create(Typeface.SERIF, Typeface.ITALIC)
            setShadowLayer(textSize * 0.15f, 0f, textSize * 0.05f, Color.argb(140, 0, 0, 0))
            textAlign = Paint.Align.RIGHT
        }
        val m = maxOf(b.width, b.height) * 0.025f
        cv.drawText(text, b.width - m, b.height - m, p)
    }
}
