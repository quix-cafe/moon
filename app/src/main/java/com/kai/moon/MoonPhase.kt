package com.kai.moon

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Moon phase from Meeus, "Astronomical Algorithms" ch. 48 (low-precision method).
 * Accurate to a fraction of a degree, far better than any widget pixel can show.
 */
data class MoonPhase(
    /** Sun–moon elongation in degrees, 0 = new, 90 = first quarter, 180 = full, 270 = last quarter. */
    val elongation: Double,
    /** Illuminated fraction of the disk, 0..1. */
    val illumination: Double,
) {
    val waxing: Boolean get() = elongation < 180.0
    val ageDays: Double get() = elongation / 360.0 * SYNODIC_MONTH

    val name: String
        get() = when {
            elongation < 6.0 || elongation >= 354.0 -> "New moon"
            elongation < 84.0 -> "Waxing crescent"
            elongation < 96.0 -> "First quarter"
            elongation < 174.0 -> "Waxing gibbous"
            elongation < 186.0 -> "Full moon"
            elongation < 264.0 -> "Waning gibbous"
            elongation < 276.0 -> "Last quarter"
            else -> "Waning crescent"
        }

    companion object {
        const val SYNODIC_MONTH = 29.530588853

        fun at(epochMillis: Long = System.currentTimeMillis()): MoonPhase {
            val jd = epochMillis / 86_400_000.0 + 2_440_587.5
            val t = (jd - 2_451_545.0) / 36_525.0
            val t2 = t * t
            val t3 = t2 * t
            val t4 = t3 * t

            val d = 297.8501921 + 445267.1114034 * t - 0.0018819 * t2 + t3 / 545868.0 - t4 / 113065000.0
            val m = 357.5291092 + 35999.0502909 * t - 0.0001536 * t2 + t3 / 24490000.0
            val mp = 134.9633964 + 477198.8675055 * t + 0.0087414 * t2 + t3 / 69699.0 - t4 / 14712000.0

            // Phase angle i (sun–moon–earth); elongation is its supplement.
            val i = 180.0 - d -
                6.289 * sinDeg(mp) +
                2.100 * sinDeg(m) -
                1.274 * sinDeg(2 * d - mp) -
                0.658 * sinDeg(2 * d) -
                0.214 * sinDeg(2 * mp) -
                0.110 * sinDeg(d)

            val elongation = normalize(180.0 - i)
            val illumination = (1.0 + cos(i * PI / 180.0)) / 2.0
            return MoonPhase(elongation, illumination)
        }

        /**
         * The new or full moon nearest [epochMillis]: its exact time and whether it's full.
         * Newton's method on the elongation, which advances ~12.2°/day (10–15°), so a few steps
         * land within seconds.
         */
        fun nearestNewOrFull(epochMillis: Long): Pair<Long, Boolean> {
            val e = at(epochMillis).elongation
            val full = e in 90.0..270.0
            val target = if (full) 180.0 else 0.0
            val msPerDegree = SYNODIC_MONTH * 86_400_000.0 / 360.0
            var t = epochMillis
            repeat(4) {
                var diff = at(t).elongation - target // signed, in -180..180
                if (diff > 180) diff -= 360 else if (diff < -180) diff += 360
                t -= (diff * msPerDegree).toLong()
            }
            return t to full
        }

        private fun sinDeg(x: Double) = sin(x * PI / 180.0)
        private fun normalize(x: Double): Double {
            val r = x % 360.0
            return if (r < 0) r + 360.0 else r
        }
    }
}
