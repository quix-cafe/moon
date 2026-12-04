package com.kai.moon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Interactive full-year sunrise/sunset chart for ZIP 19104.
 * Shows daylight & civil twilight envelopes, sunrise/sunset curves, and solstice/equinox markers.
 * Drag or tap horizontally to scrub through the year; snaps lightly onto solstices and equinoxes.
 */
class SolarChartView(context: Context) : View(context) {

    var onDaySelected: ((LocalDate) -> Unit)? = null
    var onSeasonDetent: (() -> Unit)? = null

    private var summaries: List<SunPosition.DaySummary> = emptyList()
    private var seasons: List<SunPosition.SeasonDate> = emptyList()
    private var selectedDate: LocalDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
    private var selectedHour: Double = 12.0
    private var todayDate: LocalDate = LocalDate.now(SunPosition.DEFAULT_ZONE)

    private var lastSnappedEvent: SunPosition.SeasonEvent? = null

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    private val cardRect = RectF()
    private val plotRect = RectF()
    private val reusablePath = Path()

    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(0x0D, 0x10, 0x18)
    }
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(60, 140, 150, 175)
    }
    private val twilightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(120, 34, 46, 78)
    }
    private val daylightFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.75f)
        color = Color.argb(38, 150, 160, 185)
    }
    private val sunriseLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = Color.rgb(0xFF, 0xB8, 0x4D)
    }
    private val sunsetLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.8f)
        color = Color.rgb(0xE8, 0x7A, 0x5A)
    }
    private val noonLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.9f)
        color = Color.argb(75, 255, 224, 140)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(4f)), 0f)
    }
    private val seasonLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(2.5f), dp(3f)), 0f)
    }
    private val todayLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(110, 232, 228, 218)
    }
    private val cursorLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.rgb(0xE8, 0xE4, 0xDA)
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val axisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9.5f)
        color = Color.rgb(0x80, 0x88, 0x98)
        textAlign = Paint.Align.CENTER
    }
    private val yAxisTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9f)
        color = Color.rgb(0x80, 0x88, 0x98)
        textAlign = Paint.Align.RIGHT
    }
    private val seasonLabelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = dp(9f)
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }

    fun setData(
        yearSummaries: List<SunPosition.DaySummary>,
        yearSeasons: List<SunPosition.SeasonDate>,
        selected: LocalDate,
        hourOfDay: Double,
        today: LocalDate,
    ) {
        summaries = yearSummaries
        seasons = yearSeasons
        selectedDate = selected
        selectedHour = hourOfDay
        todayDate = today
        invalidate()
    }

    fun setSelection(selected: LocalDate, hourOfDay: Double) {
        selectedDate = selected
        selectedHour = hourOfDay
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val desiredH = dp(164f).roundToInt()
        val h = resolveSize(desiredH, heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (summaries.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastSnappedEvent = null
                parent?.requestDisallowInterceptTouchEvent(true)
                scrubToX(event.x)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                scrubToX(event.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun scrubToX(touchX: Float) {
        if (plotRect.width() <= 0f || summaries.isEmpty()) return
        val frac = ((touchX - plotRect.left) / plotRect.width()).coerceIn(0f, 1f)
        var idx = (frac * (summaries.size - 1)).roundToInt().coerceIn(0, summaries.lastIndex)

        // Magnetic snap onto solstices & equinoxes within +/- 3 days.
        var snapped: SunPosition.SeasonEvent? = null
        for (s in seasons) {
            val sIdx = s.date.dayOfYear - 1
            if (abs(idx - sIdx) <= 3) {
                idx = sIdx.coerceIn(0, summaries.lastIndex)
                snapped = s.event
                break
            }
        }
        if (snapped != null && snapped != lastSnappedEvent) {
            onSeasonDetent?.invoke()
        }
        lastSnappedEvent = snapped

        val newDate = summaries[idx].date
        if (newDate != selectedDate) {
            selectedDate = newDate
            invalidate()
            onDaySelected?.invoke(newDate)
        }
    }

    private fun xForDayIndex(idx: Int): Float {
        if (summaries.size <= 1) return plotRect.left
        return plotRect.left + plotRect.width() * idx / (summaries.size - 1).toFloat()
    }

    /** Maps local hour (0..24) to Y coordinate (0h at bottom, 24h at top). */
    private fun yForHour(hour: Double): Float {
        val clamped = hour.coerceIn(0.0, 24.0).toFloat()
        return plotRect.bottom - (clamped / 24f) * plotRect.height()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val corner = dp(12f)
        cardRect.set(0f, 0f, w, h)
        canvas.drawRoundRect(cardRect, corner, corner, cardBgPaint)
        canvas.drawRoundRect(cardRect, corner, corner, cardBorderPaint)

        plotRect.set(
            dp(32f),
            dp(22f),
            w - dp(12f),
            h - dp(22f),
        )
        if (summaries.isEmpty() || plotRect.width() <= 0f || plotRect.height() <= 0f) return

        // 1. Horizontal hour gridlines (6a, 12p, 6p).
        for ((hour, label) in arrayOf(6.0 to "6a", 12.0 to "12p", 18.0 to "6p")) {
            val y = yForHour(hour)
            canvas.drawLine(plotRect.left, y, plotRect.right, y, gridPaint)
            canvas.drawText(label, plotRect.left - dp(5f), y + yAxisTextPaint.textSize * 0.35f, yAxisTextPaint)
        }

        // 2. Civil twilight polygon.
        drawBand(
            canvas,
            lower = { it.civilDawnHour ?: 0.0 },
            upper = { it.civilDuskHour ?: 24.0 },
            paint = twilightFillPaint,
        )

        // 3. Daylight polygon with warm vertical gradient.
        daylightFillPaint.shader = LinearGradient(
            0f, plotRect.top, 0f, plotRect.bottom,
            intArrayOf(
                Color.argb(120, 232, 122, 90),
                Color.argb(115, 245, 184, 65),
                Color.argb(120, 255, 184, 77),
            ),
            floatArrayOf(0.15f, 0.5f, 0.85f),
            Shader.TileMode.CLAMP,
        )
        drawBand(
            canvas,
            lower = { it.sunriseHour ?: 0.0 },
            upper = { it.sunsetHour ?: 24.0 },
            paint = daylightFillPaint,
        )

        // 4. Solar noon dashed line + sunrise & sunset curves.
        drawCurve(canvas, { it.solarNoonHour }, noonLinePaint)
        drawCurve(canvas, { it.sunriseHour }, sunriseLinePaint)
        drawCurve(canvas, { it.sunsetHour }, sunsetLinePaint)

        // 5. Solstice & equinox vertical markers + labels at top.
        for (s in seasons) {
            val idx = (s.date.dayOfYear - 1).coerceIn(0, summaries.lastIndex)
            val sx = xForDayIndex(idx)
            val color = seasonColor(s.event)
            seasonLinePaint.color = Color.argb(135, Color.red(color), Color.green(color), Color.blue(color))
            canvas.drawLine(sx, plotRect.top, sx, plotRect.bottom, seasonLinePaint)

            dotPaint.color = color
            canvas.drawCircle(sx, plotRect.top, dp(2.4f), dotPaint)

            seasonLabelPaint.color = color
            val labelX = sx.coerceIn(plotRect.left + dp(20f), plotRect.right - dp(20f))
            canvas.drawText(s.event.shortLabel, labelX, dp(13.5f), seasonLabelPaint)
        }

        // 6. Month initials along the bottom.
        val monthLetters = arrayOf("J", "F", "M", "A", "M", "J", "J", "A", "S", "O", "N", "D")
        val year = summaries.first().date.year
        for (m in 1..12) {
            val midDay = LocalDate.of(year, m, 15).dayOfYear - 1
            val mx = xForDayIndex(midDay.coerceIn(0, summaries.lastIndex))
            canvas.drawText(monthLetters[m - 1], mx, h - dp(7f), axisTextPaint)
        }

        // 7. Subtle "today" hairline if in this year.
        if (todayDate.year == year) {
            val tx = xForDayIndex((todayDate.dayOfYear - 1).coerceIn(0, summaries.lastIndex))
            canvas.drawLine(tx, plotRect.top, tx, plotRect.bottom, todayLinePaint)
        }

        // 8. Selected date vertical cursor + sunrise/sunset/current-time dots.
        val selIdx = (selectedDate.dayOfYear - 1).coerceIn(0, summaries.lastIndex)
        val selSummary = summaries[selIdx]
        val cx = xForDayIndex(selIdx)
        canvas.drawLine(cx, plotRect.top, cx, plotRect.bottom, cursorLinePaint)

        selSummary.sunriseHour?.let {
            dotPaint.color = Color.rgb(0xFF, 0xB8, 0x4D)
            canvas.drawCircle(cx, yForHour(it), dp(3.5f), dotPaint)
        }
        selSummary.sunsetHour?.let {
            dotPaint.color = Color.rgb(0xE8, 0x7A, 0x5A)
            canvas.drawCircle(cx, yForHour(it), dp(3.5f), dotPaint)
        }
        // Current selected time-of-day dot on the cursor.
        dotPaint.color = Color.rgb(0xFF, 0xF3, 0xC4)
        canvas.drawCircle(cx, yForHour(selectedHour), dp(4.2f), dotPaint)
    }

    private fun drawBand(
        canvas: Canvas,
        lower: (SunPosition.DaySummary) -> Double,
        upper: (SunPosition.DaySummary) -> Double,
        paint: Paint,
    ) {
        reusablePath.reset()
        for (i in summaries.indices) {
            val x = xForDayIndex(i)
            val y = yForHour(upper(summaries[i]))
            if (i == 0) reusablePath.moveTo(x, y) else reusablePath.lineTo(x, y)
        }
        for (i in summaries.indices.reversed()) {
            reusablePath.lineTo(xForDayIndex(i), yForHour(lower(summaries[i])))
        }
        reusablePath.close()
        canvas.drawPath(reusablePath, paint)
    }

    private fun drawCurve(
        canvas: Canvas,
        hourOf: (SunPosition.DaySummary) -> Double?,
        paint: Paint,
    ) {
        reusablePath.reset()
        var started = false
        for (i in summaries.indices) {
            val h = hourOf(summaries[i])
            if (h != null) {
                val x = xForDayIndex(i)
                val y = yForHour(h)
                if (!started) {
                    reusablePath.moveTo(x, y)
                    started = true
                } else {
                    reusablePath.lineTo(x, y)
                }
            } else {
                started = false
            }
        }
        canvas.drawPath(reusablePath, paint)
    }

    private fun seasonColor(event: SunPosition.SeasonEvent): Int = when (event) {
        SunPosition.SeasonEvent.SUMMER_SOLSTICE -> Color.rgb(0x0F, 0x9A, 0x8B) // teal
        SunPosition.SeasonEvent.WINTER_SOLSTICE -> Color.rgb(0xB8, 0x52, 0xCC) // magenta
        SunPosition.SeasonEvent.VERNAL_EQUINOX,
        SunPosition.SeasonEvent.AUTUMNAL_EQUINOX -> Color.rgb(0xE8, 0xE4, 0xDA) // warm cream
    }
}
