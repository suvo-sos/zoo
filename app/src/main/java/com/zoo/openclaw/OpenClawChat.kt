package com.zoo.openclaw

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class ChatUiMessage(
    val id: String,
    val isUser: Boolean,
    val text: String,
)

/** One reasoning ("thinking") level offered for the current model. */
data class ReasoningOption(
    val id: String,
    val label: String,
)

/** Fallback levels when the gateway doesn't advertise any (`xhigh` = extra high). */
val DEFAULT_REASONING_OPTIONS: List<ReasoningOption> = listOf(
    ReasoningOption("low", "Low"),
    ReasoningOption("medium", "Medium"),
    ReasoningOption("high", "High"),
    ReasoningOption("xhigh", "Extra high"),
)

internal fun reasoningLabel(id: String, given: String?): String {
    val label = given?.trim().orEmpty()
    if (label.isNotEmpty() && !label.equals(id, ignoreCase = true)) return label
    return when (id) {
        "xhigh" -> "Extra high"
        "off" -> "Off"
        "minimal" -> "Minimal"
        "adaptive" -> "Adaptive"
        "max" -> "Max"
        "ultra" -> "Ultra"
        else -> id.replaceFirstChar { it.uppercase() }
    }
}

data class OpenClawChatState(
    val messages: List<ChatUiMessage> = emptyList(),
    val streamingText: String = "",
    val streamingRunId: String? = null,
    val isRunning: Boolean = false,
    val isSending: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
    val sessionKey: String = OpenClawChat.DEFAULT_SESSION_KEY,
    val sessionTitle: String? = null,
    val modelName: String? = null,
    val modelRef: String? = null,
    val isSettingModel: Boolean = false,
    /** Current thinking level id for this session; null = gateway default. */
    val reasoningLevel: String? = null,
    val reasoningOptions: List<ReasoningOption> = DEFAULT_REASONING_OPTIONS,
    val isSettingReasoning: Boolean = false,
    val contextTokens: Long = 0,
)

/**
 * Live chat with an OpenClaw agent session, for the island's
 * Chat page. Starts on the main session (`agent:main:main`);
 * the header's + button creates an independent new session
 * (`agent:main:zoo-…`) without touching the old one.
 *
 * Follows the gateway clients guide: one text projection only —
 * the `chat` event stream (delta appends, authoritative first
 * snapshot, final message), never `agent` assistant deltas too.
 * On every (re)connect it subscribes to the session's messages
 * and replaces local rows with the `chat.history` projection,
 * adopting any in-flight run snapshot. Sends use `chat.send`
 * with a stable idempotency key: an uncertain send keeps its
 * key/text so a retry reconciles instead of duplicating.
 */
internal object OpenClawChat {

    const val DEFAULT_SESSION_KEY = "agent:main:main"
    private const val SUBSCRIPTION_ID = "zoo-chat-main"
    private const val PREFS = "zoo_openclaw_chat"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(OpenClawChatState())
    val state: StateFlow<OpenClawChatState> = _state.asStateFlow()

    private var started = false
    private var bootstrapping = false

    @Volatile
    private var currentKey: String = DEFAULT_SESSION_KEY

    @Volatile
    private var pendingKey: String? = null

    @Volatile
    private var pendingText: String? = null

    private var appContext: Context? = null

    fun start(context: Context) {
        synchronized(this) {
            if (started) return
            started = true
        }
        val appCtx = context.applicationContext
        appContext = appCtx
        val savedKey = appCtx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString("sessionKey", null)
        if (!savedKey.isNullOrEmpty()) {
            currentKey = savedKey
            _state.update { it.copy(sessionKey = savedKey) }
        }
        scope.launch {
            OpenClawClient.state.collect { connectionState ->
                when (connectionState) {
                    is OpenClawConnectionState.Connected -> bootstrap()
                    else -> _state.update {
                        it.copy(
                            streamingText = "",
                            streamingRunId = null,
                            isRunning = false,
                            isSending = false,
                        )
                    }
                }
            }
        }
        scope.launch {
            OpenClawClient.events.collect { frame -> handleEvent(frame) }
        }
    }

