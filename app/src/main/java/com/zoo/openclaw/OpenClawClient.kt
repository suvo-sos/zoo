package com.zoo.openclaw

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred

sealed interface OpenClawConnectionState {
    data object Disconnected : OpenClawConnectionState
    data object Connecting : OpenClawConnectionState
    data class AwaitingPairing(val requestId: String?) : OpenClawConnectionState
    data class Connected(val serverVersion: String) : OpenClawConnectionState
    data class Failed(val message: String) : OpenClawConnectionState
}

/**
 * Minimal OpenClaw Gateway WebSocket client (protocol v4),
 * implementing the documented operator handshake
 * (docs.openclaw.ai/gateway/protocol/handshake + /auth):
 *
 * 1. Gateway sends `connect.challenge {nonce, ts}`.
 * 2. Zoo replies with one `connect` req (min/maxProtocol 4,
 *    client id `zoo-android`, mode `operator`, scopes
 *    read+write) carrying the bootstrap shared token — or the
 *    stored device token once paired — plus an Ed25519 device
 *    proof signing the v3 payload bound to that nonce/ts/token.
 * 3. A new device gets `PAIRING_REQUIRED` until the owner
 *    approves it on the Mac (`openclaw devices approve <id>`),
 *    then `hello-ok` carries `auth.deviceToken`, which is
 *    persisted and used for later connects.
 *
 * After hello, [request] runs RPCs (chat.send, sessions.list,
 * chat.history…) and live event frames are re-emitted on
 * [events] for the Chat/History pages to consume.
 */
internal object OpenClawClient {

    // The gateway only accepts registered client ids/modes in
    // connect params (validation error lists them). A third-party
    // operator UI uses id "webchat-ui" with mode "ui"; the role
    // stays "operator" as a separate field.
    private const val CLIENT_ID = "webchat-ui"
    private const val CLIENT_MODE = "ui"
    private const val ROLE = "operator"
    private val SCOPES = listOf("operator.read", "operator.write")

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow<OpenClawConnectionState>(
        OpenClawConnectionState.Disconnected,
    )
    val state: StateFlow<OpenClawConnectionState> = _state.asStateFlow()

    private val _events = MutableSharedFlow<JSONObject>(extraBufferCapacity = 64)
    val events: SharedFlow<JSONObject> = _events.asSharedFlow()

    private var httpClient: OkHttpClient? = null
    private var webSocket: WebSocket? = null
    private var connectId: String? = null
    private var manualClose = false

    private var appContext: Context? = null
    private var identity: DeviceIdentity? = null
    private var currentToken: String = ""
    private var currentUrl: String = ""

    private val pending = ConcurrentHashMap<String, CompletableDeferred<JSONObject>>()

    /** Reconnect automatically only when a device token is already saved (paired before). */
    fun connectIfPaired(context: Context) {
        OpenClawPrefs.load(context)
        if (OpenClawPrefs.deviceToken.value.isNotEmpty()) {
            connect(context)
        }
    }

    fun connect(context: Context) {
        val current = _state.value
        if (current is OpenClawConnectionState.Connecting ||
            current is OpenClawConnectionState.Connected
        ) {
            return
        }
        val appCtx = context.applicationContext
        appContext = appCtx
        OpenClawPrefs.load(appCtx)

        val url = OpenClawPrefs.url.value.trim()
        // A device token minted for a different gateway URL must
        // not be presented to a new gateway; fall back to the
        // shared bootstrap token the owner entered.
        val savedUrl = OpenClawPrefs.connectedUrl.value
        if (savedUrl.isNotEmpty() && savedUrl != url &&
            OpenClawPrefs.deviceToken.value.isNotEmpty()
        ) {
            OpenClawPrefs.clearDeviceToken(appCtx)
        }
        val token = OpenClawPrefs.deviceToken.value.ifEmpty {
            OpenClawPrefs.token.value.trim()
        }
        if (url.isEmpty()) {
            _state.value = OpenClawConnectionState.Failed("Enter the gateway URL first.")
            return
        }
        if (token.isEmpty()) {
            _state.value = OpenClawConnectionState.Failed("Enter the gateway token first.")
            return
        }

        _state.value = OpenClawConnectionState.Connecting
        manualClose = false
        currentToken = token
        currentUrl = url

        scope.launch {
            val deviceIdentity = try {
                DeviceIdentity.loadOrCreate(appCtx)
            } catch (e: Exception) {
                _state.value = OpenClawConnectionState.Failed(
                    e.message ?: "Couldn't create the device identity.",
                )
                return@launch
            }
            identity = deviceIdentity

            val client = OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .pingInterval(20, TimeUnit.SECONDS)
                .build()
            httpClient = client
            val request = try {
                // webchat-ui is a browser-origin client type to the
                // gateway, which then requires an Origin header
                // matching the gateway host (private same-origin
                // hosts pass without an allowlist entry).
                val origin = runCatching {
                    val uri = URI(url)
                    val scheme = if (uri.scheme.equals("wss", true)) "https" else "http"
                    uri.authority?.takeIf { it.isNotEmpty() }?.let { "$scheme://$it" }
                }.getOrNull()
                Request.Builder().url(url)
                    .apply { if (origin != null) header("Origin", origin) }
                    .build()
            } catch (e: Exception) {
                _state.value = OpenClawConnectionState.Failed("Invalid gateway URL: $url")
                return@launch
            }
            webSocket = client.newWebSocket(request, SocketListener())
        }
    }

