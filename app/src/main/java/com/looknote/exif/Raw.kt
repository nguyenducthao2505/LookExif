package com.looknote.exif

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import java.io.File
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** Thông số giải mã RAW. */
data class RawParams(
    /** Phơi sáng thêm khi đổi RAW → ảnh (EV). */
    val ev: Float = 0.5f,
    /** Cứu vùng sáng 0..100: vai mềm nén vùng cháy. */
    val recovery: Int = 50,
    /** Chế độ vùng cháy của LibRaw: 0 cắt, 2 trộn, 5 dựng lại. */
    val hlMode: Int = 2
)

object RawNative {
    val ok: Boolean = try { System.loadLibrary("rawjni"); true } catch (t: Throwable) { false }

    @JvmStatic external fun decode(path: String, half: Int, maxW: Int, ev: Float, hlMode: Int, recovery: Float, meta: FloatArray?): IntArray?
    @JvmStatic external fun info(path: String): String?
    @JvmStatic external fun thumb(path: String): ByteArray?
}

object RawDecoder {
    private val EXT = setOf("arw", "srf", "sr2", "dng", "nef", "nrw", "cr2", "cr3", "raf", "orf", "rw2", "pef", "srw", "3fr", "iiq", "x3f")

    fun isRaw(c: Context, u: Uri): Boolean {
        val name = try { Ui.displayName(c, u) } catch (t: Throwable) { "" }
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in EXT) return true
        val type = try { c.contentResolver.getType(u) } catch (t: Throwable) { null } ?: return false
        return type.startsWith("image/x-") && !type.contains("icon") || type == "image/dng"
    }

    /** Chép RAW ra bộ nhớ tạm (LibRaw cần đường dẫn tệp). */
    fun localFile(c: Context, u: Uri): File {
        val dir = File(c.cacheDir, "raw").apply { mkdirs() }
        val name = Ui.displayName(c, u).replace(Regex("[^A-Za-z0-9.-]"), "-")
        val size = Ui.fileSize(c, u)
        val f = File(dir, "${u.toString().hashCode()}-$size-$name")
        if (f.exists() && f.length() > 0) return f
        // giữ tối đa 4 tệp RAW tạm
        dir.listFiles()?.sortedBy { it.lastModified() }?.dropLast(3)?.forEach { it.delete() }
        c.contentResolver.openInputStream(u)?.use { inp -> f.outputStream().use { inp.copyTo(it, 1 shl 20) } }
        return f
    }

    class Info(val make: String, val model: String, val lens: String, val focal: Float, val aperture: Float, val iso: Float)

    fun info(c: Context, u: Uri): Info? {
        if (!RawNative.ok) return null
        val s = RawNative.info(localFile(c, u).path) ?: return null
        val p = s.split('|')
        return Info(p.getOrElse(0) { "" }, p.getOrElse(1) { "" }, p.getOrElse(2) { "" },
            p.getOrNull(3)?.toFloatOrNull() ?: 0f, p.getOrNull(4)?.toFloatOrNull() ?: 0f, p.getOrNull(5)?.toFloatOrNull() ?: 0f)
    }

    /** Giải mã RAW thành ảnh ARGB (chưa xoay), cạnh dài không quá [maxW]. */
    fun decode(c: Context, u: Uri, maxW: Int, rp: RawParams): Bitmap? {
        if (!RawNative.ok) return null
        val f = localFile(c, u)
        val meta = FloatArray(8)
        // ảnh xem trước nhỏ: giải mã nửa kích thước cho nhanh
        val half = if (maxW in 1..3000) 1 else 0
        val px = RawNative.decode(f.path, half, maxW, rp.ev, rp.hlMode, rp.recovery / 100f, meta) ?: return null
        val w = meta[0].toInt(); val h = meta[1].toInt()
        if (w <= 0 || h <= 0 || px.size < w * h) return null
        var bmp = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888).copy(Bitmap.Config.ARGB_8888, true)
        // xoay theo hướng chụp LibRaw đọc được (3 = 180°, 5 = 90° ngược chiều kim đồng hồ, 6 = 90° thuận)
        val deg = when (meta[5].toInt()) { 3 -> 180f; 5 -> 270f; 6 -> 90f; else -> 0f }
        if (deg != 0f) {
            val m = android.graphics.Matrix().apply { postRotate(deg) }
            val r = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (r !== bmp) bmp.recycle()
            bmp = if (r.isMutable) r else r.copy(Bitmap.Config.ARGB_8888, true)
        }
        return bmp
    }
}