    /** Send [text] now. A retained failed submission retries with its original key. */
    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return
        scope.launch {
            val retryText = pendingText
            val key: String
            if (pendingKey != null && retryText == trimmed) {
                key = pendingKey!!
            } else {
                key = UUID.randomUUID().toString()
                pendingKey = key
                pendingText = trimmed
                appendOptimistic(key, trimmed)
            }
            dispatch(key, trimmed)
        }
    }

    /** Retry the retained uncertain/failed submission with its original idempotency key. */
    fun retry() {
        val key = pendingKey ?: return
        val text = pendingText ?: return
        scope.launch { dispatch(key, text) }
    }

    /** Reload the transcript projection from the gateway. */
    fun refresh() {
        scope.launch { loadHistory() }
    }

    /**
     * Set this session's model override (`sessions.patch` with
     * `model`), or clear it back to the gateway default when
     * [ref] is null. Reloads history after setting so the
     * session's reported model name refreshes.
     */
    fun setSessionModel(ref: String?, displayName: String? = null) {
        val previousRef = _state.value.modelRef
        val previousName = _state.value.modelName
        _state.update {
            it.copy(
                modelRef = ref,
                modelName = displayName ?: if (ref == null) null else it.modelName,
                isSettingModel = true,
                error = null,
            )
        }
        scope.launch {
            try {
                OpenClawClient.request(
                    "sessions.patch",
                    JSONObject()
                        .put("key", currentKey)
                        .put("model", ref ?: JSONObject.NULL),
                )
                _state.update { it.copy(isSettingModel = false) }
                loadHistory()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        modelRef = previousRef,
                        modelName = previousName,
                        isSettingModel = false,
                        error = "Couldn't change model: ${e.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /**
     * Set this session's reasoning ("thinking") level
     * (`sessions.patch` with `thinkingLevel`), or clear it back to
     * the gateway/model default when [id] is null. The gateway
     * rejects levels the current model doesn't support; that error
     * is surfaced and the previous level restored.
     */
    fun setSessionReasoning(id: String?) {
        val previous = _state.value.reasoningLevel
        _state.update {
            it.copy(reasoningLevel = id, isSettingReasoning = true, error = null)
        }
        scope.launch {
            try {
                OpenClawClient.request(
                    "sessions.patch",
                    JSONObject()
                        .put("key", currentKey)
                        .put("thinkingLevel", id ?: JSONObject.NULL),
                )
                _state.update { it.copy(isSettingReasoning = false) }
                loadHistory()
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        reasoningLevel = previous,
                        isSettingReasoning = false,
                        error = "Couldn't change reasoning: ${e.message ?: "unknown error"}",
                    )
                }
            }
        }
    }

    /** Stop the current run, if one is streaming. */
    fun stop() {
        val runId = _state.value.streamingRunId
        scope.launch {
            try {
                val params = JSONObject().put("sessionKey", currentKey)
                if (!runId.isNullOrEmpty()) params.put("runId", runId)
                OpenClawClient.request("chat.abort", params)
                // The aborted chat event settles the partial text;
                // if it never arrives, settle it locally.
                val partial = _state.value.streamingText
                if (partial.isNotBlank()) {
                    commitAssistant(runId ?: "stopped", partial, null)
                }
                _state.update {
                    it.copy(streamingText = "", streamingRunId = null, isRunning = false)
                }
            } catch (e: Exception) {
                _state.update { it.copy(error = e.message ?: "Couldn't stop the response.") }
            }
        }
    }

    /** Switch the chat to another existing session (e.g. tapped in Tasks). */
    fun switchSession(key: String, title: String? = null) {
        if (key == currentKey) {
            scope.launch { loadHistory() }
            return
        }
        scope.launch { switchTo(key, title) }
    }

    private suspend fun switchTo(key: String, title: String?) {
        val oldKey = currentKey
        try {
            OpenClawClient.request(
                "sessions.messages.unsubscribe",
                JSONObject()
                    .put("key", oldKey)
                    .put("subscriptionId", SUBSCRIPTION_ID),
            )
        } catch (_: Exception) {
            // Best effort: the old subscription dies with this
            // connection anyway.
        }
        currentKey = key
        pendingKey = null
        pendingText = null
        appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ?.edit()?.putString("sessionKey", key)?.apply()
        _state.value = OpenClawChatState(sessionKey = key, sessionTitle = title)
        bootstrap()
    }

    /**
     * Start a new independent chat session for the main agent.
     * The previous session and its history are left untouched on
     * the gateway; Zoo switches to the new session key.
     */
    fun newChat() {
        scope.launch {
            val newKey = "agent:main:zoo-" + UUID.randomUUID().toString().take(8)
            try {
                val created = OpenClawClient.request(
                    "sessions.create",
                    JSONObject()
                        .put("key", newKey)
                        .put("agentId", "main"),
                )
                val resolvedKey = created.optString("key").ifEmpty {
                    created.optJSONObject("entry")?.optString("key") ?: ""
                }.ifEmpty { newKey }

                switchTo(resolvedKey, "New chat")
            } catch (e: Exception) {
                _state.update {
                    it.copy(error = "Couldn't start a new chat: ${e.message ?: "unknown error"}")
                }
            }
        }
    }

    private suspend fun dispatch(key: String, text: String) {
        // Mark running from send time so the loading bubble stays in
        // the reply's place until the first streamed text replaces it
        // (final/aborted/error events clear it again).
        _state.update { it.copy(isSending = true, isRunning = true, error = null) }
        try {
            val ack = OpenClawClient.request(
                "chat.send",
                JSONObject()
                    .put("sessionKey", currentKey)
                    .put("message", text)
                    .put("idempotencyKey", key),
            )
            val status = ack.optString("status")
            if (status == "error" || status == "failed") {
                throw IllegalStateException(
                    ack.optString("error").ifEmpty { "The gateway rejected the message." },
                )
            }
            pendingKey = null
            pendingText = null
            _state.update { it.copy(isSending = false) }
        } catch (e: Exception) {
            // Keep the optimistic bubble and the pending key/text:
            // tapping the error retries this exact submission.
            _state.update {
                it.copy(
                    isSending = false,
                    isRunning = false,
                    error = e.message ?: "Couldn't send the message.",
                )
            }
        }
    }

    private fun appendOptimistic(key: String, text: String) {
        val id = "local-$key"
        _state.update { cur ->
            if (cur.messages.any { it.id == id }) {
                cur
            } else {
                cur.copy(messages = cur.messages + ChatUiMessage(id, true, text))
            }
        }
    }

    private suspend fun bootstrap() {
        synchronized(this) {
            if (bootstrapping) return
            bootstrapping = true
        }
        try {
            try {
                OpenClawClient.request(
                    "sessions.messages.subscribe",
                    JSONObject()
                        .put("key", currentKey)
                        .put("subscriptionId", SUBSCRIPTION_ID),
                )
            } catch (e: Exception) {
                _state.update { it.copy(error = "Couldn't subscribe to chat: ${e.message}") }
            }
            loadHistory()
        } finally {
            synchronized(this) { bootstrapping = false }
        }
    }

    private suspend fun loadHistory() {
        try {
            val result = OpenClawClient.request(
                "chat.history",
                JSONObject()
                    .put("sessionKey", currentKey)
                    .put("limit", 50),
            )
            val parsed = parseMessages(result.optJSONArray("messages"))
            val inFlight = result.optJSONObject("inFlightRun")
            val info = result.optJSONObject("sessionInfo")
            val provider = info?.optString("modelProvider")?.takeIf { it.isNotEmpty() }
            val modelId = info?.optString("model")?.takeIf { it.isNotEmpty() }
            val modelRef = if (provider != null && modelId != null) {
                "$provider/$modelId"
            } else {
                null
            }
            val displayModelName = info?.optString("modelDisplayName")
                ?.takeIf { it.isNotEmpty() }
            val contextTokens = info?.optLong("totalTokensFresh", 0L) ?: 0L
            val thinkingLevelsArr = info?.optJSONArray("thinkingLevels")
            val parsedLevels = if (thinkingLevelsArr != null) {
                List(thinkingLevelsArr.length()) { i ->
                    val obj = thinkingLevelsArr.optJSONObject(i)
                    val levelId = obj?.optString("id")?.takeIf { it.isNotEmpty() } ?: ""
                    if (levelId.isEmpty()) {
                        null
                    } else {
                        ReasoningOption(
                            levelId,
                            reasoningLabel(levelId, obj.optString("label")),
                        )
                    }
                }.filterNotNull()
            } else {
                emptyList()
            }
            val currentThinking = info?.optString("thinkingLevel")
                ?.takeIf { it.isNotEmpty() }
                ?: info?.optString("reasoningLevel")?.takeIf { it.isNotEmpty() }
            val infoTitle = info?.optString("label")?.takeIf { it.isNotEmpty() }
                ?: info?.optString("title")?.takeIf { it.isNotEmpty() }
                ?: info?.optString("displayName")?.takeIf { it.isNotEmpty() }
                ?: info?.optString("derivedTitle")?.takeIf { it.isNotEmpty() }
                ?: info?.optString("name")?.takeIf { it.isNotEmpty() }
            _state.update { cur ->
                cur.copy(
                    messages = parsed,
                    loaded = true,
                    error = null,
                    sessionTitle = infoTitle ?: cur.sessionTitle,
                    modelRef = modelRef ?: cur.modelRef,
                    // Keep the picker's pretty name when the gateway
                    // only reports the raw model id for the same ref.
                    modelName = displayModelName
                        ?: if (modelRef != null && modelRef == cur.modelRef) {
                            cur.modelName
                        } else {
                            modelId ?: cur.modelName
                        },
                    contextTokens = if (contextTokens > 0L) contextTokens else cur.contextTokens,
                    reasoningLevel = currentThinking ?: cur.reasoningLevel,
                    reasoningOptions = parsedLevels.ifEmpty { cur.reasoningOptions },
                    streamingText = inFlight?.optString("text") ?: cur.streamingText,
                    streamingRunId = inFlight?.optString("runId")?.takeIf { it.isNotEmpty() }
                        ?: cur.streamingRunId,
                    isRunning = (inFlight?.optString("runId")?.isNotEmpty() == true) ||
                        cur.isRunning,
                )
            }
            // chat.history's sessionInfo often carries no title; the
            // authoritative one lives on the sessions.list row.
            refreshTitle()
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    loaded = true,
                    error = "Couldn't load chat: ${e.message ?: "unknown error"}",
                )
            }
        }
    }

    /**
     * Set the header title from the sessions.list row for the
     * current session (same fields the History page uses), falling
     * back to a key-derived name. Keeps every chat from showing a
     * generic "New chat" header.
     */
    private suspend fun refreshTitle() {
        val keyAtStart = currentKey
        try {
            val result = OpenClawClient.request(
                "sessions.list",
                JSONObject()
                    .put("limit", 60)
                    .put("ownerFirst", true),
            )
            val sessions = result.optJSONArray("sessions") ?: return
            for (i in 0 until sessions.length()) {
                val row = sessions.optJSONObject(i) ?: continue
                if (row.optString("key") != keyAtStart) continue
                val title = row.optString("label").takeIf { it.isNotEmpty() }
                    ?: row.optString("title").takeIf { it.isNotEmpty() }
                    ?: row.optString("displayName").takeIf { it.isNotEmpty() }
                    ?: row.optString("derivedTitle").takeIf { it.isNotEmpty() }
                    ?: row.optString("name").takeIf { it.isNotEmpty() }
                    ?: fallbackTitleFor(keyAtStart)
                if (currentKey == keyAtStart) {
                    _state.update { it.copy(sessionTitle = title) }
                }
                return
            }
            if (currentKey == keyAtStart) {
                _state.update { it.copy(sessionTitle = fallbackTitleFor(keyAtStart)) }
            }
        } catch (_: Exception) {
            // Title refresh is best-effort; keep the previous title.
        }
    }

    private fun fallbackTitleFor(key: String): String = when {
        key == DEFAULT_SESSION_KEY -> "Main chat"
        key.contains(":zoo-") -> "New chat"
        key.contains(":dashboard:") -> "Dashboard"
        key.contains(":node-") -> "Node session"
        else -> key.substringAfterLast(":").ifEmpty { key }
    }

    private fun handleEvent(frame: JSONObject) {
        val event = frame.optString("event")
        val payload = frame.optJSONObject("payload") ?: return
        val sessionKey = payload.optString("sessionKey")
        if (sessionKey.isNotEmpty() && sessionKey != currentKey) return

        when (event) {
            "chat" -> handleChatEvent(payload)
            "session.message" -> {
                // A committed transcript row landed (possibly from
                // another client). Reload the projection unless a
                // stream/send is mid-flight, which settle via chat
                // events and would fight a history replacement.
                val cur = _state.value
                if (!cur.isRunning && !cur.isSending) {
                    scope.launch { loadHistory() }
                }
            }
            // agent/session.tool/session.operation events are for the
            // History page later; the chat text projection is `chat` only.
            else -> Unit
        }
    }

    private fun handleChatEvent(payload: JSONObject) {
        val runId = payload.optString("runId")
        when (payload.optString("state")) {
            "delta" -> {
                val snapshotText = payload.optJSONObject("message")
                    ?.let { extractText(it.opt("content")) }
                    ?.takeIf { it.isNotEmpty() }
                val delta = payload.optString("deltaText")
                val replace = payload.optBoolean("replace", false)
                _state.update { cur ->
                    val newText = when {
                        snapshotText != null -> snapshotText
                        replace -> delta
                        cur.streamingRunId == runId -> cur.streamingText + delta
                        else -> delta
                    }
                    cur.copy(
                        streamingText = newText,
                        streamingRunId = runId.takeIf { it.isNotEmpty() },
                        isRunning = true,
                        error = null,
                    )
                }
            }
            "final" -> {
                val messageObj = payload.optJSONObject("message")
                val finalText = messageObj?.let { extractText(it.opt("content")) }
                    ?.takeIf { it.isNotBlank() } ?: _state.value.streamingText
                commitAssistant(runId, finalText, messageObj)
                _state.update {
                    it.copy(
                        streamingText = "",
                        streamingRunId = null,
                        isRunning = false,
                    )
                }
            }
            "aborted" -> {
                val messageObj = payload.optJSONObject("message")
                val partial = messageObj?.let { extractText(it.opt("content")) }
                    ?.takeIf { it.isNotBlank() } ?: _state.value.streamingText
                commitAssistant(runId, partial, messageObj)
                val errorText = payload.optString("errorMessage").takeIf { it.isNotEmpty() }
                _state.update {
                    it.copy(
                        streamingText = "",
                        streamingRunId = null,
                        isRunning = false,
                        error = errorText,
                    )
                }
            }
            "error" -> {
                val messageObj = payload.optJSONObject("message")
                val partial = messageObj?.let { extractText(it.opt("content")) }
                    ?.takeIf { it.isNotBlank() } ?: _state.value.streamingText
                if (partial.isNotBlank()) {
                    commitAssistant(runId, partial, messageObj)
                }
                _state.update { cur ->
                    cur.copy(
                        streamingText = "",
                        streamingRunId = null,
                        isRunning = false,
                        error = payload.optString("errorMessage")
                            .ifEmpty { "The agent run failed." },
                    )
                }
            }
        }
    }

    private fun commitAssistant(runId: String, text: String, messageObj: JSONObject?) {
        if (text.isBlank()) return
        val id = messageObj?.optJSONObject("__openclaw")?.optString("id")
            ?.takeIf { it.isNotEmpty() }
            ?: messageObj?.optString("id")?.takeIf { it.isNotEmpty() }
            ?: "run-$runId"
        _state.update { cur ->
            if (cur.messages.any { it.id == id }) {
                cur
            } else {
                cur.copy(messages = cur.messages + ChatUiMessage(id, false, text))
            }
        }
    }

    private fun parseMessages(array: JSONArray?): List<ChatUiMessage> {
        if (array == null) return emptyList()
        val out = mutableListOf<ChatUiMessage>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            val kind = obj.optJSONObject("__openclaw")?.optString("kind") ?: ""
            if (kind == "compaction" || kind == "reset") continue
            val role = obj.optString("role").lowercase()
            if (role != "user" && role != "assistant") continue
            val text = extractText(obj.opt("content"))
            if (text.isBlank()) continue
            val id = obj.optJSONObject("__openclaw")?.optString("id")
                ?.takeIf { it.isNotEmpty() }
                ?: obj.optString("id").takeIf { it.isNotEmpty() }
                ?: "history-$i"
            out += ChatUiMessage(id, role == "user", text)
        }
        return out
    }

    private fun extractText(content: Any?): String = when (content) {
        is String -> content
        is JSONArray -> buildString {
            for (i in 0 until content.length()) {
                val part = content.optJSONObject(i) ?: continue
                val type = part.optString("type")
                if (type == "text" || type == "output_text") {
                    append(part.optString("text").ifEmpty { part.optString("content") })
                }
            }
        }
        is JSONObject -> content.optString("text").ifEmpty { content.optString("content") }
        else -> ""
    }
}
