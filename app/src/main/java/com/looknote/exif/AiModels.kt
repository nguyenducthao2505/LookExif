package com.looknote.exif

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import java.nio.LongBuffer

/**
 * Mô hình AI mã nguồn mở, tải về khi dùng lần đầu (giống Fotoreto), chạy offline bằng ONNX Runtime.
 * Mỗi mô hình giữ giấy phép gốc của tác giả.
 */
enum class AiModel(val title: String, val files: List<Pair<String, String>>, val sizeMb: Int, val license: String, val main: String) {
    DENOISE("Giảm nhiễu AI (SCUNet)", listOf(
        "scunet_color_real_psnr.onnx" to "https://huggingface.co/Heliosoph/scunet-onnx/resolve/main/scunet_color_real_psnr.onnx",
        "scunet_color_real_psnr.onnx.data" to "https://huggingface.co/Heliosoph/scunet-onnx/resolve/main/scunet_color_real_psnr.onnx.data"),
        77, "Apache-2.0 (Kai Zhang et al.)", "scunet_color_real_psnr.onnx"),
    INPAINT("Xóa vật thể (MI-GAN)", listOf(
        "migan_pipeline_v2.onnx" to "https://huggingface.co/andraniksargsyan/migan/resolve/main/migan_pipeline_v2.onnx"),
        28, "MIT (Picsart AI Research)", "migan_pipeline_v2.onnx"),
    MATTE("Tách chủ thể, tóc chi tiết (BiRefNet lite)", listOf(
        "birefnet_lite.onnx" to "https://huggingface.co/onnx-community/BiRefNet_lite-ONNX/resolve/main/onnx/model.onnx"),
        224, "MIT (Peng Zheng et al.)", "birefnet_lite.onnx"),
    SAM("Chạm chọn vật thể (SAM 2.1 tiny)", listOf(
        "sam2.1-tiny-encoder.ort" to "https://huggingface.co/Cr7z676/sam2.1-hiera-tiny-onnx/resolve/main/sam2.1-tiny-encoder.ort",
        "sam2.1-tiny-decoder.onnx" to "https://huggingface.co/Cr7z676/sam2.1-hiera-tiny-onnx/resolve/main/sam2.1-tiny-decoder.onnx"),
        151, "Apache-2.0 (Meta)", "sam2.1-tiny-encoder.ort"),
    DEPTH("Độ sâu để xóa phông (Depth Anything V2 small)", listOf(
        "depth_anything_v2_small_int8.onnx" to "https://huggingface.co/onnx-community/depth-anything-v2-small/resolve/main/onnx/model_quantized.onnx"),
        27, "Apache-2.0 (Depth Anything)", "depth_anything_v2_small_int8.onnx"),
    LAMA("Xóa vật thể vùng lớn (LaMa)", listOf(
        "lama_fp32.onnx" to "https://huggingface.co/Carve/LaMa-ONNX/resolve/main/lama_fp32.onnx"),
        208, "Apache-2.0 (Samsung AI Center)", "lama_fp32.onnx");

    fun dir(c: Context) = File(c.filesDir, "models/$name").apply { mkdirs() }
    fun file(c: Context, n: String = main) = File(dir(c), n)
    fun ready(c: Context) = files.all { File(dir(c), it.first).let { f -> f.exists() && f.length() > 1000 } }
}

