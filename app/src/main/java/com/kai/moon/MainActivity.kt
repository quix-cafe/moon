package com.kai.moon

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.LruCache
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong

class MainActivity : Activity() {

    private lateinit var image: ImageView
    private lateinit var info: TextView
    private lateinit var calendar: PhaseCalendar

    /** Image decoding happens here, in order, off the main thread. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    /** Which day is shown, relative to today. A horizontal drag changes it. */
    private var offsetDays = 0

    /** Thumbnails currently in the calendar, so moving the selection doesn't re-decode them. */
    private var calendarDays: List<PhaseCalendar.Day> = emptyList()
    private var calendarSelected: LocalDate? = null

    /** Decoded big-moon frames, so scrubbing back and forth doesn't re-decode. */
    private val frames = object : LruCache<Int, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private var shownFrame = -1
    /** The frame most recently asked for; older queued decodes are skipped. */
    private val wantedFrame = AtomicInteger(-1)

    // Drag-to-scrub state.
    private var downX = 0f
    private var downY = 0f
    private var scrubbing = false
    private var scrollingVertically = false
    /** Free-running scrub position (hours from now), ignoring any detent hold. */
    private var scrubHours = 0.0
    private var lastX = 0f
    /** While held in a detent: the event's offset in hours, and finger travel (px) since it caught. */
    private var detentHours: Double? = null
    private var detentTravel = 0f
    /** Days from today of the date last rendered, so releasing lands on the day you can see. */
    private var renderedDaysAway = 0
    private val touchSlop by lazy { ViewConfiguration.get(this).scaledTouchSlop }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        offsetDays = savedInstanceState?.getInt(KEY_OFFSET) ?: 0

