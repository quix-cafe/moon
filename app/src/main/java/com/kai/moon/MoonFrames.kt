package com.kai.moon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import kotlin.math.abs
import kotlin.math.min

/**
 * One lunation of real moon imagery (assets/phases/NN.webp), extracted from
 * Lunar_libration_with_phase_Oct_2007.gif by tools/extract_frames.py.
 * Frame i shows the moon at 2007-10-11 00:00 UT + 12h * i.
 */
object MoonFrames {
    private const val FIRST_FRAME_MILLIS = 1_192_060_800_000L // 2007-10-11T00:00:00Z
    private const val STEP_MILLIS = 12L * 60 * 60 * 1000
    private const val COUNT = 59
    private const val FRAME_PX = 640

    /** Elongation of every frame, computed once with the same phase model used for "now". */
    private val frameElongations: DoubleArray by lazy {
        DoubleArray(COUNT) { MoonPhase.at(FIRST_FRAME_MILLIS + it * STEP_MILLIS).elongation }
    }

    /** Index of the frame whose phase best matches [phase]. */
    fun indexFor(phase: MoonPhase): Int {
        var best = 0
        var bestDiff = Double.MAX_VALUE
        for (i in 0 until COUNT) {
            val d = abs(frameElongations[i] - phase.elongation)
            val diff = min(d, 360.0 - d)
            if (diff < bestDiff) { bestDiff = diff; best = i }
        }
        return best
    }

    /** Loads the frame for [phase], downsampled to roughly [maxPx]. */
    fun load(context: Context, phase: MoonPhase, maxPx: Int): Bitmap = load(context, indexFor(phase), maxPx)

    /** Loads frame [index] (from [indexFor]), downsampled to roughly [maxPx], with user levels applied. */
    fun load(context: Context, index: Int, maxPx: Int): Bitmap {
        val path = "phases/%02d.webp".format(index)
        val decoded = context.assets.open(path).use { stream ->
            val opts = BitmapFactory.Options().apply {
                // Frames are 640px; halve while the result still covers maxPx.
                var sample = 1
                while (FRAME_PX / (sample * 2) >= maxPx) sample *= 2
                inSampleSize = sample
            }
            BitmapFactory.decodeStream(stream, null, opts)!!
        }
        return MoonLevels.load(context).apply(decoded)
    }
}