object ModelStore {
    /** Tải các tệp của mô hình; [progress] nhận (đã tải MB, tổng MB). Ném lỗi nếu thất bại. */
    fun download(c: Context, m: AiModel, progress: (Int, Int) -> Unit) {
        var done = 0L
        for ((name, url) in m.files) {
            val dst = File(m.dir(c), name)
            if (dst.exists() && dst.length() > 1000) { done += dst.length(); continue }
            val tmp = File(m.dir(c), "$name.part")
            var u = URL(url)
            var conn: HttpURLConnection
            var hops = 0
            while (true) {
                conn = (u.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 60000; instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "SonyLook-Android")
                }
                val code = conn.responseCode
                if (code in 300..399 && hops < 8) {
                    val loc = conn.getHeaderField("Location") ?: break
                    u = URL(u, loc); conn.disconnect(); hops++; continue
                }
                if (code !in 200..299) throw IllegalStateException("Tải $name lỗi HTTP $code")
                break
            }
            val total = conn.contentLengthLong
            conn.inputStream.use { inp ->
                tmp.outputStream().use { out ->
                    val buf = ByteArray(1 shl 16)
                    var last = 0L
                    while (true) {
                        val n = inp.read(buf); if (n < 0) break
                        out.write(buf, 0, n); done += n
                        if (done - last > (2 shl 20)) { last = done; progress((done shr 20).toInt(), m.sizeMb) }
                    }
                }
            }
            if (total > 0 && tmp.length() != total) { tmp.delete(); throw IllegalStateException("Tải $name chưa đủ, thử lại") }
            tmp.renameTo(dst)
        }
        progress(m.sizeMb, m.sizeMb)
    }

    fun delete(c: Context, m: AiModel) { m.dir(c).deleteRecursively() }
}

/** Phiên ONNX Runtime dùng chung (giữ trong bộ nhớ đến khi máy cần giải phóng). */
object Ort {
    val env: OrtEnvironment by lazy { OrtEnvironment.getEnvironment() }
    private val sessions = HashMap<String, OrtSession>()

    @Synchronized
    fun session(path: File): OrtSession = sessions.getOrPut(path.path) {
        val o = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 6))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            try { addXnnpack(mapOf("intra_op_num_threads" to "4")) } catch (t: Throwable) { }
        }
        env.createSession(path.path, o)
    }

    @Synchronized
    fun release() { sessions.values.forEach { try { it.close() } catch (t: Throwable) { } }; sessions.clear() }

    /** Kiểu dữ liệu khai báo của đầu vào [name]. */
    fun typeOf(s: OrtSession, name: String): OnnxJavaType =
        (s.inputInfo[name]?.info as? TensorInfo)?.type ?: OnnxJavaType.FLOAT

    /** Tạo tensor số thực theo đúng kiểu khai báo (float / double / int64 / int32 / uint8). */
    fun tensor(s: OrtSession, name: String, data: FloatArray, shape: LongArray): OnnxTensor = when (typeOf(s, name)) {
        OnnxJavaType.INT64 -> OnnxTensor.createTensor(env, LongBuffer.wrap(LongArray(data.size) { data[it].toLong() }), shape)
        OnnxJavaType.INT32 -> OnnxTensor.createTensor(env, IntBuffer.wrap(IntArray(data.size) { data[it].toInt() }), shape)
        OnnxJavaType.UINT8 -> {
            val b = ByteBuffer.allocateDirect(data.size).order(ByteOrder.nativeOrder())
            for (v in data) b.put(v.toInt().coerceIn(0, 255).toByte())
            b.rewind(); OnnxTensor.createTensor(env, b, shape, OnnxJavaType.UINT8)
        }
        OnnxJavaType.DOUBLE -> OnnxTensor.createTensor(env, java.nio.DoubleBuffer.wrap(DoubleArray(data.size) { data[it].toDouble() }), shape)
        else -> OnnxTensor.createTensor(env, FloatBuffer.wrap(data), shape)
    }

    fun floats(t: OnnxTensor): FloatArray {
        return when (t.info.type) {
            OnnxJavaType.FLOAT -> { val fb = t.floatBuffer; FloatArray(fb.remaining()).also { fb.get(it) } }
            OnnxJavaType.UINT8 -> { val bb = t.byteBuffer; FloatArray(bb.remaining()) { (bb.get().toInt() and 0xFF).toFloat() } }
            OnnxJavaType.INT64 -> { val lb = t.longBuffer; FloatArray(lb.remaining()) { lb.get().toFloat() } }
            else -> { val fb = t.floatBuffer; FloatArray(fb.remaining()).also { fb.get(it) } }
        }
    }
}
