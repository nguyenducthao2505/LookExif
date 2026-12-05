package com.looknote.exif

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker

/**
 * Nhận dáng người (MediaPipe Pose Landmarker, 33 điểm khớp, Apache-2.0; mô hình đóng gói lúc build).
 * Mỗi người trả về mảng 33 x 3: x, y (0..1 theo ảnh) và độ tin cậy hiển thị.
 */
object PoseFinder {
    const val MODEL = "pose_landmarker_full.task"
    const val L_SHOULDER = 11; const val R_SHOULDER = 12; const val L_ELBOW = 13; const val R_ELBOW = 14
    const val L_WRIST = 15; const val R_WRIST = 16; const val L_HIP = 23; const val R_HIP = 24
    const val L_KNEE = 25; const val R_KNEE = 26; const val L_ANKLE = 27; const val R_ANKLE = 28

    private var lm: PoseLandmarker? = null
    private var failed = false

    @Synchronized
    fun detect(c: Context, b: Bitmap): List<FloatArray> {
        if (failed) return emptyList()
        return try {
            val p = lm ?: PoseLandmarker.createFromOptions(c, PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(BaseOptions.builder().setModelAssetPath(MODEL).build())
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(4)
                .setMinPoseDetectionConfidence(0.4f)
                .build()).also { lm = it }
            val src = if (b.config == Bitmap.Config.ARGB_8888) b else b.copy(Bitmap.Config.ARGB_8888, false)
            val res = p.detect(BitmapImageBuilder(src).build())
            res.landmarks().map { pts ->
                val a = FloatArray(33 * 3)
                for (k in 0 until minOf(33, pts.size)) {
                    val q = pts[k]
                    a[k * 3] = q.x(); a[k * 3 + 1] = q.y()
                    a[k * 3 + 2] = try { q.visibility().orElse(1f) } catch (t: Throwable) { 1f }
                }
                a
            }
        } catch (t: Throwable) {
            failed = true
            emptyList()
        }
    }
}