        val pad = (24 * resources.displayMetrics.density).roundToInt()
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { if (offsetDays != 0) showDay(0) } // tap to come back to today
        }
        info = TextView(this).apply {
            setTextColor(TEXT)
            textSize = 14.4f // all three lines the same size; keeps text compact so the moon can be bigger
            gravity = Gravity.CENTER
            setPadding(0, pad, 0, pad)
        }
        calendar = PhaseCalendar(this).apply {
            onDayTapped = { date -> showDay(ChronoUnit.DAYS.between(LocalDate.now(), date).toInt()) }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setPadding(pad, pad, pad, pad)
            addView(image, LinearLayout.LayoutParams(0, 0))
            addView(info, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(calendar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = pad })
        }
        val scroll = ScrollView(this)
        // The moon takes whatever height the text and calendar leave free (so the page fits without
        // scrolling), never wider than the screen and never below MIN_MOON_DP (then the page scrolls).
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            // Natural heights of everything else; these don't depend on the moon's size, so no feedback loop.
            val others = content.paddingTop + content.paddingBottom +
                info.measuredHeight + calendar.measuredHeight + pad
            val free = scroll.height - scroll.paddingTop - scroll.paddingBottom - others
            val maxSize = content.width - content.paddingLeft - content.paddingRight
            val minSize = (MIN_MOON_DP * resources.displayMetrics.density).roundToInt()
            val size = free.coerceAtMost(maxSize).coerceAtLeast(minOf(minSize, maxSize))
            if (size > 0 && size != image.layoutParams.height) {
                content.post { image.layoutParams = LinearLayout.LayoutParams(size, size) }
            }
        }
        setContentView(scroll.apply {
            setBackgroundColor(Color.BLACK)
            clipToPadding = false
            addView(content, MATCH_PARENT, WRAP_CONTENT)
            // Android 15 draws edge-to-edge: keep content clear of the status and gesture bars.
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = if (Build.VERSION.SDK_INT >= 30) {
                    insets.getInsets(WindowInsets.Type.systemBars()).let { Rect(it.left, it.top, it.right, it.bottom) }
                } else {
                    @Suppress("DEPRECATION")
                    Rect(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                        insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
                }
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        })
    }

    /** Opened from the widget while the app was already running: always go back to today. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_TODAY, false)) {
            scrubbing = false
            offsetDays = 0 // onResume, which follows, renders it
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_OFFSET, offsetDays)
    }

    override fun onResume() {
        super.onResume()
        // Rebuild everything: the date may have rolled over while we were away.
        calendarDays = emptyList()
        showDay(offsetDays)
        val app = applicationContext
        worker.execute { MoonWidgetProvider.updateAll(app) }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    /**
     * A horizontal drag anywhere scrubs through time: from the middle of the screen to either edge
     * is a week (left = later, like pushing the timeline along), less any travel held by a detent
     * (see [scrubTo]). The moon stays put and updates as you drag; on release it lands on the day shown. Vertical drags and taps go to the views as usual.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                scrubbing = false
                scrollingVertically = false
                detentHours = null
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = ev.x - downX
                val dy = ev.y - downY
                if (!scrubbing && !scrollingVertically) {
                    if (abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        scrubbing = true
                        lastX = ev.x // start from here so the moon doesn't jump by the slop
                        scrubHours = offsetDays * 24.0
                        // Tell the views the touch is ours now (no tap, no scroll).
                        val cancel = MotionEvent.obtain(ev).apply { action = MotionEvent.ACTION_CANCEL }
                        super.dispatchTouchEvent(cancel)
                        cancel.recycle()
                    } else if (abs(dy) > touchSlop) {
                        scrollingVertically = true
                    }
                }
                if (scrubbing) {
                    val step = ev.x - lastX
                    lastX = ev.x
                    render(scrubTo(step), recenterCalendar = false)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (scrubbing) {
                scrubbing = false
                showDay(renderedDaysAway)
                return true
            }
        }
        return super.dispatchTouchEvent(ev)
    }

    /**
     * Advances the scrub by a finger movement of [stepPx] and returns the hours-from-now to show.
     * New and full moons act like a detent in a dial: coming within [DETENT_CAPTURE_HOURS] (or
     * jumping over one) snaps onto it with a haptic click, and it then holds until the finger has
     * pushed [DETENT_ESCAPE_DP] further, popping out on that side.
     */
    private fun scrubTo(stepPx: Float): Double {
        detentHours?.let { held ->
            detentTravel += stepPx
            val escapePx = DETENT_ESCAPE_DP * resources.displayMetrics.density
            if (abs(detentTravel) < escapePx) return held
            // Pop out just beyond the capture zone, on the side being pushed toward (left = later).
            val direction = if (detentTravel < 0) 1 else -1
            scrubHours = held + direction * (DETENT_CAPTURE_HOURS + 0.5)
            detentHours = null
            return scrubHours
        }

        val before = scrubHours
        val halfWidth = window.decorView.width / 2f
        scrubHours -= stepPx / halfWidth * 7 * 24
        val now = System.currentTimeMillis()
        val middle = now + ((before + scrubHours) / 2 * HOUR_MS).roundToLong()
        val event = (MoonPhase.nearestNewOrFull(middle).first - now) / HOUR_MS
        val crossed = (before - event) * (scrubHours - event) < 0
        if (crossed || abs(scrubHours - event) < DETENT_CAPTURE_HOURS) {
            detentHours = event
            detentTravel = 0f
            detentClick()
            return event
        }
        return scrubHours
    }

    /**
     * A "ka-chunk" for the detent: a full-strength CLICK then a softer THUD (~200ms), as touch
     * feedback (so it follows the system haptics setting). Falls back to the system long-press haptic.
     */
    private fun detentClick() {
        if (Build.VERSION.SDK_INT >= 33) {
            val vibrator = getSystemService(VibratorManager::class.java)?.defaultVibrator
            val click = VibrationEffect.Composition.PRIMITIVE_CLICK
            val thud = VibrationEffect.Composition.PRIMITIVE_THUD
            if (vibrator != null && vibrator.areAllPrimitivesSupported(click, thud)) {
                val effect = VibrationEffect.startComposition()
                    .addPrimitive(click, 1f)
                    .addPrimitive(thud, DETENT_THUD_STRENGTH)
                    .compose()
                vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_TOUCH))
                return
            }
        }
        window.decorView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
    }

    /** Shows the moon [offset] whole days from today, at the current time of day. */
    private fun showDay(offset: Int) {
        offsetDays = offset
        render(offset * 24.0, recenterCalendar = true)
    }

    /** Shows the moon [offsetHours] from now: frame, text, and the calendar's selected day. */
    private fun render(offsetHours: Double, recenterCalendar: Boolean) {
        val today = LocalDate.now()
        val moment = ZonedDateTime.now().plusMinutes((offsetHours * 60).roundToLong())
        val selected = moment.toLocalDate()
        val phase = MoonPhase.at(moment.toInstant().toEpochMilli())
        val daysAway = ChronoUnit.DAYS.between(today, selected).toInt()
        renderedDaysAway = daysAway

        info.text = describe(phase, selected, daysAway)
        image.contentDescription = "${phase.name} on $selected. Drag sideways to change the day" +
            if (daysAway != 0) "; tap to return to today" else ""
        showFrame(MoonFrames.indexFor(phase))

        // Move the calendar's marker; re-centre (which decodes thumbnails) only when settled and off-grid.
        val range = calendar.range
        if (calendarDays.isNotEmpty() && range != null && selected in range) {
            if (selected != calendarSelected) {
                calendarSelected = selected
                calendar.bind(calendarDays, today, selected)
            }
        } else if (recenterCalendar) {
            val app = applicationContext
            val thumbPx = resources.displayMetrics.widthPixels / 7
            val center = if (calendarDays.isEmpty() && abs(daysAway) <= PhaseCalendar.DAYS_AROUND) today else selected
            worker.execute {
                val days = PhaseCalendar.compute(app, thumbPx, center)
                runOnUiThread {
                    if (isDestroyed) return@runOnUiThread
                    calendarDays = days
                    calendarSelected = today.plusDays(offsetDays.toLong())
                    calendar.bind(days, today, calendarSelected!!)
                }
            }
        }
    }

    /** Puts frame [index] in the big moon, from cache or decoded in the background (latest request wins). */
    private fun showFrame(index: Int) {
        if (index == shownFrame) return
        shownFrame = index
        frames.get(index)?.let { image.setImageBitmap(it); return }
        wantedFrame.set(index)
        val app = applicationContext
        worker.execute {
            if (wantedFrame.get() != index) return@execute // the drag has already moved on
            val bitmap = MoonFrames.load(app, index, 640)
            frames.put(index, bitmap)
            runOnUiThread { if (!isDestroyed && shownFrame == index) image.setImageBitmap(bitmap) }
        }
    }

    /** "Today · Fri, Nov 13" / "Tue, Nov 17 · in 4 days", then phase name and stats. Always three lines, so the layout doesn't jump. */
    private fun describe(phase: MoonPhase, date: LocalDate, daysAway: Int): CharSequence {
        val day = date.format(DateTimeFormatter.ofPattern("EEE, MMM d"))
        val dateLine = when (daysAway) {
            0 -> "Today · $day"
            1 -> "Tomorrow · $day"
            -1 -> "Yesterday · $day"
            else -> if (daysAway > 0) "$day · in $daysAway days" else "$day · ${-daysAway} days ago"
        }
        return SpannableStringBuilder().apply {
            append(dateLine, ForegroundColorSpan(DIM), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append("\n${phase.name}\n")
            append("${(phase.illumination * 100).roundToInt()}% illuminated · " +
                "day ${"%.1f".format(phase.ageDays)} of ${"%.1f".format(MoonPhase.SYNODIC_MONTH)}")
        }
    }

    companion object {
        /** Set by the widget's tap: show today even if the app was left on another day. */
        const val EXTRA_TODAY = "com.kai.moon.TODAY"
        private const val MIN_MOON_DP = 160
        /** How close (in scrub time) a new/full moon pulls you in. */
        private const val DETENT_CAPTURE_HOURS = 8.0
        /** How far the finger must push to leave a detent once caught. */
        private const val DETENT_ESCAPE_DP = 48
        private const val DETENT_THUD_STRENGTH = 0.6f // 0..1, the tail after the full-strength click
        private const val HOUR_MS = 3_600_000.0
        private const val KEY_OFFSET = "offset_days"
        private val TEXT = Color.rgb(0xE8, 0xE4, 0xDA)
        private val DIM = Color.rgb(0x80, 0x88, 0x98)
    }
}
