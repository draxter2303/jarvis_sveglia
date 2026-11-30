package com.draxter.jarvissveglia

import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.graphics.drawable.GradientDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.util.TypedValue
import android.view.View
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Schermata della sveglia in stile HUD: ora grande, giornata dal calendario, posticipo con un tocco
 * e spegnimento solo tenendo premuto. Dopo lo spegnimento resta aperta come briefing del mattino.
 */
class AlarmActivity : AppCompatActivity() {

    private val handler = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private var stoppedHere = false
    private var events: List<DayEvent> = emptyList()
    private var tts: TextToSpeech? = null
    private var pulse: ObjectAnimator? = null

    private val accent = 0xFFC8F542.toInt()
    private val hm = SimpleDateFormat("HH:mm", Locale.ITALY)

    private val onStateChange: () -> Unit = {
        runOnUiThread { if (!AlarmState.ringing && !stoppedHere) finish() }
    }

    private val clockTick = object : Runnable {
        override fun run() {
            val now = Date()
            findViewById<TextView>(R.id.alarmTime).text = hm.format(now)
            findViewById<TextView>(R.id.alarmSeconds).text = SimpleDateFormat(":ss", Locale.ITALY).format(now)
            findViewById<TextView>(R.id.alarmDate).text =
                SimpleDateFormat("EEEE d MMMM yyyy", Locale.ITALY).format(now).uppercase(Locale.ITALY)
            handler.postDelayed(this, 1000)
        }
    }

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
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_alarm)

        val hud = findViewById<HudFrameLayout>(R.id.hud)
        hud.accent = accent
        findViewById<TextView>(R.id.alarmSeconds).setTextColor(accent)
        findViewById<View>(R.id.alarmPulse).apply {
            background = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(accent) }
            pulse = ObjectAnimator.ofFloat(this, View.ALPHA, 1f, 0.1f).apply {
                duration = 600
                repeatMode = ValueAnimator.REVERSE
                repeatCount = ValueAnimator.INFINITE
                start()
            }
        }
        setRingingUi()

        findViewById<TextView>(R.id.btnSnooze).apply {
            text = "+${Prefs.snoozeMinutes(this@AlarmActivity)} MIN  ·  POSTICIPA"
            setTextColor(0xCCFFFFFF.toInt())
            background = box(0x0DFFFFFF, 0x4DFFFFFF)
            setOnClickListener {
                if (stoppedHere) {
                    finish()
                } else {
                    AlarmService.send(this@AlarmActivity, AlarmService.ACTION_SNOOZE)
                    finish()
                }
            }
        }
        findViewById<HudHoldButton>(R.id.btnHoldStop).apply {
            color = accent
            onComplete = { onStopped() }
        }

        // Il tasto indietro non spegne la sveglia; dopo lo spegnimento chiude.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (stoppedHere) finish()
            }
        })
        AlarmState.addListener(onStateChange)

        handler.post(clockTick)
        val content = findViewById<View>(R.id.hudContent)
        content.alpha = 0f
        content.translationY = dp(24f)
        content.animate().alpha(1f).translationY(0f).setDuration(600)
            .setInterpolator(DecelerateInterpolator()).start()
        hud.post { hud.playScan() }

        loadDay()
    }

    override fun onResume() {
        super.onResume()
        if (!AlarmState.ringing && !stoppedHere) finish()
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    private fun box(fill: Int, stroke: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(1f).toInt(), stroke)
        cornerRadius = dp(3f)
    }

    private fun setRingingUi() {
        findViewById<TextView>(R.id.alarmState).apply {
            text = "IN SUONERIA"
            setTextColor(accent)
        }
        findViewById<TextView>(R.id.alarmGreeting).text = greeting()
    }

    private fun greeting(): String {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return when (h) {
            in 4..11 -> "Buongiorno."
            in 12..17 -> "Buon pomeriggio."
            else -> "Buonasera."
        }
    }

    // --------------------------------------------------------------- giornata

    private fun loadDay() {
        io.execute {
            val list = CalendarRepo.dayEvents(this, System.currentTimeMillis())
                .filter { !CalendarRepo.isAlarmTitle(this, it.title) }
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                events = list
                renderDay()
            }
        }
    }

    private fun renderDay() {
        val now = System.currentTimeMillis()
        val summary = findViewById<TextView>(R.id.alarmSummary)
        val empty = events.isEmpty()
        listOf(R.id.alarmDayLabel, R.id.alarmTimeline, R.id.alarmPlanLabel, R.id.alarmPlan, R.id.alarmStats)
            .forEach { findViewById<View>(it).visibility = if (empty) View.GONE else View.VISIBLE }
        findViewById<View>(R.id.alarmEmpty).visibility = if (empty) View.VISIBLE else View.GONE
        if (empty) {
            summary.text = "›  Oggi il calendario è libero."
            return
        }

        val first = events.firstOrNull { it.end > now } ?: events.first()
        val lastEnd = events.maxOf { it.end }
        summary.text = "›  ${events.size} attività in programma. Si parte alle ${hm.format(Date(first.begin))} " +
            "con ${AlarmService.cleanTitle(first.title)}. Giornata fino alle ${hm.format(Date(lastEnd))}."

        // Numeri della giornata.
        val stats = findViewById<LinearLayout>(R.id.alarmStats)
        stats.removeAllViews()
        val studyMin = events.filter { ReminderKind.of(it.title) == ReminderKind.STUDY }
            .sumOf { (it.end - it.begin) / 60_000L }
        val training = events.firstOrNull { ReminderKind.of(it.title) == ReminderKind.TRAINING }
        stats.addView(statCell("ATTIVITÀ", events.size.toString(), accent))
        stats.addView(statCell("STUDIO", durationShort(studyMin), ReminderKind.STUDY.color))
        stats.addView(statCell("FINE", hm.format(Date(lastEnd)), 0xFFECEFF4.toInt()))
        if (training != null) {
            stats.addView(statCell("ALLENAMENTO", hm.format(Date(training.begin)), ReminderKind.TRAINING.color))
        }

        findViewById<HudTimelineView>(R.id.alarmTimeline).setData(events.map {
            HudTimelineView.Segment(it.begin, it.end, ReminderKind.of(it.title).color, current = it == first)
        })

        // Programma completo.
        val plan = findViewById<LinearLayout>(R.id.alarmPlan)
        plan.removeAllViews()
        events.forEachIndexed { i, e ->
            val row = planRow(e, highlight = e == first)
            plan.addView(row)
            row.alpha = 0f
            row.translationX = dp(12f)
            row.animate().alpha(1f).translationX(0f).setStartDelay(300L + i * 45L).setDuration(320).start()
        }
    }

    private fun statCell(key: String, value: String, color: Int): View {
        val cell = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(10f).toInt(), dp(8f).toInt(), dp(10f).toInt(), dp(8f).toInt())
            background = box(0x0AFFFFFF, withAlpha(color, 90))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f).toInt()
            }
        }
        cell.addView(TextView(this).apply {
            text = key
            typeface = HudFonts.mono
            letterSpacing = 0.12f
            setTextColor(0x80FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 8.5f)
            maxLines = 1
        })
        cell.addView(TextView(this).apply {
            text = value
            typeface = HudFonts.light
            setTextColor(color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            maxLines = 1
        })
        return cell
    }

    private fun planRow(e: DayEvent, highlight: Boolean): View {
        val kind = ReminderKind.of(e.title)
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(dp(12f).toInt(), dp(9f).toInt(), dp(12f).toInt(), dp(9f).toInt())
            background = if (highlight) box(withAlpha(kind.color, 22), withAlpha(kind.color, 170))
            else box(0x08FFFFFF, 0x14FFFFFF)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(5f).toInt() }
        }
        row.addView(TextView(this).apply {
            text = hm.format(Date(e.begin))
            typeface = HudFonts.mono
            setTextColor(if (highlight) 0xFFFFFFFF.toInt() else 0xB3FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            minWidth = dp(56f).toInt()
        })
        row.addView(TextView(this).apply {
            text = "${kind.glyph}  ${AlarmService.cleanTitle(e.title)}"
            typeface = HudFonts.light
            setTextColor(kind.color)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        row.addView(TextView(this).apply {
            text = durationShort((e.end - e.begin) / 60_000L)
            typeface = HudFonts.mono
            setTextColor(0x80FFFFFF.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        return row
    }

    private fun durationShort(mins: Long): String {
        val h = mins / 60
        val m = mins % 60
        return when {
            mins <= 0 -> "—"
            h == 0L -> "${m}m"
            m == 0L -> "${h}h"
            else -> "${h}h${String.format(Locale.ITALY, "%02d", m)}"
        }
    }

    // --------------------------------------------------------------- spegnimento

    private fun onStopped() {
        stoppedHere = true
        AlarmService.send(this, AlarmService.ACTION_STOP)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        findViewById<TextView>(R.id.alarmState).apply {
            text = "BRIEFING"
            setTextColor(0xFFECEFF4.toInt())
        }
        pulse?.cancel()
        findViewById<View>(R.id.alarmPulse).alpha = 1f
        findViewById<TextView>(R.id.alarmBrand).text = "◢ JARVIS // BRIEFING DEL MATTINO"
        findViewById<TextView>(R.id.btnSnooze).apply {
            text = "CHIUDI"
            setTextColor(0xFF05080B.toInt())
            background = box(accent, accent)
        }
        findViewById<HudHoldButton>(R.id.btnHoldStop).animate().alpha(0f).setDuration(400)
            .withEndAction { findViewById<View>(R.id.btnHoldStop).visibility = View.GONE }.start()
        findViewById<HudFrameLayout>(R.id.hud).playScan()

        speakBriefing()
        // Il briefing si chiude da solo dopo 2 minuti.
        handler.postDelayed({ finish() }, 120_000)
    }

    private fun speakBriefing() {
        if (!Prefs.reminderVoice(this)) return
        val am = getSystemService(AudioManager::class.java)
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL) return
        val text = briefingText()
        tts = TextToSpeech(applicationContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.ITALIAN
                tts?.setSpeechRate(1.0f)
                tts?.setPitch(0.92f)
                tts?.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ASSISTANT)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                handler.postDelayed({ tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "jarvis-briefing") }, 600)
            }
        }
    }

    private fun briefingText(): String {
        val now = System.currentTimeMillis()
        val sb = StringBuilder("${greeting()} Sono le ${spokenTime(now)}. ")
        if (events.isEmpty()) {
            sb.append("Oggi il calendario è libero.")
            return sb.toString()
        }
        val upcoming = events.filter { it.end > now }
        sb.append("Oggi hai ${events.size} attività. ")
        upcoming.firstOrNull()?.let {
            sb.append("Si comincia con ${spoken(it.title)}, alle ${spokenTime(it.begin)}. ")
        }
        events.firstOrNull { ReminderKind.of(it.title) == ReminderKind.TRAINING && it.end > now }?.let {
            sb.append("Allenamento: ${spoken(it.title).replace("Allenamento", "").trim(',', ' ')}, alle ${spokenTime(it.begin)}. ")
        }
        val studyMin = events.filter { ReminderKind.of(it.title) == ReminderKind.STUDY }
            .sumOf { (it.end - it.begin) / 60_000L }
        if (studyMin > 0) sb.append("Studio previsto: ${spokenHours(studyMin)}. ")
        sb.append("La giornata finisce alle ${spokenTime(events.maxOf { it.end })}.")
        return sb.toString()
    }

    private fun spoken(title: String) = AlarmService.cleanTitle(title).replace("–", ",").replace(" - ", ", ")

    private fun spokenTime(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        return if (m == 0) "$h" else "$h e $m"
    }

    private fun spokenHours(mins: Long): String {
        val h = mins / 60
        val m = mins % 60
        val hs = if (h == 1L) "un'ora" else "$h ore"
        return when {
            h == 0L -> "$m minuti"
            m == 0L -> hs
            else -> "$hs e $m minuti"
        }
    }

    override fun onDestroy() {
        AlarmState.removeListener(onStateChange)
        pulse?.cancel()
        handler.removeCallbacksAndMessages(null)
        tts?.stop()
        tts?.shutdown()
        io.shutdown()
        super.onDestroy()
    }
}
