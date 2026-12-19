package com.zoo.openclaw

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import androidx.core.content.ContextCompat
import com.zoo.MicPermissionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.Locale

enum class HandsFreePhase { OFF, PAUSED, LISTENING, WAITING_REPLY, SPEAKING }

data class HandsFreeState(
    val phase: HandsFreePhase = HandsFreePhase.OFF,
    val status: String = "",
) {
    val enabled: Boolean get() = phase != HandsFreePhase.OFF
}

/**
 * Hands-free conversation loop for the Chat page:
 * listen (SpeechRecognizer) -> send to the agent -> wait for the
 * reply to finish streaming -> read it aloud (TextToSpeech) ->
 * listen again, until the user toggles it off. The recognizer is
 * fully stopped while speaking so the reply can't feed back in.
 *
 * Listening is gated on the island being open: closing (retracting)
 * the island pauses hands-free (mic off, speech stopped), and
 * tapping the island open again resumes where it left off — a
 * reply that arrived or was cut off mid-speech is spoken first.
 *
 * The microphone permission is asked through MicPermissionActivity
 * because the island also lives in the overlay accessibility
 * service, where no ActivityResult launcher exists.
 */
internal object HandsFreeChat {

    private const val TAG = "HandsFree"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mainHandler = Handler(Looper.getMainLooper())

    private val _state = MutableStateFlow(HandsFreeState())
    val state: StateFlow<HandsFreeState> = _state.asStateFlow()

    /**
     * Live microphone level (0..1), from recognition RMS callbacks.
     * Kept in its own flow so the voice bar can animate without
     * recomposing the whole island on every RMS tick.
     */
    private val _audioLevel = MutableStateFlow(0f)
    val audioLevel: StateFlow<Float> = _audioLevel.asStateFlow()

    private var appContext: Context? = null
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeak: String? = null
    private var watcherStarted = false

    /** Id of the newest assistant message already (to be) spoken. */
    @Volatile
    private var lastSpokenId: String? = null

    @Volatile
    private var pendingEnable = false

    /** True while the island is expanded (listening only allowed then). */
    @Volatile
    private var chatVisible = true

    /** A reply was being awaited when the island closed. */
    @Volatile
    private var wasWaitingReply = false

    /** Reply speech interrupted by closing the island; spoken on resume. */
    @Volatile
    private var interruptedSpeakText: String? = null

    private var consecutiveListenErrors = 0
    private var speechChunksLeft = 0

    fun toggle(context: Context) {
        Log.i(TAG, "toggle (phase=${_state.value.phase})")
        if (_state.value.enabled) disable() else enable(context)
    }

