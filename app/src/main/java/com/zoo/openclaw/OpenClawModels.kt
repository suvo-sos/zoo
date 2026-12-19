package com.zoo.openclaw

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONObject

data class ModelEntry(
    /** Full gateway model ref: `<provider>/<model id>`. */
    val ref: String,
    val id: String,
    val name: String,
    val provider: String,
    val providerName: String,
    val available: Boolean,
    val isDefaultTag: Boolean,
    val isFree: Boolean,
)

data class OpenClawModelsState(
    val loading: Boolean = false,
    val models: List<ModelEntry> = emptyList(),
    val error: String? = null,
)

/**
 * The gateway model catalog for the chat settings picker,
 * loaded with `models.list` scoped to the current session
 * (verified response shape: `models[]` entries carry
 * id/name/provider/providerName/available/tags, and `id` is
 * the model id after the provider prefix, so the session
 * model ref is `<provider>/<id>`). Selecting a model patches
 * the session override via `sessions.patch` in OpenClawChat.
 */
internal object OpenClawModels {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(OpenClawModelsState())
    val state: StateFlow<OpenClawModelsState> = _state.asStateFlow()

    fun refresh(sessionKey: String) {
        scope.launch {
            _state.update { it.copy(loading = true, error = null) }
            try {
                val result = OpenClawClient.request(
                    "models.list",
                    JSONObject().put("sessionKey", sessionKey),
                    timeoutMs = 120_000,
                )
                val array = result.optJSONArray("models")
                val parsed = mutableListOf<ModelEntry>()
                if (array != null) {
                    for (i in 0 until array.length()) {
                        val obj = array.optJSONObject(i) ?: continue
                        val id = obj.optString("id").takeIf { it.isNotEmpty() } ?: continue
                        val provider = obj.optString("provider").takeIf { it.isNotEmpty() }
                            ?: continue
                        val tags = mutableListOf<String>()
                        val tagsArray = obj.optJSONArray("tags")
                        if (tagsArray != null) {
                            for (t in 0 until tagsArray.length()) {
                                tagsArray.optString(t).takeIf { it.isNotEmpty() }?.let { tags += it }
                            }
                        }
                        parsed += ModelEntry(
                            ref = "$provider/$id",
                            id = id,
                            name = obj.optString("name").ifEmpty { id },
                            provider = provider,
                            providerName = obj.optString("providerName").ifEmpty { provider },
                            available = obj.optBoolean("available", true),
                            isDefaultTag = "default" in tags,
                            isFree = id == "free" || id.endsWith(":free"),
                        )
                    }
                }
                parsed.sortWith(
                    compareByDescending<ModelEntry> { it.available }
                        .thenBy { it.providerName.lowercase() }
                        .thenBy { it.name.lowercase() },
                )
                _state.update { it.copy(loading = false, models = parsed, error = null) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        loading = false,
                        error = "Couldn't load models: ${e.message ?: "unknown error"}",
                    )
                }
            }
        }
    }
}
