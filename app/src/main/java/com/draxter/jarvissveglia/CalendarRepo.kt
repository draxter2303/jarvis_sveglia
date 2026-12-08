package com.draxter.jarvissveglia

import android.Manifest
import android.accounts.Account
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.os.Bundle
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat

data class CalendarInfo(
    val id: Long,
    val name: String,
    val account: String,
    val accountType: String,
    val visible: Boolean,
    val syncEvents: Boolean
) {
    val isGoogle get() = accountType == "com.google"
}

data class DayEvent(
    val eventId: Long,
    val begin: Long,
    val end: Long,
    val title: String,
    val location: String,
    val calendarName: String
)

/**
 * Legge il calendario del telefono (che Android tiene sincronizzato con Google Calendar).
 * Usa la tabella Instances, così anche gli eventi ricorrenti vengono espansi uno per uno.
 */
object CalendarRepo {
    private const val TAG = "CalendarRepo"

    fun hasPermission(ctx: Context) = ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.READ_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED

    fun hasWritePermission(ctx: Context) = ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.WRITE_CALENDAR
    ) == PackageManager.PERMISSION_GRANTED

    private fun instancesUri(ctx: Context, from: Long, days: Int = Prefs.lookaheadDays(ctx)) =
        CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from)
            ContentUris.appendId(it, from + days * 24L * 60 * 60 * 1000)
        }.build()

    fun isAlarmTitle(ctx: Context, title: String): Boolean {
        val keyword = Prefs.keyword(ctx).trim().lowercase()
        return keyword.isNotBlank() && title.lowercase().contains(keyword)
    }

    /** Sveglie: eventi il cui titolo contiene la parola chiave. */
    fun queryAlarms(ctx: Context): List<AlarmItem> =
        queryEvents(ctx, Prefs.lookaheadDays(ctx)).filter { isAlarmTitle(ctx, it.title) }
            .distinctBy { it.begin / 60_000L } // stesso orario da calendari diversi

    /** Promemoria: tutti gli altri eventi con un orario. */
    fun queryReminders(ctx: Context): List<AlarmItem> =
        queryEvents(ctx, Prefs.REMINDER_DAYS).filter { !isAlarmTitle(ctx, it.title) }
            .distinctBy { "${it.begin / 60_000L}|${it.title}" }

    private fun queryEvents(ctx: Context, days: Int): List<AlarmItem> {
        if (!hasPermission(ctx)) return emptyList()

        val now = System.currentTimeMillis()
        val projection = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.DESCRIPTION,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.STATUS,
            CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
            CalendarContract.Instances.END
        )
        val out = mutableListOf<AlarmItem>()
        try {
            ctx.contentResolver.query(
                instancesUri(ctx, now - 60L * 60 * 1000, days), projection, null, null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val title = c.getString(2) ?: continue
                    if (c.getInt(4) == 1) continue // eventi di tutto il giorno
                    val status = if (c.isNull(5)) -1 else c.getInt(5)
                    if (status == CalendarContract.Instances.STATUS_CANCELED) continue
                    val begin = c.getLong(1)
                    if (begin <= now) continue
                    out += AlarmItem(
                        eventId = c.getLong(0),
                        begin = begin,
                        title = title,
                        description = c.getString(3) ?: "",
                        calendarName = c.getString(6) ?: "",
                        end = if (c.isNull(7)) 0L else c.getLong(7)
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lettura calendario fallita", e)
        }
        return out
    }

    /** Tutti gli eventi con orario della giornata che contiene [dayOf] (per la linea del tempo). */
    fun dayEvents(ctx: Context, dayOf: Long): List<DayEvent> {
        if (!hasPermission(ctx)) return emptyList()
        val cal = java.util.Calendar.getInstance().apply {
            timeInMillis = dayOf
            set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, start)
            ContentUris.appendId(it, start + 24L * 60 * 60 * 1000)
        }.build()
        val out = mutableListOf<DayEvent>()
        try {
            ctx.contentResolver.query(
                uri,
                arrayOf(
                    CalendarContract.Instances.EVENT_ID,
                    CalendarContract.Instances.BEGIN,
                    CalendarContract.Instances.END,
                    CalendarContract.Instances.TITLE,
                    CalendarContract.Instances.EVENT_LOCATION,
                    CalendarContract.Instances.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Instances.ALL_DAY,
                    CalendarContract.Instances.STATUS
                ),
                null, null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    if (c.getInt(6) == 1) continue
                    if (!c.isNull(7) && c.getInt(7) == CalendarContract.Instances.STATUS_CANCELED) continue
                    out += DayEvent(
                        eventId = c.getLong(0),
                        begin = c.getLong(1),
                        end = if (c.isNull(2)) c.getLong(1) else c.getLong(2),
                        title = c.getString(3) ?: "",
                        location = c.getString(4) ?: "",
                        calendarName = c.getString(5) ?: ""
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lettura giornata fallita", e)
        }
        return out.distinctBy { "${it.begin / 60_000L}|${it.title}" }
    }

    fun calendars(ctx: Context): List<CalendarInfo> {
        if (!hasPermission(ctx)) return emptyList()
        val out = mutableListOf<CalendarInfo>()
        try {
            ctx.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                arrayOf(
                    CalendarContract.Calendars._ID,
                    CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
                    CalendarContract.Calendars.ACCOUNT_NAME,
                    CalendarContract.Calendars.ACCOUNT_TYPE,
                    CalendarContract.Calendars.VISIBLE,
                    CalendarContract.Calendars.SYNC_EVENTS
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    out += CalendarInfo(
                        id = c.getLong(0),
                        name = c.getString(1) ?: "?",
                        account = c.getString(2) ?: "",
                        accountType = c.getString(3) ?: "",
                        visible = c.getInt(4) == 1,
                        syncEvents = c.getInt(5) == 1
                    )
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Lettura calendari fallita", e)
        }
        return out
    }

    /** Problemi di sincronizzazione del telefono con Google (vuoto = tutto a posto). */
    fun syncProblems(ctx: Context): List<String> {
        if (!hasPermission(ctx)) return emptyList()
        val out = mutableListOf<String>()
        try {
            if (!ContentResolver.getMasterSyncAutomatically()) {
                out += "La sincronizzazione automatica del telefono è SPENTA: gli eventi nuovi non arrivano da Google."
            }
            calendars(ctx).filter { it.isGoogle }.map { it.account }.distinct().forEach { name ->
                val acc = Account(name, "com.google")
                if (!ContentResolver.getSyncAutomatically(acc, CalendarContract.AUTHORITY)) {
                    out += "Sincronizzazione di Calendario spenta per $name."
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Stato sincronizzazione non leggibile", e)
        }
        return out
    }

    /** True se Android sta sincronizzando (o sta per farlo) un calendario Google. */
    fun syncInProgress(ctx: Context): Boolean = try {
        calendars(ctx).filter { it.isGoogle }.map { it.account }.distinct().any { name ->
            val acc = Account(name, "com.google")
            ContentResolver.isSyncActive(acc, CalendarContract.AUTHORITY) ||
                ContentResolver.isSyncPending(acc, CalendarContract.AUTHORITY)
        }
    } catch (e: Exception) {
        false
    }

    /** Testo di diagnostica: cosa vede l'app nel calendario del telefono. */
    fun diagnose(ctx: Context): String {
        if (!hasPermission(ctx)) return "Permesso calendario NON concesso."
        val cals = calendars(ctx)
        if (cals.isEmpty()) return "Il telefono non ha nessun calendario.\nAggiungi il tuo account Google in Impostazioni > Account e attiva la sincronizzazione di Calendario."

        val keyword = Prefs.keyword(ctx).trim().lowercase()
        val total = mutableMapOf<Long, Int>()
        val matching = mutableMapOf<Long, Int>()
        try {
            ctx.contentResolver.query(
                instancesUri(ctx, System.currentTimeMillis()),
                arrayOf(CalendarContract.Instances.CALENDAR_ID, CalendarContract.Instances.TITLE),
                null, null, null
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    total[id] = (total[id] ?: 0) + 1
                    if ((c.getString(1) ?: "").lowercase().contains(keyword)) {
                        matching[id] = (matching[id] ?: 0) + 1
                    }
                }
            }
        } catch (e: Exception) {
            return "Errore leggendo gli eventi: ${e.message}"
        }

        val days = Prefs.lookaheadDays(ctx)
        val sb = StringBuilder()
        val problems = syncProblems(ctx)
        if (problems.isNotEmpty()) {
            problems.forEach { sb.append("⚠ ").append(it).append("\n") }
            sb.append("\n")
        } else if (syncInProgress(ctx)) {
            sb.append("↻ Sincronizzazione con Google in corso…\n\n")
        } else {
            sb.append("✓ Sincronizzazione con Google attiva\n\n")
        }
        sb.append("Account Google sul telefono: ")
        val googleAccounts = cals.filter { it.isGoogle }.map { it.account }.distinct()
        sb.append(if (googleAccounts.isEmpty()) "NESSUNO" else googleAccounts.joinToString())
        sb.append("\n\nCalendari (eventi nei prossimi $days giorni / con \"${Prefs.keyword(ctx)}\"):\n")
        cals.sortedByDescending { it.isGoogle }.forEach { cal ->
            val flags = buildList {
                if (!cal.syncEvents) add("NON sincronizzato")
                if (!cal.visible) add("nascosto")
            }
            sb.append("• ${cal.name}  [${total[cal.id] ?: 0} / ${matching[cal.id] ?: 0}]")
            if (cal.account.isNotBlank() && cal.account != cal.name) sb.append("\n   ${cal.account}")
            if (flags.isNotEmpty()) sb.append("  ⚠ ${flags.joinToString()}")
            sb.append("\n")
        }
        return sb.toString().trimEnd()
    }

    /** Calendari Google con la sincronizzazione spenta o nascosti. */
    fun disabledGoogleCalendars(ctx: Context) =
        calendars(ctx).filter { it.isGoogle && (!it.syncEvents || !it.visible) }

    /** Accende sincronizzazione e visibilità di tutti i calendari Google. */
    fun enableGoogleCalendars(ctx: Context): Int {
        if (!hasWritePermission(ctx)) return -1
        var changed = 0
        disabledGoogleCalendars(ctx).forEach { cal ->
            try {
                val values = ContentValues().apply {
                    put(CalendarContract.Calendars.SYNC_EVENTS, 1)
                    put(CalendarContract.Calendars.VISIBLE, 1)
                }
                changed += ctx.contentResolver.update(
                    ContentUris.withAppendedId(CalendarContract.Calendars.CONTENT_URI, cal.id),
                    values, null, null
                )
            } catch (e: Exception) {
                Log.w(TAG, "Impossibile attivare ${cal.name}", e)
            }
        }
        requestGoogleSync(ctx)
        return changed
    }

    /** Chiede ad Android di sincronizzare subito i calendari Google con il server. */
    fun requestGoogleSync(ctx: Context) {
        if (!hasPermission(ctx)) return
        try {
            val extras = Bundle().apply {
                putBoolean(ContentResolver.SYNC_EXTRAS_MANUAL, true)
                putBoolean(ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
            }
            calendars(ctx).filter { it.isGoogle }.map { it.account }.distinct().forEach { name ->
                val account = Account(name, "com.google")
                ContentResolver.setSyncAutomatically(account, CalendarContract.AUTHORITY, true)
                ContentResolver.requestSync(account, CalendarContract.AUTHORITY, extras)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Richiesta di sincronizzazione non riuscita", e)
        }
    }
}
