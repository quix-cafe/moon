package com.kai.moon

import android.content.Context
import android.graphics.Bitmap
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * User-configurable levels/contrast adjustment for moon imagery (shared by the app and widget).
 * Applied via a 256-entry RGB LUT while leaving the transparent alpha channel untouched.
 */
data class MoonLevels(
    /** Input black point (0..80): values at or below this become pure black. */
    val blackPoint: Int = DEFAULT_BLACK,
    /** Gamma exponent (0.5..2.0): >1 brightens midtones, <1 darkens midtones. */
    val gamma: Float = DEFAULT_GAMMA,
    /** Contrast multiplier around mid-gray (0.6..2.0). */
    val contrast: Float = DEFAULT_CONTRAST,
) {
    val isDefault: Boolean
        get() = blackPoint == DEFAULT_BLACK &&
            kotlin.math.abs(gamma - DEFAULT_GAMMA) < 0.005f &&
            kotlin.math.abs(contrast - DEFAULT_CONTRAST) < 0.005f

    /** Applies the levels LUT to [source] and returns a new ARGB_8888 bitmap (or [source] if default). */
    fun apply(source: Bitmap): Bitmap {
        if (isDefault) return source
        val lut = buildLut()
        val w = source.width
        val h = source.height
        val pixels = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val px = pixels[i]
            val a = px ushr 24
            if (a == 0) continue
            val r = lut[(px ushr 16) and 0xFF]
            val g = lut[(px ushr 8) and 0xFF]
            val b = lut[px and 0xFF]
            pixels[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }

    private fun buildLut(): IntArray {
        val bp = blackPoint.coerceIn(0, 120) / 255.0
        val invRange = 1.0 / (1.0 - bp).coerceAtLeast(0.05)
        val invGamma = 1.0 / gamma.coerceIn(0.4f, 2.5f).toDouble()
        val c = contrast.coerceIn(0.5f, 2.2f).toDouble()
        return IntArray(256) { i ->
            var v = ((i / 255.0) - bp) * invRange
            v = v.coerceIn(0.0, 1.0)
            v = v.pow(invGamma)
            v = ((v - 0.5) * c + 0.5).coerceIn(0.0, 1.0)
            (v * 255.0).roundToInt().coerceIn(0, 255)
        }
    }

    companion object {
        const val DEFAULT_BLACK = 0
        const val DEFAULT_GAMMA = 1.0f
        const val DEFAULT_CONTRAST = 1.0f

        private const val PREFS = "moon_levels"
        private const val KEY_BLACK = "black_point"
        private const val KEY_GAMMA = "gamma"
        private const val KEY_CONTRAST = "contrast"

        fun load(context: Context): MoonLevels {
            val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return MoonLevels(
                blackPoint = p.getInt(KEY_BLACK, DEFAULT_BLACK),
                gamma = p.getFloat(KEY_GAMMA, DEFAULT_GAMMA),
                contrast = p.getFloat(KEY_CONTRAST, DEFAULT_CONTRAST),
            )
        }

        fun save(context: Context, levels: MoonLevels) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
                .putInt(KEY_BLACK, levels.blackPoint)
                .putFloat(KEY_GAMMA, levels.gamma)
                .putFloat(KEY_CONTRAST, levels.contrast)
                .apply()
        }
    }
}
