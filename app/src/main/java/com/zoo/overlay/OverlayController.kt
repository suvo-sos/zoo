package com.zoo.overlay

import android.content.Context
import android.content.ComponentName
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Small gatekeeper for the everywhere-island: remembers whether the
 * user turned it on, exposes whether the service is alive (so the
 * in-app island can hide itself), and owns the start/stop calls.
 */
object OverlayController {

    private const val PREFS = "zoo_overlay"
    private const val KEY_ENABLED = "enabled"

    private val _running = MutableStateFlow(false)
    val running: StateFlow<Boolean> = _running

    fun isAccessibilityEnabled(context: Context): Boolean {
        val manager = context.getSystemService(Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        val expected = ComponentName(context, IslandAccessibilityService::class.java)
        return manager.getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
            .any { it.resolveInfo.serviceInfo.let { service ->
                ComponentName(service.packageName, service.name) == expected
            } }
    }

    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    private fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_ENABLED, enabled)
            .apply()
    }

    fun start(context: Context) {
        setEnabled(context, true)
        IslandAccessibilityService.instance?.showIsland()
    }

    fun requestStart(context: Context) {
        setEnabled(context, true)
    }

    fun stop(context: Context) {
        setEnabled(context, false)
        IslandAccessibilityService.instance?.hideIsland()
    }

    /** Called by the service, not by UI. */
    fun onServiceStarted() {
        _running.value = true
    }

    /** Called by the service, not by UI. */
    fun onServiceStopped() {
        _running.value = false
    }
}
