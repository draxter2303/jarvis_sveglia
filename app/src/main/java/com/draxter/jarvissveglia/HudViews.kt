package com.draxter.jarvissveglia

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.FrameLayout
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

private fun View.dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
private fun View.sp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, v, resources.displayMetrics)

object HudFonts {
    val mono: Typeface = Typeface.MONOSPACE
    val thin: Typeface = Typeface.create("sans-serif-thin", Typeface.NORMAL)
    val light: Typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
}

fun withAlpha(color: Int, alpha: Int) = (color and 0x00FFFFFF) or (alpha.coerceIn(0, 255) shl 24)

/** Sfondo HUD: griglia tenue, angoli a staffa e una linea di scansione all'apertura. */
class HudFrameLayout @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : FrameLayout(ctx, attrs) {

    var accent: Int = 0xFF22D3EE.toInt()
        set(v) { field = v; invalidate() }

    private val grid = Paint().apply { color = 0x0DFFFFFF; strokeWidth = 1f }
    private val bracket = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.SQUARE
    }
    private val scan = Paint()
    private var scanY = -1f

    init {
        setWillNotDraw(false)
    }

    fun playScan() {
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 1400
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                val f = it.animatedValue as Float
                scanY = if (f >= 1f) -1f else f * height
                invalidate()
            }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val step = dp(28f)
        var x = 0f
        while (x < width) { canvas.drawLine(x, 0f, x, height.toFloat(), grid); x += step }
        var y = 0f
        while (y < height) { canvas.drawLine(0f, y, width.toFloat(), y, grid); y += step }

        // Angoli a staffa.
        val m = dp(12f)
        val l = dp(26f)
        bracket.strokeWidth = dp(2f)
        bracket.color = withAlpha(accent, 200)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawLine(m, m, m + l, m, bracket); canvas.drawLine(m, m, m, m + l, bracket)
        canvas.drawLine(w - m, m, w - m - l, m, bracket); canvas.drawLine(w - m, m, w - m, m + l, bracket)
        canvas.drawLine(m, h - m, m + l, h - m, bracket); canvas.drawLine(m, h - m, m, h - m - l, bracket)
        canvas.drawLine(w - m, h - m, w - m - l, h - m, bracket); canvas.drawLine(w - m, h - m, w - m, h - m - l, bracket)

        if (scanY >= 0f) {
            val band = dp(90f)
            scan.shader = LinearGradient(
                0f, scanY - band, 0f, scanY,
                withAlpha(accent, 0), withAlpha(accent, 60), Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, scanY - band, w, scanY, scan)
            scan.shader = null
            scan.color = withAlpha(accent, 180)
            canvas.drawRect(0f, scanY - dp(1f), w, scanY, scan)
        }
    }
}

