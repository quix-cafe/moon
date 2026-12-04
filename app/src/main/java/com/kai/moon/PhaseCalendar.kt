package com.kai.moon

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ImageView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.roundToInt

/**
 * A week-aligned grid of the [DAYS_AROUND] days either side of a centre date, each with a small
 * thumbnail of that day's moon. Today, and the days of new and full moon, are outlined; the
 * day being viewed has its date in a filled pill. Call [bind] with data from [compute] (which
 * does the disk work).
 */
class PhaseCalendar(context: Context) : LinearLayout(context) {

    enum class Event(val label: String, val color: Int) {
        NEW("New moon", Color.rgb(0xB8, 0x32, 0xCC)), // magenta
        FULL("Full moon", Color.rgb(0x0F, 0x9A, 0x8B)), // teal
    }

    /** One calendar day: its date, phase, thumbnail, and whether a new or full moon happens that day. */
    class Day(val date: LocalDate, val phase: MoonPhase, val thumb: Bitmap, val event: Event?)

    private val density = resources.displayMetrics.density
    private fun dp(v: Number) = (v.toFloat() * density).roundToInt()

    init {
        orientation = VERTICAL
    }

    /** The dates [bind] was last given, for checking whether a date is on screen. */
    /** Called with a day's date when its cell is tapped. */
    var onDayTapped: ((LocalDate) -> Unit)? = null

    var range: ClosedRange<LocalDate>? = null
        private set

    fun bind(days: List<Day>, today: LocalDate, selected: LocalDate) {
        removeAllViews()
        range = days.firstOrNull()?.let { it.date..days.last().date }
        if (days.isEmpty()) return
        val locale = Locale.getDefault()
        val firstDow = WeekFields.of(locale).firstDayOfWeek

        // Weekday header.
        addView(row().apply {
            for (i in 0 until 7) {
                addView(label(firstDow.plus(i.toLong()).getDisplayName(TextStyle.NARROW, locale), DIM), cell())
            }
        })

        // Blank cells until the first day lands in its weekday column, then fill week rows.
        val lead = (days.first().date.dayOfWeek.value - firstDow.value + 7) % 7
        val slots: List<Day?> = List(lead) { null } + days
        for (week in slots.chunked(7)) {
            addView(row().apply {
                for (i in 0 until 7) {
                    val day = week.getOrNull(i)
                    val view = if (day == null) View(context) else {
                        dayCell(day, day.date == today, day.date == selected, day === days.first(), locale)
                    }
                    addView(view, cell())
                }
            })
        }
    }

    private fun dayCell(day: Day, isToday: Boolean, isSelected: Boolean, isFirst: Boolean, locale: Locale): View =
        LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(2), 0, dp(2))
            // New/full moon days get their colour; today gets a thicker stroke (white unless it's also an event).
            if (isToday || day.event != null) {
                background = outline(day.event?.color ?: TODAY_OUTLINE, if (isToday) 1.75 else 1.0)
            }
            // Show the month on the first cell and on each 1st, so month changes are obvious.
            val text = if (day.date.dayOfMonth == 1 || isFirst) {
                "${day.date.month.getDisplayName(TextStyle.SHORT, locale)} ${day.date.dayOfMonth}"
            } else {
                day.date.dayOfMonth.toString()
            }
            addView(label(text, if (isSelected) Color.BLACK else if (isToday) TEXT else DIM).apply {
                if (isToday || isSelected) setTypeface(typeface, Typeface.BOLD)
                if (isSelected) {
                    background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(TEXT)
                    }
                    setPadding(dp(5), 0, dp(5), 0)
                }
            }, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            addView(ImageView(context).apply {
                setImageBitmap(day.thumb)
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(1)
                leftMargin = dp(6)
                rightMargin = dp(6)
            })
            setOnClickListener { onDayTapped?.invoke(day.date) }
            contentDescription = buildString {
                append("${day.date}: ")
                if (isToday) append("today, ")
                if (isSelected) append("selected, ")
                append(day.event?.label ?: day.phase.name)
                append(", ${(day.phase.illumination * 100).roundToInt()}% illuminated")
            }
        }

    private fun outline(color: Int, widthDp: Double) = GradientDrawable().apply {
        cornerRadius = dp(8).toFloat()
        setStroke(dp(widthDp), color)
    }

    private fun row() = LinearLayout(context).apply { orientation = HORIZONTAL }

    private fun cell() = LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply {
        setMargins(dp(1), dp(1), dp(1), dp(1))
    }

    private fun label(text: String, color: Int) = TextView(context).apply {
        this.text = text
        setTextColor(color)
        textSize = 9.5f
        gravity = Gravity.CENTER
        maxLines = 1
    }

    companion object {
        const val DAYS_AROUND = 14
        private val TEXT = Color.rgb(0xE8, 0xE4, 0xDA)
        private val DIM = Color.rgb(0x80, 0x88, 0x98)
        private val TODAY_OUTLINE = Color.rgb(0x9A, 0x96, 0x8E)

        /**
         * Blocking: decodes thumbnails for the days around [center]. Each day's thumbnail uses the
         * phase at the current time of day, so it matches the big moon when that day is viewed.
         */
        fun compute(context: Context, thumbPx: Int, center: LocalDate): List<Day> {
            val now = ZonedDateTime.now()
            val base = now.with(center)
            return (-DAYS_AROUND..DAYS_AROUND).map { offset ->
                val t = base.plusDays(offset.toLong())
                val phase = MoonPhase.at(t.toInstant().toEpochMilli())
                val date = t.toLocalDate()
                Day(date, phase, MoonFrames.load(context, phase, thumbPx), eventOn(date, now.zone))
            }
        }

        /**
         * New or full moon if the exact moment falls within [date] in local time: the elongation
         * (which only ever increases, ~12°/day) crosses 0° or 180° between this midnight and the next.
         */
        private fun eventOn(date: LocalDate, zone: ZoneId): Event? {
            val start = MoonPhase.at(date.atStartOfDay(zone).toInstant().toEpochMilli()).elongation
            val end = MoonPhase.at(date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()).elongation
            return when {
                end < start -> Event.NEW // wrapped past 360° → 0°
                start < 180.0 && end >= 180.0 -> Event.FULL
                else -> null
            }
        }
    }
}
