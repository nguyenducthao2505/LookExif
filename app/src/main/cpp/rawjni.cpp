// Giải mã RAW (ARW...) bằng LibRaw cho Sony look.
#include <jni.h>
#include <cmath>
#include <cstring>
#include <string>
#include <vector>
#include <algorithm>
#include "libraw/libraw.h"

static inline float srgb(float v) {
    if (v <= 0.0031308f) return 12.92f * v;
    return 1.055f * std::pow(v, 1.0f / 2.4f) - 0.055f;
}

/**
 * decode(path, half, maxW, exposureEv, highlightMode, recovery, meta) -> ARGB int[] (chưa xoay).
 * meta (float[8]) nhận: rộng, cao, tiêu cự, khẩu độ, ISO, flip, 0, 0.
 * recovery 0..1: độ nén vùng sáng (vai mềm) khi đổi từ dữ liệu tuyến tính sang sRGB.
 */
extern "C" JNIEXPORT jintArray JNICALL
Java_com_looknote_exif_RawNative_decode(JNIEnv *env, jclass, jstring jpath, jint half, jint maxW,
                                        jfloat ev, jint hlMode, jfloat recovery, jfloatArray jmeta) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw *raw = new LibRaw();
    int ret = raw->open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) { delete raw; return nullptr; }
    libraw_output_params_t &P = raw->imgdata.params;
    P.use_camera_wb = 1;
    P.use_camera_matrix = 1;
    P.output_color = 1;      // sRGB
    P.output_bps = 16;
    P.no_auto_bright = 1;
    P.gamm[0] = 1.0; P.gamm[1] = 1.0;   // tuyến tính: tự dựng đường cong bên dưới
    P.half_size = half ? 1 : 0;
    P.highlight = hlMode;    // 0 cắt, 2 trộn, 3..9 dựng lại vùng cháy
    P.user_flip = 0;         // không xoay: phía Kotlin xoay theo EXIF
    P.user_qual = half ? 0 : 3;   // AHD khi giải mã đầy đủ
    if (raw->unpack() != LIBRAW_SUCCESS || raw->dcraw_process() != LIBRAW_SUCCESS) {
        raw->recycle(); delete raw; return nullptr;
    }
    int err = 0;
    libraw_processed_image_t *img = raw->dcraw_make_mem_image(&err);
    if (!img || img->colors != 3 || img->bits != 16) {
        if (img) LibRaw::dcraw_clear_mem(img);
        raw->recycle(); delete raw; return nullptr;
    }
    int W = img->width, H = img->height;
    int scale = 1;
    if (maxW > 0) while (std::max(W, H) / (scale + 1) >= maxW) scale++;
    int ow = W / scale, oh = H / scale;

    // bảng tông: tuyến tính → (phơi sáng, vai mềm theo kênh lớn nhất) → sRGB 8 bit
    const float gain = std::pow(2.0f, ev);
    const float knee = 1.0f - 0.45f * std::max(0.0f, std::min(1.0f, recovery));
    auto shoulder = [&](float m) -> float {
        if (m <= knee) return m;
        float t = m - knee, room = 1.0f - knee;
        return knee + room * (1.0f - std::exp(-t / room));
    };
    std::vector<unsigned char> lut(4097);
    for (int i = 0; i <= 4096; i++) lut[i] = (unsigned char) std::lround(std::min(1.0f, std::max(0.0f, srgb(i / 4096.0f))) * 255.0f);

    jintArray out = env->NewIntArray(ow * oh);
    if (!out) { LibRaw::dcraw_clear_mem(img); raw->recycle(); delete raw; return nullptr; }
    std::vector<jint> row(ow);
    const unsigned short *d = reinterpret_cast<const unsigned short *>(img->data);
    const float inv = 1.0f / 65535.0f / (scale * scale);
    for (int y = 0; y < oh; y++) {
        for (int x = 0; x < ow; x++) {
            float r = 0, g = 0, b = 0;
            for (int yy = 0; yy < scale; yy++) {
                const unsigned short *p = d + ((size_t) (y * scale + yy) * W + x * scale) * 3;
                for (int xx = 0; xx < scale; xx++) { r += p[0]; g += p[1]; b += p[2]; p += 3; }
            }
            r *= inv * gain; g *= inv * gain; b *= inv * gain;
            float m = std::max(r, std::max(g, b));
            if (m > knee && m > 0) { float k = shoulder(m) / m; r *= k; g *= k; b *= k; }
            int ri = lut[(int) (std::min(1.0f, std::max(0.0f, r)) * 4096.0f)];
            int gi = lut[(int) (std::min(1.0f, std::max(0.0f, g)) * 4096.0f)];
            int bi = lut[(int) (std::min(1.0f, std::max(0.0f, b)) * 4096.0f)];
            row[x] = (jint) (0xFF000000u | (ri << 16) | (gi << 8) | bi);
        }
        env->SetIntArrayRegion(out, y * ow, ow, row.data());
    }
    if (jmeta && env->GetArrayLength(jmeta) >= 6) {
        float meta[8] = {(float) ow, (float) oh, raw->imgdata.other.focal_len, raw->imgdata.other.aperture,
                         raw->imgdata.other.iso_speed, (float) raw->imgdata.sizes.flip, 0, 0};
        env->SetFloatArrayRegion(jmeta, 0, std::min(8, (int) env->GetArrayLength(jmeta)), meta);
    }
    LibRaw::dcraw_clear_mem(img);
    raw->recycle();
    delete raw;
    return out;
}

/** Thông tin nhanh (không giải mã ảnh): "hãng|máy|ống kính|tiêu cự|khẩu độ|ISO|flip". */
extern "C" JNIEXPORT jstring JNICALL
Java_com_looknote_exif_RawNative_info(JNIEnv *env, jclass, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw *raw = new LibRaw();
    int ret = raw->open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS) { delete raw; return nullptr; }
    std::string s = std::string(raw->imgdata.idata.make) + "|" + raw->imgdata.idata.model + "|" +
                    raw->imgdata.lens.Lens + "|" + std::to_string(raw->imgdata.other.focal_len) + "|" +
                    std::to_string(raw->imgdata.other.aperture) + "|" + std::to_string(raw->imgdata.other.iso_speed) + "|" +
                    std::to_string(raw->imgdata.sizes.flip);
    raw->recycle();
    delete raw;
    return env->NewStringUTF(s.c_str());
}

/** Ảnh JPEG nhúng sẵn trong RAW (để hiện nhanh); null nếu không có. */
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_looknote_exif_RawNative_thumb(JNIEnv *env, jclass, jstring jpath) {
    const char *path = env->GetStringUTFChars(jpath, nullptr);
    LibRaw *raw = new LibRaw();
    int ret = raw->open_file(path);
    env->ReleaseStringUTFChars(jpath, path);
    if (ret != LIBRAW_SUCCESS || raw->unpack_thumb() != LIBRAW_SUCCESS) { delete raw; return nullptr; }
    jbyteArray out = nullptr;
    if (raw->imgdata.thumbnail.tformat == LIBRAW_THUMBNAIL_JPEG && raw->imgdata.thumbnail.tlength > 0) {
        out = env->NewByteArray((jsize) raw->imgdata.thumbnail.tlength);
        env->SetByteArrayRegion(out, 0, (jsize) raw->imgdata.thumbnail.tlength, (const jbyte *) raw->imgdata.thumbnail.thumb);
    }
    raw->recycle();
    delete raw;
    return out;
}
