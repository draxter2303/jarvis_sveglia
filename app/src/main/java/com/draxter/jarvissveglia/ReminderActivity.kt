package com.draxter.jarvissveglia

import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Popup del promemoria: scheda colorata per tipo di attività, sopra il blocco schermo. */
class ReminderActivity : AppCompatActivity() {

    private var reminder: Reminder? = null
    private val handler = Handler(Looper.getMainLooper())
    private val ticker = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 30_000)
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
        setContentView(R.layout.activity_reminder)
        bind(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        bind(intent)
    }

    private fun dp(v: Float) = TypedValue.applyDimension(
        TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics
    )

    private fun bind(intent: Intent) {
        val r = Reminder.from(intent) ?: run { finish(); return }
        reminder = r
        val kind = r.kind
        val color = kind.color
        val soft = (color and 0x00FFFFFF) or 0x33000000

        findViewById<View>(R.id.accentStrip).setBackgroundColor(color)
        findViewById<TextView>(R.id.emoji).apply {
            text = kind.emoji
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(soft)
            }
        }
        findViewById<TextView>(R.id.kindLabel).apply {
            text = kind.label.uppercase(Locale.ITALY)
            setTextColor(color)
        }
        findViewById<TextView>(R.id.title).text = r.cleanTitle
        findViewById<TextView>(R.id.timeRange).text =
            listOf(r.timeRange(), r.durationText()).filter { it.isNotBlank() }.joinToString("  ·  ")
        findViewById<LinearProgressIndicator>(R.id.progress).apply {
            setIndicatorColor(color)
            trackColor = 0xFF2B303A.toInt()
            visibility = if (r.end > r.begin) View.VISIBLE else View.GONE
        }

        // Descrizione a punti.
        val list = findViewById<LinearLayout>(R.id.bulletList)
        list.removeAllViews()
        val bullets = r.bullets()
        val scroll = findViewById<ScrollView>(R.id.bulletScroll)
        scroll.visibility = if (bullets.isEmpty()) View.GONE else View.VISIBLE
        bullets.forEach { line ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, dp(4f).toInt(), 0, dp(4f).toInt())
            }
            val dot = View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(color)
                }
                layoutParams = LinearLayout.LayoutParams(dp(6f).toInt(), dp(6f).toInt()).apply {
                    topMargin = dp(8f).toInt()
                    marginEnd = dp(12f).toInt()
                }
            }
            val tv = TextView(this).apply {
                text = line
                setTextColor(0xFFECEFF4.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                setLineSpacing(dp(2f), 1f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            row.addView(dot)
            row.addView(tv)
            list.addView(row)
        }
        // La lista non deve spingere i tasti fuori dallo schermo.
        scroll.post {
            val max = (resources.displayMetrics.heightPixels * 0.38).toInt()
            if (scroll.height > max) {
                scroll.layoutParams = scroll.layoutParams.apply { height = max }
            }
        }

        // Evento successivo.
        val next = Reminders.nextAfter(this, r)
        val nextView = findViewById<TextView>(R.id.nextEvent)
        if (next != null) {
            val f = SimpleDateFormat("HH:mm", Locale.ITALY)
            nextView.text = "Dopo  ·  ${f.format(Date(next.begin))}  ${ReminderKind.of(next.title).emoji} ${AlarmService.cleanTitle(next.title)}"
            nextView.visibility = View.VISIBLE
        } else nextView.visibility = View.GONE

        // Tasti.
        findViewById<Button>(R.id.btnOk).apply {
            backgroundTintList = ColorStateList.valueOf(color)
            setTextColor(0xFF11160A.toInt())
            setOnClickListener {
                Reminders.dismiss(this@ReminderActivity, r)
                finish()
            }
        }
        findViewById<Button>(R.id.btnLater).apply {
            text = "Tra ${Reminders.SNOOZE_MINUTES} min"
            setTextColor(color)
            strokeColorCompat(this, color)
            setOnClickListener {
                Reminders.snooze(this@ReminderActivity, r)
                finish()
            }
        }
        findViewById<Button>(R.id.btnCalendar).apply {
            setTextColor(0xFF9AA2B1.toInt())
            setOnClickListener {
                Reminders.dismiss(this@ReminderActivity, r)
                try {
                    startActivity(Reminders.calendarIntent(this@ReminderActivity, r))
                } catch (_: Exception) {
                }
                finish()
            }
        }
        // Tocco fuori dalla scheda: chiude il popup ma lascia la notifica.
        findViewById<View>(R.id.scrim).setOnClickListener { finish() }
        findViewById<View>(R.id.card).apply {
            clipToOutline = true
            setOnClickListener { }
        }

        handler.removeCallbacks(ticker)
        handler.post(ticker)
    }

    private fun strokeColorCompat(b: Button, color: Int) {
        if (b is com.google.android.material.button.MaterialButton) {
            b.strokeColor = ColorStateList.valueOf(color)
        }
    }

    private fun updateStatus() {
        val r = reminder ?: return
        val now = System.currentTimeMillis()
        val status = findViewById<TextView>(R.id.status)
        val progress = findViewById<LinearProgressIndicator>(R.id.progress)
        status.text = when {
            now < r.begin - 60_000 -> "Tra ${minutesText(r.begin - now)}"
            r.end > now && now > r.begin + 60_000 -> "In corso  ·  finisce tra ${minutesText(r.end - now)}"
            r.end in 1..now -> "Terminato"
            else -> "Inizia ora"
        }
        if (r.end > r.begin) {
            val frac = ((now - r.begin).toDouble() / (r.end - r.begin)).coerceIn(0.0, 1.0)
            progress.setProgressCompat((frac * 100).toInt(), true)
        }
        if (r.end in 1..now) {
            handler.removeCallbacks(ticker)
        }
    }

    private fun minutesText(ms: Long): String {
        val mins = ((ms + 59_999) / 60_000L).coerceAtLeast(1)
        val h = mins / 60
        val m = mins % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }

    override fun onDestroy() {
        handler.removeCallbacks(ticker)
        super.onDestroy()
    }
}
