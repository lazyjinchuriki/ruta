package dev.codesurgen.ruta

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/**
 * Reads a message aloud with the phone's speech engine ("Message popup": handlebar accept). The
 * sound goes where media goes, so into connected earbuds; music is ducked while it speaks. Nothing
 * is said while a call of any kind has the phone's audio ([inCallMode]). The engine is started on
 * first use and released with the link ([shutdown]). Without an engine nothing is said and the log
 * says so. What is spoken is never logged. Main thread only.
 */
object MessageSpeaker {
    private const val UTTERANCE = "ruta-message"

    private var tts: TextToSpeech? = null
    private var ready = false
    private var failed = false
    /** Asked for before the engine was up; spoken when it is. */
    private var waiting: String? = null
    private var audio: AudioManager? = null
    private var focus: AudioFocusRequest? = null

    private val attributes: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()

    /** Speaks [text], replacing what is being read. False when the phone has no usable speech engine. */
    fun speak(context: Context, text: String): Boolean {
        val app = context.applicationContext
        audio = app.getSystemService(AudioManager::class.java)
        tts?.takeIf { ready }?.let { return say(it, text) }
        waiting = text
        if (tts != null) return true // Still starting: onInit speaks.
        failed = false
        val engine = runCatching { TextToSpeech(app) { status -> Ui.run { onInit(status) } } }.getOrNull()
        if (engine == null || failed) {
            // No engine, or it reported failure from inside its constructor.
            runCatching { engine?.shutdown() }
            waiting = null
            if (engine == null) DiagLog.append("Read aloud: no speech engine on this phone")
            return false
        }
        tts = engine
        if (ready) waiting?.let { waiting = null; return say(engine, it) }
        return true
    }

    /** Something is being read or about to be (the engine is starting). */
    val speaking: Boolean get() = waiting != null || focus != null

    /** Stops what is being read (a call came in). */
    fun stop() {
        waiting = null
        runCatching { tts?.stop() }
        releaseFocus()
    }

    /** Releases the engine; the next [speak] starts it again. */
    fun shutdown() {
        stop()
        runCatching { tts?.shutdown() }
        tts = null; ready = false
    }

    private fun onInit(status: Int) {
        if (status != TextToSpeech.SUCCESS) {
            DiagLog.append("Read aloud: speech engine unavailable (status $status)")
            failed = true; waiting = null
            runCatching { tts?.shutdown() }
            tts = null; ready = false
            return
        }
        ready = true
        val engine = tts ?: return // Still inside the constructor: speak() takes over.
        waiting?.let { waiting = null; say(engine, it) }
    }

    private fun say(engine: TextToSpeech, text: String): Boolean = runCatching {
        // Never into a call: this usage is audible during one, and an internet call (WhatsApp, Meet, ...)
        // may have started while the engine was coming up.
        if (audio?.inCallMode() == true) {
            DiagLog.append("Read aloud skipped: a call has the phone's audio")
            return@runCatching false
        }
        engine.setAudioAttributes(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { Ui.run { releaseFocus() } }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { Ui.run { releaseFocus() } }
            // No onStop: a flushed utterance must not take the focus away from the one that replaced it; stop() releases it.
        })
        requestFocus()
        val queued = engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, UTTERANCE) == TextToSpeech.SUCCESS
        if (!queued) { releaseFocus(); DiagLog.append("Read aloud: the speech engine refused") }
        queued
    }.getOrElse { releaseFocus(); DiagLog.append("Read aloud failed: ${it.javaClass.simpleName}"); false }

    /** Asks other players to lower their volume while the message is read. */
    private fun requestFocus() {
        if (focus != null) return
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(attributes).build()
        runCatching { audio?.requestAudioFocus(request) }
        focus = request
    }

    private fun releaseFocus() {
        val request = focus ?: return
        focus = null
        runCatching { audio?.abandonAudioFocusRequest(request) }
    }
}
