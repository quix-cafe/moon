package com.kai.moon

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.VibratorManager
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.animation.AccelerateInterpolator
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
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

    private enum class Tab { MOON, SUN }
    private enum class TabAnimStyle(val label: String) {
        FLIP_FADE("Flip + Fade"),
        FLIP("Card Flip"),
        FADE("Crossfade"),
    }

    private var activeTab = Tab.MOON
    private var tabAnimStyle = TabAnimStyle.FLIP_FADE
    private var tabAnimDurationMs = DEFAULT_ANIM_MS

    // Static top date header shared across tab flips.
    private lateinit var dateHeader: TextView

    // Moon tab views.
    private lateinit var moonScroll: ScrollView
    private lateinit var moonContainer: FrameLayout
    private lateinit var image: ImageView
    private lateinit var levelsGear: TextView
    private lateinit var info: TextView
    private lateinit var calendar: PhaseCalendar

    // Sun tab views.
    private lateinit var sunScroll: ScrollView
    private lateinit var sunDome: SunDomeView
    private lateinit var sunInfo: TextView
    private lateinit var sunTimeLabel: TextView
    private lateinit var timeSeek: SeekBar
    private lateinit var sunNowBtn: TextView
    private lateinit var solarChart: SolarChartView

    // Bottom tab bar views.
    private lateinit var tabBar: LinearLayout
    private lateinit var moonTabBtn: TextView
    private lateinit var sunTabBtn: TextView

    /** Image decoding happens here, in order, off the main thread. */
    private val worker: ExecutorService = Executors.newSingleThreadExecutor()

    /** Which day is shown on the Moon tab, relative to today. A horizontal drag changes it. */
    private var offsetDays = 0

    // Sun tab state (ZIP 19104, America/New_York).
    private var sunDate: LocalDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
    private var sunMinuteOfDay: Int = currentMinuteInZone()
    private var sunFollowNow = true
    private var cachedSunYear = -1
    private var cachedYearSummaries: List<SunPosition.DaySummary> = emptyList()
    private var cachedSeasons: List<SunPosition.SeasonDate> = emptyList()
    private var cachedSummerPath: List<SunPosition> = emptyList()
    private var cachedWinterPath: List<SunPosition> = emptyList()
    private var cachedDayPathDate: LocalDate? = null
    private var cachedDayPath: List<SunPosition> = emptyList()
    private var updatingSeekBar = false
    private var lastSnappedSolarMark: Int? = null

    /** Thumbnails currently in the calendar, so moving the selection doesn't re-decode them. */
    private var calendarDays: List<PhaseCalendar.Day> = emptyList()
    private var calendarSelected: LocalDate? = null

    // Latest formatted date line for each tab so the static header updates smoothly on switch.
    private var moonDateLine: String = ""
    private var sunDateLine: String = ""

    /** Decoded big-moon frames, so scrubbing back and forth doesn't re-decode. */
    private val frames = object : LruCache<Int, Bitmap>(32 * 1024 * 1024) {
        override fun sizeOf(key: Int, value: Bitmap) = value.byteCount
    }
    private var shownFrame = -1
    /** The frame most recently asked for; older queued decodes are skipped. */
    private val wantedFrame = AtomicInteger(-1)

    // Drag-to-scrub state (Moon tab).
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
        loadTabAnimPrefs()
        offsetDays = savedInstanceState?.getInt(KEY_OFFSET) ?: 0
        activeTab = if (savedInstanceState?.getString(KEY_TAB) == Tab.SUN.name) Tab.SUN else Tab.MOON
        savedInstanceState?.let { state ->
            if (state.containsKey(KEY_SUN_DAY)) {
                sunDate = LocalDate.ofEpochDay(state.getLong(KEY_SUN_DAY))
                sunMinuteOfDay = state.getInt(KEY_SUN_MIN, currentMinuteInZone())
                sunFollowNow = state.getBoolean(KEY_SUN_NOW, true)
            }
        }

        val density = resources.displayMetrics.density
        val pad = (20 * density).roundToInt()
        val smallPad = (10 * density).roundToInt()

        dateHeader = TextView(this).apply {
            setTextColor(DIM)
            textSize = 14.0f
            gravity = Gravity.CENTER
            setPadding(pad, smallPad, pad, (2 * density).roundToInt())
            setOnClickListener {
                if (activeTab == Tab.MOON) {
                    if (offsetDays != 0) showDay(0)
                } else {
                    sunFollowNow = true
                    sunDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
                    sunMinuteOfDay = currentMinuteInZone()
                    renderSun()
                }
            }
        }

        moonScroll = buildMoonPage(pad, smallPad, density)
        sunScroll = buildSunPage(pad, smallPad, density)

        val camDist = 3200f * density
        moonScroll.cameraDistance = camDist
        sunScroll.cameraDistance = camDist

        val pages = FrameLayout(this).apply {
            addView(moonScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(sunScroll, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }

        val divider = View(this).apply {
            setBackgroundColor(Color.rgb(0x1E, 0x22, 0x2E))
        }

        moonTabBtn = buildTabButton("☾  Moon") { selectTab(Tab.MOON) }
        sunTabBtn = buildTabButton("☀  Sun") { selectTab(Tab.SUN) }
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setBackgroundColor(Color.BLACK)
            addView(moonTabBtn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
            addView(sunTabBtn, LinearLayout.LayoutParams(0, MATCH_PARENT, 1f))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            addView(dateHeader, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(pages, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(divider, LinearLayout.LayoutParams(MATCH_PARENT, (1 * density).roundToInt().coerceAtLeast(1)))
            addView(tabBar, LinearLayout.LayoutParams(MATCH_PARENT, (52 * density).roundToInt()))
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
        }
        setContentView(root)
        applyTabUi(animate = false)
    }

    private fun buildMoonPage(pad: Int, smallPad: Int, density: Float): ScrollView {
        info = TextView(this).apply {
            setTextColor(TEXT)
            textSize = 14.0f // matches Sun tab subheader for visual alignment across flips
            gravity = Gravity.CENTER
            setPadding(0, (2 * density).roundToInt(), 0, smallPad)
        }
        image = ImageView(this).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setOnClickListener { if (offsetDays != 0) showDay(0) } // tap to come back to today
        }
        val gearSize = (36 * density).roundToInt()
        levelsGear = TextView(this).apply {
            text = "⚙"
            textSize = 18f
            setTextColor(Color.argb(185, 0x9A, 0xA2, 0xB2))
            gravity = Gravity.CENTER
            contentDescription = "Adjust moon levels and contrast"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(135, 0x16, 0x1A, 0x24))
                setStroke((1 * density).roundToInt().coerceAtLeast(1), Color.argb(80, 0x90, 0x98, 0xA8))
            }
            setOnClickListener { showLevelsDialog() }
        }
        moonContainer = FrameLayout(this).apply {
            addView(image, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
            addView(levelsGear, FrameLayout.LayoutParams(gearSize, gearSize, Gravity.BOTTOM or Gravity.END).apply {
                val m = (6 * density).roundToInt()
                setMargins(m, m, m, m)
            })
        }
        calendar = PhaseCalendar(this).apply {
            onDayTapped = { date -> showDay(ChronoUnit.DAYS.between(LocalDate.now(), date).toInt()) }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, 0, pad, smallPad)
            addView(info, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(moonContainer, LinearLayout.LayoutParams(0, 0))
            addView(calendar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = smallPad })
        }
        val scroll = ScrollView(this)
        // The moon takes whatever height the header and compact calendar leave free.
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val others = content.paddingTop + content.paddingBottom +
                info.measuredHeight + calendar.measuredHeight + smallPad
            val free = scroll.height - scroll.paddingTop - scroll.paddingBottom - others
            val maxSize = content.width - content.paddingLeft - content.paddingRight
            val minSize = (MIN_MOON_DP * density).roundToInt()
            val size = free.coerceAtMost(maxSize).coerceAtLeast(minOf(minSize, maxSize))
            if (size > 0 && size != moonContainer.layoutParams.height) {
                content.post { moonContainer.layoutParams = LinearLayout.LayoutParams(size, size) }
            }
        }
        return scroll.apply {
            setBackgroundColor(Color.BLACK)
            clipToPadding = false
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun buildSunPage(pad: Int, smallPad: Int, density: Float): ScrollView {
        sunInfo = TextView(this).apply {
            setTextColor(TEXT)
            textSize = 14.0f
            gravity = Gravity.CENTER
            setPadding(0, (2 * density).roundToInt(), 0, smallPad)
            setOnClickListener {
                // Tap subheader to return to today & current time.
                sunFollowNow = true
                sunDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
                sunMinuteOfDay = currentMinuteInZone()
                renderSun()
            }
        }
        sunDome = SunDomeView(this)
        sunTimeLabel = TextView(this).apply {
            setTextColor(Color.rgb(0xF5, 0xB8, 0x41))
            textSize = 13.0f
            gravity = Gravity.CENTER
            setPadding(0, (12 * density).roundToInt(), 0, (4 * density).roundToInt())
            setOnClickListener {
                sunFollowNow = true
                sunMinuteOfDay = currentMinuteInZone()
                renderSun()
            }
        }
        timeSeek = SeekBar(this).apply {
            max = 1439
            progress = sunMinuteOfDay
            splitTrack = false
            thumb = makeThumb(density, 22f, Color.rgb(0xF5, 0xB8, 0x41))
            progressTintList = ColorStateList.valueOf(Color.rgb(0xF5, 0xB8, 0x41))
            progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(0x2A, 0x30, 0x40))
            setPadding((12 * density).roundToInt(), (6 * density).roundToInt(), (12 * density).roundToInt(), (6 * density).roundToInt())
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser && !updatingSeekBar) {
                        sunFollowNow = false
                        val snapped = snapTimeToSolarMark(progress)
                        if (snapped != null) {
                            if (snapped != lastSnappedSolarMark) {
                                lastSnappedSolarMark = snapped
                                detentClick()
                            }
                            sunMinuteOfDay = snapped
                            updatingSeekBar = true
                            seekBar?.progress = snapped
                            updatingSeekBar = false
                        } else {
                            lastSnappedSolarMark = null
                            sunMinuteOfDay = progress
                        }
                        renderSun()
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar?) {
                    lastSnappedSolarMark = null
                }
                override fun onStopTrackingTouch(seekBar: SeekBar?) {
                    lastSnappedSolarMark = null
                }
            })
        }
        solarChart = SolarChartView(this).apply {
            onDaySelected = { newDate ->
                sunFollowNow = false
                sunDate = newDate
                renderSun()
            }
            onSeasonDetent = { detentClick() }
        }
        sunNowBtn = TextView(this).apply {
            text = "Now"
            textSize = 12.5f
            setTextColor(Color.rgb(0xF5, 0xB8, 0x41))
            gravity = Gravity.CENTER
            val hPad = (18 * density).roundToInt()
            val vPad = (6 * density).roundToInt()
            setPadding(hPad, vPad, hPad, vPad)
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(Color.argb(140, 0x16, 0x1A, 0x24))
                setStroke((1 * density).roundToInt().coerceAtLeast(1), Color.argb(110, 0xF5, 0xB8, 0x41))
            }
            setOnClickListener {
                sunFollowNow = true
                sunDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
                sunMinuteOfDay = currentMinuteInZone()
                renderSun()
            }
        }

        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(pad, 0, pad, smallPad)
            addView(sunInfo, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(sunDome, LinearLayout.LayoutParams(MATCH_PARENT, 0))
            addView(solarChart, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = smallPad
            })
            addView(sunTimeLabel, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(timeSeek, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                topMargin = (2 * density).roundToInt()
            })
            addView(sunNowBtn, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply {
                topMargin = (6 * density).roundToInt()
            })
        }
        val scroll = ScrollView(this)
        content.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            val others = content.paddingTop + content.paddingBottom +
                sunInfo.measuredHeight + smallPad + solarChart.measuredHeight +
                sunTimeLabel.measuredHeight + (2 * density).roundToInt() + timeSeek.measuredHeight +
                (6 * density).roundToInt() + sunNowBtn.measuredHeight
            val free = scroll.height - scroll.paddingTop - scroll.paddingBottom - others
            val maxW = content.width - content.paddingLeft - content.paddingRight
            val minSize = (220 * density).roundToInt()
            val size = free.coerceAtMost(maxW).coerceAtLeast(minOf(minSize, maxW))
            if (size > 0 && size != sunDome.layoutParams.height) {
                content.post { sunDome.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, size) }
            }
        }
        return scroll.apply {
            setBackgroundColor(Color.BLACK)
            clipToPadding = false
            addView(content, MATCH_PARENT, WRAP_CONTENT)
        }
    }

    private fun buildTabButton(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 14.5f
        gravity = Gravity.CENTER
        setOnClickListener { onClick() }
    }

    private fun selectTab(tab: Tab) {
        if (activeTab == tab) return
        activeTab = tab
        if (tab == Tab.SUN) renderSun()
        applyTabUi(animate = true)
    }

    /**
     * Switches between Moon and Sun tabs with a tangible two-half 3D card flip spinning on center
     * (solid faces, subtle depth scale, and a light settle overshoot — no crossfade).
     */
    private fun applyTabUi(animate: Boolean) {
        val moonActive = activeTab == Tab.MOON
        moonTabBtn.setTextColor(if (moonActive) TEXT else DIM)
        moonTabBtn.setTypeface(null, if (moonActive) Typeface.BOLD else Typeface.NORMAL)
        sunTabBtn.setTextColor(if (!moonActive) Color.rgb(0xF5, 0xB8, 0x41) else DIM)
        sunTabBtn.setTypeface(null, if (!moonActive) Typeface.BOLD else Typeface.NORMAL)
        updateStaticDateHeader()

        moonScroll.animate().cancel()
        sunScroll.animate().cancel()

        if (!animate) {
            moonScroll.visibility = if (moonActive) View.VISIBLE else View.GONE
            sunScroll.visibility = if (!moonActive) View.VISIBLE else View.GONE
            resetFlipState(moonScroll)
            resetFlipState(sunScroll)
            return
        }

        val incoming = if (moonActive) moonScroll else sunScroll
        val outgoing = if (moonActive) sunScroll else moonScroll
        val dir = if (moonActive) 1f else -1f

        val pw = outgoing.width.takeIf { it > 0 }?.toFloat() ?: resources.displayMetrics.widthPixels.toFloat()
        val ph = outgoing.height.takeIf { it > 0 }?.toFloat() ?: (resources.displayMetrics.heightPixels * 0.7f)
        outgoing.pivotX = pw / 2f
        outgoing.pivotY = ph / 2f
        incoming.pivotX = pw / 2f
        incoming.pivotY = ph / 2f

        val total = tabAnimDurationMs.toLong().coerceIn(80L, 600L)

        when (tabAnimStyle) {
            TabAnimStyle.FADE -> {
                outgoing.visibility = View.VISIBLE
                resetFlipState(outgoing)
                outgoing.animate()
                    .alpha(0f)
                    .setDuration(total)
                    .setInterpolator(DecelerateInterpolator())
                    .withEndAction {
                        if ((outgoing === moonScroll && activeTab != Tab.MOON) ||
                            (outgoing === sunScroll && activeTab != Tab.SUN)
                        ) {
                            outgoing.visibility = View.GONE
                            resetFlipState(outgoing)
                        }
                    }
                    .start()

                incoming.visibility = View.VISIBLE
                resetFlipState(incoming)
                incoming.alpha = 0f
                incoming.animate()
                    .alpha(1f)
                    .setDuration(total)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            }
            TabAnimStyle.FLIP_FADE -> {
                val outDur = (total * 0.55f).toLong().coerceAtLeast(50L)
                val inDelay = (total * 0.30f).toLong()
                val inDur = (total * 0.70f).toLong().coerceAtLeast(60L)

                outgoing.visibility = View.VISIBLE
                resetFlipState(outgoing)
                outgoing.animate()
                    .rotationY(dir * 90f)
                    .scaleX(0.92f)
                    .scaleY(0.92f)
                    .alpha(0f)
                    .setDuration(outDur)
                    .setInterpolator(AccelerateInterpolator(1.4f))
                    .withEndAction {
                        if ((outgoing === moonScroll && activeTab != Tab.MOON) ||
                            (outgoing === sunScroll && activeTab != Tab.SUN)
                        ) {
                            outgoing.visibility = View.GONE
                            resetFlipState(outgoing)
                        }
                    }
                    .start()

                incoming.visibility = View.VISIBLE
                resetFlipState(incoming)
                incoming.alpha = 0f
                incoming.rotationY = -dir * 90f
                incoming.scaleX = 0.92f
                incoming.scaleY = 0.92f
                incoming.animate()
                    .rotationY(0f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .alpha(1f)
                    .setStartDelay(inDelay)
                    .setDuration(inDur)
                    .setInterpolator(DecelerateInterpolator(1.5f))
                    .start()
            }
            TabAnimStyle.FLIP -> {
                val half1 = (total * 0.45f).toLong().coerceAtLeast(45L)
                val half2 = (total * 0.55f).toLong().coerceAtLeast(55L)

                incoming.visibility = View.INVISIBLE
                outgoing.visibility = View.VISIBLE
                resetFlipState(outgoing)
                outgoing.animate()
                    .rotationY(dir * 90f)
                    .scaleX(0.90f)
                    .scaleY(0.90f)
                    .setDuration(half1)
                    .setInterpolator(AccelerateInterpolator(1.6f))
                    .withEndAction {
                        outgoing.visibility = View.GONE
                        resetFlipState(outgoing)

                        incoming.visibility = View.VISIBLE
                        incoming.alpha = 1f
                        incoming.rotationY = -dir * 90f
                        incoming.scaleX = 0.90f
                        incoming.scaleY = 0.90f
                        incoming.animate()
                            .rotationY(0f)
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(half2)
                            .setInterpolator(OvershootInterpolator(0.5f))
                            .start()
                    }
                    .start()
            }
        }
    }

    private fun resetFlipState(v: View) {
        v.alpha = 1f
        v.rotationY = 0f
        v.scaleX = 1f
        v.scaleY = 1f
    }

    private fun updateStaticDateHeader() {
        dateHeader.text = if (activeTab == Tab.MOON) moonDateLine else sunDateLine
    }

    /** Opens a bottom-anchored live levels/contrast panel so the moon above stays visible. */
    private fun showLevelsDialog() {
        val density = resources.displayMetrics.density
        val pad = (18 * density).roundToInt()
        var current = MoonLevels.load(this)

        lateinit var blackVal: TextView
        lateinit var gammaVal: TextView
        lateinit var contrastVal: TextView
        lateinit var blackSeek: SeekBar
        lateinit var gammaSeek: SeekBar
        lateinit var contrastSeek: SeekBar

        fun updateLabels(l: MoonLevels) {
            blackVal.text = "${l.blackPoint}"
            gammaVal.text = "%.2f".format(l.gamma)
            contrastVal.text = "%.2f".format(l.contrast)
        }

        fun applyLive(l: MoonLevels, syncAll: Boolean) {
            current = l
            updateLabels(l)
            MoonLevels.save(this, l)
            reloadMoonForLevels(refreshCalendarAndWidget = syncAll)
        }

        fun sliderRow(
            title: String,
            maxVal: Int,
            initial: Int,
            onValueLabel: (TextView) -> Unit,
            onSeekBar: (SeekBar) -> Unit,
            onChange: (Int, Boolean) -> Unit,
        ): LinearLayout {
            val valText = TextView(this).apply {
                setTextColor(Color.rgb(0xC8, 0xC4, 0xB8))
                textSize = 12.5f
            }
            onValueLabel(valText)
            val header = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(TextView(this@MainActivity).apply {
                    text = title
                    setTextColor(TEXT)
                    textSize = 13f
                }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
                addView(valText, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
            }
            val bar = SeekBar(this).apply {
                max = maxVal
                progress = initial
                splitTrack = false
                thumb = makeThumb(density, 28f, TEXT)
                progressTintList = ColorStateList.valueOf(TEXT)
                progressBackgroundTintList = ColorStateList.valueOf(Color.rgb(0x2E, 0x34, 0x44))
                val hPad = (14 * density).roundToInt()
                val vPad = (8 * density).roundToInt()
                setPadding(hPad, vPad, hPad, vPad)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                        if (fromUser) onChange(progress, false)
                    }
                    override fun onStartTrackingTouch(seekBar: SeekBar?) {}
                    override fun onStopTrackingTouch(seekBar: SeekBar?) {
                        onChange(progress, true)
                    }
                })
            }
            onSeekBar(bar)
            return LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(0, (6 * density).roundToInt(), 0, (4 * density).roundToInt())
                addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
                addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, (14 * density).roundToInt(), pad, (10 * density).roundToInt())
            background = GradientDrawable().apply {
                cornerRadius = 16 * density
                setColor(Color.rgb(0x12, 0x15, 0x1F))
                setStroke((1 * density).roundToInt().coerceAtLeast(1), Color.argb(90, 0x80, 0x88, 0x98))
            }
        }

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(this@MainActivity).apply {
                text = "Moon Levels (App & Widget)"
                setTextColor(TEXT)
                textSize = 14.5f
                setTypeface(null, Typeface.BOLD)
            }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        }
        container.addView(titleRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = (6 * density).roundToInt()
        })

        // Black point: 0..80
        container.addView(sliderRow(
            title = "Black point",
            maxVal = 80,
            initial = current.blackPoint.coerceIn(0, 80),
            onValueLabel = { blackVal = it },
            onSeekBar = { blackSeek = it },
        ) { p, done -> applyLive(current.copy(blackPoint = p), done) })

        // Gamma: 0.50..2.00 mapped to 0..150
        container.addView(sliderRow(
            title = "Midtones (gamma)",
            maxVal = 150,
            initial = ((current.gamma - 0.5f) * 100f).roundToInt().coerceIn(0, 150),
            onValueLabel = { gammaVal = it },
            onSeekBar = { gammaSeek = it },
        ) { p, done -> applyLive(current.copy(gamma = 0.5f + p / 100f), done) })

        // Contrast: 0.60..2.00 mapped to 0..140
        container.addView(sliderRow(
            title = "Contrast",
            maxVal = 140,
            initial = ((current.contrast - 0.6f) * 100f).roundToInt().coerceIn(0, 140),
            onValueLabel = { contrastVal = it },
            onSeekBar = { contrastSeek = it },
        ) { p, done -> applyLive(current.copy(contrast = 0.6f + p / 100f), done) })

        // Divider + Tab Animation settings.
        container.addView(View(this).apply {
            setBackgroundColor(Color.argb(60, 0x80, 0x88, 0x98))
        }, LinearLayout.LayoutParams(MATCH_PARENT, (1 * density).roundToInt().coerceAtLeast(1)).apply {
            topMargin = (8 * density).roundToInt()
            bottomMargin = (8 * density).roundToInt()
        })

        container.addView(TextView(this).apply {
            text = "Tab Animation"
            setTextColor(TEXT)
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = (6 * density).roundToInt()
        })

        val styleButtons = mutableMapOf<TabAnimStyle, TextView>()
        fun refreshStylePills() {
            for ((style, tv) in styleButtons) {
                val active = style == tabAnimStyle
                tv.setTextColor(if (active) Color.BLACK else TEXT)
                tv.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
                tv.background = GradientDrawable().apply {
                    cornerRadius = 14 * density
                    setColor(if (active) TEXT else Color.rgb(0x1C, 0x20, 0x2E))
                }
            }
        }
        val styleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (style in TabAnimStyle.values()) {
                val btn = TextView(this@MainActivity).apply {
                    text = style.label
                    textSize = 12f
                    gravity = Gravity.CENTER
                    setPadding((8 * density).roundToInt(), (7 * density).roundToInt(), (8 * density).roundToInt(), (7 * density).roundToInt())
                    setOnClickListener {
                        tabAnimStyle = style
                        saveTabAnimPrefs()
                        refreshStylePills()
                    }
                }
                styleButtons[style] = btn
                addView(btn, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
                    val m = (3 * density).roundToInt()
                    setMargins(m, 0, m, 0)
                })
            }
        }
        refreshStylePills()
        container.addView(styleRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = (4 * density).roundToInt()
        })

        lateinit var speedVal: TextView
        lateinit var speedSeek: SeekBar
        container.addView(sliderRow(
            title = "Flip duration",
            maxVal = 370, // 80..450 ms
            initial = (tabAnimDurationMs - 80).coerceIn(0, 370),
            onValueLabel = { speedVal = it },
            onSeekBar = { speedSeek = it },
        ) { p, _ ->
            tabAnimDurationMs = 80 + p
            speedVal.text = "${tabAnimDurationMs} ms"
            saveTabAnimPrefs()
        })
        speedVal.text = "${tabAnimDurationMs} ms"

        updateLabels(current)

        val dialog = AlertDialog.Builder(this)
            .setView(container)
            .create()

        val btnRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            setPadding(0, (8 * density).roundToInt(), 0, 0)
            val resetBtn = TextView(this@MainActivity).apply {
                text = "Reset"
                setTextColor(DIM)
                textSize = 14f
                setPadding((14 * density).roundToInt(), (8 * density).roundToInt(), (14 * density).roundToInt(), (8 * density).roundToInt())
                setOnClickListener {
                    val def = MoonLevels()
                    blackSeek.progress = def.blackPoint
                    gammaSeek.progress = ((def.gamma - 0.5f) * 100f).roundToInt()
                    contrastSeek.progress = ((def.contrast - 0.6f) * 100f).roundToInt()
                    tabAnimStyle = TabAnimStyle.FLIP_FADE
                    tabAnimDurationMs = DEFAULT_ANIM_MS
                    speedSeek.progress = (tabAnimDurationMs - 80).coerceIn(0, 370)
                    speedVal.text = "${tabAnimDurationMs} ms"
                    saveTabAnimPrefs()
                    refreshStylePills()
                    applyLive(def, syncAll = true)
                }
            }
            val doneBtn = TextView(this@MainActivity).apply {
                text = "Done"
                setTextColor(TEXT)
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setPadding((14 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt(), (8 * density).roundToInt())
                setOnClickListener { dialog.dismiss() }
            }
            addView(resetBtn)
            addView(doneBtn)
        }
        container.addView(btnRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        dialog.setOnDismissListener {
            reloadMoonForLevels(refreshCalendarAndWidget = true)
        }
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawableResource(android.R.color.transparent)
            setGravity(Gravity.BOTTOM)
            setDimAmount(0.18f)
        }
    }

    private fun reloadMoonForLevels(refreshCalendarAndWidget: Boolean) {
        frames.evictAll()
        shownFrame = -1
        if (refreshCalendarAndWidget) {
            calendarDays = emptyList()
            showDay(offsetDays)
            val app = applicationContext
            worker.execute { MoonWidgetProvider.updateAll(app) }
        } else {
            render(offsetDays * 24.0, recenterCalendar = false)
        }
    }

    /** Opened from the widget while the app was already running: always go back to today on Moon. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_TODAY, false)) {
            scrubbing = false
            offsetDays = 0 // onResume, which follows, renders it
            activeTab = Tab.MOON
            applyTabUi(animate = false)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(KEY_OFFSET, offsetDays)
        outState.putString(KEY_TAB, activeTab.name)
        outState.putLong(KEY_SUN_DAY, sunDate.toEpochDay())
        outState.putInt(KEY_SUN_MIN, sunMinuteOfDay)
        outState.putBoolean(KEY_SUN_NOW, sunFollowNow)
    }

    override fun onResume() {
        super.onResume()
        // Rebuild everything: the date may have rolled over while we were away.
        calendarDays = emptyList()
        showDay(offsetDays)
        if (sunFollowNow) {
            sunDate = LocalDate.now(SunPosition.DEFAULT_ZONE)
            sunMinuteOfDay = currentMinuteInZone()
        }
        renderSun()
        val app = applicationContext
        worker.execute { MoonWidgetProvider.updateAll(app) }
    }

    override fun onDestroy() {
        super.onDestroy()
        worker.shutdownNow()
    }

    /**
     * On the Moon tab, a horizontal drag anywhere above the tab bar scrubs through time.
     * On the Sun tab, touches go directly to the 3D dome, time slider, and yearly solar chart.
     */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (activeTab != Tab.MOON) {
            scrubbing = false
            return super.dispatchTouchEvent(ev)
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = ev.x
                downY = ev.y
                scrubbing = false
                // Don't start scrubbing if the touch begins on the bottom tab bar.
                scrollingVertically = ev.rawY >= tabBarTopOnScreen()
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

    private fun tabBarTopOnScreen(): Float {
        val loc = IntArray(2)
        tabBar.getLocationOnScreen(loc)
        return loc[1].toFloat()
    }

    private fun ensureSunYearCache(year: Int) {
        if (cachedSunYear == year) return
        cachedSunYear = year
        cachedYearSummaries = SunPosition.yearSummaries(year)
        cachedSeasons = SunPosition.seasons(year)
        val summerDate = cachedSeasons.first { it.event == SunPosition.SeasonEvent.SUMMER_SOLSTICE }.date
        val winterDate = cachedSeasons.first { it.event == SunPosition.SeasonEvent.WINTER_SOLSTICE }.date
        cachedSummerPath = SunPosition.dailyPath(summerDate)
        cachedWinterPath = SunPosition.dailyPath(winterDate)
    }

    private fun renderSun() {
        ensureSunYearCache(sunDate.year)
        if (cachedDayPathDate != sunDate) {
            cachedDayPathDate = sunDate
            cachedDayPath = SunPosition.dailyPath(sunDate)
        }

        val zone = SunPosition.DEFAULT_ZONE
        val today = LocalDate.now(zone)
        val hour = sunMinuteOfDay / 60
        val minute = sunMinuteOfDay % 60
        val moment = sunDate.atTime(hour, minute).atZone(zone)
        val sun = SunPosition.at(moment.toInstant().toEpochMilli())
        val summary = cachedYearSummaries[(sunDate.dayOfYear - 1).coerceIn(0, cachedYearSummaries.lastIndex)]
        val seasonMatch = cachedSeasons.firstOrNull { it.date == sunDate }

        sunDome.setData(sun, cachedDayPath, cachedSummerPath, cachedWinterPath)

        updatingSeekBar = true
        timeSeek.progress = sunMinuteOfDay
        updatingSeekBar = false

        val hourFrac = sunMinuteOfDay / 60.0
        solarChart.setData(cachedYearSummaries, cachedSeasons, sunDate, hourFrac, today)
        sunDateLine = formatSunDateLine(today, seasonMatch)
        if (activeTab == Tab.SUN) dateHeader.text = sunDateLine
        sunInfo.text = describeSun(sun, summary)
        sunTimeLabel.text = formatSunTimeLabel(hourFrac, summary)
    }

    private fun formatSunDateLine(today: LocalDate, seasonMatch: SunPosition.SeasonDate?): String {
        val dayStr = sunDate.format(DateTimeFormatter.ofPattern("EEE, MMM d"))
        val daysAway = ChronoUnit.DAYS.between(today, sunDate).toInt()
        return when {
            seasonMatch != null -> "${seasonMatch.event.label} · $dayStr"
            daysAway == 0 -> "Today · $dayStr"
            daysAway == 1 -> "Tomorrow · $dayStr"
            daysAway == -1 -> "Yesterday · $dayStr"
            daysAway > 0 -> "$dayStr · in $daysAway days"
            else -> "$dayStr · ${-daysAway} days ago"
        }
    }

    private fun formatSunTimeLabel(hourFrac: Double, summary: SunPosition.DaySummary): String {
        val timeStr = SunPosition.formatHour(hourFrac)
        val riseMin = summary.sunriseHour?.let { (it * 60.0).roundToInt() }
        val noonMin = (summary.solarNoonHour * 60.0).roundToInt()
        val setMin = summary.sunsetHour?.let { (it * 60.0).roundToInt() }
        val tag = when {
            riseMin != null && sunMinuteOfDay == riseMin -> " · Sunrise"
            sunMinuteOfDay == noonMin -> " · Solar noon"
            setMin != null && sunMinuteOfDay == setMin -> " · Sunset"
            else -> ""
        }
        return "$timeStr$tag"
    }

    private fun describeSun(
        sun: SunPosition,
        summary: SunPosition.DaySummary,
    ): CharSequence {
        val shadowPart = sun.shadowRatio?.let { r ->
            if (r < 20.0) " · Shadow ${"%.1f".format(r)}×" else " · Long shadow"
        } ?: " · Below horizon"
        val line1 = "Alt ${"%.1f".format(sun.altitudeDeg)}° · Az ${sun.azimuthDeg.roundToInt()}° ${sun.compassPoint}$shadowPart"
        val line2 = "Rise ${SunPosition.formatHour(summary.sunriseHour)} · " +
            "Set ${SunPosition.formatHour(summary.sunsetHour)} · " +
            SunPosition.formatDuration(summary.dayLengthHours)

        return SpannableStringBuilder().apply {
            append("$line1\n")
            append(line2, ForegroundColorSpan(Color.rgb(0xC8, 0xC4, 0xB8)), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
    }

    private fun makeThumb(density: Float, sizeDp: Float, color: Int): GradientDrawable {
        val px = (sizeDp * density).roundToInt()
        return GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setSize(px, px)
            setColor(color)
            setStroke((2 * density).roundToInt().coerceAtLeast(1), Color.rgb(0x12, 0x15, 0x1F))
        }
    }

    /** Snaps [minuteOfDay] to sunrise, astronomical (solar) noon, or sunset if within +/-14 min. */
    private fun snapTimeToSolarMark(minuteOfDay: Int): Int? {
        ensureSunYearCache(sunDate.year)
        val summary = cachedYearSummaries[(sunDate.dayOfYear - 1).coerceIn(0, cachedYearSummaries.lastIndex)]
        val marks = listOfNotNull(
            summary.sunriseHour?.let { (it * 60.0).roundToInt().coerceIn(0, 1439) },
            (summary.solarNoonHour * 60.0).roundToInt().coerceIn(0, 1439),
            summary.sunsetHour?.let { (it * 60.0).roundToInt().coerceIn(0, 1439) },
        )
        return marks.minByOrNull { abs(it - minuteOfDay) }?.takeIf { abs(it - minuteOfDay) <= 14 }
    }

    private fun loadTabAnimPrefs() {
        val p = getSharedPreferences(PREFS_UI, MODE_PRIVATE)
        tabAnimStyle = runCatching {
            TabAnimStyle.valueOf(p.getString(KEY_ANIM_STYLE, TabAnimStyle.FLIP_FADE.name)!!)
        }.getOrDefault(TabAnimStyle.FLIP_FADE)
        tabAnimDurationMs = p.getInt(KEY_ANIM_MS, DEFAULT_ANIM_MS).coerceIn(80, 450)
    }

    private fun saveTabAnimPrefs() {
        getSharedPreferences(PREFS_UI, MODE_PRIVATE).edit()
            .putString(KEY_ANIM_STYLE, tabAnimStyle.name)
            .putInt(KEY_ANIM_MS, tabAnimDurationMs)
            .apply()
    }

    private fun currentMinuteInZone(): Int {
        val now = ZonedDateTime.now(SunPosition.DEFAULT_ZONE)
        return now.hour * 60 + now.minute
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

        moonDateLine = formatMoonDateLine(selected, daysAway)
        if (activeTab == Tab.MOON) dateHeader.text = moonDateLine
        info.text = describeMoon(phase)
        image.contentDescription = "${phase.name} on $selected. Drag sideways to change the day" +
            if (daysAway != 0) "; tap to return to today" else ""
        showFrame(MoonFrames.indexFor(phase))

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

    private fun formatMoonDateLine(date: LocalDate, daysAway: Int): String {
        val day = date.format(DateTimeFormatter.ofPattern("EEE, MMM d"))
        return when (daysAway) {
            0 -> "Today · $day"
            1 -> "Tomorrow · $day"
            -1 -> "Yesterday · $day"
            else -> if (daysAway > 0) "$day · in $daysAway days" else "$day · ${-daysAway} days ago"
        }
    }

    /** Phase name and stats (always two lines, matching the Sun subheader so layout aligns). */
    private fun describeMoon(phase: MoonPhase): CharSequence = SpannableStringBuilder().apply {
        append("${phase.name}\n")
        append(
            "${(phase.illumination * 100).roundToInt()}% illuminated · " +
                "day ${"%.1f".format(phase.ageDays)} of ${"%.1f".format(MoonPhase.SYNODIC_MONTH)}",
            ForegroundColorSpan(Color.rgb(0xC8, 0xC4, 0xB8)),
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
        )
    }

    companion object {
        /** Set by the widget's tap: show today even if the app was left on another day. */
        const val EXTRA_TODAY = "com.kai.moon.TODAY"
        private const val MIN_MOON_DP = 180
        /** How close (in scrub time) a new/full moon pulls you in. */
        private const val DETENT_CAPTURE_HOURS = 8.0
        /** How far the finger must push to leave a detent once caught. */
        private const val DETENT_ESCAPE_DP = 48
        private const val DETENT_THUD_STRENGTH = 0.6f // 0..1, the tail after the full-strength click
        private const val HOUR_MS = 3_600_000.0
        private const val KEY_OFFSET = "offset_days"
        private const val KEY_TAB = "active_tab"
        private const val KEY_SUN_DAY = "sun_day"
        private const val KEY_SUN_MIN = "sun_min"
        private const val KEY_SUN_NOW = "sun_now"
        private const val PREFS_UI = "ui_prefs"
        private const val KEY_ANIM_STYLE = "tab_anim_style"
        private const val KEY_ANIM_MS = "tab_anim_ms"
        private const val DEFAULT_ANIM_MS = 180
        private val TEXT = Color.rgb(0xE8, 0xE4, 0xDA)
        private val DIM = Color.rgb(0x80, 0x88, 0x98)
    }
}