    /** Disconnect and immediately reconnect with the saved settings. */
    fun reconnect(context: Context) {
        disconnect()
        connect(context)
    }

    fun disconnect() {
        manualClose = true
        failPending(IllegalStateException("Disconnected"))
        connectId = null
        runCatching { webSocket?.close(1000, "disconnect") }
        webSocket = null
        _state.value = OpenClawConnectionState.Disconnected
    }

    /**
     * Run one RPC and return its payload. Successful `res`
     * frames unwrap to `payload`; error frames throw with the
     * gateway's message. Used by the Chat/History pages.
     */
    suspend fun request(
        method: String,
        params: JSONObject = JSONObject(),
        timeoutMs: Long = 30_000,
    ): JSONObject {
        val ws = webSocket
            ?: throw IllegalStateException("Not connected to the gateway.")
        if (_state.value !is OpenClawConnectionState.Connected) {
            throw IllegalStateException("Not connected to the gateway.")
        }
        val id = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<JSONObject>()
        pending[id] = deferred
        val frame = JSONObject()
            .put("type", "req")
            .put("id", id)
            .put("method", method)
            .put("params", params)
        if (!ws.send(frame.toString())) {
            pending.remove(id)
            throw IllegalStateException("Couldn't send the request to the gateway.")
        }
        val frameResult = try {
            withTimeout(timeoutMs) { deferred.await() }
        } catch (e: Exception) {
            pending.remove(id)
            throw e
        }
        if (!frameResult.optBoolean("ok", false)) {
            throw IllegalStateException(errorMessage(frameResult))
        }
        return frameResult.optJSONObject("payload") ?: JSONObject()
    }

    private fun failPending(cause: Throwable) {
        val waiting = pending.values.toList()
        pending.clear()
        waiting.forEach { it.completeExceptionally(cause) }
    }

    // One listener instance per socket: callbacks from a socket
    // that has been replaced (reconnect) must not touch the new
    // connection's state or pending requests. (Plain nested class:
    // OpenClawClient is an object, so `inner` is not allowed.)
    private class SocketListener : WebSocketListener() {
        override fun onMessage(socket: WebSocket, text: String) {
            if (socket !== this@OpenClawClient.webSocket) return
            val frame = runCatching { JSONObject(text) }.getOrNull() ?: return
            when (frame.optString("type")) {
                "event" -> {
                    val payload = frame.optJSONObject("payload") ?: JSONObject()
                    if (frame.optString("event") == "connect.challenge") {
                        handleChallenge(payload)
                    } else {
                        _events.tryEmit(frame)
                    }
                }
                "res" -> {
                    val id = frame.optString("id")
                    pending.remove(id)?.complete(frame)
                    if (id == connectId) {
                        handleHello(frame)
                    }
                }
            }
        }

        override fun onFailure(socket: WebSocket, t: Throwable, response: Response?) {
            if (socket !== this@OpenClawClient.webSocket) return
            if (manualClose) return
            failPending(IllegalStateException(t.message ?: "Connection failed."))
            _state.value = OpenClawConnectionState.Failed(
                "Couldn't reach the gateway: ${t.message ?: "network error"}. " +
                    "Check the URL and that the gateway is running on the Mac.",
            )
        }

        override fun onClosed(socket: WebSocket, code: Int, reason: String) {
            if (socket !== this@OpenClawClient.webSocket) return
            if (manualClose) return
            failPending(IllegalStateException("Connection closed."))
            val current = _state.value
            if (current is OpenClawConnectionState.Connected ||
                current is OpenClawConnectionState.Connecting
            ) {
                _state.value = OpenClawConnectionState.Failed(
                    "Connection closed by the gateway${if (reason.isNotEmpty()) ": $reason" else ""}.",
                )
            }
        }
    }

