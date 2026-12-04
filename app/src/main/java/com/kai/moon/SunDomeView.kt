package com.kai.moon

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * Interactive 3D perspective model of a celestial hemisphere over a compass plane, showing:
 * - Compass rose & horizon plane (N/E/S/W + degree ticks)
 * - Spherical sky dome wireframe
 * - Summer & winter solstice reference sun paths
 * - Selected day's sun path (above and below horizon) with sunrise/sunset markers
 * - Current sun position with azimuth drop-line and radial glow
 * - Center vertical stick (gnomon) and live cast shadow on the compass plane
 *
 * Drag anywhere on the dome to orbit the 3D camera; tap to reset to the default angle.
 */
class SunDomeView(context: Context) : View(context) {

    private var currentSun: SunPosition = SunPosition.at()
    private var dayPath: List<SunPosition> = emptyList()
    private var summerPath: List<SunPosition> = emptyList()
    private var winterPath: List<SunPosition> = emptyList()

    // Camera spherical angles (radians):
    // camYaw = 0 places camera to the South looking North (E on right, W on left, S in front).
    private var camYaw = DEFAULT_YAW
    private var camPitch = DEFAULT_PITCH

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val density = resources.displayMetrics.density
    private fun dp(v: Float) = v * density

    // Pre-allocated paints for smooth 60fps orbit.
    private val groundFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val horizonGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val shadowPenumbraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = dp(4.5f)
        color = Color.argb(95, 2, 4, 10)
    }
    private val horizonRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.5f)
        color = Color.argb(180, 145, 155, 175)
    }
    private val compassTickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(115, 130, 140, 160)
    }
    private val compassRosePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(90, 140, 150, 170)
    }
    private val compassNorthPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(190, 224, 92, 76)
    }
    private val domeWirePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.9f)
        color = Color.argb(50, 130, 145, 175)
    }
    private val refArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
        pathEffect = DashPathEffect(floatArrayOf(dp(4f), dp(4f)), 0f)
    }
    private val dayArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(2.6f)
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(0xF5, 0xB8, 0x41)
    }
    private val nightArcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1.1f)
        color = Color.argb(65, 120, 140, 185)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(4f)), 0f)
    }
    private val dropLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(1f)
        color = Color.argb(120, 245, 184, 65)
        pathEffect = DashPathEffect(floatArrayOf(dp(3f), dp(3f)), 0f)
    }
    private val sunRayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(0.9f)
        color = Color.argb(75, 255, 214, 110)
    }
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.argb(240, 4, 6, 11)
    }
    private val shadowRimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeWidth = dp(1.4f)
        color = Color.argb(210, 245, 196, 88)
    }
    private val stickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = dp(3.0f)
        strokeCap = Paint.Cap.ROUND
        color = Color.rgb(0xE8, 0xE4, 0xDA)
    }
    private val stickTipPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Color.rgb(0xFF, 0xDF, 0x8E)
    }
    private val sunGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val sunCorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val cardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp(12.5f)
        typeface = Typeface.DEFAULT_BOLD
    }
    private val subCardinalPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        textSize = dp(9.5f)
        color = Color.argb(130, 150, 160, 180)
    }

    private val reusablePath = Path()

    // Projection state updated each frame.
    private var cx = 0f
    private var cy = 0f
    private var scale = 1f
    private var cosY = 1f
    private var sinY = 0f
    private var cosP = 1f
    private var sinP = 0f

    fun setData(
        sun: SunPosition,
        todayPath: List<SunPosition>,
        summerSolsticePath: List<SunPosition>,
        winterSolsticePath: List<SunPosition>,
    ) {
        currentSun = sun
        dayPath = todayPath
        summerPath = summerSolsticePath
        winterPath = winterSolsticePath
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - lastX
                val dy = event.y - lastY
                if (!dragging && hypot(event.x - downX, event.y - downY) > touchSlop) {
                    dragging = true
                }
                if (dragging) {
                    camYaw += dx * 0.0085f
                    camPitch = (camPitch + dy * 0.0075f).coerceIn(MIN_PITCH, MAX_PITCH)
                    lastX = event.x
                    lastY = event.y
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP -> {
                if (!dragging) {
                    // Tap resets camera to default oblique south-facing 3D view.
                    camYaw = DEFAULT_YAW
                    camPitch = DEFAULT_PITCH
                    invalidate()
                }
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    /**
     * Projects world 3D point (x=East, y=North, z=Up) onto screen (sx, sy) with perspective.
     * Camera sits above the horizon plane looking down toward the origin.
     * Returns floatArrayOf(sx, sy, depth) where larger depth = farther into the screen.
     */
    private fun project(x: Float, y: Float, z: Float, out: FloatArray) {
        // Rotate around Z by camYaw so camera sits on -Y looking toward +Y.
        val rx = x * cosY - y * sinY
        val ry = x * sinY + y * cosY
        // Tilt by camPitch (looking down from above: +Y and +Z both project upward on screen).
        val cz = ry * sinP + z * cosP
        val depth = ry * cosP - z * sinP // +depth is away from camera (into screen)
        val persp = CAM_DIST / (CAM_DIST + depth)
        out[0] = cx + rx * scale * persp
        out[1] = cy - cz * scale * persp
        out[2] = depth
    }

    /** Converts (azimuthDeg, altitudeDeg) on unit sphere to (x=East, y=North, z=Up). */
    private fun celestialToXyz(azDeg: Double, altDeg: Double, out: FloatArray) {
        val az = azDeg * PI / 180.0
        val alt = altDeg * PI / 180.0
        val cosAlt = cos(alt)
        out[0] = (cosAlt * sin(az)).toFloat()
        out[1] = (cosAlt * cos(az)).toFloat()
        out[2] = sin(alt).toFloat()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        cx = w / 2f
        cy = h * 0.50f
        scale = min(w, h) * 0.40f
        cosY = cos(camYaw.toDouble()).toFloat()
        sinY = sin(camYaw.toDouble()).toFloat()
        cosP = cos(camPitch.toDouble()).toFloat()
        sinP = sin(camPitch.toDouble()).toFloat()

        val p = FloatArray(3)
        val p2 = FloatArray(3)
        val xyz = FloatArray(3)

        // 1. Night (below-horizon) portion of today's sun path (behind ground plane).
        if (dayPath.isNotEmpty()) {
            drawSunArc(canvas, dayPath, aboveHorizon = false, nightArcPaint, p, xyz)
        }

        // 1b. Soft atmospheric sunrise/noon/sunset glow bloom behind the horizon on the sun's bearing.
        drawAtmosphericGlow(canvas, p)

        // 2. Ground horizon disk with dynamic sunrise-noon-sunset directional gradient & glow.
        configureGroundGradient(p)
        drawCirclePath(canvas, radius = 1.0f, z = 0f, segments = 72, groundFillPaint, p)

        // Concentric reference rings on the compass plane.
        domeWirePaint.alpha = 40
        drawCirclePath(canvas, radius = 0.66f, z = 0f, segments = 56, domeWirePaint, p)
        drawCirclePath(canvas, radius = 0.33f, z = 0f, segments = 40, domeWirePaint, p)

        // 3. Compass rose star + degree ticks + cardinal labels.
        drawCompassPlane(canvas, p, p2)

        // 4. Horizon ring.
        drawCirclePath(canvas, radius = 1.0f, z = 0f, segments = 72, horizonRingPaint, p)

        // 5. Spherical dome wireframe (altitude rings 30°, 60° + N-S and E-W meridians).
        drawDomeWireframe(canvas, p)

        // 6. Summer & Winter solstice reference paths (above horizon).
        if (summerPath.isNotEmpty()) {
            refArcPaint.color = Color.argb(95, 0x0F, 0x9A, 0x8B) // teal (matches full moon accent)
            drawSunArc(canvas, summerPath, aboveHorizon = true, refArcPaint, p, xyz)
        }
        if (winterPath.isNotEmpty()) {
            refArcPaint.color = Color.argb(95, 0xB8, 0x52, 0xCC) // magenta (matches new moon accent)
            drawSunArc(canvas, winterPath, aboveHorizon = true, refArcPaint, p, xyz)
        }

        // 7. Cast shadow on the compass plane + center stick (gnomon).
        drawGnomonAndShadow(canvas, p, p2, xyz)

        // 8. Selected day's sun path (above horizon) + sunrise/sunset horizon dots.
        if (dayPath.isNotEmpty()) {
            drawSunArc(canvas, dayPath, aboveHorizon = true, dayArcPaint, p, xyz)
            drawHorizonCrossings(canvas, dayPath, p, xyz)
        }

        // 9. Current sun orb + azimuth drop-line.
        drawCurrentSun(canvas, p, p2, xyz)
    }

    private fun drawCirclePath(
        canvas: Canvas,
        radius: Float,
        z: Float,
        segments: Int,
        paint: Paint,
        p: FloatArray,
    ) {
        reusablePath.reset()
        for (i in 0..segments) {
            val a = 2.0 * PI * i / segments
            project((radius * cos(a)).toFloat(), (radius * sin(a)).toFloat(), z, p)
            if (i == 0) reusablePath.moveTo(p[0], p[1]) else reusablePath.lineTo(p[0], p[1])
        }
        reusablePath.close()
        canvas.drawPath(reusablePath, paint)
    }

    private fun drawCompassPlane(canvas: Canvas, p: FloatArray, p2: FloatArray) {
        // Degree ticks every 15° around the perimeter.
        for (deg in 0 until 360 step 15) {
            val rad = deg * PI / 180.0
            val sx = sin(rad).toFloat()
            val cy0 = cos(rad).toFloat()
            val inner = when {
                deg % 90 == 0 -> 0.88f
                deg % 45 == 0 -> 0.91f
                else -> 0.94f
            }
            project(sx * inner, cy0 * inner, 0f, p)
            project(sx, cy0, 0f, p2)
            compassTickPaint.alpha = if (deg % 90 == 0) 170 else 90
            canvas.drawLine(p[0], p[1], p2[0], p2[1], compassTickPaint)
        }

        // Subtle N-S and E-W crosshairs on the plane.
        compassTickPaint.alpha = 55
        project(0f, -0.88f, 0f, p); project(0f, 0.88f, 0f, p2)
        canvas.drawLine(p[0], p[1], p2[0], p2[1], compassTickPaint)
        project(-0.88f, 0f, 0f, p); project(0.88f, 0f, 0f, p2)
        canvas.drawLine(p[0], p[1], p2[0], p2[1], compassTickPaint)

        // 4-point compass rose triangles around the center.
        val roseLen = 0.24f
        val roseHalfW = 0.045f
        val dirs = arrayOf(
            floatArrayOf(0f, 1f, 1f, 0f),   // N
            floatArrayOf(1f, 0f, 0f, -1f),  // E
            floatArrayOf(0f, -1f, -1f, 0f), // S
            floatArrayOf(-1f, 0f, 0f, 1f),  // W
        )
        dirs.forEachIndexed { idx, d ->
            reusablePath.reset()
            project(d[0] * roseLen, d[1] * roseLen, 0f, p)
            reusablePath.moveTo(p[0], p[1])
            project(d[2] * roseHalfW, d[3] * roseHalfW, 0f, p)
            reusablePath.lineTo(p[0], p[1])
            project(0f, 0f, 0f, p)
            reusablePath.lineTo(p[0], p[1])
            project(-d[2] * roseHalfW, -d[3] * roseHalfW, 0f, p)
            reusablePath.lineTo(p[0], p[1])
            reusablePath.close()
            canvas.drawPath(reusablePath, if (idx == 0) compassNorthPaint else compassRosePaint)
        }

        // Cardinal labels outside the horizon ring.
        val labelR = 1.13f
        val cardinals = arrayOf(
            Triple("N", 0.0, Color.rgb(0xE8, 0x6A, 0x5A)),
            Triple("E", 90.0, Color.rgb(0xE8, 0xE4, 0xDA)),
            Triple("S", 180.0, Color.rgb(0xE8, 0xE4, 0xDA)),
            Triple("W", 270.0, Color.rgb(0xE8, 0xE4, 0xDA)),
        )
        for ((label, az, color) in cardinals) {
            val rad = az * PI / 180.0
            project((labelR * sin(rad)).toFloat(), (labelR * cos(rad)).toFloat(), 0f, p)
            cardinalPaint.color = color
            canvas.drawText(label, p[0], p[1] + cardinalPaint.textSize * 0.35f, cardinalPaint)
        }
        val subs = arrayOf("NE" to 45.0, "SE" to 135.0, "SW" to 225.0, "NW" to 315.0)
        for ((label, az) in subs) {
            val rad = az * PI / 180.0
            project((1.10f * sin(rad)).toFloat(), (1.10f * cos(rad)).toFloat(), 0f, p)
            canvas.drawText(label, p[0], p[1] + subCardinalPaint.textSize * 0.35f, subCardinalPaint)
        }
    }

    private fun drawDomeWireframe(canvas: Canvas, p: FloatArray) {
        // Altitude parallels at 30° and 60°.
        domeWirePaint.alpha = 46
        for (altDeg in intArrayOf(30, 60)) {
            val rad = altDeg * PI / 180.0
            drawCirclePath(canvas, cos(rad).toFloat(), sin(rad).toFloat(), 56, domeWirePaint, p)
        }
        // N-S and E-W meridian arcs over zenith.
        domeWirePaint.alpha = 52
        for (azBase in doubleArrayOf(0.0, 90.0)) {
            val azRad = azBase * PI / 180.0
            val ux = sin(azRad).toFloat()
            val uy = cos(azRad).toFloat()
            reusablePath.reset()
            val steps = 48
            for (i in 0..steps) {
                val theta = PI * i / steps // 0..PI across zenith
                val c = cos(theta).toFloat()
                val s = sin(theta).toFloat()
                project(ux * c, uy * c, s, p)
                if (i == 0) reusablePath.moveTo(p[0], p[1]) else reusablePath.lineTo(p[0], p[1])
            }
            canvas.drawPath(reusablePath, domeWirePaint)
        }
    }

    private fun drawSunArc(
        canvas: Canvas,
        points: List<SunPosition>,
        aboveHorizon: Boolean,
        paint: Paint,
        p: FloatArray,
        xyz: FloatArray,
    ) {
        reusablePath.reset()
        var penDown = false
        for (pt in points) {
            val include = if (aboveHorizon) pt.altitudeDeg >= -0.5 else pt.altitudeDeg <= 0.5
            if (include) {
                celestialToXyz(pt.azimuthDeg, pt.altitudeDeg, xyz)
                project(xyz[0], xyz[1], xyz[2], p)
                if (!penDown) {
                    reusablePath.moveTo(p[0], p[1])
                    penDown = true
                } else {
                    reusablePath.lineTo(p[0], p[1])
                }
            } else {
                penDown = false
            }
        }
        canvas.drawPath(reusablePath, paint)
    }

    private fun drawHorizonCrossings(
        canvas: Canvas,
        points: List<SunPosition>,
        p: FloatArray,
        xyz: FloatArray,
    ) {
        for (i in 1 until points.size) {
            val a = points[i - 1]
            val b = points[i]
            if ((a.altitudeDeg < 0.0 && b.altitudeDeg >= 0.0) || (a.altitudeDeg >= 0.0 && b.altitudeDeg < 0.0)) {
                val t = (-a.altitudeDeg / (b.altitudeDeg - a.altitudeDeg)).coerceIn(0.0, 1.0)
                val az = a.azimuthDeg + (b.azimuthDeg - a.azimuthDeg) * t
                celestialToXyz(az, 0.0, xyz)
                project(xyz[0], xyz[1], 0f, p)
                markerPaint.color = if (a.altitudeDeg < 0.0) {
                    Color.rgb(0xFF, 0xA8, 0x4C) // sunrise
                } else {
                    Color.rgb(0xE8, 0x6A, 0x5A) // sunset
                }
                canvas.drawCircle(p[0], p[1], dp(3.5f), markerPaint)
            }
        }
    }

    private fun drawGnomonAndShadow(
        canvas: Canvas,
        p: FloatArray,
        p2: FloatArray,
        xyz: FloatArray,
    ) {
        val base = FloatArray(3)
        val tip = FloatArray(3)
        project(0f, 0f, 0f, base)
        project(0f, 0f, STICK_HEIGHT, tip)

        // Cast shadow when the sun is above the horizon.
        if (currentSun.altitudeDeg > 0.3) {
            val altRad = currentSun.altitudeDeg * PI / 180.0
            val shadowAzRad = (currentSun.azimuthDeg + 180.0) * PI / 180.0
            val rawLen = (STICK_HEIGHT / tan(altRad)).toFloat()
            val shadowLen = rawLen.coerceAtMost(0.98f)
            val sx = (shadowLen * sin(shadowAzRad)).toFloat()
            val sy = (shadowLen * cos(shadowAzRad)).toFloat()
            project(sx, sy, 0f, p)

            // Subtle light ray from sun through stick tip to shadow tip.
            celestialToXyz(currentSun.azimuthDeg, currentSun.altitudeDeg, xyz)
            project(xyz[0], xyz[1], xyz[2], p2)
            canvas.drawLine(p2[0], p2[1], tip[0], tip[1], sunRayPaint)
            canvas.drawLine(tip[0], tip[1], p[0], p[1], sunRayPaint)

            // Crisp tapered cast shadow polygon on the compass plane + golden outline for contrast.
            val perpX = cos(shadowAzRad).toFloat()
            val perpY = -sin(shadowAzRad).toFloat()
            val baseHalfW = 0.032f
            val tipHalfW = 0.016f
            val s1 = FloatArray(3)
            val s2 = FloatArray(3)
            val s3 = FloatArray(3)
            val s4 = FloatArray(3)
            project(perpX * baseHalfW, perpY * baseHalfW, 0f, s1)
            project(-perpX * baseHalfW, -perpY * baseHalfW, 0f, s2)
            project(sx - perpX * tipHalfW, sy - perpY * tipHalfW, 0f, s3)
            project(sx + perpX * tipHalfW, sy + perpY * tipHalfW, 0f, s4)

            reusablePath.reset()
            reusablePath.moveTo(s1[0], s1[1])
            reusablePath.lineTo(s2[0], s2[1])
            reusablePath.lineTo(s3[0], s3[1])
            reusablePath.lineTo(s4[0], s4[1])
            reusablePath.close()
            canvas.drawPath(reusablePath, shadowPenumbraPaint)
            canvas.drawPath(reusablePath, shadowPaint)
            canvas.drawPath(reusablePath, shadowRimPaint)

            // Shadow tip dot.
            markerPaint.color = Color.rgb(0xF5, 0xC4, 0x58)
            canvas.drawCircle(p[0], p[1], dp(3.0f), markerPaint)
        }

        // Gnomon stick (center vertical pin).
        canvas.drawLine(base[0], base[1], tip[0], tip[1], stickPaint)
        canvas.drawCircle(tip[0], tip[1], dp(2.5f), stickTipPaint)
    }

    private fun drawCurrentSun(
        canvas: Canvas,
        p: FloatArray,
        p2: FloatArray,
        xyz: FloatArray,
    ) {
        celestialToXyz(currentSun.azimuthDeg, currentSun.altitudeDeg, xyz)
        project(xyz[0], xyz[1], xyz[2], p)

        // Azimuth drop-line down to the horizon plane.
        project(xyz[0], xyz[1], 0f, p2)
        dropLinePaint.alpha = if (currentSun.altitudeDeg >= 0) 130 else 55
        canvas.drawLine(p[0], p[1], p2[0], p2[1], dropLinePaint)

        val above = currentSun.altitudeDeg >= 0.0
        val glowR = dp(if (above) 20f else 12f)
        val coreR = dp(if (above) 6.5f else 4.5f)

        sunGlowPaint.shader = RadialGradient(
            p[0], p[1], glowR,
            if (above) intArrayOf(
                Color.argb(190, 255, 224, 120),
                Color.argb(70, 245, 166, 35),
                Color.TRANSPARENT,
            ) else intArrayOf(
                Color.argb(110, 130, 155, 220),
                Color.argb(30, 90, 110, 170),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(p[0], p[1], glowR, sunGlowPaint)

        sunCorePaint.color = if (above) Color.rgb(0xFF, 0xF3, 0xC4) else Color.rgb(0x88, 0x9C, 0xCC)
        canvas.drawCircle(p[0], p[1], coreR, sunCorePaint)
    }

    /**
     * Draws a soft radial atmospheric bloom centered on the sun's horizon azimuth, shifting from
     * deep twilight indigo through warm sunrise gold / sunset coral to bright midday sky glow.
     */
    private fun drawAtmosphericGlow(canvas: Canvas, p: FloatArray) {
        val alt = currentSun.altitudeDeg
        if (alt < -12.0) return
        val azRad = currentSun.azimuthDeg * PI / 180.0
        val hx = sin(azRad).toFloat()
        val hy = cos(azRad).toFloat()
        project(hx * 0.92f, hy * 0.92f, 0.05f, p)

        val isMorning = currentSun.azimuthDeg < 180.0
        val horizonTint = if (isMorning) {
            Color.rgb(0xFF, 0xA4, 0x48) // sunrise amber-gold
        } else {
            Color.rgb(0xF0, 0x6E, 0x52) // sunset coral-rose
        }
        val noonTint = Color.rgb(0x6E, 0xA8, 0xE5) // crisp zenithal sky blue
        val twilightTint = Color.rgb(0x6E, 0x48, 0x9C) // twilight violet

        val (glowColor, strength) = when {
            alt < 0.0 -> {
                val t = ((alt + 12.0) / 12.0).toFloat().coerceIn(0f, 1f)
                lerpColor(twilightTint, horizonTint, t * 0.75f) to (t * 0.42f)
            }
            alt < 22.0 -> {
                val t = (alt / 22.0).toFloat().coerceIn(0f, 1f)
                lerpColor(horizonTint, noonTint, t * 0.65f) to (0.45f - t * 0.12f)
            }
            else -> {
                val t = ((alt - 22.0) / 48.0).toFloat().coerceIn(0f, 1f)
                lerpColor(lerpColor(horizonTint, noonTint, 0.65f), noonTint, t) to 0.32f
            }
        }

        val glowR = scale * 1.15f
        val aCenter = (strength * 255f).toInt().coerceIn(0, 255)
        val aMid = (strength * 95f).toInt().coerceIn(0, 255)
        horizonGlowPaint.shader = RadialGradient(
            p[0], p[1], glowR,
            intArrayOf(
                Color.argb(aCenter, Color.red(glowColor), Color.green(glowColor), Color.blue(glowColor)),
                Color.argb(aMid, Color.red(glowColor), Color.green(glowColor), Color.blue(glowColor)),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawCircle(p[0], p[1], glowR, horizonGlowPaint)
    }

    /**
     * Shades the compass shadow plane with a directional radial gradient anchored toward the sun's
     * azimuth, fading smoothly across sunrise -> noon -> sunset -> twilight -> night.
     */
    private fun configureGroundGradient(p: FloatArray) {
        val alt = currentSun.altitudeDeg
        val azRad = currentSun.azimuthDeg * PI / 180.0
        // Focus point shifts from horizon rim (low sun) toward center (high noon).
        val radialPull = (1.0 - (alt.coerceIn(0.0, 75.0) / 90.0) * 0.65).toFloat()
        project(sin(azRad).toFloat() * radialPull * 0.85f, cos(azRad).toFloat() * radialPull * 0.85f, 0f, p)

        val isMorning = currentSun.azimuthDeg < 180.0
        val nightHot = Color.rgb(0x16, 0x1B, 0x2B)
        val nightCool = Color.rgb(0x0B, 0x0E, 0x17)

        val twilightHot = if (isMorning) Color.rgb(0x5A, 0x36, 0x4A) else Color.rgb(0x5E, 0x2F, 0x4A)
        val twilightCool = Color.rgb(0x14, 0x18, 0x29)

        val goldenHot = if (isMorning) Color.rgb(0xA8, 0x6A, 0x38) else Color.rgb(0xA8, 0x52, 0x44)
        val goldenMid = if (isMorning) Color.rgb(0x4A, 0x3A, 0x46) else Color.rgb(0x4A, 0x32, 0x46)
        val goldenCool = Color.rgb(0x1B, 0x20, 0x32)

        val noonHot = Color.rgb(0x6B, 0x7A, 0x8F)
        val noonMid = Color.rgb(0x36, 0x43, 0x59)
        val noonCool = Color.rgb(0x1E, 0x26, 0x36)

        val (cHot, cMid, cCool) = when {
            alt <= -10.0 -> Triple(nightHot, lerpColor(nightHot, nightCool, 0.5f), nightCool)
            alt < -1.0 -> {
                val t = ((alt + 10.0) / 9.0).toFloat().coerceIn(0f, 1f)
                val h = lerpColor(nightHot, twilightHot, t)
                val c = lerpColor(nightCool, twilightCool, t)
                Triple(h, lerpColor(h, c, 0.55f), c)
            }
            alt < 6.0 -> {
                val t = ((alt + 1.0) / 7.0).toFloat().coerceIn(0f, 1f)
                Triple(
                    lerpColor(twilightHot, goldenHot, t),
                    lerpColor(lerpColor(twilightHot, twilightCool, 0.55f), goldenMid, t),
                    lerpColor(twilightCool, goldenCool, t),
                )
            }
            alt < 28.0 -> {
                val t = ((alt - 6.0) / 22.0).toFloat().coerceIn(0f, 1f)
                Triple(
                    lerpColor(goldenHot, noonHot, t),
                    lerpColor(goldenMid, noonMid, t),
                    lerpColor(goldenCool, noonCool, t),
                )
            }
            else -> Triple(noonHot, noonMid, noonCool)
        }

        groundFillPaint.shader = RadialGradient(
            p[0], p[1], scale * 1.9f,
            intArrayOf(cHot, cMid, cCool),
            floatArrayOf(0f, 0.45f, 1f),
            Shader.TileMode.CLAMP,
        )
    }

    private fun lerpColor(a: Int, b: Int, t: Float): Int {
        val f = t.coerceIn(0f, 1f)
        return Color.rgb(
            (Color.red(a) + (Color.red(b) - Color.red(a)) * f).toInt(),
            (Color.green(a) + (Color.green(b) - Color.green(a)) * f).toInt(),
            (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * f).toInt(),
        )
    }

    companion object {
        private const val CAM_DIST = 4.2f
        private const val STICK_HEIGHT = 0.34f
        // Oblique south-southeast view from above so the southern sun arc sweeps cleanly in front.
        private const val DEFAULT_YAW = 0.35f
        private const val DEFAULT_PITCH = 0.52f
        private const val MIN_PITCH = 0.14f
        private const val MAX_PITCH = 1.48f
    }
}
