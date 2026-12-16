package com.draxter.jarvissveglia

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private val io = Executors.newSingleThreadExecutor()
    private var syncingUi = false

    private lateinit var enabledSwitch: MaterialSwitch
    private lateinit var keywordInput: EditText
    private lateinit var snoozeInput: EditText
    private lateinit var offsetInput: EditText
    private lateinit var nextAlarm: TextView
    private lateinit var alarmList: LinearLayout
    private lateinit var nextRing: HudRingView
    private val ui = Handler(Looper.getMainLooper())
    private var lastItems: List<AlarmItem> = emptyList()
    private var ringAnimated = false
    private lateinit var syncInfo: TextView
    private lateinit var permBox: View
    private lateinit var permText: TextView
    private lateinit var permButton: Button
    private lateinit var diagText: TextView
    private lateinit var reminderList: LinearLayout
    private lateinit var remindersSwitch: MaterialSwitch
    private lateinit var reminderOffsetInput: EditText
    private lateinit var enableCalendarsBtn: Button

    private val askLocation = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { /* il meteo userà la posizione dalla prossima volta */ }

    private fun showVoiceStatus() {
        val st = JarvisVoice.status
        findViewById<TextView>(R.id.voiceStatus).text = when (st) {
            "ok" -> "Voce di Jarvis: pronta"
            "voce italiana non installata" ->
                "⚠ Voce italiana non installata. Impostazioni > Sistema > Lingua > Sintesi vocale: scegli \"Servizi vocali di Google\" e scarica l'italiano."
            "nessun motore di sintesi vocale sul telefono" ->
                "⚠ Nessun motore di sintesi vocale. Installa \"Servizi di sintesi vocale di Google\" dal Play Store."
            else -> "Voce di Jarvis: $st"
        }
        if (st != "ok" && st != "non ancora usata") {
            Toast.makeText(this, findViewById<TextView>(R.id.voiceStatus).text, Toast.LENGTH_LONG).show()
        }
    }

    private val askWriteCalendar = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) enableCalendars()
        else Toast.makeText(this, "Senza questo permesso attivala dall'app Calendario", Toast.LENGTH_LONG).show()
    }

    private val askPermissions = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        if (result[Manifest.permission.READ_CALENDAR] == true) {
            (application as App).registerObserver()
            CalendarRepo.requestGoogleSync(this)
        }
        refresh(sync = true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        nextRing = findViewById(R.id.nextRing)
        nextRing.color = getColor(R.color.accent)
        setupFold(R.id.diagHeader, R.id.diagBox, "◆  COSA VEDE L'APP NEL CALENDARIO")
        setupFold(R.id.settingsHeader, R.id.settingsBox, "◆  IMPOSTAZIONI")
        staggerIn(findViewById(R.id.mainColumn))

        enabledSwitch = findViewById(R.id.switchEnabled)
        keywordInput = findViewById(R.id.inputKeyword)
        snoozeInput = findViewById(R.id.inputSnooze)
        offsetInput = findViewById(R.id.inputOffset)
        nextAlarm = findViewById(R.id.nextAlarm)
        alarmList = findViewById(R.id.alarmList)
        syncInfo = findViewById(R.id.syncInfo)
        permBox = findViewById(R.id.permBox)
        permText = findViewById(R.id.permText)
        permButton = findViewById(R.id.permButton)
        diagText = findViewById(R.id.diagText)
        reminderList = findViewById(R.id.reminderList)
        remindersSwitch = findViewById(R.id.switchReminders)
        reminderOffsetInput = findViewById(R.id.inputReminderOffset)
        remindersSwitch.isChecked = Prefs.remindersEnabled(this)
        reminderOffsetInput.setText(Prefs.reminderOffsetMinutes(this).toString())
        findViewById<MaterialSwitch>(R.id.switchPopup).apply {
            isChecked = Prefs.reminderPopup(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setReminderPopup(this@MainActivity, checked) }
        }
        findViewById<MaterialSwitch>(R.id.switchVoice).apply {
            isChecked = Prefs.reminderVoice(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setReminderVoice(this@MainActivity, checked) }
        }
        findViewById<MaterialSwitch>(R.id.switchOverlay).setOnCheckedChangeListener { _, checked ->
            if (syncingUi) return@setOnCheckedChangeListener
            Prefs.setReminderOverlay(this, checked)
            if (checked && !Settings.canDrawOverlays(this)) {
                Toast.makeText(this, "Attiva \"Jarvis Sveglia\" nell'elenco e torna indietro", Toast.LENGTH_LONG).show()
                startSafe(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            }
        }
        findViewById<MaterialSwitch>(R.id.switchBriefing).apply {
            isChecked = Prefs.briefingVoice(this@MainActivity)
            setOnCheckedChangeListener { _, checked -> Prefs.setBriefingVoice(this@MainActivity, checked) }
        }
        findViewById<EditText>(R.id.inputCity).setText(Prefs.weatherCity(this))
        findViewById<Button>(R.id.btnTestBriefing).setOnClickListener {
            Prefs.setWeatherCity(this, findViewById<EditText>(R.id.inputCity).text.toString())
            if (Prefs.weatherCity(this).isBlank() && !WeatherRepo.hasLocationPermission(this)) {
                askLocation.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
            }
            Toast.makeText(this, "Preparo il briefing…", Toast.LENGTH_SHORT).show()
            io.execute {
                val events = Briefing.todayEvents(this)
                val w = WeatherRepo.fetch(this) ?: WeatherRepo.cached(this, 12 * 60 * 60 * 1000L)
                val text = Briefing.build(events, w)
                runOnUiThread {
                    JarvisVoice.speak(this, text, alarmVolume = true)
                    if (w == null) Toast.makeText(
                        this, "Meteo non disponibile: concedi la posizione o scrivi una città", Toast.LENGTH_LONG
                    ).show()
                    nextAlarm.postDelayed({ showVoiceStatus() }, 2500)
                }
            }
        }
        remindersSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.setRemindersEnabled(this, checked)
            refresh(sync = true)
        }
        findViewById<Button>(R.id.btnTestReminder).setOnClickListener {
            AlarmScheduler.testReminder(this, 10)
            Toast.makeText(this, "Il promemoria di prova arriva tra 10 secondi: puoi anche bloccare il telefono", Toast.LENGTH_LONG).show()
        }
        enableCalendarsBtn = findViewById(R.id.btnEnableCalendars)
        enableCalendarsBtn.setOnClickListener {
            if (enableCalendarsBtn.tag == "settings") {
                Toast.makeText(this, "Attiva la sincronizzazione automatica e Calendario per il tuo account Google", Toast.LENGTH_LONG).show()
                startSafe(Intent(Settings.ACTION_SYNC_SETTINGS))
                return@setOnClickListener
            }
            if (CalendarRepo.hasWritePermission(this)) enableCalendars()
            else askWriteCalendar.launch(Manifest.permission.WRITE_CALENDAR)
        }

        enabledSwitch.isChecked = Prefs.enabled(this)
        keywordInput.setText(Prefs.keyword(this))
        snoozeInput.setText(Prefs.snoozeMinutes(this).toString())
        offsetInput.setText(Prefs.offsetMinutes(this).toString())

        enabledSwitch.setOnCheckedChangeListener { _, checked ->
            Prefs.setEnabled(this, checked)
            refresh(sync = true)
        }
        findViewById<Button>(R.id.btnSave).setOnClickListener {
            Prefs.setKeyword(this, keywordInput.text.toString().ifBlank { "Sveglia" })
            Prefs.setSnoozeMinutes(this, snoozeInput.text.toString().toIntOrNull() ?: 5)
            Prefs.setOffsetMinutes(this, offsetInput.text.toString().toIntOrNull() ?: 0)
            Prefs.setReminderOffsetMinutes(this, reminderOffsetInput.text.toString().toIntOrNull() ?: 0)
            Prefs.setWeatherCity(this, findViewById<EditText>(R.id.inputCity).text.toString())
            reminderOffsetInput.setText(Prefs.reminderOffsetMinutes(this).toString())
            keywordInput.setText(Prefs.keyword(this))
            snoozeInput.setText(Prefs.snoozeMinutes(this).toString())
            offsetInput.setText(Prefs.offsetMinutes(this).toString())
            Toast.makeText(this, "Salvato", Toast.LENGTH_SHORT).show()
            refresh(sync = true)
        }
        findViewById<Button>(R.id.btnSync).setOnClickListener {
            CalendarRepo.requestGoogleSync(this)
            Toast.makeText(this, "Sincronizzo con Google Calendar…", Toast.LENGTH_SHORT).show()
            refresh(sync = true)
            // La sincronizzazione con Google richiede qualche secondo: ricontrolla dopo.
            nextAlarm.postDelayed({ refresh(sync = true) }, 8000)
        }
        findViewById<Button>(R.id.btnTest).setOnClickListener {
            if (!AlarmScheduler.canScheduleExact(this)) {
                Toast.makeText(this, "Prima concedi il permesso per le sveglie", Toast.LENGTH_LONG).show()
            } else {
                AlarmScheduler.testAlarm(this, 10)
                Toast.makeText(this, "La sveglia di prova suona tra 10 secondi", Toast.LENGTH_LONG).show()
            }
        }
        findViewById<Button>(R.id.btnCancelSnooze).setOnClickListener {
            AlarmScheduler.cancelSnooze(this)
            refresh(sync = false)
        }
        permButton.setOnClickListener { fixNextPermission() }
    }

    override fun onResume() {
        super.onResume()
        showVoiceStatus()
        refresh(sync = true)
        ui.removeCallbacks(tick)
        ui.postDelayed(tick, 30_000)
    }

    override fun onPause() {
        super.onPause()
        ui.removeCallbacks(tick)
    }

    /** Il conto alla rovescia si aggiorna da solo ogni 30 secondi, senza rileggere il calendario. */
    private val tick = object : Runnable {
        override fun run() {
            renderNext(lastItems, animate = false)
            ui.postDelayed(this, 30_000)
        }
    }

    private fun dp(v: Float) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)

    /** Entrata morbida: i blocchi della schermata compaiono uno dopo l'altro. */
    private fun staggerIn(g: ViewGroup) {
        for (i in 0 until minOf(g.childCount, 10)) {
            val v = g.getChildAt(i)
            v.alpha = 0f
            v.translationY = dp(16f)
            v.animate().alpha(1f).translationY(0f).setStartDelay(40L * i).setDuration(320)
                .setInterpolator(DecelerateInterpolator(2f)).start()
        }
    }

    /** Titolo che apre e chiude la sezione sotto, con la freccia che ruota. */
    private fun setupFold(headerId: Int, boxId: Int, title: String) {
        val header = findViewById<TextView>(headerId)
        val box = findViewById<View>(boxId)
        fun paint() { header.text = title + if (box.visibility == View.VISIBLE) "   ⌄" else "   ›" }
        paint()
        header.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if (box.visibility == View.VISIBLE) {
                box.visibility = View.GONE
            } else {
                box.visibility = View.VISIBLE
                box.alpha = 0f
                box.translationY = -dp(8f)
                box.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(DecelerateInterpolator(2f)).start()
            }
            paint()
        }
    }

    private fun refresh(sync: Boolean) {
        updatePermissionBox()
        syncingUi = true
        findViewById<MaterialSwitch>(R.id.switchOverlay).isChecked =
            Prefs.reminderOverlay(this) && Settings.canDrawOverlays(this)
        syncingUi = false
        io.execute {
            val items = if (sync) AlarmScheduler.sync(this, "app aperta") else Prefs.scheduled(this)
            val diag = CalendarRepo.diagnose(this)
            val disabled = CalendarRepo.disabledGoogleCalendars(this).isNotEmpty()
            val syncOff = CalendarRepo.syncProblems(this).isNotEmpty()
            runOnUiThread {
                render(items)
                diagText.text = diag
                enableCalendarsBtn.visibility = if (disabled || syncOff) View.VISIBLE else View.GONE
                enableCalendarsBtn.text = if (disabled) "Attiva la sincronizzazione dei calendari Google"
                else "Apri le impostazioni di sincronizzazione"
                enableCalendarsBtn.tag = if (disabled) "enable" else "settings"
            }
        }
    }

    /** Anello e testo della prossima sveglia. L'anello si riempie man mano che la sveglia si avvicina (ultime 24 ore). */
    private fun renderNext(items: List<AlarmItem>, animate: Boolean) {
        val time = SimpleDateFormat("HH:mm", Locale.ITALY)
        val offset = Prefs.offsetMinutes(this) * 60_000L
        val accent = getColor(R.color.accent)
        val dim = getColor(R.color.muted)
        if (!Prefs.enabled(this)) {
            nextRing.color = dim
            nextRing.mainText = "OFF"
            nextRing.subText = "sveglie disattivate"
            nextRing.setProgress(0f, false)
            nextAlarm.text = "Riattivale con l'interruttore qui sopra."
        } else if (items.isEmpty()) {
            nextRing.color = dim
            nextRing.mainText = "--:--"
            nextRing.subText = "nessuna sveglia"
            nextRing.setProgress(0f, false)
            nextAlarm.text = if (CalendarRepo.hasPermission(this))
                "Nessun evento con \"${Prefs.keyword(this)}\" nei prossimi ${Prefs.lookaheadDays(this)} giorni.\nApri \"Cosa vede l'app nel calendario\" qui sotto."
            else "Serve l'accesso al calendario"
        } else {
            val at = items.first().begin - offset
            val left = (at - System.currentTimeMillis()).coerceAtLeast(0)
            nextRing.color = accent
            nextRing.mainText = time.format(Date(at))
            nextRing.subText = countdown(at)
            nextRing.setProgress(1f - (left / (24 * 3600_000f)).coerceIn(0f, 1f), animate)
            nextAlarm.text = "${relativeDay(at)} alle ${time.format(Date(at))}"
        }
    }

    /** Una riga in stile HUD: barretta colorata, giorno e ora, titolo. */
    private fun row(color: Int, top: String, main: String, right: String?): View {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = Gravity.CENTER_VERTICAL
        r.setPadding(0, dp(8f).toInt(), 0, dp(8f).toInt())
        val bar = View(this)
        bar.setBackgroundColor(color)
        r.addView(bar, LinearLayout.LayoutParams(dp(3f).toInt(), dp(34f).toInt()))
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12f).toInt(), 0, dp(8f).toInt(), 0)
        col.addView(TextView(this).apply {
            text = top
            setTextColor(color)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        col.addView(TextView(this).apply {
            text = main
            setTextColor(getColor(R.color.text))
            typeface = HudFonts.light
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setPadding(0, dp(3f).toInt(), 0, 0)
            maxLines = 2
        })
        r.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (right != null) r.addView(TextView(this).apply {
            text = right
            setTextColor(color)
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            letterSpacing = 0.08f
        })
        return r
    }

    private fun emptyRow(text: String): View = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.muted))
        typeface = Typeface.MONOSPACE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(0, dp(10f).toInt(), 0, dp(10f).toInt())
        setLineSpacing(0f, 1.2f)
    }

    private fun render(items: List<AlarmItem>) {
        val day = SimpleDateFormat("EEE d MMM", Locale.ITALY)
        val time = SimpleDateFormat("HH:mm", Locale.ITALY)
        val offset = Prefs.offsetMinutes(this) * 60_000L
        lastItems = items
        renderNext(items, animate = !ringAnimated)
        ringAnimated = true

        val accent = getColor(R.color.accent)
        alarmList.removeAllViews()
        if (items.isEmpty()) alarmList.addView(emptyRow("Nessuna sveglia in programma."))
        items.forEachIndexed { i, item ->
            val at = item.begin - offset
            alarmList.addView(row(if (i == 0) accent else withAlpha(accent, 150),
                "${day.format(Date(at)).uppercase(Locale.ITALY)}  ·  ${time.format(Date(at))}",
                AlarmService.cleanTitle(item.title), if (i == 0) countdown(at).uppercase(Locale.ITALY) else null))
        }

        val reminders = Prefs.scheduledReminders(this)
        val remOffset = Prefs.reminderOffsetMinutes(this) * 60_000L
        reminderList.removeAllViews()
        when {
            !Prefs.remindersEnabled(this) -> reminderList.addView(emptyRow("Promemoria disattivati"))
            reminders.isEmpty() -> reminderList.addView(emptyRow("Nessun altro evento nelle prossime ${Prefs.REMINDER_DAYS * 24} ore"))
            else -> {
                reminders.take(12).forEach {
                    val at = it.begin - remOffset
                    val k = ReminderKind.of(it.title)
                    reminderList.addView(row(k.color, "${k.glyph} ${day.format(Date(at)).uppercase(Locale.ITALY)}  ·  ${time.format(Date(at))}",
                        AlarmService.cleanTitle(it.title), k.label.uppercase(Locale.ITALY)))
                }
                if (reminders.size > 12) reminderList.addView(emptyRow("… e altri ${reminders.size - 12}"))
            }
        }

        val snoozeAt = Prefs.snoozeAt(this)
        val snoozeBtn = findViewById<Button>(R.id.btnCancelSnooze)
        if (snoozeAt > System.currentTimeMillis()) {
            snoozeBtn.visibility = View.VISIBLE
            snoozeBtn.text = "Annulla posticipo delle ${time.format(Date(snoozeAt))}"
        } else snoozeBtn.visibility = View.GONE

        val last = Prefs.lastSync(this)
        syncInfo.text = if (last == 0L) "Mai sincronizzato" else
            "Ultimo aggiornamento: ${SimpleDateFormat("d MMM HH:mm:ss", Locale.ITALY).format(Date(last))} (${Prefs.lastSyncReason(this)})"
    }

    private fun enableCalendars() {
        io.execute {
            val n = CalendarRepo.enableGoogleCalendars(this)
            runOnUiThread {
                Toast.makeText(
                    this,
                    if (n > 0) "Calendari attivati: la sincronizzazione con Google parte ora" else "Nessun calendario da attivare",
                    Toast.LENGTH_LONG
                ).show()
                refresh(sync = true)
                nextAlarm.postDelayed({ refresh(sync = true) }, 10000)
                nextAlarm.postDelayed({ refresh(sync = true) }, 30000)
            }
        }
    }

    private fun relativeDay(ms: Long): String {
        val target = Calendar.getInstance().apply { timeInMillis = ms }
        val today = Calendar.getInstance()
        val diff = ((startOfDay(target) - startOfDay(today)) / (24 * 60 * 60 * 1000L)).toInt()
        return when (diff) {
            0 -> "Oggi"
            1 -> "Domani"
            else -> SimpleDateFormat("EEEE d MMMM", Locale.ITALY).format(Date(ms))
                .replaceFirstChar { it.uppercase() }
        }
    }

    private fun startOfDay(c: Calendar): Long = (c.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0)
        set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    private fun countdown(at: Long): String {
        val mins = ((at - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
        val h = mins / 60
        val m = mins % 60
        return if (h > 0) "tra ${h} h ${m} min" else "tra ${m} min"
    }

    // ---- Permessi ----

    private enum class Missing { CALENDAR, NOTIFICATIONS, EXACT, FULLSCREEN, BATTERY }

    private fun missingPermissions(): List<Missing> {
        val out = mutableListOf<Missing>()
        if (!CalendarRepo.hasPermission(this)) out += Missing.CALENDAR
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) out += Missing.NOTIFICATIONS
        if (!AlarmScheduler.canScheduleExact(this)) out += Missing.EXACT
        if (Build.VERSION.SDK_INT >= 34 &&
            !getSystemService(NotificationManager::class.java).canUseFullScreenIntent()
        ) out += Missing.FULLSCREEN
        if (!getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName))
            out += Missing.BATTERY
        return out
    }

    private fun updatePermissionBox() {
        val missing = missingPermissions()
        if (missing.isEmpty()) {
            permBox.visibility = View.GONE
            return
        }
        permBox.visibility = View.VISIBLE
        permText.text = when (missing.first()) {
            Missing.CALENDAR -> "Serve l'accesso al calendario per leggere gli eventi \"${Prefs.keyword(this)}\"."
            Missing.NOTIFICATIONS -> "Servono le notifiche per mostrare la sveglia."
            Missing.EXACT -> "Serve il permesso \"Sveglie e promemoria\" per suonare all'orario esatto."
            Missing.FULLSCREEN -> "Serve il permesso per mostrare la sveglia a schermo intero sul blocco schermo."
            Missing.BATTERY -> "Consigliato: togli l'ottimizzazione batteria, così la sveglia si aggiorna anche in background."
        } + if (missing.size > 1) "\n(${missing.size} permessi da sistemare)" else ""
        permButton.text = if (missing.first() == Missing.BATTERY) "Togli ottimizzazione" else "Concedi"
    }

    @SuppressLint("BatteryLife")
    private fun fixNextPermission() {
        when (missingPermissions().firstOrNull()) {
            Missing.CALENDAR, Missing.NOTIFICATIONS -> {
                val perms = mutableListOf(Manifest.permission.READ_CALENDAR, Manifest.permission.ACCESS_COARSE_LOCATION)
                if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
                askPermissions.launch(perms.toTypedArray())
            }
            Missing.EXACT -> if (Build.VERSION.SDK_INT >= 31) startSafe(
                Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName"))
            )
            Missing.FULLSCREEN -> if (Build.VERSION.SDK_INT >= 34) startSafe(
                Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:$packageName"))
            )
            Missing.BATTERY -> startSafe(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            )
            null -> {}
        }
    }

    private fun startSafe(intent: Intent) {
        try {
            startActivity(intent)
        } catch (e: Exception) {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
    }
}
