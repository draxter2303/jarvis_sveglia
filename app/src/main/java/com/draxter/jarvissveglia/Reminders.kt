package com.draxter.jarvissveglia

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Tipo di attività, ricavato dal titolo: decide colore, icona ed etichetta del popup. */
enum class ReminderKind(val label: String, val glyph: String, val color: Int, val words: List<String>) {
    FOOD("Pasto", "◆", 0xFF4ADE80.toInt(), listOf("colazione", "pranzo", "cena", "merenda", "spuntino")),
    TRAINING("Allenamento", "▲", 0xFFFF8A3D.toInt(), listOf("allenamento", "palestra", "corsa", "planche", "front lever", "pull-up", "calisthenics")),
    STUDY("Studio", "■", 0xFF4DA3FF.toInt(), listOf("studio", "ripasso", "quiz", "simulazione", "interroga", "lezione", "esame", "revisione")),
    BREAK("Pausa", "●", 0xFFB18CFF.toInt(), listOf("pausa", "doccia", "recupero", "riposo")),
    TRAVEL("Viaggio", "➤", 0xFF22D3EE.toInt(), listOf("treno", "train", "volo", "bus", "viaggio")),
    ROUTINE("Routine", "◇", 0xFFC8F542.toInt(), listOf("preparazione", "routine", "sveglia")),
    OTHER("Evento", "◈", 0xFF22D3EE.toInt(), emptyList());

    companion object {
        fun of(title: String): ReminderKind {
            val t = title.lowercase()
            return values().firstOrNull { k -> k.words.any { t.contains(it) } } ?: OTHER
        }
    }
}

/** Dati di un promemoria, passati tra notifica, popup e azioni. */
data class Reminder(
    val title: String,
    val description: String,
    val begin: Long,
    val end: Long,
    val eventId: Long,
    val code: Int
) {
    val cleanTitle get() = AlarmService.cleanTitle(title)
    val kind get() = ReminderKind.of(title)

    fun timeRange(): String {
        val f = SimpleDateFormat("HH:mm", Locale.ITALY)
        return if (end > begin) "${f.format(Date(begin))} – ${f.format(Date(end))}" else f.format(Date(begin))
    }

    fun durationText(): String {
        if (end <= begin) return ""
        val mins = (end - begin) / 60_000L
        val h = mins / 60
        val m = mins % 60
        return when {
            h == 0L -> "$m min"
            m == 0L -> "$h h"
            else -> "$h h $m min"
        }
    }

    /** Righe della descrizione; le liste "a · b · c" diventano punti elenco. */
    fun bullets(): List<String> = description.lines().map { it.trim() }.filter { it.isNotEmpty() }
        .flatMap { line ->
            val parts = line.split(" · ").map { it.trim() }.filter { it.isNotEmpty() }
            if (parts.size >= 3) parts else listOf(line)
        }

    fun putInto(i: Intent): Intent = i
        .putExtra(AlarmScheduler.EXTRA_TITLE, title)
        .putExtra(AlarmScheduler.EXTRA_DESC, description)
        .putExtra(AlarmScheduler.EXTRA_BEGIN, begin)
        .putExtra(AlarmScheduler.EXTRA_END, end)
        .putExtra(AlarmScheduler.EXTRA_EVENT_ID, eventId)
        .putExtra(AlarmScheduler.EXTRA_CODE, code)

    companion object {
        fun from(i: Intent): Reminder? {
            val title = i.getStringExtra(AlarmScheduler.EXTRA_TITLE) ?: return null
            return Reminder(
                title = title,
                description = i.getStringExtra(AlarmScheduler.EXTRA_DESC) ?: "",
                begin = i.getLongExtra(AlarmScheduler.EXTRA_BEGIN, System.currentTimeMillis()),
                end = i.getLongExtra(AlarmScheduler.EXTRA_END, 0L),
                eventId = i.getLongExtra(AlarmScheduler.EXTRA_EVENT_ID, 0L),
                code = i.getIntExtra(AlarmScheduler.EXTRA_CODE, title.hashCode())
            )
        }
    }
}

object Reminders {
    const val ACTION_DONE = "com.draxter.jarvissveglia.REMINDER_DONE"
    const val ACTION_SNOOZE = "com.draxter.jarvissveglia.REMINDER_SNOOZE"
    const val SNOOZE_MINUTES = 5

    /** Prossimo evento in calendario dopo questo (promemoria o sveglia). */
    fun nextAfter(ctx: Context, r: Reminder): AlarmItem? =
        (Prefs.scheduledReminders(ctx) + Prefs.scheduled(ctx))
            .filter { it.begin > r.begin + 30_000 }
            .minByOrNull { it.begin }

