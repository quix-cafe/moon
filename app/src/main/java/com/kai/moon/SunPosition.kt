package com.kai.moon

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Solar position, sunrise/sunset, and solstice/equinox calculations (Meeus / NOAA).
 * Default location is ZIP 19104 (Philadelphia, PA).
 */
data class SunPosition(
    /** Elevation above the horizon in degrees (-90..+90). */
    val altitudeDeg: Double,
    /** Compass bearing clockwise from true North in degrees (0=N, 90=E, 180=S, 270=W). */
    val azimuthDeg: Double,
    /** Solar declination in degrees (-23.44..+23.44). */
    val declinationDeg: Double,
) {
    /** Shadow length as a multiple of stick height when above the horizon, or null at night. */
    val shadowRatio: Double?
        get() = if (altitudeDeg > 0.25) 1.0 / tan(altitudeDeg * DEG2RAD) else null

    val compassPoint: String
        get() {
            val dirs = arrayOf(
                "N", "NNE", "NE", "ENE", "E", "ESE", "SE", "SSE",
                "S", "SSW", "SW", "WSW", "W", "WNW", "NW", "NNW",
            )
            val idx = (((azimuthDeg + 11.25) % 360.0) / 22.5).toInt() and 15
            return dirs[idx]
        }

    data class DaySummary(
        val date: LocalDate,
        /** Local clock hour (0..24) of sunrise, or null if polar day/night. */
        val sunriseHour: Double?,
        /** Local clock hour (0..24) of sunset, or null if polar day/night. */
        val sunsetHour: Double?,
        /** Local clock hour of civil dawn (sun at -6°). */
        val civilDawnHour: Double?,
        /** Local clock hour of civil dusk (sun at -6°). */
        val civilDuskHour: Double?,
        /** Local clock hour of solar noon. */
        val solarNoonHour: Double,
        /** Peak sun altitude (degrees) at solar noon. */
        val maxAltitudeDeg: Double,
    ) {
        val dayLengthHours: Double
            get() = if (sunriseHour != null && sunsetHour != null) {
                (sunsetHour - sunriseHour).coerceAtLeast(0.0)
            } else if (maxAltitudeDeg > 0) 24.0 else 0.0
    }

    enum class SeasonEvent(val label: String, val shortLabel: String, val targetLonDeg: Double) {
        VERNAL_EQUINOX("Spring Equinox", "Equinox", 0.0),
        SUMMER_SOLSTICE("Summer Solstice", "Summer", 90.0),
        AUTUMNAL_EQUINOX("Fall Equinox", "Equinox", 180.0),
        WINTER_SOLSTICE("Winter Solstice", "Winter", 270.0),
    }

    data class SeasonDate(
        val event: SeasonEvent,
        val date: LocalDate,
        val instantMillis: Long,
    )

    companion object {
        const val ZIP_LABEL = "19104"
        const val DEFAULT_LAT = 39.9566
        const val DEFAULT_LON = -75.1995
        val DEFAULT_ZONE: ZoneId = ZoneId.of("America/New_York")

        private const val DEG2RAD = PI / 180.0
        private const val RAD2DEG = 180.0 / PI

        /** Solar position at [epochMillis] for [lat], [lon] (degrees, N/E positive). */
        fun at(
            epochMillis: Long = System.currentTimeMillis(),
            lat: Double = DEFAULT_LAT,
            lon: Double = DEFAULT_LON,
        ): SunPosition {
            val jd = epochMillis / 86_400_000.0 + 2_440_587.5
            val jc = (jd - 2_451_545.0) / 36_525.0

            val (declRad, eqTimeMin) = solarDeclinationAndEqTime(jc)

            // True solar time in minutes (0..1440).
            val utcMinutes = ((epochMillis % 86_400_000L) + 86_400_000L) % 86_400_000L / 60_000.0
            val tst = normalizeMinutes(utcMinutes + eqTimeMin + 4.0 * lon)
            val haDeg = tst / 4.0 - 180.0
            val haRad = haDeg * DEG2RAD
            val latRad = lat * DEG2RAD

            val sinAlt = (sin(latRad) * sin(declRad) + cos(latRad) * cos(declRad) * cos(haRad))
                .coerceIn(-1.0, 1.0)
            val altRad = asin(sinAlt)

            // Azimuth clockwise from North via atan2 for quadrant safety.
            val azRad = atan2(
                -sin(haRad) * cos(declRad),
                sin(declRad) * cos(latRad) - cos(declRad) * sin(latRad) * cos(haRad),
            )
            val azDeg = normalizeDeg(azRad * RAD2DEG)

            return SunPosition(
                altitudeDeg = altRad * RAD2DEG,
                azimuthDeg = azDeg,
                declinationDeg = declRad * RAD2DEG,
            )
        }

        /**
         * Samples the sun's path across [date] at [steps] evenly spaced points from 00:00 to 24:00
         * in [zone].
         */
        fun dailyPath(
            date: LocalDate,
            steps: Int = 96,
            lat: Double = DEFAULT_LAT,
            lon: Double = DEFAULT_LON,
            zone: ZoneId = DEFAULT_ZONE,
        ): List<SunPosition> {
            val startMillis = date.atStartOfDay(zone).toInstant().toEpochMilli()
            val endMillis = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
            val span = endMillis - startMillis
            return List(steps + 1) { i ->
                at(startMillis + span * i / steps, lat, lon)
            }
        }

        /** Sunrise, sunset, civil twilight, and solar noon for [date] in local clock hours. */
        fun daySummary(
            date: LocalDate,
            lat: Double = DEFAULT_LAT,
            lon: Double = DEFAULT_LON,
            zone: ZoneId = DEFAULT_ZONE,
        ): DaySummary {
            val noonZdt = date.atTime(12, 0).atZone(zone)
            val offsetHours = noonZdt.offset.totalSeconds / 3600.0
            val jdNoon = noonZdt.toInstant().toEpochMilli() / 86_400_000.0 + 2_440_587.5
            val jc = (jdNoon - 2_451_545.0) / 36_525.0

            val (declRad, eqTimeMin) = solarDeclinationAndEqTime(jc)
            val solarNoonHour = (720.0 - 4.0 * lon - eqTimeMin) / 60.0 + offsetHours

            val latRad = lat * DEG2RAD
            val maxAltDeg = 90.0 - kotlin.math.abs(lat - declRad * RAD2DEG)

            val sunHalfSpan = hourAngleForElevation(latRad, declRad, -0.833) // refraction + solar radius
            val civilHalfSpan = hourAngleForElevation(latRad, declRad, -6.0)

            return DaySummary(
                date = date,
                sunriseHour = sunHalfSpan?.let { solarNoonHour - it },
                sunsetHour = sunHalfSpan?.let { solarNoonHour + it },
                civilDawnHour = civilHalfSpan?.let { solarNoonHour - it },
                civilDuskHour = civilHalfSpan?.let { solarNoonHour + it },
                solarNoonHour = solarNoonHour,
                maxAltitudeDeg = maxAltDeg,
            )
        }

        /** All 365/366 daily summaries for [year]. */
        fun yearSummaries(
            year: Int,
            lat: Double = DEFAULT_LAT,
            lon: Double = DEFAULT_LON,
            zone: ZoneId = DEFAULT_ZONE,
        ): List<DaySummary> {
            val first = LocalDate.of(year, 1, 1)
            val count = first.lengthOfYear()
            return List(count) { i -> daySummary(first.plusDays(i.toLong()), lat, lon, zone) }
        }

        /** Solstices and equinoxes for [year] in [zone], solved via Newton's method on apparent solar longitude. */
        fun seasons(year: Int, zone: ZoneId = DEFAULT_ZONE): List<SeasonDate> {
            val approxDays = listOf(
                SeasonEvent.VERNAL_EQUINOX to LocalDate.of(year, 3, 20),
                SeasonEvent.SUMMER_SOLSTICE to LocalDate.of(year, 6, 21),
                SeasonEvent.AUTUMNAL_EQUINOX to LocalDate.of(year, 9, 22),
                SeasonEvent.WINTER_SOLSTICE to LocalDate.of(year, 12, 21),
            )
            return approxDays.map { (event, guessDate) ->
                var millis = guessDate.atTime(12, 0).atZone(ZoneId.of("UTC")).toInstant().toEpochMilli()
                val msPerDeg = 365.2422 * 86_400_000.0 / 360.0
                repeat(4) {
                    val jd = millis / 86_400_000.0 + 2_440_587.5
                    val jc = (jd - 2_451_545.0) / 36_525.0
                    val lon = apparentSolarLongitudeDeg(jc)
                    var diff = lon - event.targetLonDeg
                    if (diff > 180.0) diff -= 360.0 else if (diff < -180.0) diff += 360.0
                    millis -= (diff * msPerDeg).toLong()
                }
                val localDate = Instant.ofEpochMilli(millis).atZone(zone).toLocalDate()
                SeasonDate(event, localDate, millis)
            }
        }

        /** Formats fractional local hour (e.g. 7.083) as "7:05 AM". */
        fun formatHour(hour: Double?): String {
            if (hour == null) return "—"
            val totalMin = kotlin.math.round(hour * 60.0).toInt().mod(1440)
            val h24 = totalMin / 60
            val m = totalMin % 60
            val amPm = if (h24 < 12) "AM" else "PM"
            val h12 = when {
                h24 == 0 -> 12
                h24 > 12 -> h24 - 12
                else -> h24
            }
            return "%d:%02d %s".format(h12, m, amPm)
        }

        /** Formats duration in hours as "9h 31m". */
        fun formatDuration(hours: Double): String {
            val totalMin = kotlin.math.round(hours * 60.0).toInt().coerceAtLeast(0)
            return "%dh %02dm".format(totalMin / 60, totalMin % 60)
        }

        private fun hourAngleForElevation(latRad: Double, declRad: Double, elevDeg: Double): Double? {
            val cosHa = (sin(elevDeg * DEG2RAD) - sin(latRad) * sin(declRad)) /
                (cos(latRad) * cos(declRad))
            if (cosHa < -1.0 || cosHa > 1.0) return null
            return acos(cosHa) * RAD2DEG / 15.0 // hours from solar noon
        }

        private fun apparentSolarLongitudeDeg(jc: Double): Double {
            val l0 = normalizeDeg(280.46646 + jc * (36000.76983 + 0.0003032 * jc))
            val m = 357.52911 + jc * (35999.05029 - 0.0001537 * jc)
            val mRad = m * DEG2RAD
            val c = sin(mRad) * (1.914602 - jc * (0.004817 + 0.000014 * jc)) +
                sin(2 * mRad) * (0.019993 - 0.000101 * jc) +
                sin(3 * mRad) * 0.000289
            val trueLon = l0 + c
            val omega = 125.04 - 1934.136 * jc
            return normalizeDeg(trueLon - 0.00569 - 0.00478 * sin(omega * DEG2RAD))
        }

        /** Returns (declination in radians, equation of time in minutes). */
        private fun solarDeclinationAndEqTime(jc: Double): Pair<Double, Double> {
            val l0 = normalizeDeg(280.46646 + jc * (36000.76983 + 0.0003032 * jc))
            val m = 357.52911 + jc * (35999.05029 - 0.0001537 * jc)
            val mRad = m * DEG2RAD
            val e = 0.016708634 - jc * (0.000042037 + 0.0000001267 * jc)
            val appLonRad = apparentSolarLongitudeDeg(jc) * DEG2RAD

            val meanObliq = 23.0 + (26.0 + (21.448 - jc * (46.815 + jc * (0.00059 - jc * 0.001813))) / 60.0) / 60.0
            val omega = 125.04 - 1934.136 * jc
            val obliqRad = (meanObliq + 0.00256 * cos(omega * DEG2RAD)) * DEG2RAD

            val declRad = asin((sin(obliqRad) * sin(appLonRad)).coerceIn(-1.0, 1.0))

            val y = tan(obliqRad / 2.0).let { it * it }
            val l0Rad = l0 * DEG2RAD
            val eqTimeRad = y * sin(2 * l0Rad) -
                2 * e * sin(mRad) +
                4 * e * y * sin(mRad) * cos(2 * l0Rad) -
                0.5 * y * y * sin(4 * l0Rad) -
                1.25 * e * e * sin(2 * mRad)
            val eqTimeMin = 4.0 * eqTimeRad * RAD2DEG

            return declRad to eqTimeMin
        }

        private fun normalizeDeg(d: Double): Double {
            val r = d % 360.0
            return if (r < 0.0) r + 360.0 else r
        }

        private fun normalizeMinutes(m: Double): Double {
            val r = m % 1440.0
            return if (r < 0.0) r + 1440.0 else r
        }
    }
}