    fun enable(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (ContextCompat.checkSelfPermission(ctx, android.Manifest.permission.RECORD_AUDIO)
            != PackageManager.PERMISSION_GRANTED
        ) {
            pendingEnable = true
            setPhase(HandsFreePhase.OFF, "Allow the microphone to use hands-free chat.")
            ctx.startActivity(
                Intent(ctx, MicPermissionActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
            return
        }
        startEnabled(ctx)
    }

    /** Called by MicPermissionActivity with the permission outcome. */
    fun onMicPermissionResult(granted: Boolean) {
        if (!pendingEnable) return
        pendingEnable = false
        val ctx = appContext ?: return
        if (granted) {
            startEnabled(ctx)
        } else {
            setPhase(HandsFreePhase.OFF, "Microphone permission denied.")
        }
    }

    fun disable() {
        pendingEnable = false
        wasWaitingReply = false
        interruptedSpeakText = null
        speechChunksLeft = 0
        stopListening()
        destroyRecognizer()
        tts?.stop()
        lastSpokenId = null
        consecutiveListenErrors = 0
        _audioLevel.value = 0f
        setPhase(HandsFreePhase.OFF, "")
    }

    /**
     * Island opened/closed (the caller keys this on the expanded
     * state). Closing stops the mic and speech right away; opening
     * resumes — speaking any interrupted/arrived reply first, then
     * listening again.
     */
    fun setChatVisible(visible: Boolean) {
        chatVisible = visible
        if (!_state.value.enabled) return
        if (!visible) {
            _audioLevel.value = 0f
            when (_state.value.phase) {
                HandsFreePhase.LISTENING -> {
                    stopListening()
                    setPhase(HandsFreePhase.PAUSED, "Paused — tap the island to talk")
                }
                HandsFreePhase.WAITING_REPLY -> {
                    wasWaitingReply = true
                    setPhase(HandsFreePhase.PAUSED, "Paused — tap the island to talk")
                }
                HandsFreePhase.SPEAKING -> {
                    speechChunksLeft = 0
                    tts?.stop()
                    setPhase(HandsFreePhase.PAUSED, "Paused — tap the island to talk")
                }
                else -> Unit
            }
            return
        }
        // Resumed: finish speech first, then a pending reply, else listen.
        val interrupted = interruptedSpeakText
        when {
            interrupted != null -> {
                setPhase(HandsFreePhase.SPEAKING, "Speaking…")
                speak(interrupted)
            }
            wasWaitingReply -> {
                setPhase(HandsFreePhase.WAITING_REPLY, "Thinking…")
                maybeSpeakReply(OpenClawChat.state.value)
            }
            _state.value.phase == HandsFreePhase.PAUSED -> startListening()
            else -> Unit
        }
    }

    private fun startEnabled(ctx: Context) {
        // Availability is proven by actually creating the recognizer
        // in startListening; a package-manager query can be blinded
        // by Android 11+ package visibility and wrongly report none.
        ensureTts(ctx)
        ensureWatcher()
        // Never speak replies from before hands-free was turned on.
        lastSpokenId = OpenClawChat.state.value.messages
            .lastOrNull { !it.isUser }?.id
        consecutiveListenErrors = 0
        wasWaitingReply = false
        interruptedSpeakText = null
        if (chatVisible) {
            // Phase must leave OFF first: startListening guards on it.
            setPhase(HandsFreePhase.LISTENING, "Listening…")
            startListening()
        } else {
            setPhase(HandsFreePhase.PAUSED, "Paused — tap the island to talk")
        }
    }

    private fun ensureWatcher() {
        if (watcherStarted) return
        watcherStarted = true
        scope.launch {
            OpenClawChat.state.collect { chat -> maybeSpeakReply(chat) }
        }
    }

    private fun maybeSpeakReply(chat: OpenClawChatState) {
        if (_state.value.phase != HandsFreePhase.WAITING_REPLY) return
        if (chat.isRunning || chat.isSending) return
        val reply = chat.messages.lastOrNull { !it.isUser }
        if (reply != null && reply.id != lastSpokenId) {
            lastSpokenId = reply.id
            wasWaitingReply = false
            speak(reply.text)
        } else if (chat.error != null) {
            // Send failed / run errored with no reply: listen again.
            wasWaitingReply = false
            startListening()
        }
    }

    // --- Listening -------------------------------------------------

    private fun startListening() {
        if (_state.value.phase == HandsFreePhase.OFF) return
        if (pendingEnable) return
        if (!chatVisible) {
            setPhase(HandsFreePhase.PAUSED, "Paused — tap the island to talk")
            return
        }
        val ctx = appContext ?: return
        if (recognizer == null) {
            recognizer = try {
                SpeechRecognizer.createSpeechRecognizer(ctx).apply {
                    setRecognitionListener(listener)
                }
            } catch (e: Exception) {
                Log.e(TAG, "createSpeechRecognizer failed", e)
                setPhase(
                    HandsFreePhase.OFF,
                    "Speech recognition isn't available on this device.",
                )
                return
            }
            Log.i(TAG, "recognizer created")
        }
        setPhase(HandsFreePhase.LISTENING, "Listening…")
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(
                RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                RecognizerIntent.LANGUAGE_MODEL_FREE_FORM,
            )
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault().toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 1_500L)
        }
        try {
            recognizer?.startListening(intent)
        } catch (e: Exception) {
            onListenError(SpeechRecognizer.ERROR_NETWORK)
        }
    }

    private fun stopListening() {
        try {
            recognizer?.stopListening()
            recognizer?.cancel()
        } catch (_: Exception) {
            // Recognizer may already be released; nothing to clean up.
        }
    }

