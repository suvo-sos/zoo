package com.zoo.overlay

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.view.accessibility.AccessibilityEvent
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.zoo.island.IslandPrefs
import com.zoo.island.ZooIsland
import com.zoo.openclaw.OpenClawClient
import com.zoo.openclaw.OpenClawPrefs
import com.zoo.ui.theme.ZooTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Hosts the island in an accessibility overlay window, which can sit
 * above the status bar and receive taps there. It does not inspect
 * app windows or respond to accessibility events.
 */
class IslandAccessibilityService : AccessibilityService(),
    LifecycleOwner,
    SavedStateRegistryOwner,
    ViewModelStoreOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    private val handler = Handler(Looper.getMainLooper())
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private lateinit var windowManager: WindowManager
    private var root: ComposeView? = null
    private var params: WindowManager.LayoutParams? = null
    private var compactTapView: View? = null
    private var compactTapParams: WindowManager.LayoutParams? = null
    private var targetWidthDp = COMPACT_W_DP
    private var targetHeightDp = COMPACT_H_DP
    private var mainTouchable = false
    // Incremented on every ACTION_OUTSIDE the expanded window watches.
    private var outsideTapSignal by mutableIntStateOf(0)

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    companion object {
        private const val COMPACT_W_DP = 190f
        private const val COMPACT_H_DP = 32f
        private const val WINDOW_EXTRA_W_DP = 64f
        // Must outlast the close spring's tail: shrinking the window
        // while the pill is still wider than the window clips it.
        private const val CLOSE_SETTLE_MS = 1200L

        @Volatile
        var instance: IslandAccessibilityService? = null
            private set
    }

    override fun onCreate() {
        super.onCreate()
        savedStateRegistryController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        val currentServiceInfo = serviceInfo
        if ((currentServiceInfo.flags and
                AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON) != 0
        ) {
            currentServiceInfo.flags = currentServiceInfo.flags and
                AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON.inv()
            serviceInfo = currentServiceInfo
        }
        instance = this
        IslandPrefs.load(this)
        OpenClawPrefs.load(this)
        OpenClawClient.connectIfPaired(this)
        targetHeightDp = compactHeightDp()

        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        // Geometry changes from the front page apply live: the
        // window docks at the chosen distance and side offset.
        serviceScope.launch {
            IslandPrefs.topOffsetDp.collect { resizeWindow() }
        }
        serviceScope.launch {
            IslandPrefs.xOffsetDp.collect { resizeWindow() }
        }
        if (OverlayController.isEnabled(this)) showIsland()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) = Unit

    override fun onInterrupt() = Unit

    /** Explicit Distance-from-top, or Auto: flush with the screen top. */
    private fun effectiveTopOffsetDp(): Float =
        maxOf(0f, IslandPrefs.topOffsetDp.value ?: IslandPrefs.autoTopOffsetDp())

    fun showIsland() {
        if (root != null) return
        val density = resources.displayMetrics.density
        val topOffsetDp = effectiveTopOffsetDp()

        val p = WindowManager.LayoutParams(
            widthPx(expandedWindowWidthDp(), density),
            heightPx(targetHeightDp + topOffsetDp, density),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            // The wide visual window keeps one stable horizontal frame. A
            // small separate tap window handles the compact state so the
            // main window can pass other touches through while closed.
            gravity = Gravity.TOP or Gravity.LEFT
            x = centeredWindowLeftPx(width)
            y = 0
        }

        val view = ComposeView(this).apply {
            // FLAG_WATCH_OUTSIDE_TOUCH delivers ACTION_OUTSIDE for taps
            // outside the expanded frame while the app underneath gets
            // the real touch. Forward it so the island retracts too.
            // (ComposeView is final, so no dispatchTouchEvent override.)
            setOnTouchListener { _, event ->
                if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
                    outsideTapSignal++
                }
                false
            }
            setViewTreeLifecycleOwner(this@IslandAccessibilityService)
            setViewTreeSavedStateRegistryOwner(this@IslandAccessibilityService)
            setViewTreeViewModelStoreOwner(this@IslandAccessibilityService)
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed,
            )
            setContent {
                ZooTheme {
                    IslandContent()
                }
            }
        }

        root = view
        params = p
        try {
            windowManager.addView(view, p)
            OverlayController.onServiceStarted()
            showCompactTapWindow()
        } catch (e: Exception) {
            root = null
            params = null
        }
    }

    fun hideIsland() {
        handler.removeCallbacksAndMessages(null)
        removeCompactTapWindow()
        root?.let {
            try {
                windowManager.removeView(it)
            } catch (e: Exception) {
                // Already detached.
            }
        }
        root = null
        params = null
        OverlayController.onServiceStopped()
    }

    @Composable
    private fun IslandContent() {
        val metrics = resources.displayMetrics
        // Live pref, not the one-time capture from showIsland():
        // the topOffset param is also the sentinel that disables
        // the composition side offset in the overlay.
        val topOffsetDp by IslandPrefs.topOffsetDp.collectAsStateWithLifecycle()
        ZooIsland(
            modifier = Modifier.fillMaxSize(),
            topOffset = maxOf(
                0f,
                topOffsetDp ?: IslandPrefs.autoTopOffsetDp(),
            ).dp,
            openTapSignal = openTapSignal.intValue,
            screenHeightDp = metrics.heightPixels / metrics.density,
            onTargetSizeChange = ::onTargetSize,
            // Reduce height and hand compact taps to the small window.
            // The main window keeps its expanded width to avoid a late
            // horizontal relayout after the closing spring settles.
            onClosedSettled = {
                handler.removeCallbacks(shrinkRunnable)
                resizeWindow()
                setMainTouchable(false)
                showCompactTapWindow()
            },
            onFocusNeeded = ::setFocusable,
            outsideTapSignal = outsideTapSignal,
        )
    }

    /**
     * The island reports the size it is animating towards. Grow at
     * once so a sheet is never clipped; shrink only after the close
     * animation settles so the pill stays inside the window while
     * it retracts.
     */
    private fun onTargetSize(widthDp: Float, heightDp: Float) {
        val widthChanged = kotlin.math.abs(widthDp - targetWidthDp) > 0.5f
        val heightChanged = kotlin.math.abs(heightDp - targetHeightDp) > 0.5f
        if (!widthChanged && !heightChanged) return

        val grew = widthDp > targetWidthDp + 0.5f || heightDp > targetHeightDp + 0.5f
        targetWidthDp = widthDp
        targetHeightDp = heightDp
        if (heightDp > compactHeightDp() + 1f) {
            setMainTouchable(true)
            removeCompactTapWindow()
        } else if (widthChanged) {
            updateCompactTapWindow()
        }
        // Focus follows whatever the island reports (a text field
        // showing keyboard input, e.g. the future chat input).
        handler.removeCallbacks(shrinkRunnable)
        if (grew) {
            resizeWindow()
        } else {
            handler.postDelayed(shrinkRunnable, CLOSE_SETTLE_MS)
        }
    }

    private var focusable = false

    private val openTapSignal = androidx.compose.runtime.mutableIntStateOf(0)

    private fun setMainTouchable(touchable: Boolean) {
        if (mainTouchable == touchable) return
        mainTouchable = touchable
        val view = root ?: return
        val p = params ?: return
        p.flags = if (touchable) {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            focusable = false
            p.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        try {
            windowManager.updateViewLayout(view, p)
        } catch (e: Exception) {
            // Window gone; nothing to update.
        }
    }

    private fun showCompactTapWindow() {
        if (compactTapView != null || root == null) return
        val density = resources.displayMetrics.density
        val tapParams = WindowManager.LayoutParams(
            widthPx(targetWidthDp, density),
            heightPx(targetHeightDp, density),
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.LEFT
            x = centeredWindowLeftPx(width)
            y = 0
        }
        val tapView = View(this).apply {
            isClickable = true
            setBackgroundColor(android.graphics.Color.TRANSPARENT)
            setOnClickListener {
                removeCompactTapWindow()
                setMainTouchable(true)
                openTapSignal.intValue++
            }
        }
        try {
            windowManager.addView(tapView, tapParams)
            compactTapView = tapView
            compactTapParams = tapParams
        } catch (e: Exception) {
            compactTapView = null
            compactTapParams = null
        }
    }

    private fun updateCompactTapWindow() {
        val view = compactTapView ?: return
        val p = compactTapParams ?: return
        val density = resources.displayMetrics.density
        p.width = widthPx(targetWidthDp, density)
        p.height = heightPx(targetHeightDp, density)
        p.x = centeredWindowLeftPx(p.width)
        try {
            windowManager.updateViewLayout(view, p)
        } catch (e: Exception) {
            // Window gone; nothing to update.
        }
    }

    private fun removeCompactTapWindow() {
        val view = compactTapView ?: return
        try {
            windowManager.removeView(view)
        } catch (e: Exception) {
            // Already detached.
        }
        compactTapView = null
        compactTapParams = null
    }

    private fun setFocusable(on: Boolean) {
        if (focusable == on) return
        focusable = on
        val view = root ?: return
        val p = params ?: return
        p.flags = if (on) {
            p.flags and WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE.inv()
        } else {
            p.flags or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
        }
        if (on) {
            // Let the sheet take the soft keyboard over other apps.
            // ADJUST_NOTHING: the sheet lifts itself with imePadding;
            // resizing the overlay window as well double-compensated
            // and made sheets jump when the keyboard opened.
            p.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
        }
        try {
            windowManager.updateViewLayout(view, p)
        } catch (e: Exception) {
            // Window gone; nothing to update.
        }
    }

    private val shrinkRunnable = Runnable { resizeWindow() }

    private fun resizeWindow() {
        val view = root ?: return
        val p = params ?: return
        val density = resources.displayMetrics.density
        val topOffsetDp = effectiveTopOffsetDp()

        // Keep the main window's horizontal frame at expanded width even
        // while the island is compact. While compact, a small tap window
        // receives island taps and the main window is non-touchable, so
        // taps outside still reach the app below.
        p.width = widthPx(expandedWindowWidthDp(), density)
        p.height = heightPx(targetHeightDp + topOffsetDp, density)
        // Side offset only, clamped so the window (and the pill in
        // it) can never slide partly off-screen. No expanded shift
        // here or in composition: the island stays perfectly
        // centred (owner request — the old −28dp battery shift,
        // applied in both places, double-shifted the pill in
        // overlay and snapped back on close: the left shake).
        p.x = centeredWindowLeftPx(p.width)
        try {
            windowManager.updateViewLayout(view, p)
        } catch (e: Exception) {
            // Window gone; nothing to resize.
        }
    }

    /**
     * The user's side offset in px, clamped so the whole window
     * stays on screen at the current target width: at extreme
     * offsets the pill used to slide partly off the edge and get
     * cut when opening.
     */
    private fun clampedSideOffsetPx(): Int {
        val density = resources.displayMetrics.density
        val screenWDp = resources.displayMetrics.widthPixels / density
        // Clamp against the EXPANDED window width, never the current
        // target: with the compact width the clamp loosens at the
        // post-close window shrink, so on narrower screens the
        // user's offset suddenly applies in full and the whole
        // closed island jumps sideways ~1.2s after closing (owner
        // report: closed pill shakes left-right after every close).
        val windowWDp = expandedWidthDp(screenWDp) + WINDOW_EXTRA_W_DP
        val maxShiftDp = ((screenWDp - windowWDp) / 2f - 4f).coerceAtLeast(0f)
        val shiftDp = IslandPrefs.xOffsetDp.value.coerceIn(-maxShiftDp, maxShiftDp)
        return (shiftDp * density).roundToInt()
    }

    /** Keep the island center fixed while the overlay window changes width. */
    private fun centeredWindowLeftPx(windowWidthPx: Int): Int {
        val screenWidthPx = resources.displayMetrics.widthPixels
        return ((screenWidthPx - windowWidthPx) / 2f + clampedSideOffsetPx())
            .roundToInt()
    }

    /** Mirrors ZooIsland's expanded-width derivation (same prefs). */
    private fun expandedWidthDp(screenWDp: Float): Float {
        val autoDp = minOf(432f, screenWDp - 32f)
        val pref = IslandPrefs.widthDp.value
        return (pref ?: autoDp).coerceIn(
            IslandPrefs.WIDTH_MIN,
            maxOf(IslandPrefs.WIDTH_MIN, autoDp),
        )
    }

    private fun expandedWindowWidthDp(): Float {
        val density = resources.displayMetrics.density
        val screenWDp = resources.displayMetrics.widthPixels / density
        return expandedWidthDp(screenWDp)
    }

    private fun compactHeightDp(): Float =
        COMPACT_H_DP * IslandPrefs.heightScale.value

    // The window is wider than the island target by WINDOW_EXTRA_W_DP
    // (32dp a side): absorbs the island shadow and any residual
    // spring overshoot so nothing clips at the window edge.
    private fun widthPx(dp: Float, density: Float) = ((dp + WINDOW_EXTRA_W_DP) * density).toInt()

    private fun heightPx(dp: Float, density: Float) = ((dp + 8f) * density).toInt()

    override fun onDestroy() {
        hideIsland()
        serviceScope.cancel()
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
        if (instance === this) instance = null
        super.onDestroy()
    }

}
