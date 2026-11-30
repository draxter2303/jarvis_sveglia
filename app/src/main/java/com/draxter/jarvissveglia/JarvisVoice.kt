package com.draxter.jarvissveglia

import android.content.Context
import android.media.AudioAttributes
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import java.util.Locale

/**
 * Voce di Jarvis (sintesi vocale del telefono). Un solo motore per tutta l'app, così continua
 * a parlare anche se la schermata si chiude.
 */
object JarvisVoice {
    private const val TAG = "JarvisVoice"
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val queue = mutableListOf<Pair<String, Boolean>>()

    /** Esito dell'ultimo avvio, mostrato nell'app ("ok" se va tutto bene). */
    @Volatile var status: String = "non ancora usata"
        private set

    /**
     * Legge [text]. Con [alarmVolume] usa il volume della sveglia (si sente anche in silenzioso),
     * altrimenti quello delle notifiche.
     */
    fun speak(ctx: Context, text: String, alarmVolume: Boolean) {
        main.post {
            queue += text to alarmVolume
            val engine = tts
            if (engine == null) {
                init(ctx.applicationContext)
            } else if (ready) {
                flush()
            }
        }
    }

    fun stop() {
        main.post { tts?.stop() }
    }

    private fun init(app: Context) {
        ready = false
        var engine: TextToSpeech? = null
        engine = TextToSpeech(app) { st ->
            main.post {
                val e = engine ?: return@post
                if (st != TextToSpeech.SUCCESS) {
                    status = "nessun motore di sintesi vocale sul telefono"
                    Log.w(TAG, status)
                    queue.clear()
                    e.shutdown()
                    tts = null
                    return@post
                }
                val r = e.setLanguage(Locale.ITALIAN)
                status = if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
                    // Ripiega sulla lingua del telefono, ma segnala il problema.
                    e.setLanguage(Locale.getDefault())
                    "voce italiana non installata"
                } else "ok"
                e.setSpeechRate(1.0f)
                e.setPitch(0.9f)
                e.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) {}
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        status = "errore durante la lettura"
                    }
                })
                ready = true
                flush()
            }
        }
        tts = engine
    }

    private fun flush() {
        val e = tts ?: return
        val items = queue.toList()
        queue.clear()
        items.forEachIndexed { i, (text, alarm) ->
            e.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(if (alarm) AudioAttributes.USAGE_ALARM else AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            val params = Bundle()
            e.speak(text, if (i == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, "jarvis-${System.nanoTime()}")
        }
    }
}
