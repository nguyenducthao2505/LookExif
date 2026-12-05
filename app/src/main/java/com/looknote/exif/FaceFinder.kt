package com.looknote.exif

import android.graphics.Bitmap
import android.graphics.PointF
import android.graphics.Rect
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceContour
import com.google.mlkit.vision.face.FaceLandmark
import kotlin.math.abs

/** Kết quả nhận diện: vùng mặt cho làm da, số người nhắm mắt, khung mặt lớn nhất. */
class FaceScan(val regions: List<FaceRegion>, val eyesClosed: Int, val largest: Rect?)

/** Nhận diện khuôn mặt bằng ML Kit (chạy offline) và dựng vùng loại trừ mắt, mày, môi, mũi. */
object FaceFinder {

    fun detect(b: Bitmap): List<FaceRegion> = analyze(b).regions

    /** @param fast chế độ nhanh (dùng khi quét hàng loạt) */
    fun analyze(b: Bitmap, fast: Boolean = false): FaceScan {
        val opts = FaceDetectorOptions.Builder()
            .setPerformanceMode(if (fast) FaceDetectorOptions.PERFORMANCE_MODE_FAST else FaceDetectorOptions.PERFORMANCE_MODE_ACCURATE)
            .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
            .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
            .setContourMode(if (fast) FaceDetectorOptions.CONTOUR_MODE_NONE else FaceDetectorOptions.CONTOUR_MODE_ALL)
            .setMinFaceSize(0.05f)
            .build()
        val det = FaceDetection.getClient(opts)
        return try {
            val faces = Tasks.await(det.process(InputImage.fromBitmap(b, 0)))
            var closed = 0
            for (f in faces) {
                val l = f.leftEyeOpenProbability; val r = f.rightEyeOpenProbability
                // chỉ tính khi mặt đủ lớn để đánh giá mắt
                if (l != null && r != null && f.boundingBox.width() > b.width * 0.06f && l < 0.3f && r < 0.3f) closed++
            }
            FaceScan(faces.map { toRegion(it) }, closed, faces.maxByOrNull { it.boundingBox.width() }?.boundingBox)
        } catch (e: Exception) {
            FaceScan(emptyList(), 0, null)
        } finally {
            det.close()
        }
    }

