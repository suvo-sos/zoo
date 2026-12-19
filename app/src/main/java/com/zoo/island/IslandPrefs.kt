package com.zoo.island

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext

/**
 * User-adjustable island geometry from the front page: distance
 * from the top, side offset, expanded width, overall size scale,
 * and corner radius. Null means "automatic" (width
 * min(432, screen−32), scale 1, top dock 5dp from the top edge —
 * the owner's default).
 * Persisted with apply() (see edit() below) so adjusting never
 * blocks the main thread on disk.
 */
internal object IslandPrefs {

    const val WIDTH_MIN = 260f
    const val WIDTH_MAX = 432f
    const val SCALE_MIN = 0.8f
    const val SCALE_MAX = 1.15f
    const val HEIGHT_MIN = 0.7f
    const val HEIGHT_MAX = 1.15f
    // 0, not negative: negative offsets fed Modifier.padding in
    // ZooIsland, which throws on negative padding — the
    // Distance-from-top minus crash. Explicit values are an
    // absolute distance from the screen top; Auto (null) docks
    // 5dp below the top edge (owner default).
    const val TOP_MIN = 0f
    const val TOP_MAX = 80f
    const val AUTO_TOP_MIN_DP = 5f
    const val SIDE_MIN = -80f
    const val SIDE_MAX = 80f
    const val RADIUS_MIN = 22f
    const val RADIUS_MAX = 44f

    private const val PREFS = "zoo_island_geometry"

    private val _topOffsetDp = MutableStateFlow<Float?>(null)
    val topOffsetDp: StateFlow<Float?> = _topOffsetDp.asStateFlow()

    private val _xOffsetDp = MutableStateFlow(0f)
    val xOffsetDp: StateFlow<Float> = _xOffsetDp.asStateFlow()

    private val _widthDp = MutableStateFlow<Float?>(null)
    val widthDp: StateFlow<Float?> = _widthDp.asStateFlow()

    private val _scale = MutableStateFlow(1f)
    val scale: StateFlow<Float> = _scale.asStateFlow()

    private val _heightScale = MutableStateFlow(1f)
    val heightScale: StateFlow<Float> = _heightScale.asStateFlow()

    private val _radiusDp = MutableStateFlow<Float?>(null)
    val radiusDp: StateFlow<Float?> = _radiusDp.asStateFlow()

    /** User-chosen photo for the island expanded page, as a
     *  persisted content:// URI string; null = plain black. */
    private val _backgroundUri = MutableStateFlow<String?>(null)
    val backgroundUri: StateFlow<String?> = _backgroundUri.asStateFlow()

    private var loaded = false

    /** Auto top dock (Distance-from-top = Auto): 5dp from the top. */
    fun autoTopOffsetDp(): Float = AUTO_TOP_MIN_DP

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        _topOffsetDp.value = if (prefs.contains("topOffsetDp")) {
            prefs.getFloat("topOffsetDp", 0f)
        } else {
            null
        }
        _xOffsetDp.value = prefs.getFloat("xOffsetDp", 0f)
        _widthDp.value = if (prefs.contains("widthDp")) {
            prefs.getFloat("widthDp", 0f)
        } else {
            null
        }
        _scale.value = prefs.getFloat("scale", 1f)
        _heightScale.value = prefs.getFloat("heightScale", 1f)
        _radiusDp.value = if (prefs.contains("radiusDp")) {
            prefs.getFloat("radiusDp", 32f)
        } else {
            null
        }
        _backgroundUri.value = prefs.getString("backgroundUri", null)
    }

    private fun edit(context: Context, block: (android.content.SharedPreferences.Editor) -> Unit) {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // apply(), not commit(): geometry setters run on the main
        // thread on every adjuster tap (and, with the old sliders,
        // every drag tick). commit() blocks on disk I/O there,
        // which froze the UI while the island recomposed around it
        // (owner: "when I am adjusting the island it is crashing").
        // The StateFlows above already hold the new values in
        // memory; apply() persists them moments later.
        prefs.edit().apply { block(this) }.apply()
    }

    fun setTopOffset(context: Context, value: Float?) {
        _topOffsetDp.value = value
        edit(context) { editor ->
            if (value == null) editor.remove("topOffsetDp") else editor.putFloat("topOffsetDp", value)
        }
    }

    fun setXOffset(context: Context, value: Float) {
        _xOffsetDp.value = value
        edit(context) { it.putFloat("xOffsetDp", value) }
    }

    fun setWidth(context: Context, value: Float?) {
        _widthDp.value = value
        edit(context) { editor ->
            if (value == null) editor.remove("widthDp") else editor.putFloat("widthDp", value)
        }
    }

    fun setScale(context: Context, value: Float) {
        _scale.value = value
        edit(context) { it.putFloat("scale", value) }
    }

    fun setHeightScale(context: Context, value: Float) {
        _heightScale.value = value
        edit(context) { it.putFloat("heightScale", value) }
    }

    fun setRadius(context: Context, value: Float?) {
        _radiusDp.value = value
        edit(context) { editor ->
            if (value == null) editor.remove("radiusDp") else editor.putFloat("radiusDp", value)
        }
    }

    fun setBackgroundUri(context: Context, uriString: String?) {
        _backgroundUri.value = uriString
        edit(context) { editor ->
            if (uriString == null) editor.remove("backgroundUri")
            else editor.putString("backgroundUri", uriString)
        }
    }

    fun reset(context: Context) {
        _topOffsetDp.value = null
        _xOffsetDp.value = 0f
        _widthDp.value = null
        _scale.value = 1f
        _heightScale.value = 1f
        _radiusDp.value = null
        _backgroundUri.value = null
        edit(context) { it.clear() }
    }
}

/**
 * Decodes the chosen background photo downsampled to fit
 * [maxDimPx] on its longest side (the island surface is only a
 * few hundred dp across; full-resolution photos would waste
 * memory). Null when the URI is unreadable/gone — callers simply
 * draw no background then.
 */
internal suspend fun loadIslandBackgroundBitmap(
    context: Context,
    uriString: String,
    maxDimPx: Int,
): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val uri = Uri.parse(uriString)
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, bounds)
        }
        var sample = 1
        var w = bounds.outWidth
        var h = bounds.outHeight
        while (maxOf(w, h) > maxDimPx && sample < 64) {
            sample *= 2
            w /= 2
            h /= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        context.contentResolver.openInputStream(uri)?.use { input ->
            BitmapFactory.decodeStream(input, null, opts)?.asImageBitmap()
        }
    }.getOrNull()
}