    private fun handleChallenge(payload: JSONObject) {
        val ws = webSocket ?: return
        val deviceIdentity = identity ?: return
        val nonce = payload.optString("nonce")
        val ts = payload.optLong("ts", -1L)
        if (nonce.isEmpty() || ts < 0L) {
            _state.value = OpenClawConnectionState.Failed("Invalid gateway challenge.")
            return
        }
        // v3 payload (packages/gateway-client device-auth):
        // v3|deviceId|clientId|clientMode|role|scopesCsv|signedAtMs|token|nonce|platform|deviceFamily
        // platform/deviceFamily are trimmed + lowercased; the
        // gateway recomputes them from the client fields we send.
        val payloadToSign = listOf(
            "v3",
            deviceIdentity.deviceId,
            CLIENT_ID,
            CLIENT_MODE,
            ROLE,
            SCOPES.joinToString(","),
            ts.toString(),
            currentToken,
            nonce,
            "android",
            "android",
        ).joinToString("|")

        val signature = try {
            deviceIdentity.sign(payloadToSign)
        } catch (e: Exception) {
            _state.value = OpenClawConnectionState.Failed(
                "Couldn't sign the device proof: ${e.message ?: "signing failed"}.",
            )
            return
        }

        val ctx = appContext
        val version = ctx?.let { appVersion(it) } ?: "1.0"
        val params = JSONObject()
            .put("minProtocol", 4)
            .put("maxProtocol", 4)
            .put(
                "client",
                JSONObject()
                    .put("id", CLIENT_ID)
                    .put("displayName", "Zoo")
                    .put("version", version)
                    .put("platform", "android")
                    // deviceFamily must be non-empty (gateway schema);
                    // the v3 payload signs its normalized form.
                    .put("deviceFamily", "android")
                    .put("mode", CLIENT_MODE),
            )
            .put("role", ROLE)
            .put("scopes", JSONArray(SCOPES))
            .put("caps", JSONArray())
            .put("commands", JSONArray())
            .put("permissions", JSONObject())
            .put("auth", JSONObject().put("token", currentToken))
            .put("locale", Locale.getDefault().toLanguageTag())
            .put("userAgent", "zoo-android/$version")
            .put(
                "device",
                JSONObject()
                    .put("id", deviceIdentity.deviceId)
                    .put("publicKey", deviceIdentity.publicKeyBase64Url)
                    .put("signature", signature)
                    .put("signedAt", ts)
                    .put("nonce", nonce),
            )

        val id = UUID.randomUUID().toString()
        connectId = id
        val frame = JSONObject()
            .put("type", "req")
            .put("id", id)
            .put("method", "connect")
            .put("params", params)
        if (!ws.send(frame.toString())) {
            _state.value = OpenClawConnectionState.Failed("Couldn't send the connect request.")
        }
    }

    private fun handleHello(frame: JSONObject) {
        if (frame.optBoolean("ok", false)) {
            val payload = frame.optJSONObject("payload") ?: JSONObject()
            val ctx = appContext
            val deviceToken = payload.optJSONObject("auth")?.optString("deviceToken")
            if (ctx != null) {
                if (!deviceToken.isNullOrEmpty()) {
                    OpenClawPrefs.setDeviceToken(ctx, deviceToken)
                }
                OpenClawPrefs.setConnectedUrl(ctx, currentUrl)
            }
            val version = payload.optJSONObject("server")?.optString("version") ?: ""
            _state.value = OpenClawConnectionState.Connected(version)
            return
        }
        val message = errorMessage(frame)
        val code = errorCode(frame)
        val requestId = errorRequestId(frame)
        val pairingLike = code.contains("PAIRING", ignoreCase = true) ||
            message.contains("pair", ignoreCase = true)
        _state.value = if (pairingLike) {
            OpenClawConnectionState.AwaitingPairing(requestId)
        } else {
            OpenClawConnectionState.Failed(message)
        }
    }

    private fun errorObject(frame: JSONObject): JSONObject? =
        frame.optJSONObject("error")
            ?: frame.optJSONObject("payload")?.optJSONObject("error")
            ?: frame.optJSONObject("payload")

    private fun errorCode(frame: JSONObject): String =
        errorObject(frame)?.optString("code") ?: ""

    private fun errorMessage(frame: JSONObject): String {
        val err = errorObject(frame) ?: return "Gateway error."
        val message = err.optString("message")
        if (message.isNotEmpty()) return message
        val code = err.optString("code")
        return if (code.isNotEmpty()) "Gateway error: $code" else "Gateway error."
    }

    private fun errorRequestId(frame: JSONObject): String? {
        val details = errorObject(frame)?.optJSONObject("details")
            ?: frame.optJSONObject("payload")?.optJSONObject("details")
            ?: return null
        return details.optString("requestId").takeIf { it.isNotEmpty() }
            ?: details.optString("id").takeIf { it.isNotEmpty() }
    }

    private fun appVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "1.0"
}