    private fun toRegion(f: Face): FaceRegion {
        val box = f.boundingBox
        val l = box.left.toFloat(); val t = box.top.toFloat()
        val w = box.width().toFloat(); val h = box.height().toFloat()
        val cx = l + w / 2f
        fun lm(type: Int): PointF? = f.getLandmark(type)?.position

        val eyeL = lm(FaceLandmark.LEFT_EYE) ?: PointF(l + w * 0.32f, t + h * 0.42f)
        val eyeR = lm(FaceLandmark.RIGHT_EYE) ?: PointF(l + w * 0.68f, t + h * 0.42f)
        val nose = lm(FaceLandmark.NOSE_BASE) ?: PointF(cx, t + h * 0.64f)
        val mL = lm(FaceLandmark.MOUTH_LEFT)
        val mR = lm(FaceLandmark.MOUTH_RIGHT)
        val mB = lm(FaceLandmark.MOUTH_BOTTOM)

        val ex = ArrayList<Ellipse>()
        val eyes = listOf(eyeL, eyeR).map { Ellipse(it.x, it.y, w * 0.11f, w * 0.06f) }
        var mouth: Ellipse? = null
        for (e in listOf(eyeL, eyeR)) {
            ex += Ellipse(e.x, e.y, w * 0.15f, w * 0.09f)                // mắt
            ex += Ellipse(e.x, e.y - w * 0.13f, w * 0.17f, w * 0.06f)    // lông mày
        }
        if (mL != null && mR != null) {
            val mcx = (mL.x + mR.x) / 2f
            val mcy = if (mB != null) (mL.y + mR.y) / 2f * 0.6f + mB.y * 0.4f else (mL.y + mR.y) / 2f
            ex += Ellipse(mcx, mcy, abs(mR.x - mL.x) / 2f * 1.3f + 2f, w * 0.12f)
            mouth = Ellipse(mcx, mcy, abs(mR.x - mL.x) / 2f * 1.05f + 2f, w * 0.07f)
        } else {
            ex += Ellipse(cx, t + h * 0.8f, w * 0.22f, w * 0.12f)
        }
        ex += Ellipse(nose.x, nose.y, w * 0.12f, w * 0.06f)              // chân mũi
        // viền trong môi: mép dưới môi trên + mép trên môi dưới (đi ngược) = vùng hở miệng (răng)
        val poly = try {
            val up = f.getContour(FaceContour.UPPER_LIP_BOTTOM)?.points
            val lo = f.getContour(FaceContour.LOWER_LIP_TOP)?.points
            if (up != null && lo != null && up.size >= 3 && lo.size >= 3) {
                val pts = up + lo.reversed()
                FloatArray(pts.size * 2) { k -> if (k % 2 == 0) pts[k / 2].x else pts[k / 2].y }
            } else null
        } catch (t: Throwable) { null }
        fun pts(type: Int): List<PointF>? = try { f.getContour(type)?.points?.takeIf { it.size >= 3 } } catch (t: Throwable) { null }
        fun join(a: List<PointF>?, b: List<PointF>?): FloatArray? {
            if (a == null || b == null) return null
            val p = a + b.reversed()
            return FloatArray(p.size * 2) { k -> if (k % 2 == 0) p[k / 2].x else p[k / 2].y }
        }
        fun ring(a: List<PointF>?): FloatArray? = a?.let { p -> FloatArray(p.size * 2) { k -> if (k % 2 == 0) p[k / 2].x else p[k / 2].y } }
        val lips = join(pts(FaceContour.UPPER_LIP_TOP), pts(FaceContour.LOWER_LIP_BOTTOM))
        val brows = listOfNotNull(join(pts(FaceContour.LEFT_EYEBROW_TOP), pts(FaceContour.LEFT_EYEBROW_BOTTOM)),
            join(pts(FaceContour.RIGHT_EYEBROW_TOP), pts(FaceContour.RIGHT_EYEBROW_BOTTOM)))
        val eyePolys = listOfNotNull(ring(pts(FaceContour.LEFT_EYE)), ring(pts(FaceContour.RIGHT_EYE)))
        val cheeks = try {
            val a = f.getContour(FaceContour.LEFT_CHEEK)?.points?.firstOrNull()
            val b = f.getContour(FaceContour.RIGHT_CHEEK)?.points?.firstOrNull()
            if (a != null && b != null) floatArrayOf(a.x, a.y, b.x, b.y) else null
        } catch (t: Throwable) { null }
        // mắt theo viền mắt (chính xác hơn điểm mốc) nếu có
        val eyes2 = if (eyePolys.size == 2) eyePolys.map { p ->
            var x0 = Float.MAX_VALUE; var x1 = -Float.MAX_VALUE; var y0 = Float.MAX_VALUE; var y1 = -Float.MAX_VALUE
            for (k in p.indices step 2) { x0 = minOf(x0, p[k]); x1 = maxOf(x1, p[k]); y0 = minOf(y0, p[k + 1]); y1 = maxOf(y1, p[k + 1]) }
            Ellipse((x0 + x1) / 2f, (y0 + y1) / 2f, (x1 - x0) / 2f * 1.05f, maxOf((y1 - y0) / 2f * 1.2f, w * 0.03f))
        } else eyes
        return FaceRegion(l, t, l + w, t + h, ex, eyes2, mouth, poly, lips, brows, eyePolys, cheeks)
    }

    /** Độ nét vùng mặt lớn nhất (hoặc giữa ảnh nếu không có mặt). */
    fun sharpness(b: Bitmap, face: Rect?): Double {
        val w = b.width; val h = b.height
        val px = IntArray(w * h)
        b.getPixels(px, 0, w, 0, 0, w, h)
        return if (face != null) {
            Analysis.sharpness(px, w, h, face.left.coerceIn(0, w - 1), face.top.coerceIn(0, h - 1),
                face.right.coerceIn(1, w), face.bottom.coerceIn(1, h))
        } else {
            Analysis.sharpness(px, w, h, w / 4, h / 4, w * 3 / 4, h * 3 / 4)
        }
    }
}
