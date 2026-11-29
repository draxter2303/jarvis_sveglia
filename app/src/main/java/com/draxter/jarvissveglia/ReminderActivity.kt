package com.draxter.jarvissveglia

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/** Popup HUD del promemoria: a tutto schermo, con anello, giornata, dettagli e voce. */
class ReminderActivity : AppCompatActivity() {

    private var reminder: Reminder? = null
    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeech: String? = null
    private var autoClose: ObjectAnimator? = null

    private val clockFmt = SimpleDateFormat("HH:mm:ss", Locale.ITALY)
    private val dateFmt = SimpleDateFormat("EEE d MMM yyyy", Locale.ITALY)
    private val hm = SimpleDateFormat("HH:mm", Locale.ITALY)

    private val clockTick = object : Runnable {
        override fun run() {
            val now = Date()
            findViewById<TextView>(R.id.hudClock).text = clockFmt.format(now)
            findViewById<TextView>(R.id.hudDate).text = dateFmt.format(now).uppercase(Locale.ITALY)
            handler.postDelayed(this, 1000)
        }
    }
    private val statusTick = object : Runnable {
        override fun run() {
            updateLive(animate = false)
            handler.postDelayed(this, 30_000)
        }
    }
    private val closeRunnable = Runnable { finish() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        setContentView(R.layout.activity_reminder)
        bind(intent, firstShow = savedInstanceState == null)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        bind(intent, firstShow = true)
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun box(fill: Int, stroke: Int, radius: Float = dp(2f)) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1f).toInt(), stroke)
        cornerRadius = radius
    }

    private fun sameEvent(e: DayEvent, r: Reminder) =
        e.begin / 60_000 == r.begin / 60_000 && AlarmService.cleanTitle(e.title) == r.cleanTitle

    // ------------------------------------------------------------------ bind

    private fun bind(intent: Intent, firstShow: Boolean) {
        val r = Reminder.from(intent) ?: run { finish(); return }
        reminder = r
        val kind = r.kind
        val c = kind.color

        val hud = findViewById<HudFrameLayout>(R.id.hud)
        hud.accent = c

        findViewById<TextView>(R.id.hudKind).apply {
            text = "${kind.glyph}  ${kind.label.uppercase(Locale.ITALY)}"
            setTextColor(c)
            background = box(withAlpha(c, 30), withAlpha(c, 160))
        }
        findViewById<View>(R.id.hudPulse).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(c) }
            ObjectAnimator.ofFloat(this, View.ALPHA, 1f, 0.15f).apply {
                duration = 900
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
        findViewById<TextView>(R.id.hudTitle).text = r.cleanTitle
        findViewById<HudRingView>(R.id.hudRing).color = c

        renderStats(r, null)
        renderBullets(r, c)
        styleButtons(r, c)
        updateLive(animate = firstShow)

        handler.removeCallbacks(clockTick); handler.post(clockTick)
        handler.removeCallbacks(statusTick); handler.postDelayed(statusTick, 30_000)

        if (firstShow) {
            val content = findViewById<View>(R.id.hudContent)
            content.alpha = 0f
            content.translationY = dp(24f)
            content.animate().alpha(1f).translationY(0f).setDuration(500)
                .setInterpolator(DecelerateInterpolator()).start()
            hud.post { hud.playScan() }
            startAutoClose(c)
        }

        // Giornata ed evento successivo: lettura del calendario in background.
        io.execute {
            val events = CalendarRepo.dayEvents(this, r.begin)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                renderStats(r, events.firstOrNull { sameEvent(it, r) })
                renderDay(r, events)
                renderNext(r, events)
                val speech = speechText(r, events)
                findViewById<TextView>(R.id.hudSpoken).text = "›  $speech"
                if (firstShow) speak(r, speech)
            }
        }
    }

    // ----------------------------------------------------------------- parti

    private fun statRow(key: String, value: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(3f).toInt(), 0, dp(5f).toInt())
        }
        row.addView(TextView(this).apply {
            text = key
            typeface = HudFonts.mono
            letterSpacing = 0.2f
            setTextColor(0x73FFFFFF)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9.5f)
        })
        row.addView(TextView(this).apply {
            text = value
            typeface = HudFonts.light
            setTextColor(0xFFECEFF4.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            maxLines = 2
        })
        return row
    }

    private fun renderStats(r: Reminder, self: DayEvent?) {
        val box = findViewById<LinearLayout>(R.id.hudStats)
        box.removeAllViews()
        box.addView(statRow("INIZIO", hm.format(Date(r.begin))))
        if (r.end > r.begin) {
            box.addView(statRow("FINE", hm.format(Date(r.end))))
            box.addView(statRow("DURATA", r.durationText()))
        }
        val loc = self?.location?.takeIf { it.isNotBlank() }
        if (loc != null) box.addView(statRow("LUOGO", loc))
        val cal = self?.calendarName?.takeIf { it.isNotBlank() }
        if (loc == null && cal != null) box.addView(statRow("CALENDARIO", cal))
    }

    private fun renderBullets(r: Reminder, c: Int) {
        val list = findViewById<LinearLayout>(R.id.hudBullets)
        list.removeAllViews()
        val bullets = r.bullets()
        findViewById<View>(R.id.hudDetailsLabel).visibility = if (bullets.isEmpty()) View.GONE else View.VISIBLE
        bullets.forEachIndexed { i, line ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(5f).toInt(), 0, dp(5f).toInt())
            }
            row.addView(TextView(this).apply {
                text = String.format(Locale.ITALY, "%02d", i + 1)
                typeface = HudFonts.mono
                setTextColor(withAlpha(c, 220))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                setPadding(0, dp(2f).toInt(), dp(14f).toInt(), 0)
            })
            row.addView(TextView(this).apply {
                text = line
                typeface = HudFonts.light
                setTextColor(0xFFECEFF4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setLineSpacing(dp(2f), 1f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            list.addView(row)
            if (i < bullets.size - 1) list.addView(View(this).apply {
                setBackgroundColor(0x14FFFFFF)
                layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(1f).toInt())
            })
            row.alpha = 0f
            row.translationX = dp(12f)
            row.animate().alpha(1f).translationX(0f).setStartDelay(250L + i * 60L).setDuration(350).start()
        }
    }

    private fun renderDay(r: Reminder, events: List<DayEvent>) {
        val timeline = findViewById<HudTimelineView>(R.id.hudTimeline)
        val text = findViewById<TextView>(R.id.hudDayText)
        val show = events.isNotEmpty()
        listOf(findViewById<View>(R.id.hudDayLabel), timeline, text).forEach {
            it.visibility = if (show) View.VISIBLE else View.GONE
        }
        if (!show) return
        timeline.setData(events.map {
            HudTimelineView.Segment(it.begin, it.end, ReminderKind.of(it.title).color, current = sameEvent(it, r))
        })
        val idx = events.indexOfFirst { sameEvent(it, r) }
        val position = if (idx >= 0) idx + 1 else events.count { it.begin <= r.begin }
        val remaining = events.count { it.begin > r.begin }
        val lastEnd = events.maxOf { it.end }
        text.text = "ATTIVITÀ $position/${events.size}   ·   RESTANTI $remaining\n" +
            "GIORNATA ${hm.format(Date(events.first().begin))} → ${hm.format(Date(lastEnd))}   ·   LIBERO DALLE ${hm.format(Date(lastEnd))}"
    }

    private fun renderNext(r: Reminder, events: List<DayEvent>) {
        val box = findViewById<LinearLayout>(R.id.hudNext)
        box.removeAllViews()
        events.filter { it.begin > r.begin + 30_000 }.take(3).forEach { e ->
            box.addView(nextRow(hm.format(Date(e.begin)), e.title, e.begin, r))
        }
        // Prossima sveglia (anche domani).
        val alarm = Prefs.scheduled(this).firstOrNull { it.begin > r.begin }
        if (alarm != null) {
            val f = SimpleDateFormat("EEE HH:mm", Locale.ITALY)
            box.addView(nextRow(f.format(Date(alarm.begin)).uppercase(Locale.ITALY), "Sveglia", alarm.begin, r, glyph = "◉"))
        }
        findViewById<View>(R.id.hudNextLabel).visibility = if (box.childCount == 0) View.GONE else View.VISIBLE
    }

    private fun nextRow(time: String, title: String, begin: Long, r: Reminder, glyph: String? = null): View {
        val kind = ReminderKind.of(title)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12f).toInt(), dp(10f).toInt(), dp(12f).toInt(), dp(10f).toInt())
            background = box(0x0AFFFFFF, 0x1FFFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(6f).toInt() }
        }
        row.addView(TextView(this).apply {
            text = time
            typeface = HudFonts.mono
            setTextColor(0xFFECEFF4.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = dp(72f).toInt()
        })
        row.addView(TextView(this).apply {
            text = "${glyph ?: kind.glyph}  ${AlarmService.cleanTitle(title)}"
            typeface = HudFonts.light
            setTextColor(kind.color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = "+${shortDuration(begin - r.begin)}"
            typeface = HudFonts.mono
            setTextColor(0x80FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        return row
    }

    private fun styleButtons(r: Reminder, c: Int) {
        findViewById<TextView>(R.id.hudBtnCalendar).apply {
            setTextColor(0xB3FFFFFF.toInt())
            background = box(0x00000000, 0x40FFFFFF)
            setOnClickListener {
                Reminders.dismiss(this@ReminderActivity, r)
                try { startActivity(Reminders.calendarIntent(this@ReminderActivity, r)) } catch (_: Exception) {}
                finish()
            }
        }
        findViewById<TextView>(R.id.hudBtnLater).apply {
            text = "+${Reminders.SNOOZE_MINUTES} MIN"
            setTextColor(c)
            background = box(withAlpha(c, 18), withAlpha(c, 200))
            setOnClickListener {
                Reminders.snooze(this@ReminderActivity, r)
                finish()
            }
        }
        findViewById<TextView>(R.id.hudBtnOk).apply {
            setTextColor(0xFF05080B.toInt())
            background = box(c, c)
            setOnClickListener {
                Reminders.dismiss(this@ReminderActivity, r)
                finish()
            }
        }
    }

    // ------------------------------------------------------------------ live

    private fun updateLive(animate: Boolean) {
        val r = reminder ?: return
        val now = System.currentTimeMillis()
        val ring = findViewById<HudRingView>(R.id.hudRing)
        val status = findViewById<TextView>(R.id.hudStatus)
        when {
            now < r.begin - 60_000 -> {
                status.text = "INIZIA TRA ${shortDuration(r.begin - now).uppercase(Locale.ITALY)}"
                ring.mainText = clockDuration(r.begin - now)
                ring.subText = "al via"
                ring.setProgress(0f, animate)
            }
            r.end > r.begin && now < r.end -> {
                val frac = ((now - r.begin).toFloat() / (r.end - r.begin)).coerceIn(0f, 1f)
                status.text = if (now < r.begin + 60_000) "INIZIA ORA" else "IN CORSO · ${(frac * 100).toInt()}%"
                ring.mainText = clockDuration(r.end - now)
                ring.subText = "rimanente"
                ring.setProgress(frac, animate)
            }
            r.end in 1..now -> {
                status.text = "TERMINATO"
                ring.mainText = "0:00"
                ring.subText = "concluso"
                ring.setProgress(1f, animate)
            }
            else -> {
                status.text = "ADESSO"
                ring.mainText = hm.format(Date(r.begin))
                ring.subText = "orario"
                ring.setProgress(1f, animate)
            }
        }
    }

    private fun startAutoClose(c: Int) {
        val bar = findViewById<View>(R.id.hudAutoBar)
        bar.setBackgroundColor(withAlpha(c, 200))
        bar.visibility = View.VISIBLE
        autoClose?.cancel()
        autoClose = ObjectAnimator.ofFloat(bar, View.SCALE_X, 1f, 0f).apply {
            duration = AUTO_CLOSE_MS
            interpolator = LinearInterpolator()
            start()
        }
        handler.removeCallbacks(closeRunnable)
        handler.postDelayed(closeRunnable, AUTO_CLOSE_MS)
    }

    /** Appena l'utente tocca lo schermo, il popup non si chiude più da solo. */
    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (ev.action == MotionEvent.ACTION_DOWN && autoClose != null) {
            autoClose?.cancel()
            autoClose = null
            handler.removeCallbacks(closeRunnable)
            findViewById<View>(R.id.hudAutoBar).visibility = View.INVISIBLE
        }
        return super.dispatchTouchEvent(ev)
    }

    // ------------------------------------------------------------------ voce

    private fun speechText(r: Reminder, events: List<DayEvent>): String {
        val now = System.currentTimeMillis()
        val sb = StringBuilder("Sono le ${spokenTime(now)}. ")
        sb.append(if (now < r.begin - 60_000) "Tra ${spokenDuration(r.begin - now)}: " else "Inizia ")
        sb.append(r.cleanTitle.replace("–", ",").replace(" - ", ", "))
        if (r.end > r.begin) sb.append(", fino alle ${spokenTime(r.end)}")
        sb.append(".")
        val next = events.firstOrNull { it.begin > r.begin + 30_000 }
        if (next != null) {
            sb.append(" Dopo: ${AlarmService.cleanTitle(next.title).replace("–", ",")}, alle ${spokenTime(next.begin)}.")
        }
        return sb.toString()
    }

    private fun speak(r: Reminder, text: String) {
        if (!Prefs.reminderVoice(this)) return
        val am = getSystemService(AudioManager::class.java)
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return // silenzioso o vibrazione
        synchronized(spoken) {
            if (!spoken.add(r.code to r.begin)) return
        }
        pendingSpeech = text
        if (tts == null) {
            tts = TextToSpeech(applicationContext) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.ITALIAN
                    tts?.setSpeechRate(1.02f)
                    tts?.setPitch(0.92f)
                    tts?.setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANT)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    ttsReady = true
                    handler.post { flushSpeech() }
                }
            }
        } else flushSpeech()
    }

    private fun flushSpeech() {
        val t = pendingSpeech ?: return
        if (!ttsReady) return
        pendingSpeech = null
        // Lascia finire il suono della notifica prima di parlare.
        handler.postDelayed({ tts?.speak(t, TextToSpeech.QUEUE_FLUSH, null, "jarvis-reminder") }, 1200)
    }

    // ------------------------------------------------------------ formattazione

    private fun shortDuration(ms: Long): String {
        val mins = ((ms + 59_999) / 60_000L).coerceAtLeast(0)
        val h = mins / 60
        val m = mins % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m"
        }
    }

    private fun clockDuration(ms: Long): String {
        val mins = ((ms + 59_999) / 60_000L).coerceAtLeast(0)
        return "${mins / 60}:${String.format(Locale.ITALY, "%02d", mins % 60)}"
    }

    private fun spokenTime(t: Long): String {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = t }
        val h = c.get(java.util.Calendar.HOUR_OF_DAY)
        val m = c.get(java.util.Calendar.MINUTE)
        return if (m == 0) "$h" else "$h e $m"
    }

    private fun spokenDuration(ms: Long): String {
        val mins = ((ms + 59_999) / 60_000L).coerceAtLeast(1)
        val h = mins / 60
        val m = mins % 60
        val hs = if (h == 1L) "un'ora" else "$h ore"
        val mm = if (m == 1L) "un minuto" else "$m minuti"
        return when {
            h == 0L -> mm
            m == 0L -> hs
            else -> "$hs e $mm"
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        autoClose?.cancel()
        tts?.stop()
        tts?.shutdown()
        io.shutdown()
        super.onDestroy()
    }

    companion object {
        private const val AUTO_CLOSE_MS = 90_000L
        /** Promemoria già letti ad alta voce (per non ripeterli se il popup si riapre). */
        private val spoken = mutableSetOf<Pair<Int, Long>>()
    }
}