    fun calendarIntent(ctx: Context, r: Reminder): Intent {
        val i = if (r.eventId > 0) {
            Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, r.eventId))
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, r.begin)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, r.end)
        } else Intent(ctx, MainActivity::class.java)
        return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun popupIntent(ctx: Context, r: Reminder): Intent =
        r.putInto(Intent(ctx, ReminderActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)

    private fun actionPi(ctx: Context, r: Reminder, action: String, reqOffset: Int): PendingIntent =
        PendingIntent.getBroadcast(
            ctx, r.code xor reqOffset,
            r.putInto(Intent(ctx, ReminderActionReceiver::class.java).setAction(action)),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

    fun show(ctx: Context, r: Reminder) {
        val kind = r.kind
        val now = System.currentTimeMillis()
        val next = nextAfter(ctx, r)
        val f = SimpleDateFormat("HH:mm", Locale.ITALY)

        val popup = PendingIntent.getActivity(
            ctx, r.code, popupIntent(ctx, r),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val openCal = PendingIntent.getActivity(
            ctx, r.code xor 0x1000, calendarIntent(ctx, r),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val headline = listOfNotNull(r.timeRange(), r.durationText().ifBlank { null }).joinToString("  ·  ")
        val big = StringBuilder(headline)
        val bullets = r.bullets()
        if (bullets.isNotEmpty()) {
            big.append("\n")
            bullets.take(10).forEach { big.append("\n•  ").append(it) }
            if (bullets.size > 10) big.append("\n…")
        }
        if (next != null) big.append("\n\n›  DOPO  ${f.format(Date(next.begin))}  ${AlarmService.cleanTitle(next.title)}")

        val builder = NotificationCompat.Builder(ctx, App.CHANNEL_REMINDER)
            .setSmallIcon(R.drawable.ic_event)
            .setColor(kind.color)
            .setContentTitle("${kind.glyph}  ${r.cleanTitle}")
            .setLargeIcon(hudIcon(ctx, r))
            .setContentText(if (now >= r.begin - 60_000) "Inizia ora  ·  $headline" else headline)
            .setStyle(NotificationCompat.BigTextStyle().bigText(big).setSummaryText(kind.label))
            .setSubText(kind.label)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setWhen(r.begin)
            .setShowWhen(true)
            .setContentIntent(popup)
            .setAutoCancel(true)
            .addAction(0, "OK", actionPi(ctx, r, ACTION_DONE, 0x2000))
            .addAction(0, "+$SNOOZE_MINUTES MIN", actionPi(ctx, r, ACTION_SNOOZE, 0x3000))
            .addAction(0, "CALENDARIO", openCal)

        // Col telefono bloccato apre il popup a tutto schermo (sbloccato resta un banner).
        if (Prefs.reminderPopup(ctx)) builder.setFullScreenIntent(popup, true)
        // Sparisce da sola quando l'evento finisce.
        if (r.end > now) builder.setTimeoutAfter(r.end - now)

        try {
            NotificationManagerCompat.from(ctx).notify(r.code, builder.build())
        } catch (_: SecurityException) {
        }

        // Con il permesso "sopra le altre app" il popup HUD si apre anche mentre usi il telefono.
        if (Prefs.reminderOverlay(ctx) && android.provider.Settings.canDrawOverlays(ctx)) {
            try {
                ctx.startActivity(popupIntent(ctx, r))
            } catch (_: Exception) {
            }
        }
    }

    /** Icona grande della notifica: anello HUD con il simbolo del tipo di attività. */
    private fun hudIcon(ctx: Context, r: Reminder): android.graphics.Bitmap {
        val size = (64 * ctx.resources.displayMetrics.density).toInt().coerceAtLeast(96)
        val bmp = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
        val c = android.graphics.Canvas(bmp)
        val color = r.kind.color
        val p = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG)
        val cx = size / 2f
        p.color = 0xFF05080B.toInt()
        c.drawCircle(cx, cx, cx, p)
        p.style = android.graphics.Paint.Style.STROKE
        // Tacche.
        for (i in 0 until 24) {
            val a = Math.toRadians(i * 15.0 - 90)
            p.strokeWidth = size * 0.012f
            p.color = withAlpha(color, if (i % 6 == 0) 230 else 90)
            val r1 = cx * 0.86f
            val r2 = cx * if (i % 6 == 0) 0.97f else 0.92f
            c.drawLine(
                cx + (r1 * Math.cos(a)).toFloat(), cx + (r1 * Math.sin(a)).toFloat(),
                cx + (r2 * Math.cos(a)).toFloat(), cx + (r2 * Math.sin(a)).toFloat(), p
            )
        }
        p.strokeWidth = size * 0.04f
        p.color = withAlpha(color, 60)
        val o = android.graphics.RectF(cx * 0.28f, cx * 0.28f, size - cx * 0.28f, size - cx * 0.28f)
        c.drawOval(o, p)
        p.color = color
        p.strokeCap = android.graphics.Paint.Cap.ROUND
        c.drawArc(o, -90f, 270f, false, p)
        p.style = android.graphics.Paint.Style.FILL
        p.textAlign = android.graphics.Paint.Align.CENTER
        p.textSize = size * 0.30f
        p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        c.drawText(r.kind.glyph, cx, cx + p.textSize * 0.36f, p)
        return bmp
    }

    fun dismiss(ctx: Context, r: Reminder) {
        NotificationManagerCompat.from(ctx).cancel(r.code)
    }

    /** Ripropone il promemoria tra qualche minuto (codice separato, la sincronizzazione non lo tocca). */
    fun snooze(ctx: Context, r: Reminder) {
        dismiss(ctx, r)
        val at = System.currentTimeMillis() + SNOOZE_MINUTES * 60_000L
        val snoozeCode = Int.MIN_VALUE + (Math.abs(r.code.toLong()) % 1_000_000L).toInt()
        AlarmScheduler.scheduleReminder(
            ctx,
            AlarmItem(r.eventId, r.begin, r.title, r.description, "", r.end),
            at, snoozeCode
        )
    }
}

/** Scatta all'orario del promemoria. */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val r = Reminder.from(intent) ?: return
        Reminders.show(ctx, r)
    }
}

/** Tasti della notifica: Ok e Posticipa. */
class ReminderActionReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val r = Reminder.from(intent) ?: return
        when (intent.action) {
            Reminders.ACTION_SNOOZE -> Reminders.snooze(ctx, r)
            else -> Reminders.dismiss(ctx, r)
        }
    }
}
