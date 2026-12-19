package com.zoo.openclaw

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

data class TaskRow(
    val key: String,
    val agentId: String?,
    val title: String,
    val statusText: String,
    val isRunning: Boolean,
    val modelName: String?,
    val updatedAt: Long,
)

data class OpenClawTasksState(
    val tasks: List<TaskRow> = emptyList(),
    val loading: Boolean = false,
    val loaded: Boolean = false,
    val error: String? = null,
)

/**
 * Real agent sessions/runs for the island's History page, fed by
 * the gateway: `sessions.subscribe` gives the initial roster in
 * one call (install the event listener first — events can arrive
 * before the snapshot), `sessions.changed`/`session.message`
 * rows then update it live, and [refresh] re-reads `sessions.list`
 * snapshots. Running rows come first, then most recently updated.
 *
 * A row is the gateway session itself: title from the session
 * label, status from `hasActiveRun`/`activeRunIds`/
 * `subagentRunState`, model from the row's model facts. Cron and
 * sentinel (`global`/`unknown`) sessions are filtered out.
 */
internal object OpenClawTasks {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(OpenClawTasksState())
    val state: StateFlow<OpenClawTasksState> = _state.asStateFlow()

    private var started = false
    private var bootstrapping = false

    fun start() {
        synchronized(this) {
            if (started) return
            started = true
        }
        scope.launch {
            OpenClawClient.state.collect { connectionState ->
                if (connectionState is OpenClawConnectionState.Connected) {
                    bootstrap()
                } else {
                    // Rows keep their last known data, but nothing
                    // is running from the user's point of view once
                    // the gateway link is gone.
                    _state.update { cur ->
                        cur.copy(
                            tasks = cur.tasks.map { task ->
                                if (task.isRunning) {
                                    task.copy(isRunning = false, statusText = "Idle")
                                } else {
                                    task
                                }
                            },
                        )
                    }
                }
            }
        }
        scope.launch {
            OpenClawClient.events.collect { frame -> handleEvent(frame) }
        }
    }

    /** Re-read the session snapshot from the gateway. */
    fun refresh() {
        scope.launch { loadSnapshot() }
    }

    private suspend fun bootstrap() {
        synchronized(this) {
            if (bootstrapping) return
            bootstrapping = true
        }
        try {
            try {
                OpenClawClient.request(
                    "sessions.subscribe",
                    JSONObject()
                        .put("limit", 60)
                        .put("ownerFirst", true),
                )
            } catch (_: Exception) {
                // The snapshot read below still works without the
                // subscription; live updates resume next connect.
            }
            loadSnapshot()
        } finally {
            synchronized(this) { bootstrapping = false }
        }
    }

    private suspend fun loadSnapshot() {
        _state.update { it.copy(loading = true) }
        try {
            val result = OpenClawClient.request(
                "sessions.list",
                JSONObject()
                    .put("limit", 60)
                    .put("ownerFirst", true),
            )
            val parsed = parseRows(result.optJSONArray("sessions"))
            _state.update {
                it.copy(tasks = parsed, loading = false, loaded = true, error = null)
            }
        } catch (e: Exception) {
            _state.update {
                it.copy(
                    loading = false,
                    loaded = true,
                    error = "Couldn't load tasks: ${e.message ?: "unknown error"}",
                )
            }
        }
    }

    private fun handleEvent(frame: JSONObject) {
        val event = frame.optString("event")
        val payload = frame.optJSONObject("payload") ?: return
        when (event) {
            "sessions.changed", "session.message" -> {
                val session = payload.optJSONObject("session")
                if (session != null) {
                    if (session.optBoolean("archived", false)) {
                        removeByKey(session.optString("key"))
                    } else {
                        parseRow(session)?.let { upsert(it) }
                    }
                    return
                }
                val reason = payload.optString("reason")
                val key = payload.optString("sessionKey").ifEmpty { payload.optString("key") }
                when (reason) {
                    "delete" -> if (key.isNotEmpty()) removeByKey(key)
                    "reset" -> scope.launch { loadSnapshot() }
                    else -> {
                        // Keyless/broad invalidation: refresh the roster.
                        if (key.isEmpty()) scope.launch { loadSnapshot() }
                    }
                }
            }
            "socket.drain" -> {
                if (payload.optString("reason") == "delete") {
                    removeByKey(payload.optString("sessionKey"))
                }
            }
        }
    }

    private fun upsert(row: TaskRow) {
        _state.update { cur ->
            val rest = cur.tasks.filterNot {
                it.key == row.key && it.agentId == row.agentId
            }
            cur.copy(tasks = sortRows(rest + row))
        }
    }

    private fun removeByKey(key: String) {
        if (key.isEmpty()) return
        _state.update { cur ->
            cur.copy(tasks = cur.tasks.filterNot { it.key == key })
        }
    }

    private fun sortRows(rows: List<TaskRow>): List<TaskRow> =
        rows.sortedWith(
            compareByDescending<TaskRow> { it.isRunning }
                .thenByDescending { it.updatedAt },
        )

    private fun parseRows(array: JSONArray?): List<TaskRow> {
        if (array == null) return emptyList()
        val out = mutableListOf<TaskRow>()
        for (i in 0 until array.length()) {
            val obj = array.optJSONObject(i) ?: continue
            parseRow(obj)?.let { out += it }
        }
        return sortRows(out)
    }

    private fun parseRow(obj: JSONObject): TaskRow? {
        val key = obj.optString("key").takeIf { it.isNotEmpty() } ?: return null
        if (key == "global" || key == "unknown") return null
        if (key.contains(":cron:")) return null
        if (obj.optBoolean("archived", false)) return null

        val agentId = obj.optString("agentId").takeIf { it.isNotEmpty() }
        val title = obj.optString("label").takeIf { it.isNotEmpty() }
            ?: obj.optString("title").takeIf { it.isNotEmpty() }
            ?: obj.optString("displayName").takeIf { it.isNotEmpty() }
            ?: obj.optString("derivedTitle").takeIf { it.isNotEmpty() }
            ?: fallbackTitle(key)

        val activeIds = obj.optJSONArray("activeRunIds")
        val activeCount = activeIds?.length() ?: 0
        val isRunning = obj.optBoolean("hasActiveRun", false) || activeCount > 0
        val subagentState = obj.optString("subagentRunState")
        val statusText = when {
            isRunning -> if (activeCount > 1) "Running · $activeCount" else "Running"
            subagentState == "paused" -> "Paused"
            subagentState == "interrupted" -> "Interrupted"
            subagentState == "active" -> "Running"
            else -> obj.optString("status").takeIf { it.isNotEmpty() }
                ?.replaceFirstChar { it.uppercaseChar() }
                ?: "Idle"
        }

        val modelName = obj.optString("modelDisplayName").takeIf { it.isNotEmpty() }
            ?: obj.optString("model").takeIf { it.isNotEmpty() }
            ?: obj.optString("modelProvider").takeIf { it.isNotEmpty() }

        return TaskRow(
            key = key,
            agentId = agentId,
            title = title,
            statusText = statusText,
            isRunning = isRunning,
            modelName = modelName,
            updatedAt = obj.optLong("updatedAt", 0L),
        )
    }

    private fun fallbackTitle(key: String): String = when {
        key == OpenClawChat.DEFAULT_SESSION_KEY -> "Main chat"
        key.contains(":zoo-") -> "New chat"
        key.contains(":dashboard:") -> "Dashboard"
        key.contains(":node-") -> "Node session"
        else -> key.substringAfterLast(":").ifEmpty { key }
    }
}
