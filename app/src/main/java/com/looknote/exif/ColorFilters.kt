package com.looknote.exif

/**
 * Nhóm "Bộ lọc màu": các phong cách theo thể loại ảnh (cưới, chân dung, ngoài trời, phim, studio, newborn, Tết,
 * đen trắng, phong cảnh). Thông số do app tự dựng bằng công cụ Develop (đường cong, Color Balance, Color Editor,
 * Skin Tone, hạt, vignette), không sao chép preset của phần mềm khác.
 */
class ColorFilter(val id: String, val group: String, val name: String, val dev: DevelopParams)

object ColorFilters {
    private fun cb(sh: Pair<Float, Float> = 0f to 0f, mid: Pair<Float, Float> = 0f to 0f, hi: Pair<Float, Float> = 0f to 0f,
                   all: Pair<Float, Float> = 0f to 0f, lSh: Float = 0f, lHi: Float = 0f) =
        floatArrayOf(all.first, all.second, 0f, sh.first, sh.second, lSh, mid.first, mid.second, 0f, hi.first, hi.second, lHi)

    private fun c(vararg p: Float) = p

    val all: List<ColorFilter> = listOf(
        // ---- Cưới ----
        ColorFilter("wed-clean", "Cưới", "Cưới trong trẻo", DevelopParams(
            exposure = 0.15f, contrast = -8, highlight = 25, shadow = 15, vibrance = 10, saturation = -8,
            curveRgb = c(0f, 0.03f, 0.25f, 0.27f, 0.75f, 0.78f, 1f, 0.98f),
            cb = cb(sh = 200f to 12f, hi = 55f to 10f),
            colors = listOf(ColorAdj(135f, 30f, dHue = -6f, dSat = -20f, name = "Lục"), ColorAdj(58f, 18f, dLight = 10f, dSat = -5f, name = "Cam")),
            skin = SkinToneAdj(uHue = 35f, uSat = 25f))),
        ColorFilter("wed-ivory", "Cưới", "Cưới ngà ấm", DevelopParams(
            contrast = -12, temp = 10, saturation = -15, highlight = 30,
            curveRgb = c(0f, 0.07f, 0.3f, 0.3f, 0.8f, 0.8f, 1f, 0.96f),
            cb = cb(sh = 60f to 10f, hi = 70f to 14f), skin = SkinToneAdj(uHue = 30f, uSat = 20f), grain = 10)),
        // ---- Chân dung ----
        ColorFilter("skin-bright", "Chân dung", "Da sáng tự nhiên", DevelopParams(
            exposure = 0.2f, shadow = 20, vibrance = 15,
            colors = listOf(ColorAdj(58f, 18f, dLight = 15f, dSat = -8f, name = "Cam"), ColorAdj(30f, 22f, dHue = 4f, dSat = -10f, name = "Đỏ")),
            skin = SkinToneAdj(uHue = 45f, uSat = 35f, uLight = 20f, dLight = 6f))),
        ColorFilter("pink-soft", "Chân dung", "Hồng hào mềm", DevelopParams(
            contrast = -10, tint = 8, brightness = 10, vibrance = 10,
            cb = cb(hi = 15f to 14f, sh = 300f to 6f),
            curveRgb = c(0f, 0.05f, 0.5f, 0.53f, 1f, 1f), skin = SkinToneAdj(uHue = 30f, dSat = 8f, dHue = -3f))),
        // ---- Ngoài trời ----
        ColorFilter("golden", "Ngoài trời", "Nắng vàng", DevelopParams(
            temp = 22, contrast = 8, highlight = 20, vibrance = 15,
            cb = cb(hi = 70f to 22f, sh = 30f to 8f),
            colors = listOf(ColorAdj(135f, 30f, dHue = -14f, dSat = -10f, name = "Lục"), ColorAdj(90f, 20f, dSat = 10f, name = "Vàng")),
            skin = SkinToneAdj(uHue = 30f, uSat = 20f))),
        ColorFilter("fresh-green", "Ngoài trời", "Xanh tươi", DevelopParams(
            vibrance = 20, clarity = 10, contrast = 8,
            colors = listOf(ColorAdj(135f, 30f, dHue = 6f, dSat = 18f, dLight = 5f, name = "Lục"), ColorAdj(90f, 20f, dHue = 8f, name = "Vàng"),
                ColorAdj(270f, 30f, dSat = 10f, dLight = -8f, name = "Lam")),
            skin = SkinToneAdj(uHue = 30f, uSat = 20f))),
        // ---- Phim / đường phố ----
        ColorFilter("street-film", "Phim", "Phim đường phố", DevelopParams(
            contrast = 12, saturation = -15, grain = 30, grainSize = 35,
            curveRgb = c(0f, 0.08f, 0.25f, 0.24f, 0.75f, 0.78f, 1f, 0.95f),
            cb = cb(sh = 190f to 18f, hi = 50f to 14f), vignette = -15)),
        ColorFilter("hk90", "Phim", "Hồng Kông 90s", DevelopParams(
            contrast = 15, temp = 8, saturation = 5, grain = 25,
            curveRgb = c(0f, 0.06f, 0.3f, 0.26f, 0.7f, 0.74f, 1f, 0.96f),
            cb = cb(sh = 165f to 28f, hi = 45f to 20f),
            colors = listOf(ColorAdj(135f, 30f, dHue = 18f, dSat = -10f, name = "Lục"), ColorAdj(30f, 22f, dSat = 12f, name = "Đỏ")), vignette = -20)),
        ColorFilter("cinema", "Phim", "Cinema xanh cam", DevelopParams(
            contrast = 10, highlight = 15,
            cb = cb(sh = 205f to 30f, hi = 55f to 22f),
            colors = listOf(ColorAdj(200f, 30f, dSat = 10f, name = "Lam ngọc"), ColorAdj(135f, 30f, dHue = 25f, dSat = -25f, name = "Lục")),
            skin = SkinToneAdj(uHue = 40f, uSat = 20f), vignette = -12)),
        // ---- Studio / newborn ----
        ColorFilter("studio-clean", "Studio", "Studio sạch", DevelopParams(
            contrast = 6, clarity = 8, white = 10, black = -5, skin = SkinToneAdj(uHue = 40f, uSat = 30f, uLight = 15f))),
        ColorFilter("newborn", "Studio", "Newborn mềm", DevelopParams(
            contrast = -18, temp = 8, saturation = -20, clarity = -15, brightness = 12,
            curveRgb = c(0f, 0.08f, 1f, 0.97f), skin = SkinToneAdj(uHue = 45f, uSat = 35f, uLight = 25f))),
        // ---- Tết / lễ hội ----
        ColorFilter("tet-red", "Tết", "Tết đỏ ấm", DevelopParams(
            temp = 10, contrast = 8, vibrance = 10,
            colors = listOf(ColorAdj(30f, 22f, dSat = 18f, dLight = -4f, name = "Đỏ"), ColorAdj(90f, 20f, dSat = 12f, name = "Vàng"),
                ColorAdj(135f, 30f, dSat = -15f, name = "Lục")),
            skin = SkinToneAdj(uHue = 35f, uSat = 25f))),
        // ---- Phong cảnh ----
        ColorFilter("sunset", "Phong cảnh", "Hoàng hôn", DevelopParams(
            temp = 15, contrast = 12, highlight = 30, shadow = 15, dehaze = 10,
            cb = cb(hi = 40f to 25f, sh = 300f to 12f),
            colors = listOf(ColorAdj(58f, 18f, dSat = 20f, name = "Cam"), ColorAdj(310f, 20f, dSat = 15f, name = "Tím")))),
        ColorFilter("blue-sky", "Phong cảnh", "Trời xanh trong", DevelopParams(
            dehaze = 15, clarity = 12, highlight = 25, vibrance = 15,
            colors = listOf(ColorAdj(270f, 30f, dSat = 20f, dLight = -15f, name = "Lam"), ColorAdj(200f, 30f, dSat = 12f, name = "Lam ngọc")))),
        // ---- Đen trắng ----
        ColorFilter("bw-contrast", "Đen trắng", "Đen trắng tương phản", DevelopParams(
            saturation = -100, contrast = 25, clarity = 15, grain = 15,
            colors = listOf(ColorAdj(58f, 18f, dLight = 15f, name = "Cam"), ColorAdj(270f, 30f, dLight = -25f, name = "Lam")),
            curveRgb = c(0f, 0f, 0.25f, 0.2f, 0.75f, 0.8f, 1f, 1f))),
        ColorFilter("bw-soft", "Đen trắng", "Đen trắng mềm", DevelopParams(
            saturation = -100, contrast = -10, grain = 20,
            colors = listOf(ColorAdj(58f, 18f, dLight = 20f, name = "Cam")),
            curveRgb = c(0f, 0.07f, 1f, 0.96f)))
    )

    fun byId(id: String) = all.firstOrNull { it.id == id }
    val groups: List<String> get() = all.map { it.group }.distinct()
}
