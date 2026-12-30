package com.velox.ai.voice

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow.DROP_OLDEST
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

sealed interface SttEvent {
    data object Started : SttEvent
    data class Partial(val text: String) : SttEvent
    /** [whileSpeaking]: heard while the assistant was talking – only useful as a "stop", never a command. */
    data class Final(val text: String, val whileSpeaking: Boolean = false) : SttEvent
    /** 0..1 microphone level for the audio-reactive orb. */
    data class Level(val level: Float) : SttEvent
    data class Failure(val code: Int, val message: String) : SttEvent
}

/**
 * Continuous speech-to-text built on the platform [SpeechRecognizer] (Google recognizer).
 * After every result / timeout the recogniser is restarted automatically while [active]
 * is true, giving a "always listening" experience with partial transcripts and RMS levels.
 *
 * All recogniser calls are confined to the main thread, as required by the framework.
 */
@Singleton
class SpeechRecognizerManager @Inject constructor(@ApplicationContext private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private val _events = MutableSharedFlow<SttEvent>(extraBufferCapacity = 64, onBufferOverflow = DROP_OLDEST)
    val events: SharedFlow<SttEvent> = _events.asSharedFlow()

    private var recognizer: SpeechRecognizer? = null
    private var restartJob: Job? = null

    @Volatile var active: Boolean = false
        private set

    /**
 * half-duplex with barge-in: while the assistant speaks the recogniser keeps running, but
 * everything it hears is flagged [SttEvent.Final.whileSpeaking] – the service only honours a
 * "stop" out of it and never acts on the assistant's own words (the echo guard).
 */
    @Volatile var stopOnly: Boolean = false
        private set

    /** Speaker on → results are "stop only"; speaker off → a fresh capture starts for the real command. */
    fun setStopOnly(value: Boolean) {
        if (stopOnly == value) return
        stopOnly = value
        if (!value && active) scope.launch { delay(80); if (active && !stopOnly) beginListening() }
    }

    @Volatile var languageTag: String = "en-US"

    fun start(languageTag: String) {
        this.languageTag = languageTag
        if (active) return
        active = true
        scope.launch { beginListening() }
    }

    fun stop() {
        active = false
        restartJob?.cancel()
        scope.launch {
            runCatching { recognizer?.stopListening() }
            runCatching { recognizer?.cancel() }
        }
    }

    /* ───────────────────────── internals ───────────────────────── */

    private fun beginListening() {
        if (!active) return
        val r = obtainRecognizer() ?: return
        runCatching { r.startListening(buildIntent()) }
            .onFailure {
                active = false
                emit(SttEvent.Failure(-1, "Could not start listening: ${it.message}"))
            }
    }

    private fun obtainRecognizer(): SpeechRecognizer? {
        recognizer?.let { return it }
        if (!SpeechRecognizer.isRecognitionAvailable(context)) {
            active = false
            emit(SttEvent.Failure(-1, "Speech recognition is not available on this device"))
            return null
        }
        return SpeechRecognizer.createSpeechRecognizer(context).also {
            it.setRecognitionListener(listener)
            recognizer = it
        }
    }

    private fun buildIntent(): Intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, languageTag)
        putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, languageTag)
        putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
        putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, context.packageName)
        // Let the user finish the sentence: the Google recogniser ends an utterance after a short
        // pause by default, which produced half-heard commands ("YouTube…" → the app opened).
        // These extras are undocumented-but-honoured hints of the recogniser (values in ms).
        putExtra("android.speech.extras.SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS", 1500L)
        putExtra("android.speech.extras.SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS", 2500L)
        putExtra("android.speech.extras.SPEECH_INPUT_MINIMUM_LENGTH_MILLIS", 1000L)
        // Noise suppression for the recogniser's microphone (Android 12+): the voice-communication
        // source switches on the phone's hardware noise suppressor and echo canceller.
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, android.media.MediaRecorder.AudioSource.VOICE_COMMUNICATION)
        }
    }

    private fun emit(event: SttEvent) { _events.tryEmit(event) }

    private fun scheduleRestart(delayMs: Long) {
        restartJob?.cancel()
        restartJob = scope.launch { delay(delayMs); if (active) beginListening() }
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) { emit(SttEvent.Started) }
        override fun onBeginningOfSpeech() = Unit
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onEvent(eventType: Int, params: Bundle?) = Unit

        override fun onRmsChanged(rmsdB: Float) {
            // -2 dB ≈ loud … 10 dB ≈ silence → normalise to 0..1
            emit(SttEvent.Level(((10f - rmsdB) / 12f).coerceIn(0f, 1f)))
        }

        override fun onError(error: Int) {
            // ERROR_CLIENT is what our own cancel() / restart produces – never shown.
            val silent = error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == SpeechRecognizer.ERROR_CLIENT
            if (!silent) {
                val message = when (error) {
                    SpeechRecognizer.ERROR_NETWORK -> "Speech recognition needs an internet connection"
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission is missing"
                    SpeechRecognizer.ERROR_AUDIO -> "Audio problem – is another app using the microphone?"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Speech recogniser busy"
                    else -> "Speech recognition error $error"
                }
                emit(SttEvent.Failure(error, message))
            }
            if (active) {
                scheduleRestart(if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_CLIENT || error == SpeechRecognizer.ERROR_AUDIO) 1200L else 400L)
            }
        }

        override fun onResults(results: Bundle?) {
            val text = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
            if (text.isNotBlank()) emit(SttEvent.Final(text, whileSpeaking = stopOnly))
            if (active) scheduleRestart(500L)
        }

        override fun onPartialResults(partialResults: Bundle?) {
            if (stopOnly) return                     // the orb must not show the assistant's own words
            val text = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
            if (!text.isNullOrBlank()) emit(SttEvent.Partial(text))
        }
    }
}
