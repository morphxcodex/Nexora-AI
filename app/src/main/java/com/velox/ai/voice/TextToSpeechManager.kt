package com.velox.ai.voice

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import com.velox.ai.data.prefs.LanguagePref
import com.velox.ai.data.prefs.PremiumVoices
import com.velox.ai.data.prefs.UserPreferences
import com.velox.ai.data.prefs.UserSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Speech output of the agent.
 *
 * Two engines sit behind one [speak] call:
 *  1. **Premium neural voice** – the reply is synthesised by Google's Gemini TTS model with a
 *     chosen prebuilt voice (default "Enceladus", a warm male voice) and played back. It speaks
 *     Bangla and English natively, so one voice covers the Bilingual mode.
 *  2. **Device voice** – the phone's text-to-speech engine. Used when the premium voice is off,
 *     no API key is set, the text is very long or the online synthesis fails (rate limit, no
 *     network). In Bilingual mode the voice is chosen from the script of the text itself, and the
 *     best available voice (male preferred) is picked automatically unless the user pinned one.
 *
 * A new utterance always interrupts the previous one (flush); pass `flush = false` to queue it.
 */
@Singleton
class TextToSpeechManager @Inject constructor(
    @ApplicationContext private val context: Context,
    private val prefs: UserPreferences,
    private val neural: NeuralTts,
    private val cloud: CloudTts,
    private val edge: EdgeTts,
    private val sarvam: SarvamTts,
    private val cues: SoundCues,
) {
    private var engine: TextToSpeech? = null

    /**
 * "one voice, never another": set while the realtime Live voice owns the conversation and is
 * temporarily down – the standard engines then stay silent (text only) instead of answering in a
 * different voice. Cleared the moment Live is back or the agent restarts.
 */
    @Volatile var suppressed: Boolean = false

    @Volatile private var ready = false
    private var pending: String? = null
    private var lastSettingsHash: Int = 0

    /** Voice synthesised by the device engine (for the Settings picker). */
    private val _voices = MutableStateFlow<List<Voice>>(emptyList())
    val voices: StateFlow<List<Voice>> = _voices.asStateFlow()

    /** True while a reply is being synthesised or spoken (either engine). */
    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    /**
 * half-duplex: true while the assistant talks **and** for a short tail afterwards – the
 * microphone is paused meanwhile, so it never hears (and never answers) its own voice.
 */
    private val _micPaused = MutableStateFlow(false)
    val micPaused: StateFlow<Boolean> = _micPaused.asStateFlow()

    /** Last text handed to an engine + when it ended – lets the listener drop an echo of our own speech. */
    @Volatile var lastSpoken: String = ""; private set
    @Volatile private var lastSpokenEndedAt: Long = 0L
    @Volatile private var halfDuplexOn = true
    fun isEcho(transcript: String): Boolean = isEchoOfSpoken(transcript, lastSpoken, lastSpokenEndedAt, System.currentTimeMillis())

    /** Which engine spoke the last reply – shown in Settings so the user can see why a voice works or not. */
    private val _lastEngine = MutableStateFlow("—")
    val lastEngine: StateFlow<String> = _lastEngine.asStateFlow()

    /** Device engine has no voice for the last text's language (drives the Settings warning). */
    private val _missingLanguage = MutableStateFlow<String?>(null)
    val missingLanguage: StateFlow<String?> = _missingLanguage.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    /** Re-opens the microphone if a silent engine leaves "speaking" stuck on. */
    private var micWatchdog: Job? = null

    init {
        scope.launch {
            _speaking.collect { on ->
                if (on) {
                    _micPaused.value = halfDuplexOn
                    // Safety net: a stuck "speaking" flag (engine died silently) must never mute the mic for good.
                    micWatchdog?.cancel()
                    micWatchdog = scope.launch { delay(MIC_WATCHDOG_MS); if (!_speaking.value) _micPaused.value = false }
                } else {
                    lastSpokenEndedAt = System.currentTimeMillis()
                    delay(MIC_TAIL_MS)
                    if (!_speaking.value) _micPaused.value = false
                }
            }
        }
    }
    private var premiumJob: Job? = null

    /**
     * After a failed Gemini synthesis the fallback engine is used for a while instead of hammering the
     * API – and, more importantly, so the voice does not flip between engines on every reply. With the
     * voice lock on the pause is longer (one voice for the whole conversation matters more than premium
     * quality on a flaky minute).
     */
    @Volatile private var premiumBackoffUntil = 0L
    @Volatile private var edgeBackoffUntil = 0L
    @Volatile private var sarvamBackoffUntil = 0L
    /** Device voices chosen once per language while the voice lock is on (lang tag → voice name), so the offline voice stays the same. */
    private val lockedDeviceVoices = HashMap<String, String>()
    private var lastDeviceVoice: String = ""
    private var lastDeviceLang: String = ""
    private var lastDeviceGender: Gender = Gender.UNKNOWN

    /** The fixed offline voice(s) currently in use – shown in Settings → Voice. */
    fun deviceVoiceSummary(): String {
        val e = engine ?: return "Phone voice not ready yet"
        val loc = Locale.forLanguageTag(prefs.current.language.tag)
        val names = lockedDeviceVoices.entries.sortedBy { it.key }
        return if (names.isEmpty()) {
            val v = autoVoice(e, loc, prefs.current.maleVoiceOnly)
            "Auto · " + (v?.let { describeVoice(it) } ?: "no voice for ${loc.toLanguageTag()}")
        } else names.joinToString(" · ") { (tag, name) -> "$tag: ${e.voices?.firstOrNull { it.name == name }?.let { describeVoice(it) } ?: name}" }
    }

    private fun describeVoice(v: Voice): String = "${v.name} (${voiceGender(v).name.lowercase()})"

    @Synchronized
    fun init() {
        if (engine != null) return
        // Prefer Google's TTS engine: it is the one that ships good Bangla voices on most phones.
        val preferred = listOf("com.google.android.tts").firstOrNull { pkg ->
            runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
        }
        engine = TextToSpeech(context.applicationContext, { status ->
            if (status == TextToSpeech.SUCCESS) {
                ready = true
                engine?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) { _speaking.value = true }
                    override fun onDone(utteranceId: String?) { _speaking.value = false }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { _speaking.value = false }
                    override fun onError(utteranceId: String?, errorCode: Int) { _speaking.value = false }
                })
                _voices.value = engine?.voices?.sortedBy { it.name }.orEmpty()
                lastSettingsHash = 0
                applySettings(prefs.current)
                pending?.let { deviceSpeak(it, flush = true); pending = null }
            } else {
                ready = false
            }
        }, preferred)
    }

    /** Applies pitch / rate / language to the device engine. Cheap to call repeatedly. */
    fun applySettings(settings: UserSettings) {
        // half-duplex can be switched off in Settings → Voice ("Microphone off while talking").
        halfDuplexOn = settings.halfDuplex
        if (!halfDuplexOn) _micPaused.value = false
        val hash = listOf(settings.ttsPitch, settings.ttsRate, settings.ttsVoice, settings.language).hashCode()
        if (hash == lastSettingsHash) return
        lastSettingsHash = hash
        val e = engine ?: return
        if (!ready) return
        e.setPitch(settings.ttsPitch)
        e.setSpeechRate(settings.ttsRate)
        runCatching { e.setLanguage(Locale.forLanguageTag(settings.language.tag)) }
        if (settings.ttsVoice.isNotBlank()) {
            e.voices?.firstOrNull { it.name == settings.ttsVoice }?.let { runCatching { e.setVoice(it) } }
        }
    }

    /**
     * Speaks [text] with the first engine that works: Gemini TTS (needs the user's key) →
     * Google voice (no key, internet, natural Bangla) → the device engine (offline).
     */
    /**
     * Speaks [text] with ONE voice for the life of the installation – the **voice print**:
     *  * The very first reply detects which engine/voice is available and pins it (persisted).
     *  * Every later reply tries the pinned engine FIRST, with extra retries, so the assistant never
     *    sounds like someone else. Only when the pinned engine is really unreachable is another
     *    engine used for that single reply (and the print is kept, so the next reply returns to it).
     *  * Natural order before a print exists: Velox voice (built-in) → Gemini TTS → Google voice → phone voice.
     */
    fun speak(text: String, flush: Boolean = true) {
        val clean = text.trim().take(4000)
        if (clean.isEmpty() || suppressed) return
        synchronized(streamLock) { streamActive = false; pendingSentences.clear(); speakChannel = Channel(Channel.UNLIMITED) }
        streamJob?.cancel(); streamJob = null
        clearPrefetch()
        premiumJob?.cancel()
        premiumJob = scope.launch { speakText(clean, flush, prefs.current) }
    }

    /* ───────────────── streaming speech: a sentence is spoken the moment it is complete ───────────────── */

    private val streamLock = Any()
    private var streamActive = false
    private var streamFrom = 0                 // characters of the streamed answer already cut into sentences
    private var streamPrefix = ""              // text seen so far – a stream that restarts (retry) resets the cutter
    private val pendingSentences = ArrayDeque<String>() // complete sentences waiting for the commit delay
    private var pendingSince = 0L
    private var streamCommitted = 0            // sentences already handed to the speaker
    private var speakAll = true
    // A suspending channel – the previous blocking queue froze the main thread (and with it the
    // whole UI + the commit timer) until a sentence arrived, which is why speech "got stuck".
    private var speakChannel = Channel<String>(Channel.UNLIMITED)
    private var streamJob: Job? = null
    private val END_OF_STREAM = "\u0000"

    /* ── audio prefetch: the next sentence is synthesised while the current one plays (no gaps) ── */
    private val prefetchScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val prefetched = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<ByteArray?>>()
    private fun prefetchKey(engine: String, voice: String, text: String) = "$engine\u0001$voice\u0001$text"

    /** Starts synthesising [sentence] with the engine that will most likely speak it. */
    private fun prefetch(sentence: String, s: UserSettings) {
        val bangla = isBangla(sentence)
        val engine = when {
            s.voicePrintEngine == ENGINE_SARVAM && bangla -> ENGINE_SARVAM
            s.voicePrintEngine == ENGINE_EDGE -> ENGINE_EDGE
            s.voicePrintEngine.isBlank() && s.sarvamApiKey.isNotBlank() && bangla -> ENGINE_SARVAM
            s.voicePrintEngine.isBlank() && s.edgeVoice -> ENGINE_EDGE
            else -> return
        }
        if (engine == ENGINE_EDGE && !s.edgeVoice) return
        val voice = if (engine == ENGINE_SARVAM) s.sarvamVoice else if (bangla) s.edgeBnVoice else s.edgeEnVoice
        val key = prefetchKey(engine, voice, sentence)
        if (prefetched.containsKey(key)) return
        prefetched[key] = prefetchScope.async {
            if (engine == ENGINE_SARVAM) sarvam.prefetch(sentence, s.sarvamApiKey, voice) else edge.prefetch(sentence, voice)
        }
        // never let the cache grow: drop entries nobody consumed
        if (prefetched.size > 12) prefetched.keys.take(prefetched.size - 12).forEach { prefetched.remove(it)?.cancel() }
    }

    /** Waits for a prefetched clip (or returns null when there is none). */
    private suspend fun takePrefetch(engine: String, voice: String, text: String): ByteArray? {
        val d = prefetched.remove(prefetchKey(engine, voice, text)) ?: return null
        return runCatching { withTimeoutOrNull(12_000) { d.await() } }.getOrNull()
    }

    private fun clearPrefetch() { prefetched.values.forEach { it.cancel() }; prefetched.clear() }

    /** Starts a streamed answer: [all] = read everything, false = only the first sentence (after an action). */
    fun beginStream(all: Boolean) {
        if (suppressed) return
        synchronized(streamLock) {
            streamActive = true; streamFrom = 0; streamPrefix = ""; pendingSentences.clear(); pendingSince = 0L; streamCommitted = 0; speakAll = all
            speakChannel = Channel(Channel.UNLIMITED)
            premiumJob?.cancel()
            premiumJob = null
        }
        clearPrefetch()
        streamJob = scope.launch {
            for (sentence in speakChannel) {
                if (sentence == END_OF_STREAM) break
                runCatching { speakText(sentence, streamCommitted <= 1, prefs.current) }.onFailure { if (it is CancellationException) throw it }
            }
        }
        scope.launch {
            while (true) {
                delay(150)
                val commit = synchronized(streamLock) { pendingSentences.isNotEmpty() && pendingSince > 0 && System.currentTimeMillis() - pendingSince >= COMMIT_DELAY_MS }
                if (commit) commitPending()
                val finished = synchronized(streamLock) { !streamActive && pendingSentences.isEmpty() }
                if (finished) break
            }
        }
    }

    /** Called with the answer text accumulated so far; every completed sentence becomes speakable. */
    fun streamText(partial: String) {
        synchronized(streamLock) {
            if (!streamActive) return
            val text = partial.trim()
            if (!text.startsWith(streamPrefix) && !streamPrefix.startsWith(text)) { streamFrom = 0; pendingSentences.clear(); pendingSince = 0L }
            streamPrefix = text
            if (text.length <= streamFrom) return
            val (sentences, upTo) = cutSentences(text, streamFrom, final = false)
            streamFrom = upTo
            if (sentences.isNotEmpty()) {
                if (pendingSentences.isEmpty()) pendingSince = System.currentTimeMillis()
                pendingSentences += sentences
            }
        }
    }

    /** The answer is complete: speak what is left (or only the first sentence when the answer follows an action). */
    fun endStream(full: String) {
        synchronized(streamLock) {
            if (!streamActive) return
            val text = full.trim()
            if (text.length > streamFrom) {
                val (sentences, upTo) = cutSentences(text, streamFrom, final = true)
                streamFrom = upTo
                if (sentences.isNotEmpty()) { if (pendingSentences.isEmpty()) pendingSince = System.currentTimeMillis(); pendingSentences += sentences }
            }
            streamActive = false
        }
        commitPending()
    }

    /** The model called a tool instead of answering: nothing that was not spoken yet gets spoken. */
    fun cancelStream() {
        synchronized(streamLock) { streamActive = false; pendingSentences.clear(); pendingSince = 0L; speakChannel.trySend(END_OF_STREAM) }
    }

    private fun commitPending() {
        val now: List<String>
        synchronized(streamLock) {
            var list = pendingSentences.toList(); pendingSentences.clear(); pendingSince = 0L
            if (!speakAll && streamCommitted == 0 && list.size > 1) list = list.take(1)
            streamCommitted += list.size
            now = list
        }
        val s = prefs.current
        now.forEach { prefetch(it, s); speakChannel.trySend(it) }
        if (synchronized(streamLock) { !streamActive }) speakChannel.trySend(END_OF_STREAM)
    }

    /**
     * Cuts [text] from [from] into complete sentences (। ! ? . newline). Returns the sentences and
     * the index up to which the text was consumed; with [final] the unfinished remainder counts too.
     */
    private fun cutSentences(text: String, from: Int, final: Boolean): Pair<List<String>, Int> {
        val out = ArrayList<String>()
        var start = from
        var i = from
        while (i < text.length) {
            val c = text[i]
            val boundary = c == '।' || c == '!' || c == '?' || c == '\n' || (c == '.' && (i + 1 >= text.length || text[i + 1] == ' '))
            if (boundary) {
                val piece = speechClean(text.substring(start, i + 1))
                if (piece.length >= MIN_SENTENCE || (final && out.isEmpty() && piece.isNotEmpty())) { out += piece; start = i + 1 }
                else if (piece.isEmpty()) start = i + 1
            }
            i++
        }
        if (final && start < text.length) {
            val rest = speechClean(text.substring(start))
            if (rest.isNotEmpty()) out += rest
            start = text.length
        }
        return out to start
    }

    /** Strips markdown, bullets, links and emoji from one sentence so it reads naturally. */
    private fun speechClean(s: String): String = s
        .replace(Regex("https?://\\S+"), "")
        .replace(Regex("[*_#>`~]+"), "")
        .replace(Regex("^\\s*[-•▪◦]\\s*"), "")
        .replace(Regex("(?m)^\\s*(sources?|সূত্র|উৎস)\\s*[:：].*$"), "")
        .filterNot { it.code in 0x1F000..0x1FAFF || it.code in 0x2600..0x27BF || it.code == 0xFE0F || it.code == 0x200D }   // emoji
        .replace(Regex("\\s+"), " ")
        .trim()

    /**
     * Engine chain for one piece of text. Order: pinned engine first (if still enabled), then the
     * natural order – built-in Velox voice → Gemini TTS → Google voice → phone voice.
     * Returns the engine that spoke (null = nothing could).
     */
    private suspend fun speakText(clean: String, flush: Boolean, s: UserSettings): String? {
        // an error / system message is NEVER read aloud ("rejected by the model", "ERROR: …", "HTTP 400 …").
        // It stays in the chat; the disconnect cue says enough.
        if (com.velox.ai.ai.isErrorMessage(clean)) { cues.disconnectedThrottled(); return null }
        lastSpoken = clean
        // "speaking" starts with the synthesis, not with the first sample – the microphone is
        // closed for the whole time (network synthesis of the next sentence included), so the
        // speaker can never leak into the recogniser between two sentences.
        _speaking.value = true
        val print = s.voicePrintEngine
        val natural = listOfNotNull(
            // optional studio Bangla voice first – only for Bangla sentences, only with a key
            ENGINE_SARVAM.takeIf { s.sarvamApiKey.isNotBlank() && isBangla(clean) },
            ENGINE_EDGE.takeIf { s.edgeVoice },
            ENGINE_GEMINI.takeIf { s.premiumVoice && s.apiKey.isNotBlank() && clean.length <= PREMIUM_MAX_CHARS },
            ENGINE_CLOUD.takeIf { s.cloudVoice },
            ENGINE_DEVICE,
        )
        if (natural.isEmpty()) { _speaking.value = false; return null }
        val pinned = print.takeIf { it in natural }            // a pinned engine that was switched off is ignored
        // strict voice lock: once a voice has spoken, it is THE voice – no silent fallback to
        // another engine (that is what made the assistant sound like a different person). Sarvam's
        // English partner is the built-in voice, so those two count as one voice.
        val order = when {
            pinned == null -> natural
            !s.voiceLock -> listOf(pinned) + natural.filter { it != pinned }
            pinned == ENGINE_SARVAM -> listOf(ENGINE_SARVAM, ENGINE_EDGE).filter { it in natural }
            else -> listOf(pinned)
        }
        if (order.isEmpty()) { _speaking.value = false; cues.disconnectedThrottled(); return null }
        var used: String? = null
        var usedVoice = ""
        var usedLang = ""
        for (engine in order) {
            when (engine) {
                ENGINE_SARVAM -> {
                    if (System.currentTimeMillis() < sarvamBackoffUntil) continue
                    if (speakWithSarvam(clean, s)) { used = engine; usedVoice = s.sarvamVoice; usedLang = "bn" }
                    else sarvamBackoffUntil = System.currentTimeMillis() + SARVAM_BACKOFF_MS
                }
                ENGINE_EDGE -> {
                    if (System.currentTimeMillis() < edgeBackoffUntil) continue
                    if (speakWithEdge(clean, s)) { used = engine; usedVoice = "${s.edgeBnVoice} + ${s.edgeEnVoice}"; usedLang = "bn+en" }
                    else edgeBackoffUntil = System.currentTimeMillis() + EDGE_BACKOFF_MS
                }
                ENGINE_GEMINI -> {
                    if (System.currentTimeMillis() < premiumBackoffUntil) continue
                    val voice = s.premiumVoiceName.ifBlank { PremiumVoices.DEFAULT }
                    val ok = speakWithGemini(clean, s, voice, attemptsPerModel = if (pinned == null || pinned == ENGINE_GEMINI) PINNED_ATTEMPTS else 1)
                    if (ok) { used = engine; usedVoice = voice; usedLang = "bn+en" }
                    else premiumBackoffUntil = System.currentTimeMillis() + if (pinned == ENGINE_GEMINI || s.voiceLock) PINNED_BACKOFF_MS else PREMIUM_BACKOFF_MS
                }
                ENGINE_CLOUD -> {
                    val lang = cloud.languageFor(clean)
                    if (speakWithCloud(clean, lang, retries = if (pinned == ENGINE_CLOUD) 1 else 0)) { used = engine; usedVoice = "Google voice"; usedLang = lang }
                }
                ENGINE_DEVICE -> { deviceSpeak(clean, flush); used = engine; usedVoice = lastDeviceVoice; usedLang = lastDeviceLang }
            }
            if (used != null) break
        }
        // Pin the first voice that really spoke – but never the phone voice while a better engine is
        // merely busy, so the next reply can still land on the built-in / studio voice.
        if (used != null && pinned == null && (used == ENGINE_EDGE || used == ENGINE_GEMINI || used == ENGINE_SARVAM || natural.none { it == ENGINE_EDGE || it == ENGINE_GEMINI || it == ENGINE_SARVAM })) {
            pinVoicePrint(used, usedVoice, usedLang)
        }
        if (used == null) { _speaking.value = false; cues.disconnectedThrottled() }   // the voice is unreachable: cue only, never another voice
        return used
    }

    /**
     * Built-in Velox voice. One neural voice per sentence: the Bangla voice when the sentence is
     * (mostly) Bangla – it reads embedded English words fine – and the English voice otherwise.
     */
    /** Bangla (also Bangla with embedded English words) – decides which voice / engine speaks a sentence. */
    private fun isBangla(clean: String): Boolean {
        val letters = clean.count { it.isLetter() }
        val bn = clean.count { it.code in 0x0980..0x09FF }
        return bn > 0 && bn * 10 >= letters * 4
    }

    /** Optional Sarvam studio voice for Bangla – the most human-like one; false (→ fallback) when unreachable. */
    private suspend fun speakWithSarvam(clean: String, s: UserSettings): Boolean {
        val ready = takePrefetch(ENGINE_SARVAM, s.sarvamVoice, clean)
        val ok = if (ready != null) sarvam.playPrepared(ready) { _speaking.value = it } else sarvam.speak(clean, s.sarvamApiKey, s.sarvamVoice) { _speaking.value = it }
        if (ok) {
            _lastEngine.value = "Sarvam studio · ${SarvamVoices.label(s.sarvamVoice).substringBefore(" ·")} (human-like Bangla)"
            _missingLanguage.value = null
        }
        return ok
    }

    private suspend fun speakWithEdge(clean: String, s: UserSettings): Boolean {
        val voice = if (isBangla(clean)) s.edgeBnVoice else s.edgeEnVoice
        val ready = takePrefetch(ENGINE_EDGE, voice, clean)
        val ok = if (ready != null) edge.playPrepared(ready) { _speaking.value = it } else edge.speak(clean, voice) { _speaking.value = it }
        if (ok) {
            _lastEngine.value = "Velox voice · ${EdgeVoices.label(voice).substringBefore(" ·")} (built-in neural)"
            _missingLanguage.value = null
        }
        return ok
    }

    /** Remembers the first voice that actually spoke – this is the voice the assistant keeps. */
    private fun pinVoicePrint(engine: String, voice: String, lang: String) {
        prefs.update { it.copy(voicePrintEngine = engine, voicePrintVoice = voice, voicePrintLang = lang) }
        Log.i("VeloxTts", "voice print pinned: $engine / $voice / $lang")
    }

    /** Built-in voice availability check (Settings). */
    suspend fun testEdgeVoice(): Boolean = edge.test(prefs.current.edgeEnVoice).also { if (!it) _lastEngine.value = "Velox voice · unreachable – ${edge.lastError ?: "no answer"}" }

    /** Settings button: speaks a short Bangla line with the Sarvam studio voice. */
    suspend fun testSarvamVoice(): Boolean {
        val s = prefs.current
        if (s.sarvamApiKey.isBlank()) { _lastEngine.value = "Sarvam studio · no API key yet"; return false }
        return sarvam.test(s.sarvamApiKey, s.sarvamVoice).also { if (!it) _lastEngine.value = "Sarvam studio · failed – ${sarvam.lastError ?: "no answer"}" }
    }

    /**
     * Gemini TTS with ONE voice (the locked one when the voice lock is on). Each model gets one
     * short retry on 429 / 503, then the fallback model is tried – a single rate-limited reply must
     * not send the conversation to another engine, which would sound like a different person.
     */
    private suspend fun speakWithGemini(clean: String, s: UserSettings, voice: String, attemptsPerModel: Int): Boolean {
        for (model in listOf(PremiumVoices.MODEL, PremiumVoices.MODEL_FALLBACK)) {
            for (attempt in 0..attemptsPerModel) {
                try {
                    _speaking.value = true
                    val audio = neural.synthesize(clean, s.apiKey, voice, model)
                    _speaking.value = true
                    neural.play(audio)
                    _lastEngine.value = "Gemini TTS · $voice ($model)"
                    _missingLanguage.value = null
                    return true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: NeuralTts.SynthesisException) {
                    if (e.code == 400) { _speaking.value = false; return false }        // bad voice name – same for both models
                    if (e.code != 429 && e.code != 503) break                            // other failure → next model
                    if (attempt < attemptsPerModel) delay(RETRY_MS[attempt.coerceAtMost(RETRY_MS.lastIndex)])   // rate limited → retry, same voice
                } catch (e: Exception) {
                    break
                }
            }
        }
        _speaking.value = false
        return false
    }

    /** Google voice (translate_tts) – no API key; false when offline / blocked so the device engine takes over. */
    private suspend fun speakWithCloud(clean: String, lang: String, retries: Int): Boolean {
        var ok = false
        for (attempt in 0..retries) {
            _speaking.value = true
            ok = runCatching { cloud.speak(clean, lang, { _speaking.value = it }) }.getOrElse { false }
            _speaking.value = false
            if (ok || attempt >= retries) break
            runCatching { delay(1_000L) }
        }
        if (ok) { _lastEngine.value = "Google voice · $lang (no key)"; _missingLanguage.value = null }
        return ok
    }

    fun stop() {
        synchronized(streamLock) { streamActive = false; pendingSentences.clear(); speakChannel = Channel(Channel.UNLIMITED) }
        streamJob?.cancel(); streamJob = null
        clearPrefetch()
        premiumJob?.cancel()
        premiumJob = null
        runCatching { engine?.stop() }
        _speaking.value = false
    }

    /** Device-engine path (also the fallback for the premium voice). */
    private fun deviceSpeak(clean: String, flush: Boolean) {
        val e = engine
        if (e == null || !ready) {
            pending = clean
            init()
            _speaking.value = false                 // the deferred utterance sets it again when it really starts
            return
        }
        val s = prefs.current
        // The offline voice is ALWAYS one fixed male voice per language – the language follows the
        // script of the text, the voice is chosen once and kept for the life of the installation.
        var loc = Locale.forLanguageTag(s.language.tag)
        if (s.ttsVoice.isBlank() || s.maleVoiceOnly) loc = localeFor(e, clean, s)
        runCatching { e.setLanguage(loc) }
        // A hand-picked phone voice is honoured only while it fits the policy (male-only → male voices).
        val chosen = s.ttsVoice.takeIf { it.isNotBlank() }?.let { name -> e.voices?.firstOrNull { it.name == name } }
            ?.takeIf { !s.maleVoiceOnly || voiceGender(it) == Gender.MALE }
        val v = chosen ?: lockedDeviceVoices[loc.toLanguageTag()]?.let { name -> e.voices?.firstOrNull { it.name == name } }
            ?: autoVoice(e, loc, s.maleVoiceOnly)?.also { lockedDeviceVoices[loc.toLanguageTag()] = it.name }
        v?.let { runCatching { e.setVoice(it) } }
        // Fixed tone: a male voice speaks at its natural pitch; a forced female voice (no male voice
        // installed for the language) is lowered so it sounds deep and stays that way every time.
        val gender = v?.let { voiceGender(it) } ?: Gender.UNKNOWN
        val pitch = if (!s.maleVoiceOnly) s.ttsPitch else when (gender) { Gender.MALE -> 0.95f; Gender.UNKNOWN -> 0.9f; Gender.FEMALE -> 0.55f }
        runCatching { e.setPitch(pitch); e.setSpeechRate(s.ttsRate) }
        lastDeviceLang = loc.toLanguageTag()
        lastDeviceVoice = v?.name.orEmpty()
        lastDeviceGender = gender
        val available = runCatching { e.isLanguageAvailable(loc) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
        _missingLanguage.value = if (available < TextToSpeech.LANG_AVAILABLE) loc.toLanguageTag() else null
        _lastEngine.value = "Phone voice · ${v?.name ?: loc.toLanguageTag()}" + when (gender) { Gender.MALE -> " (male)"; Gender.FEMALE -> " (female, lowered)"; Gender.UNKNOWN -> "" } +
            if (available < TextToSpeech.LANG_AVAILABLE) " (not installed)" else ""
        val params = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, android.media.AudioManager.STREAM_MUSIC) }
        e.speak(clean, if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, params, "velox-${System.nanoTime()}")
    }

    /**
     * In Bilingual mode the voice follows the script of [text] (Bangla, Hindi/Devanagari, Arabic,
     * Thai … default English); otherwise the configured language. The first installed voice wins.
     */
    private fun localeFor(e: TextToSpeech, text: String, s: UserSettings): Locale {
        if (s.language != LanguagePref.BILINGUAL) return Locale.forLanguageTag(s.language.tag)
        val candidates = when {
            BANGLA_SCRIPT.containsMatchIn(text) -> listOf("bn-BD", "bn-IN")
            DEVANAGARI_SCRIPT.containsMatchIn(text) -> listOf("hi-IN")
            ARABIC_SCRIPT.containsMatchIn(text) -> listOf("ar-SA", "ar-EG")
            THAI_SCRIPT.containsMatchIn(text) -> listOf("th-TH")
            else -> listOf("en-US", "en-GB")
        }
        for (tag in candidates) {
            val loc = Locale.forLanguageTag(tag)
            if (e.isLanguageAvailable(loc) >= TextToSpeech.LANG_AVAILABLE) return loc
        }
        return Locale.forLanguageTag(candidates.first())
    }

    /**
     * Best device voice for [locale]: male names first (the agent's persona), then quality, with a
     * small bonus for the richer online voices. Google voices are named e.g. "en-us-x-sfg#male_2-local".
     */
    private fun autoVoice(e: TextToSpeech, locale: Locale, maleOnly: Boolean): Voice? {
        val lang = locale.language
        val candidates = e.voices.orEmpty().filter { it.locale?.language == lang }
        val males = candidates.filter { voiceGender(it) == Gender.MALE }.sortedByDescending { it.quality }
        if (males.isNotEmpty()) return males.first()
        if (maleOnly) {
            // no male voice for this language: an unknown-gender voice (often male) is preferred over a clearly female one
            return candidates.filter { voiceGender(it) == Gender.UNKNOWN }.maxByOrNull { it.quality }
                ?: candidates.maxByOrNull { it.quality }                 // only female voices exist → one fixed, lowered later
        }
        return candidates.maxByOrNull { v -> v.quality * 10 + (if (v.isNetworkConnectionRequired) 5 else 0) - v.latency / 100 }
    }

    enum class Gender { MALE, FEMALE, UNKNOWN }

    /**
     * Gender of a phone voice from its name (Android voices carry no gender field):
     * Google TTS "en-us-x-sfg#male_2-local", Samsung "en_US_sm3" / "en_US_sf1", names containing
     * male / female, and a list of common male / female first names used by other engines.
     */
    fun voiceGender(v: Voice): Gender {
        val n = v.name.lowercase()
        if (n.contains("female") || n.contains("woman") || n.contains("#female") || Regex("[_-]sf\\d+$").containsMatchIn(n)) return Gender.FEMALE
        if (n.contains("male") || Regex("[_-]sm\\d+$").containsMatchIn(n) || MALE_HINTS.any { n.contains(it) }) return Gender.MALE
        if (FEMALE_HINTS.any { n.contains(it) }) return Gender.FEMALE
        return Gender.UNKNOWN
    }
    private val MALE_HINTS = listOf("daniel", "tom", "david", "mark", "james", "ravi", "madhur", "hemant", "rahul", "vikram", "prabhat", "karthik", "arjun", "guy", "christopher", "george", "oliver", "harry", "thomas", "fred", "rishi", "william", "aarav", "niranjan", "luis", "diego", "juan", "tahar", "bappy", "sudip")
    private val FEMALE_HINTS = listOf("karen", "moira", "tessa", "fiona", "veena", "victoria", "zira", "hazel", "heather", "amy", "joanna", "salli", "kendall", "kimberly", "samantha", "nabanita", "kabita", "lekha", "kalpana", "neerja", "aditi", "susan", "allison", "ava", "nicki", "google uk english female", "x-sfg")

    /** Whether the device engine has a voice for [tag] (e.g. "bn-BD") – drives the Settings hint. */
    fun deviceLanguageAvailable(tag: String): Boolean {
        val e = engine ?: return false
        return e.isLanguageAvailable(Locale.forLanguageTag(tag)) >= TextToSpeech.LANG_AVAILABLE
    }

    /** Locally available voices for the selected language (used by Settings). */
    fun voicesFor(tag: String): List<Voice> =
        _voices.value.filter { it.locale?.language == Locale.forLanguageTag(tag).language || it.locale?.language == "en" }

    private companion object {
        /** Longer replies go straight to the device voice (online synthesis would take too long). */
        const val PREMIUM_MAX_CHARS = 1200
        const val PREMIUM_BACKOFF_MS = 45_000L
        const val PREMIUM_BACKOFF_LOCKED_MS = 150_000L
        const val PINNED_ATTEMPTS = 2
        const val PINNED_BACKOFF_MS = 20_000L
        val RETRY_MS = longArrayOf(1_200L, 3_000L)
        const val ENGINE_GEMINI = "gemini"
        const val ENGINE_CLOUD = "cloud"
        const val ENGINE_DEVICE = "device"
        const val ENGINE_EDGE = "edge"
        const val ENGINE_SARVAM = "sarvam"
        const val EDGE_BACKOFF_MS = 20_000L
        const val SARVAM_BACKOFF_MS = 30_000L
        /** A completed sentence is handed to the speaker after this delay (gives a tool-call turn time to reveal itself). */
        const val COMMIT_DELAY_MS = 450L
        /** Speaker tail (reverb / last phoneme) before the microphone opens again. */
        const val MIC_TAIL_MS = 450L
        /** Upper bound for one utterance; after that a silent engine can no longer keep the mic closed. */
        const val MIC_WATCHDOG_MS = 90_000L
        const val MIN_SENTENCE = 6
        /** Unicode range of the Bengali script (used to pick the right voice in Bilingual mode). */
        val BANGLA_SCRIPT = Regex("[\\u0980-\\u09FF]")
        val DEVANAGARI_SCRIPT = Regex("[\\u0900-\\u097F]")
        val ARABIC_SCRIPT = Regex("[\\u0600-\\u06FF]")
        val THAI_SCRIPT = Regex("[\\u0E00-\\u0E7F]")
    }
}