    private fun destroyRecognizer() {
        try {
            recognizer?.destroy()
        } catch (_: Exception) {
            // As above.
        }
        recognizer = null
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) = Unit
        override fun onBeginningOfSpeech() {
            consecutiveListenErrors = 0
        }
        override fun onRmsChanged(rmsdB: Float) {
            // Recognition RMS arrives roughly in -2..10 dB; normalize
            // to 0..1 with a fast attack / slow release smoothing.
            val normalized = ((rmsdB + 2f) / 12f).coerceIn(0f, 1f)
            _audioLevel.update { maxOf(normalized, it * 0.82f) }
        }
        override fun onBufferReceived(buffer: ByteArray?) = Unit
        override fun onEndOfSpeech() = Unit
        override fun onPartialResults(partialResults: Bundle?) {
            if (_state.value.phase != HandsFreePhase.LISTENING) return
            val text = partialResults
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isNotEmpty()) setPhase(HandsFreePhase.LISTENING, text)
        }
        override fun onResults(results: Bundle?) {
            _audioLevel.value = 0f
            Log.i(TAG, "onResults enabled=${_state.value.enabled}")
            if (!_state.value.enabled) return
            val text = results
                ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                ?.firstOrNull()?.trim().orEmpty()
            if (text.isEmpty()) {
                startListening()
                return
            }
            wasWaitingReply = false
            setPhase(HandsFreePhase.WAITING_REPLY, "You: $text")
            OpenClawChat.send(text)
        }
        override fun onError(error: Int) {
            Log.w(TAG, "recognizer onError=$error enabled=${_state.value.enabled}")
            if (!_state.value.enabled) return
            onListenError(error)
        }
        override fun onEvent(eventType: Int, params: Bundle?) = Unit
    }

    private fun onListenError(error: Int) {
        _audioLevel.value = 0f
        if (!_state.value.enabled) return
        if (error == SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS) {
            destroyRecognizer()
            setPhase(HandsFreePhase.OFF, "Microphone permission denied.")
            return
        }
        consecutiveListenErrors++
        if (consecutiveListenErrors >= 5) {
            destroyRecognizer()
            setPhase(HandsFreePhase.OFF, "Couldn't hear you — tap hands-free to try again.")
            return
        }
        setPhase(HandsFreePhase.LISTENING, "Listening…")
        mainHandler.postDelayed(
            { if (_state.value.phase == HandsFreePhase.LISTENING) startListening() },
            400L,
        )
    }

    // --- Speaking --------------------------------------------------

    private fun ensureTts(ctx: Context) {
        if (tts != null) return
        tts = TextToSpeech(ctx) { status ->
            mainHandler.post {
                if (status == TextToSpeech.SUCCESS) {
                    tts?.language = Locale.getDefault()
                    ttsReady = true
                    pendingSpeak?.let { pendingSpeak = null; speakNow(it) }
                } else {
                    ttsReady = false
                }
            }
        }.apply {
            setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                override fun onStart(utteranceId: String?) = Unit
                override fun onDone(utteranceId: String?) = onChunkFinished()
                override fun onError(utteranceId: String?) = onChunkFinished()
                @Deprecated("Deprecated in Java")
                override fun onError(utteranceId: String?, errorCode: Int) = onChunkFinished()
            })
        }
    }

    private fun onChunkFinished() {
        mainHandler.post {
            if (_state.value.phase != HandsFreePhase.SPEAKING) return@post
            speechChunksLeft--
            if (speechChunksLeft <= 0) {
                speechChunksLeft = 0
                interruptedSpeakText = null
                startListening()
            }
        }
    }

    private fun speak(rawText: String) {
        val text = spokenText(rawText)
        if (text.isEmpty()) {
            startListening()
            return
        }
        interruptedSpeakText = text
        if (!ttsReady) {
            pendingSpeak = text
            setPhase(HandsFreePhase.SPEAKING, "Speaking…")
            return
        }
        speakNow(text)
    }

    private fun speakNow(text: String) {
        if (_state.value.phase == HandsFreePhase.OFF) return
        if (_state.value.phase == HandsFreePhase.PAUSED) {
            // Island closed before TTS was ready: speak on resume.
            pendingSpeak = text
            return
        }
        pendingSpeak = null
        val engine = tts ?: return
        stopListening()
        setPhase(HandsFreePhase.SPEAKING, "Speaking…")
        // TextToSpeech truncates very long utterances; queue in pieces.
        val chunks = chunkForSpeech(text)
        speechChunksLeft = chunks.size
        chunks.forEachIndexed { index, chunk ->
            engine.speak(
                chunk,
                if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
                null,
                "zoo-handsfree-$index",
            )
        }
        if (chunks.isEmpty()) startListening()
    }

    private fun chunkForSpeech(text: String, maxChars: Int = 900): List<String> {
        if (text.length <= maxChars) return listOf(text)
        val out = mutableListOf<String>()
        var rest = text
        while (rest.length > maxChars) {
            var cut = rest.lastIndexOfAny(
                charArrayOf('.', '!', '?', '\n'),
                maxChars,
            )
            if (cut < maxChars / 3) cut = maxChars
            out += rest.substring(0, cut + 1).trim()
            rest = rest.substring(cut + 1).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out
    }

    /** Strip markdown so replies read cleanly aloud. */
    private fun spokenText(raw: String): String {
        var text = raw
        text = text.replace(Regex("```.*?```", RegexOption.DOT_MATCHES_ALL), "code block omitted")
        text = text.replace(Regex("`([^`]*)`"), "$1")
        text = text.replace(Regex("!?\\[([^\\]]*)\\]\\([^)]*\\)"), "$1")
        text = text.replace(Regex("(?m)^#{1,6}\\s*"), "")
        text = text.replace(Regex("[*_>~]"), "")
        text = text.replace(Regex("\\s+"), " ").trim()
        return text
    }

    private fun setPhase(phase: HandsFreePhase, status: String) {
        _state.update { it.copy(phase = phase, status = status) }
    }
}
