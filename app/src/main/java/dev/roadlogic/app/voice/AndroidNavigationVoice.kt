package dev.roadlogic.app.voice

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import java.util.Locale
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Main-thread owner of the Android engine and transient audio focus. */
class AndroidNavigationVoice(context: Context) {
    private val app = context.applicationContext
    private val handler = Handler(Looper.getMainLooper())
    private val audioManager = app.getSystemService(AudioManager::class.java)
    private val audioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
        .build()
    private val mutableCatalogue = MutableStateFlow(VoiceCatalogue())
    val catalogue = mutableCatalogue.asStateFlow()
    private var tts: TextToSpeech? = null
    private var engineName: String? = null
    private var nativeVoices = emptyMap<VoiceId, Voice>()
    private var generation = 0
    private var nextId = 0
    private var speaking: Utterance? = null

    private data class Utterance(
        val id: String,
        val focus: AudioFocusRequest,
        val timeout: Runnable,
        val onFinished: (Boolean) -> Unit,
    )

    fun prepare() {
        val existing = tts
        if (existing != null && catalogue.value.loading) return
        if (existing != null && engineName != null && existing.defaultEngine == engineName) {
            readVoices(existing)
            return
        }
        close()
        val version = generation
        mutableCatalogue.value = VoiceCatalogue()
        tts = TextToSpeech(app) { status ->
            handler.post {
                val engine = tts
                if (version != generation || engine == null) return@post
                if (status == TextToSpeech.SUCCESS) {
                    engine.setAudioAttributes(audioAttributes)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String) = Unit
                        override fun onDone(utteranceId: String) {
                            handler.post { finish(utteranceId) }
                        }
                        @Deprecated("Required by UtteranceProgressListener")
                        override fun onError(utteranceId: String) {
                            handler.post { finish(utteranceId, interrupt = true) }
                        }
                        override fun onStop(utteranceId: String, interrupted: Boolean) {
                            handler.post { finish(utteranceId, completed = false) }
                        }
                    })
                    engineName = engine.defaultEngine
                    readVoices(engine)
                } else {
                    close()
                    mutableCatalogue.value = VoiceCatalogue(loading = false)
                }
            }
        }
        handler.postDelayed({
            if (version == generation && catalogue.value.loading) {
                close()
                mutableCatalogue.value = VoiceCatalogue(loading = false)
            }
        }, 8_000)
    }

    private fun readVoices(engine: TextToSpeech) {
        val packageName = engineName.orEmpty()
        nativeVoices = engine.voices.orEmpty().asSequence()
            .filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
            .filter { TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED !in it.features.orEmpty() }
            .associateBy { VoiceId(packageName, it.name) }
        val voices = nativeVoices.map { (id, voice) -> InstalledVoice(id, voice.locale) }
            .sortedWith(compareBy({ it.locale != Locale.UK }, { it.locale.toLanguageTag() }, { it.id.name }))
        mutableCatalogue.value = VoiceCatalogue(
            loading = false,
            voices = voices,
            systemVoice = engine.defaultVoice?.let { VoiceId(packageName, it.name) },
        )
    }

    /** Returns false when a voice or audio focus is unavailable. Prompts are never queued for later. */
    fun speak(text: String, selection: VoiceId?, onFinished: (Boolean) -> Unit = {}): Boolean {
        val engine = tts ?: return false
        val selected = catalogue.value.resolve(selection) ?: return false
        val voice = nativeVoices[selected.id] ?: return false
        stop()
        if (engine.setVoice(voice) != TextToSpeech.SUCCESS) return false

        val id = "roadlogic-${++nextId}"
        val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener({ change ->
                if (change < 0) finish(id, interrupt = true)
            }, handler)
            .build()
        if (audioManager.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) return false
        val timeout = Runnable { finish(id, interrupt = true) }
        speaking = Utterance(id, focus, timeout, onFinished)
        if (engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, id) != TextToSpeech.SUCCESS) {
            stop()
            return false
        }
        handler.postDelayed(timeout, 15_000)
        return true
    }

    fun stop() {
        val utterance = speaking ?: return
        release(utterance, interrupt = true)
    }

    fun close() {
        generation++
        stop()
        tts?.shutdown()
        tts = null
        engineName = null
        nativeVoices = emptyMap()
    }

    private fun finish(id: String, interrupt: Boolean = false, completed: Boolean = !interrupt) {
        val utterance = speaking?.takeIf { it.id == id } ?: return
        release(utterance, interrupt)
        utterance.onFinished(completed)
    }

    private fun release(utterance: Utterance, interrupt: Boolean) {
        speaking = null
        handler.removeCallbacks(utterance.timeout)
        if (interrupt) tts?.stop()
        audioManager.abandonAudioFocusRequest(utterance.focus)
    }
}
