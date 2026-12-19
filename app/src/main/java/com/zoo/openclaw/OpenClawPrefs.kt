package com.zoo.openclaw

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Where Zoo connects to OpenClaw: the gateway URL the owner
 * entered on the Home page, the shared gateway (bootstrap) token
 * they pasted there, and the per-device token the gateway minted
 * for Zoo's device identity after pairing approval.
 *
 * Stored in app-private SharedPreferences (sandboxed to Zoo).
 * The shared token is only a bootstrap credential — after the
 * owner approves Zoo on the Mac (`openclaw devices approve …`)
 * the gateway's issued device token is what later connects use.
 */
internal object OpenClawPrefs {

    // Owner's Mac on the home LAN today (gateway.bind=lan, port
    // 18789). Editable in the app when the Mac's IP changes.
    const val DEFAULT_URL = "ws://10.117.28.162:18789"

    const val DEFAULT_NAME = "Home Gateway"

    private const val PREFS = "zoo_openclaw"

    private val _url = MutableStateFlow(DEFAULT_URL)
    val url: StateFlow<String> = _url.asStateFlow()

    private val _token = MutableStateFlow("")
    val token: StateFlow<String> = _token.asStateFlow()

    private val _deviceToken = MutableStateFlow("")
    val deviceToken: StateFlow<String> = _deviceToken.asStateFlow()

    private val _connectedUrl = MutableStateFlow("")
    val connectedUrl: StateFlow<String> = _connectedUrl.asStateFlow()

    private val _gatewayName = MutableStateFlow(DEFAULT_NAME)
    val gatewayName: StateFlow<String> = _gatewayName.asStateFlow()

    private var loaded = false

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _url.value = prefs.getString("url", DEFAULT_URL)?.takeIf { it.isNotEmpty() } ?: DEFAULT_URL
        _token.value = prefs.getString("token", "") ?: ""
        _deviceToken.value = prefs.getString("deviceToken", "") ?: ""
        _connectedUrl.value = prefs.getString("connectedUrl", "") ?: ""
        _gatewayName.value = prefs.getString("gatewayName", DEFAULT_NAME)
            ?.takeIf { it.isNotEmpty() } ?: DEFAULT_NAME
    }

    private fun edit(context: Context, block: (android.content.SharedPreferences.Editor) -> Unit) {
        // apply(), not commit(): setters run on the main thread on
        // every keystroke in the connection fields.
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().apply { block(this) }.apply()
    }

    fun setUrl(context: Context, value: String) {
        _url.value = value
        edit(context) { it.putString("url", value) }
    }

    fun setToken(context: Context, value: String) {
        _token.value = value
        edit(context) { it.putString("token", value) }
    }

    fun setDeviceToken(context: Context, value: String) {
        _deviceToken.value = value
        edit(context) { it.putString("deviceToken", value) }
    }

    fun clearDeviceToken(context: Context) {
        _deviceToken.value = ""
        edit(context) { it.remove("deviceToken") }
    }

    fun setConnectedUrl(context: Context, value: String) {
        _connectedUrl.value = value
        edit(context) { it.putString("connectedUrl", value) }
    }

    fun setGatewayName(context: Context, value: String) {
        _gatewayName.value = value
        edit(context) { it.putString("gatewayName", value) }
    }

    /** Forget this gateway: clear URL/token/device token and reset to defaults. */
    fun forget(context: Context) {
        _url.value = DEFAULT_URL
        _token.value = ""
        _deviceToken.value = ""
        _connectedUrl.value = ""
        _gatewayName.value = DEFAULT_NAME
        edit(context) { editor ->
            editor.putString("url", DEFAULT_URL)
            editor.putString("token", "")
            editor.putString("gatewayName", DEFAULT_NAME)
            editor.remove("deviceToken")
            editor.remove("connectedUrl")
        }
    }
}