/** Anello di avanzamento con tacche, valore al centro. */
class HudRingView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var color: Int = 0xFF22D3EE.toInt()
        set(v) { field = v; invalidate() }
    var mainText = ""
        set(v) { field = v; invalidate() }
    var subText = ""
        set(v) { field = v; invalidate() }

    private var shown = 0f
    private var animator: ValueAnimator? = null

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; color = 0xFF1C222B.toInt() }
    private val arc = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
    private val tick = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val main = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = HudFonts.thin; color = 0xFFECEFF4.toInt()
    }
    private val sub = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER; typeface = HudFonts.mono; letterSpacing = 0.15f
    }
    private val oval = RectF()

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // per il bagliore (shadow layer)
    }

    fun setProgress(p: Float, animate: Boolean) {
        val target = p.coerceIn(0f, 1f)
        animator?.cancel()
        if (!animate) { shown = target; invalidate(); return }
        animator = ValueAnimator.ofFloat(0f, target).apply {
            duration = 1200
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { shown = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onDraw(canvas: Canvas) {
        val size = min(width, height).toFloat()
        val cx = width / 2f
        val cy = height / 2f
        val r = size / 2f - dp(14f)

        // Tacche esterne (60, ogni 5 più lunga).
        for (i in 0 until 60) {
            val a = Math.toRadians((i * 6 - 90).toDouble())
            val long = i % 5 == 0
            val r1 = r + dp(7f)
            val r2 = r1 + if (long) dp(6f) else dp(3f)
            val lit = i / 60f <= shown && shown > 0f
            tick.color = if (lit) withAlpha(color, if (long) 230 else 150) else if (long) 0x55FFFFFF else 0x22FFFFFF
            tick.strokeWidth = if (long) dp(1.5f) else dp(1f)
            canvas.drawLine(
                cx + (r1 * cos(a)).toFloat(), cy + (r1 * sin(a)).toFloat(),
                cx + (r2 * cos(a)).toFloat(), cy + (r2 * sin(a)).toFloat(), tick
            )
        }

        track.strokeWidth = dp(3f)
        oval.set(cx - r, cy - r, cx + r, cy + r)
        canvas.drawOval(oval, track)

        arc.strokeWidth = dp(4f)
        arc.color = color
        arc.setShadowLayer(dp(8f), 0f, 0f, withAlpha(color, 170))
        if (shown > 0.002f) canvas.drawArc(oval, -90f, 360f * shown, false, arc)

        // Punto luminoso alla fine dell'arco.
        val a = Math.toRadians((360.0 * shown) - 90.0)
        dot.color = 0xFFFFFFFF.toInt()
        dot.setShadowLayer(dp(10f), 0f, 0f, color)
        canvas.drawCircle(cx + (r * cos(a)).toFloat(), cy + (r * sin(a)).toFloat(), dp(4f), dot)

        // Testi.
        main.textSize = r * 0.46f
        canvas.drawText(mainText, cx, cy + main.textSize * 0.30f, main)
        sub.textSize = sp(10f)
        sub.color = withAlpha(color, 230)
        canvas.drawText(subText.uppercase(), cx, cy + main.textSize * 0.30f + sp(18f), sub)
    }
}

/** Linea del tempo della giornata: un segmento per evento, il marcatore "adesso". */
class HudTimelineView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    data class Segment(val begin: Long, val end: Long, val color: Int, val current: Boolean)

    private var segments: List<Segment> = emptyList()
    private var from = 0L
    private var to = 1L
    private var reveal = 0f

    private val seg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val base = Paint().apply { color = 0x33FFFFFF }
    private val hour = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0x66FFFFFF; typeface = HudFonts.mono; textAlign = Paint.Align.CENTER
    }
    private val now = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val path = Path()

    fun setData(list: List<Segment>) {
        segments = list
        if (list.isNotEmpty()) {
            val hourMs = 60 * 60 * 1000L
            from = (list.minOf { it.begin } / hourMs) * hourMs
            to = ((list.maxOf { maxOf(it.end, it.begin + 15 * 60_000L) } + hourMs - 1) / hourMs) * hourMs
        }
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 900
            startDelay = 300
            interpolator = DecelerateInterpolator()
            addUpdateListener { reveal = it.animatedValue as Float; invalidate() }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val h = dp(46f).toInt()
        setMeasuredDimension(MeasureSpec.getSize(widthMeasureSpec), h)
    }

    private fun xOf(t: Long): Float {
        val span = (to - from).coerceAtLeast(1L)
        return ((t - from).toFloat() / span) * width
    }

    override fun onDraw(canvas: Canvas) {
        if (segments.isEmpty()) return
        val midY = dp(14f)
        canvas.drawRect(0f, midY - dp(0.5f), width * reveal, midY + dp(0.5f), base)

        val gap = dp(1.5f)
        segments.forEach { s ->
            val x1 = xOf(s.begin)
            val x2 = maxOf(xOf(s.end), x1 + dp(3f))
            if (x1 > width * reveal) return@forEach
            val half = if (s.current) dp(7f) else dp(3f)
            seg.color = if (s.current) s.color else withAlpha(s.color, 110)
            if (s.current) seg.setShadowLayer(dp(8f), 0f, 0f, s.color) else seg.clearShadowLayer()
            canvas.drawRect(x1 + gap, midY - half, minOf(x2, width * reveal) - gap, midY + half, seg)
        }
        seg.clearShadowLayer()

        // Ore.
        hour.textSize = sp(9f)
        val hourMs = 60 * 60 * 1000L
        val stepH = if ((to - from) / hourMs > 10) 3 else 2
        var t = from
        val cal = java.util.Calendar.getInstance()
        while (t <= to) {
            cal.timeInMillis = t
            val h = cal.get(java.util.Calendar.HOUR_OF_DAY)
            val x = xOf(t).coerceIn(dp(10f), width - dp(10f))
            if (h % stepH == 0) canvas.drawText(String.format("%02d", h), x, dp(40f), hour)
            canvas.drawRect(xOf(t) - dp(0.5f), midY + dp(9f), xOf(t) + dp(0.5f), midY + dp(12f), base)
            t += hourMs
        }

        // Adesso.
        val nx = xOf(System.currentTimeMillis())
        if (nx in 0f..width.toFloat()) {
            now.setShadowLayer(dp(6f), 0f, 0f, 0xFFFFFFFF.toInt())
            canvas.drawRect(nx - dp(1f), midY - dp(11f), nx + dp(1f), midY + dp(11f), now)
            now.clearShadowLayer()
            path.reset()
            path.moveTo(nx - dp(4f), 0f); path.lineTo(nx + dp(4f), 0f); path.lineTo(nx, dp(4f)); path.close()
            canvas.drawPath(path, now)
        }
    }

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null)
    }
}

