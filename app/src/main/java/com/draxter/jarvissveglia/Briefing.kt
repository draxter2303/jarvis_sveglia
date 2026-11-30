package com.draxter.jarvissveglia

import android.content.Context
import java.util.Calendar

/** Testo del briefing del mattino: saluto, meteo e giornata. */
object Briefing {

    fun greeting(now: Long = System.currentTimeMillis()): String {
        val h = Calendar.getInstance().apply { timeInMillis = now }.get(Calendar.HOUR_OF_DAY)
        return when (h) {
            in 4..11 -> "Buongiorno."
            in 12..17 -> "Buon pomeriggio."
            else -> "Buonasera."
        }
    }

    fun todayEvents(ctx: Context): List<DayEvent> =
        CalendarRepo.dayEvents(ctx, System.currentTimeMillis())
            .filter { !CalendarRepo.isAlarmTitle(ctx, it.title) }

    fun build(events: List<DayEvent>, weather: WeatherInfo?): String {
        val now = System.currentTimeMillis()
        val sb = StringBuilder("${greeting(now)} Sono le ${spokenTime(now)}, ${spokenDate(now)}. ")

        if (weather != null) sb.append(WeatherRepo.spoken(weather)).append(" ")

        if (events.isEmpty()) {
            sb.append("Oggi il calendario è libero. Buona giornata.")
            return sb.toString()
        }
        val upcoming = events.filter { it.end > now }
        sb.append("Oggi hai ${events.size} attività in programma. ")
        upcoming.firstOrNull()?.let {
            sb.append("Si comincia con ${spoken(it.title)}, alle ${spokenTime(it.begin)}. ")
        }
        upcoming.firstOrNull { ReminderKind.of(it.title) == ReminderKind.TRAINING }?.let {
            val what = spoken(it.title).replace("Allenamento", "", ignoreCase = true).trim(',', ' ')
            sb.append("Allenamento alle ${spokenTime(it.begin)}")
            if (what.isNotBlank()) sb.append(": $what")
            sb.append(". ")
        }
        val studyMin = events.filter { ReminderKind.of(it.title) == ReminderKind.STUDY }
            .sumOf { (it.end - it.begin) / 60_000L }
        if (studyMin > 0) {
            val subjects = events.filter { ReminderKind.of(it.title) == ReminderKind.STUDY }
                .mapNotNull { subjectOf(it.title) }.distinct()
            sb.append("Studio previsto: ${spokenHours(studyMin)}")
            if (subjects.isNotEmpty()) sb.append(", tra ${joinIt(subjects)}")
            sb.append(". ")
        }
        sb.append("La giornata finisce alle ${spokenTime(events.maxOf { it.end })}. Buona giornata.")
        return sb.toString()
    }

    /** "Studio pomeridiano - Fisica" → "fisica". */
    private fun subjectOf(title: String): String? {
        val t = AlarmService.cleanTitle(title)
        val parts = t.split(" - ", " – ")
        if (parts.size < 2) return null
        val s = parts.last().trim()
        return if (s.length in 3..30 && !s.startsWith("/")) s.lowercase() else null
    }

    private fun joinIt(items: List<String>): String =
        if (items.size == 1) items[0] else items.dropLast(1).joinToString(", ") + " e " + items.last()

    private fun spoken(title: String) = AlarmService.cleanTitle(title).replace("–", ",").replace(" - ", ", ")

    fun spokenTime(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val h = c.get(Calendar.HOUR_OF_DAY)
        val m = c.get(Calendar.MINUTE)
        return if (m == 0) "$h" else "$h e $m"
    }

    private fun spokenDate(t: Long): String {
        val c = Calendar.getInstance().apply { timeInMillis = t }
        val days = arrayOf("domenica", "lunedì", "martedì", "mercoledì", "giovedì", "venerdì", "sabato")
        val months = arrayOf("gennaio", "febbraio", "marzo", "aprile", "maggio", "giugno", "luglio",
            "agosto", "settembre", "ottobre", "novembre", "dicembre")
        val d = c.get(Calendar.DAY_OF_MONTH)
        return "${days[c.get(Calendar.DAY_OF_WEEK) - 1]} ${if (d == 1) "primo" else d.toString()} ${months[c.get(Calendar.MONTH)]}"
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
}