/**
 * Tasto "tieni premuto": si riempie mentre lo tieni, e scatta solo a riempimento completo.
 * Se lo lasci prima, si svuota.
 */
class HudHoldButton @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null
) : View(ctx, attrs) {

    var color: Int = 0xFFC8F542.toInt()
        set(v) { field = v; invalidate() }
    var label = "TIENI PREMUTO PER SPEGNERE"
        set(v) { field = v; invalidate() }
    var holdingLabel = "CONTINUA A TENERE…"
    var holdMs = 2500L
    var onComplete: (() -> Unit)? = null

    private var progress = 0f
    private var animator: ValueAnimator? = null
    private var done = false
    private var holding = false

    private val border = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = HudFonts.mono; textAlign = Paint.Align.CENTER; letterSpacing = 0.15f
    }
    private val rect = RectF()

    init {
        isClickable = true
        isFocusable = true
        contentDescription = "Tieni premuto per spegnere la sveglia"
    }

    fun reset() {
        done = false
        animateTo(0f, 250)
    }

    private fun animateTo(target: Float, ms: Long) {
        animator?.cancel()
        animator = ValueAnimator.ofFloat(progress, target).apply {
            duration = ms
            interpolator = if (target > progress) android.view.animation.LinearInterpolator() else DecelerateInterpolator()
            addUpdateListener {
                progress = it.animatedValue as Float
                // Piccole vibrazioni a ogni quarto.
                val q = (progress * 4).toInt()
                if (holding && q != lastQuarter) {
                    lastQuarter = q
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                }
                if (progress >= 1f && !done && holding) {
                    done = true
                    performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    onComplete?.invoke()
                }
                invalidate()
            }
            start()
        }
    }

    private var lastQuarter = 0

    override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
        if (done) return true
        when (event.actionMasked) {
            android.view.MotionEvent.ACTION_DOWN -> {
                holding = true
                lastQuarter = 0
                parent?.requestDisallowInterceptTouchEvent(true)
                animateTo(1f, ((1f - progress) * holdMs).toLong().coerceAtLeast(1))
                invalidate()
                return true
            }
            android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                holding = false
                if (!done) animateTo(0f, 350)
                invalidate()
                return true
            }
        }
        return true
    }

    /** Per i servizi di accessibilità un'attivazione vale come pressione completa. */
    override fun performClick(): Boolean {
        super.performClick()
        if (!done) {
            done = true
            progress = 1f
            invalidate()
            onComplete?.invoke()
        }
        return true
    }

    override fun onDraw(canvas: Canvas) {
        val sw = dp(1.5f)
        rect.set(sw, sw, width - sw, height - sw)
        val radius = dp(3f)

        fill.color = withAlpha(color, 26)
        canvas.drawRoundRect(rect, radius, radius, fill)
        if (progress > 0f) {
            fill.color = withAlpha(color, if (done) 255 else 200)
            canvas.save()
            canvas.clipRect(rect.left, rect.top, rect.left + rect.width() * progress, rect.bottom)
            canvas.drawRoundRect(rect, radius, radius, fill)
            canvas.restore()
        }
        border.strokeWidth = sw
        border.color = withAlpha(color, 220)
        canvas.drawRoundRect(rect, radius, radius, border)

        // Tacche di avanzamento in basso.
        val ticks = 20
        for (i in 1 until ticks) {
            val x = rect.left + rect.width() * i / ticks
            fill.color = if (i / ticks.toFloat() <= progress) 0x6605080B else withAlpha(color, 70)
            canvas.drawRect(x - dp(0.5f), rect.bottom - dp(6f), x + dp(0.5f), rect.bottom - dp(2f), fill)
        }

        text.textSize = sp(13f)
        text.color = if (progress > 0.5f) 0xFF05080B.toInt() else color
        val t = when {
            done -> "SVEGLIA SPENTA"
            holding -> "$holdingLabel ${(progress * 100).toInt()}%"
            else -> label
        }
        canvas.drawText(t, width / 2f, height / 2f + text.textSize * 0.35f, text)
    }
}
