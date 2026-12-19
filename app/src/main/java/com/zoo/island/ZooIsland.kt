package com.zoo.island

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zoo.PairingApprovalCard
import com.zoo.R
import com.zoo.openclaw.ChatUiMessage
import com.zoo.openclaw.HandsFreeChat
import com.zoo.openclaw.HandsFreePhase
import com.zoo.openclaw.ModelEntry
import com.zoo.openclaw.OpenClawChat
import com.zoo.openclaw.OpenClawModels
import com.zoo.openclaw.OpenClawClient
import com.zoo.openclaw.OpenClawConnectionState
import com.zoo.openclaw.OpenClawPrefs
import com.zoo.openclaw.OpenClawTasks
import com.zoo.openclaw.TaskRow
import kotlinx.coroutines.delay
import java.net.URI
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sin

/** Which chat-header popup sheet is showing, if any. */
private enum class ChatSheet { None, Menu, Models, Reasoning }

/** Which gateway-page sheet is showing, if any. */
private enum class GateSheet { None, Edit, Rename }

/**
 * The Zoo island: a Dynamic-Island-style pill for controlling
 * OpenClaw, carried over from Zoo Claw's island shell. All crypto
 * faces (wallet/chart/trades/news/…) were removed.
 *
 * Expanded, the island is a 3-page horizontal pager —
 * one page spring, swipe left/right or tap the vertical
 * page dots on the right edge to move between pages. Pages are
 * laid out Gateway | Chat | History with Chat in the center:
 *   0 Chat · 1 History · 2 Gateway
 * Retraction from any page resets to Chat while invisible.
 * Tap-to-expand / tap-outside-to-close, user geometry
 * (`IslandPrefs`), and the overlay host contract
 * (`onTargetSizeChange`, `onClosedSettled`, `onFocusNeeded`,
 * outside/open tap signals) are Zoo's machinery, unchanged.
 *
 * All pages are live via the gateway client (protocol v4 +
 * pairing, connected from the Home page's connection card):
 * Chat streams replies (OpenClawChat); History lists agent
 * sessions (OpenClawTasks); Gateway shows connection/gateway
 * settings with colorful cards. Tasks data still feeds the
 * closed pill's Working state (OpenClawTasks).
 */
@Composable
fun ZooIsland(
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false,
    topOffset: Dp? = null,
    screenHeightDp: Float? = null,
    onTargetSizeChange: (widthDp: Float, heightDp: Float) -> Unit = { _, _ -> },
    // Fired once when the springs finish settling closed, so the
    // overlay host can shrink its window at that exact frame
    // instead of on a timer (a late discrete relayout read as a
    // shake after every close).
    onClosedSettled: () -> Unit = {},
    // Fired while the Chat page's text field is showing (the
    // overlay window becomes focusable then, for the keyboard).
    onFocusNeeded: (Boolean) -> Unit = {},
    // Outside taps reported by the host window. In-app the
    // full-screen outside-tap layer below handles these itself;
    // in the overlay the window is tight around the island, so
    // outside taps never reach that layer and the service
    // forwards them through here instead (ACTION_OUTSIDE via
    // FLAG_WATCH_OUTSIDE_TOUCH).
    outsideTapSignal: Int = 0,
    // Closed accessibility overlays use a small touch window over
    // the pill while the wide visual window is pass-through.
    openTapSignal: Int = 0,
) {
    var expanded by rememberSaveable { mutableStateOf(initiallyExpanded) }
    // Expanded pages: 0 Chat, 1 History, 2 Gateway (one spring target).
    var page by rememberSaveable { mutableIntStateOf(0) }
    // Live horizontal drag fraction (-1..1 of a page width) while
    // the user swipes left/right: added to the page spring target
    // so the pages follow the finger, then reset to 0 on release
    // (the spring settles onto the new page's base coordinate).
    var swipeDragFraction by remember { mutableFloatStateOf(0f) }
    // Last swipe-triggered page change time: two swipe detectors
    // listen on the island (Initial-pass tracker + standard
    // horizontal drag detector below) so a swipe anywhere on the
    // island body changes the page; this guard stops the second
    // detector from switching again on the same swipe.
    var lastPageSwipeAtMs by remember { mutableLongStateOf(0L) }
    // Chat draft lives at island level so it survives page flips
    // and the Chat face/leaving composition during transitions.
    var chatDraft by rememberSaveable { mutableStateOf("") }
    // Chat header's 3-dots bottom popup (settings/actions list).
    var chatSheet by rememberSaveable { mutableStateOf(ChatSheet.None) }
    // Gateway page sheets (edit/add/rename gateway).
    var gateSheet by rememberSaveable { mutableStateOf(GateSheet.None) }
    var editUrl by rememberSaveable { mutableStateOf("") }
    var editToken by rememberSaveable { mutableStateOf("") }
    var renameText by rememberSaveable { mutableStateOf("") }

    val islandContext = LocalContext.current
    val haptics = LocalHapticFeedback.current
    // Shared by both island swipe detectors (see lastPageSwipeAtMs).
    val switchPageBySwipe: (Float) -> Unit = { dx ->
        val now = System.currentTimeMillis()
        if (now - lastPageSwipeAtMs > 350L) {
            // Spatial mapping for Gateway | Chat | History: left
            // swipe reveals the right neighbour, right swipe the
            // left neighbour.
            val target = when {
                dx < -56f && page == 0 -> 1
                dx > 56f && page == 1 -> 0
                dx > 56f && page == 0 -> 2
                dx < -56f && page == 2 -> 0
                else -> null
            }
            if (target != null) {
                lastPageSwipeAtMs = now
                haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                page = target
            }
        }
    }

    // Live OpenClaw connection for the island pages. Loading here
    // too covers the overlay host, whose process may compose the
    // island before MainActivity ever ran.
    LaunchedEffect(Unit) {
        OpenClawPrefs.load(islandContext)
        OpenClawClient.connectIfPaired(islandContext)
        OpenClawChat.start(islandContext)
        OpenClawTasks.start()
    }
    val connectionState by OpenClawClient.state.collectAsStateWithLifecycle()
    val chatState by OpenClawChat.state.collectAsStateWithLifecycle()
    val handsFreeState by HandsFreeChat.state.collectAsStateWithLifecycle()
    val tasksState by OpenClawTasks.state.collectAsStateWithLifecycle()
    val gatewayName by OpenClawPrefs.gatewayName.collectAsStateWithLifecycle()
    val gatewayUrl by OpenClawPrefs.url.collectAsStateWithLifecycle()
    val gatewayToken by OpenClawPrefs.token.collectAsStateWithLifecycle()
    val pairingRequestId = (connectionState as? OpenClawConnectionState.AwaitingPairing)?.requestId
    val connectionSummary = when (connectionState) {
        is OpenClawConnectionState.Connected -> "Connected"
        is OpenClawConnectionState.Connecting -> "Connecting…"
        is OpenClawConnectionState.AwaitingPairing -> "Pairing…"
        is OpenClawConnectionState.Failed -> "Error"
        is OpenClawConnectionState.Disconnected -> "Disconnected"
    }
    val gatewayStatusSummary = when (connectionState) {
        is OpenClawConnectionState.Connected ->
            if (chatState.loaded) "Ready" else "Connecting…"
        is OpenClawConnectionState.Connecting -> "Connecting…"
        is OpenClawConnectionState.AwaitingPairing -> "Pairing required"
        is OpenClawConnectionState.Failed -> "Needs attention"
        is OpenClawConnectionState.Disconnected -> "Not connected"
    }

    // Closed-pill activity states: while any run is active the
    // pill shows Working + the task; when the last run settles
    // (still connected, no chat error) it flashes Done briefly
    // so the user knows the agent finished without opening it.
    val anyRunning = chatState.isRunning || tasksState.tasks.any { it.isRunning }
    // What the pill shows while working: the agent's latest
    // streamed line when our chat is producing text, otherwise
    // the running task's title.
    val workingTitle = when {
        chatState.isRunning -> chatState.streamingText.lines()
            .lastOrNull { it.isNotBlank() }?.trim()?.take(48)
            ?: chatState.sessionTitle
            ?: "Chat"
        anyRunning -> tasksState.tasks.firstOrNull { it.isRunning }?.title ?: "Agent"
        else -> null
    }
    var activeTitle by remember { mutableStateOf<String?>(null) }
    var wasRunning by remember { mutableStateOf(false) }
    // Green-dot "response done" state: sticks on the closed pill
    // until the island is opened or the next run starts.
    var doneFlash by remember { mutableStateOf(false) }
    // Keyed on anyRunning only: keying on connectionState restarted
    // this effect mid-flash and left doneFlash stuck on.
    val latestConnectionState by rememberUpdatedState(connectionState)
    val latestChatError by rememberUpdatedState(chatState.error)
    LaunchedEffect(anyRunning) {
        if (anyRunning) {
            activeTitle = if (chatState.isRunning) {
                chatState.sessionTitle ?: "Chat"
            } else {
                tasksState.tasks.firstOrNull { it.isRunning }?.title ?: "Agent"
            }
            wasRunning = true
            doneFlash = false
        } else if (wasRunning) {
            wasRunning = false
            if (latestConnectionState is OpenClawConnectionState.Connected &&
                latestChatError == null
            ) {
                // Stays as a green dot on the closed pill until the
                // island is opened (cleared in the expanded effect).
                doneFlash = true
            }
        }
    }

    // Hands-free chat listens only while the island is open:
    // tapping the island open resumes it, closing pauses it.
    LaunchedEffect(expanded) {
        HandsFreeChat.setChatVisible(expanded)
        if (expanded) doneFlash = false
    }

    // Short hands-free label for the settings popup row.
    val handsFreeClosedText = when (handsFreeState.phase) {
        HandsFreePhase.LISTENING -> "Listening…"
        HandsFreePhase.WAITING_REPLY -> "Thinking…"
        HandsFreePhase.SPEAKING -> "Speaking…"
        HandsFreePhase.PAUSED -> "Voice paused"
        HandsFreePhase.OFF -> null
    }

    // Opening the History page always re-reads the live roster.
    LaunchedEffect(page) {
        if (page == 1) OpenClawTasks.refresh()
    }

    // System animations-off (animator duration scale 0) snaps the
    // island springs straight to their targets.
    val reducedMotion = remember {
        runCatching {
            android.provider.Settings.Global.getFloat(
                islandContext.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }

    // User geometry from the front page (see IslandPrefs).
    val prefsTopOffset by IslandPrefs.topOffsetDp.collectAsStateWithLifecycle()
    val prefsXOffset by IslandPrefs.xOffsetDp.collectAsStateWithLifecycle()
    val prefsWidth by IslandPrefs.widthDp.collectAsStateWithLifecycle()
    val prefsScale by IslandPrefs.scale.collectAsStateWithLifecycle()
    val prefsHeightScale by IslandPrefs.heightScale.collectAsStateWithLifecycle()
    val prefsRadius by IslandPrefs.radiusDp.collectAsStateWithLifecycle()
    // User-chosen photo behind the Chat page, picked on the
    // Island tab. Downsampled once per URI change.
    val backgroundUri by IslandPrefs.backgroundUri.collectAsStateWithLifecycle()
    var backgroundBitmap by remember(backgroundUri) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(backgroundUri) {
        backgroundBitmap = backgroundUri?.let { uri ->
            loadIslandBackgroundBitmap(islandContext, uri, maxDimPx = 720)
        }
    }
    val geometryScale = prefsScale.coerceIn(IslandPrefs.SCALE_MIN, IslandPrefs.SCALE_MAX)
    val heightScale = prefsHeightScale.coerceIn(IslandPrefs.HEIGHT_MIN, IslandPrefs.HEIGHT_MAX)

    // Display width, not LocalConfiguration: in the overlay the
    // configuration follows the (tight) window, which grows when
    // the island opens — deriving the island width from it made
    // the island resize/move whenever its size changed. Display
    // metrics are constant, so the geometry never jumps.
    val screenWidthDp = (islandContext.resources.displayMetrics.widthPixels /
        islandContext.resources.displayMetrics.density).toInt()
    val hostScreenHeightDp = screenHeightDp ?: LocalConfiguration.current.screenHeightDp.toFloat()
    val autoWidthDp = min(432f, screenWidthDp - 32f)
    val expandedWidthDp = (prefsWidth ?: autoWidthDp)
        .coerceIn(
            IslandPrefs.WIDTH_MIN,
            maxOf(IslandPrefs.WIDTH_MIN, autoWidthDp),
        )
    // Closed pill width follows the Width setting proportionally
    // (190dp at auto width), still scaled by Overall size, so
    // Width + Height tune the closed island too.
    val compactWidthDp = (expandedWidthDp * (158f / autoWidthDp.coerceAtLeast(1f)) *
        geometryScale).coerceAtLeast(146f)
    val compactHeightDp = 32f * heightScale
    val chatHeightDp = maxOf(
        320f,
        minOf(460f, hostScreenHeightDp * 0.55f, hostScreenHeightDp - 160f),
    ) * heightScale
    val historyHeightDp = chatHeightDp
    // Gateway cards (Connection + Gateway) fit the Chat height
    // now that the Add Gateway card is removed.
    val gatewayHeightDp = chatHeightDp
    // Voice mode shrinks the Chat face: no text input, just the
    // AI response on the left and the voice dots on the right.
    val voiceChatHeightDp = minOf(chatHeightDp, 230f * heightScale)

    val motion = rememberIslandMotion(
        target = if (expanded) 1f else 0f,
        // Horizontal pager coordinate: Gateway -1, Chat 0, History +1,
        // plus the live finger-drag fraction so pages follow the
        // finger while swiping (clamped to the end pages).
        pageTarget = if (expanded) {
            val base = when (page) {
                1 -> 1f
                2 -> -1f
                else -> 0f
            }
            (base + swipeDragFraction).coerceIn(-1f, 1f)
        } else {
            0f
        },
        expandedWidthDp = expandedWidthDp,
        compactWidthDp = compactWidthDp,
        compactHeightDp = compactHeightDp,
        expandedHeightDp = if (handsFreeState.enabled) voiceChatHeightDp else chatHeightDp,
        historyHeightDp = historyHeightDp,
        gatewayHeightDp = gatewayHeightDp,
        compactRadiusDp = (prefsRadius ?: 32f) * 16f / 32f,
        expandedRadiusDp = prefsRadius ?: 32f,
        reducedMotion = reducedMotion,
        onSettledClosed = onClosedSettled,
    )

    val targetWidthDp = if (expanded) expandedWidthDp else compactWidthDp
    val targetHeightDp = when {
        !expanded -> compactHeightDp
        page == 1 -> historyHeightDp
        page == 2 -> gatewayHeightDp
        else -> if (handsFreeState.enabled) voiceChatHeightDp else chatHeightDp
    }
    LaunchedEffect(expanded, page, chatSheet, gateSheet, targetWidthDp, targetHeightDp) {
        if (chatSheet != ChatSheet.None || gateSheet != GateSheet.None) {
            // The settings popup is a full-width sheet at the
            // bottom, so the host window has to cover the screen
            // while it is open (Zoo behaviour). The overlay adds
            // the dock offset on top, so take it off here.
            onTargetSizeChange(
                screenWidthDp.toFloat(),
                hostScreenHeightDp - maxOf(0f, topOffset?.value ?: 0f),
            )
        } else {
            onTargetSizeChange(targetWidthDp, targetHeightDp)
        }
    }

    // The overlay window must be focusable while a text field is
    // on screen (chat composer, model search, gateway edit
    // sheets); snapped back off elsewhere.
    LaunchedEffect(expanded, page, chatSheet, gateSheet) {
        onFocusNeeded(
            (expanded && page == 0) ||
                chatSheet == ChatSheet.Models ||
                gateSheet != GateSheet.None,
        )
    }

    // Retraction from any page resets to Chat while invisible,
    // so the next open starts on the Chat page (Zoo behaviour).
    LaunchedEffect(expanded) {
        if (!expanded) {
            swipeDragFraction = 0f
            delay(520)
            if (page != 0) page = 0
        }
    }

    // Overlay outside taps (see outsideTapSignal): same rule as
    // the in-app outside-tap layer — only while expanded.
    LaunchedEffect(outsideTapSignal) {
        if (outsideTapSignal > 0 && expanded) {
            expanded = false
        }
    }

    LaunchedEffect(openTapSignal) {
        if (openTapSignal > 0 && !expanded) expanded = true
    }

    // System Back retracts the island. Guarded: the overlay
    // window has no Activity back dispatcher in its view tree,
    // and composing BackHandler there crashes the service on
    // start. In the overlay, system Back belongs to the
    // foreground app anyway (outside taps retract the island).
    if (LocalOnBackPressedDispatcherOwner.current != null) {
        BackHandler(
            enabled = expanded || chatSheet != ChatSheet.None || gateSheet != GateSheet.None,
        ) {
            when {
                gateSheet != GateSheet.None -> gateSheet = GateSheet.None
                chatSheet == ChatSheet.Models -> chatSheet = ChatSheet.Menu
                chatSheet == ChatSheet.Reasoning -> chatSheet = ChatSheet.Menu
                chatSheet == ChatSheet.Menu -> chatSheet = ChatSheet.None
                else -> expanded = false
            }
        }
    }

    // Auto docks 5dp below the top edge (IslandPrefs default);
    // an explicit saved offset wins; the overlay host passes its
    // own topOffset (see IslandAccessibilityService).
    val topPadding = when {
        prefsTopOffset != null -> maxOf(0f, prefsTopOffset!!).dp
        topOffset != null -> maxOf(0f, topOffset.value).dp
        else -> IslandPrefs.AUTO_TOP_MIN_DP.dp
    }

    Box(modifier.fillMaxSize()) {
        // Tap anywhere outside to retract, like the page behind
        // the island. Only present while expanded, so the
        // collapsed island never steals touches from the app.
        // Retracts only on taps nothing else consumed (checked in
        // the Final pass, after the page below had its Main pass):
        // interacting with the app page must not close the island.
        if (expanded && chatSheet == ChatSheet.None && gateSheet == GateSheet.None) {
            Box(
                Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val down = awaitPointerEvent(PointerEventPass.Initial)
                                    .changes.firstOrNull() ?: continue
                                if (!down.changedToDown() || down.isConsumed) continue
                                var upConsumed = false
                                var upSeen = false
                                while (!upSeen) {
                                    val event = awaitPointerEvent(PointerEventPass.Final)
                                    val change = event.changes.firstOrNull() ?: continue
                                    if (change.changedToUp()) {
                                        upConsumed = change.isConsumed
                                        upSeen = true
                                    }
                                }
                                if (!upConsumed) expanded = false
                            }
                        }
                    },
            )
        }

        // The island stays perfectly steady while opening/closing
        // — no press squish. This source only consumes taps.
        val islandPressSource = remember { MutableInteractionSource() }

        // Horizontal placement: the side offset (in-app only; the
        // overlay service shifts its window instead), clamped so
        // the expanded island can never slide partly off-screen
        // and get cut while opening.
        val maxSideShiftDp =
            ((screenWidthDp - expandedWidthDp) / 2f - 4f).coerceAtLeast(0f)
        val effectiveSideOffsetDp =
            prefsXOffset.coerceIn(-maxSideShiftDp, maxSideShiftDp)
        val totalShiftDp = (if (topOffset == null) effectiveSideOffsetDp else 0f)
            .coerceIn(-maxSideShiftDp, maxSideShiftDp)

        Box(
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = topPadding)
                .offset(x = totalShiftDp.dp),
        ) {
            val shape = RoundedCornerShape(motion.radius.dp)
            Box(
                Modifier
                    .width(motion.width.dp)
                    .height(motion.height.dp)
                    .shadow(6.dp, shape)
                    .clip(shape)
                    .background(Color.Black)
                    // Horizontal page swipe only (owner: instead of
                    // swipe up/down, swipe left/right; pages are laid
                    // out Gateway | Chat | History with Chat centered,
                    // so swiping left from Chat slides History in from
                    // the right, swiping right slides Gateway in from
                    // the left). Tracked in the Initial pass (parent
                    // first): once a drag is clearly horizontal-
                    // dominant it is consumed here so the faces' lists
                    // never fight it; taps and vertical scrolls are
                    // untouched (nothing is consumed until the
                    // dominance check passes).
                    .then(
                        if (expanded) {
                            Modifier.pointerInput(page) {
                                awaitPointerEventScope {
                                    while (true) {
                                        var downEvent = awaitPointerEvent(PointerEventPass.Initial)
                                        var change = downEvent.changes.firstOrNull {
                                            it.changedToDown() && !it.isConsumed
                                        } ?: continue
                                        val startX = change.position.x
                                        val startY = change.position.y
                                        var decided = false
                                        var dx = 0f
                                        while (true) {
                                            val event = awaitPointerEvent(PointerEventPass.Initial)
                                            change = event.changes.firstOrNull() ?: break
                                            dx = change.position.x - startX
                                            val dy = change.position.y - startY
                                            if (!decided &&
                                                abs(dx) > 24f &&
                                                abs(dx) > abs(dy) * 0.9f
                                            ) {
                                                decided = true
                                            }
                                            if (decided) {
                                                change.consume()
                                                // Pages follow the finger:
                                                // swipe left (dx<0) moves
                                                // the coordinate toward the
                                                // right neighbour (+1).
                                                swipeDragFraction =
                                                    (-dx / size.width.toFloat())
                                                        .coerceIn(-1f, 1f)
                                            }
                                            // Ignore-consumed variant: this
                                            // tracker already consumed the
                                            // change above, and changedToUp()
                                            // returns false for consumed
                                            // changes — using it here meant
                                            // the release was never seen and
                                            // the page snapped back instead
                                            // of switching (the bug where
                                            // swiping over the chat list
                                            // moved the page but never
                                            // changed it).
                                            if (change.changedToUpIgnoreConsumed()) {
                                                if (decided) {
                                                    switchPageBySwipe(dx)
                                                }
                                                // Release: the spring now
                                                // settles onto the (possibly
                                                // new) page's base coordinate.
                                                swipeDragFraction = 0f
                                                break
                                            }
                                            // Pointer gone without an up
                                            // (canceled): stop tracking.
                                            if (!change.pressed) {
                                                swipeDragFraction = 0f
                                                break
                                            }
                                        }
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    // Standard horizontal drag detector as a second
                    // listener (owner: swiping left/right anywhere on
                    // the island — over the chat messages too, not
                    // only at the top — must change the page). The
                    // faces' lists scroll vertically, so horizontal
                    // drags stay unconsumed and reach this detector;
                    // switchPageBySwipe's time guard prevents a
                    // double switch when both detectors fire.
                    .then(
                        if (expanded) {
                            Modifier.pointerInput(page) {
                                var totalDx = 0f
                                detectHorizontalDragGestures(
                                    onDragStart = { totalDx = 0f },
                                    onDragEnd = {
                                        switchPageBySwipe(totalDx)
                                        swipeDragFraction = 0f
                                    },
                                    onDragCancel = {
                                        swipeDragFraction = 0f
                                    },
                                ) { change, amount ->
                                    totalDx += amount
                                    if (abs(totalDx) > 24f) {
                                        change.consume()
                                        swipeDragFraction =
                                            (-totalDx / size.width.toFloat())
                                                .coerceIn(-1f, 1f)
                                    }
                                }
                            }
                        } else {
                            Modifier
                        },
                    )
                    // Consume taps on the island itself: without
                    // this, taps on empty parts of the expanded
                    // faces fall through to the outside-tap layer
                    // behind and close it.
                    .clickable(
                        interactionSource = islandPressSource,
                        indication = null,
                    ) {},
            ) {
                if (motion.compactAlpha > 0.001f) {
                    CompactFace(
                        morphAlpha = motion.compactAlpha,
                        workingTitle = workingTitle,
                        showDone = doneFlash,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = motion.compactAlpha
                                scaleX = motion.compactScale
                                scaleY = motion.compactScale
                            }
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { if (!expanded) expanded = true },
                    )
                }
                if (motion.faceAlpha > 0.001f) {
                    ChatFace(
                        draft = chatDraft,
                        onDraftChange = { chatDraft = it },
                        background = backgroundBitmap,
                        title = chatState.sessionTitle
                            ?: if (chatState.sessionKey == OpenClawChat.DEFAULT_SESSION_KEY) {
                                "Main chat"
                            } else {
                                "New chat"
                            },
                        onNewChat = { OpenClawChat.newChat() },
                        onMore = { chatSheet = ChatSheet.Menu },
                        messages = chatState.messages,
                        streamingText = chatState.streamingText,
                        showLoading = chatState.isRunning || chatState.isSending,
                        chatLoaded = chatState.loaded,
                        canSend = connectionState is OpenClawConnectionState.Connected,
                        sendError = chatState.error,
                        onSend = {
                            OpenClawChat.send(chatDraft)
                            chatDraft = ""
                        },
                        onRetry = { OpenClawChat.retry() },
                        handsFreeOn = handsFreeState.enabled,
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = motion.faceAlpha
                                scaleX = motion.faceScale
                                scaleY = motion.faceScale
                                translationX = motion.faceShift
                            },
                    )
                }
                if (motion.historyAlpha > 0.001f) {
                    HistoryFace(
                        tasks = tasksState.tasks,
                        loading = tasksState.loading,
                        error = tasksState.error,
                        onRefresh = { OpenClawTasks.refresh() },
                        onTaskClick = { task ->
                            OpenClawChat.switchSession(task.key, task.title)
                            page = 0
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = motion.historyAlpha
                                scaleX = motion.historyScale
                                scaleY = motion.historyScale
                                translationX = motion.historyShift
                            },
                    )
                }
                if (motion.gatewayAlpha > 0.001f) {
                    GatewayFace(
                        gatewayName = gatewayName,
                        gatewayUrl = gatewayUrl,
                        connectionSummary = connectionSummary,
                        statusSummary = gatewayStatusSummary,
                        pairingRequestId = pairingRequestId,
                        isActiveConnection = connectionState is OpenClawConnectionState.Connected ||
                            connectionState is OpenClawConnectionState.Connecting ||
                            connectionState is OpenClawConnectionState.AwaitingPairing,
                        onReconnect = { OpenClawClient.reconnect(islandContext) },
                        onDisconnect = { OpenClawClient.disconnect() },
                        onToggleConnection = { on ->
                            if (on) {
                                OpenClawClient.connect(islandContext)
                            } else {
                                OpenClawClient.disconnect()
                            }
                        },
                        onEdit = {
                            editUrl = gatewayUrl
                            editToken = gatewayToken
                            gateSheet = GateSheet.Edit
                        },
                        onRename = {
                            renameText = gatewayName
                            gateSheet = GateSheet.Rename
                        },
                        onForget = {
                            OpenClawClient.disconnect()
                            OpenClawPrefs.forget(islandContext)
                        },
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer {
                                alpha = motion.gatewayAlpha
                                scaleX = motion.gatewayScale
                                scaleY = motion.gatewayScale
                                translationX = motion.gatewayShift
                            },
                    )
                }
                if (motion.dotsAlpha > 0.001f) {
                    // Page dots at the top center of the island
                    // (owner request), in the pager's left-to-right
                    // order: Gateway | Chat | History. Tap a dot to
                    // jump straight to that page.
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopCenter)
                            .padding(top = 9.dp)
                            .graphicsLayer { alpha = motion.dotsAlpha },
                    ) {
                        PageDot(near = motion.dotNearGateway, onClick = { page = 2 })
                        PageDot(near = motion.dotNearChat, onClick = { page = 0 })
                        PageDot(near = motion.dotNearHistory, onClick = { page = 1 })
                    }
                }
            }
        }

        // Chat header 3-dots popup: a short settings/actions list
        // in a bottom sheet composed above the island (Zoo sheet
        // behaviour) — stop (while running) and providers &
        // models. New chat lives on the header + button.
        BottomSheetScaffold(
            visible = chatSheet != ChatSheet.None,
            title = when (chatSheet) {
                ChatSheet.Models -> "Providers & models"
                ChatSheet.Reasoning -> "Reasoning"
                else -> "Chat settings"
            },
            onClose = { chatSheet = ChatSheet.None },
            onBack = if (chatSheet == ChatSheet.Models || chatSheet == ChatSheet.Reasoning) {
                { chatSheet = ChatSheet.Menu }
            } else {
                null
            },
        ) {
            when (chatSheet) {
                ChatSheet.Menu -> {
            Column(
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
            ) {
                if (chatState.isRunning) {
                    ChatSettingsRow("Stop response", null, Color(0xFFFF8A80)) {
                        OpenClawChat.stop()
                        chatSheet = ChatSheet.None
                    }
                    StatusDivider()
                }
                ChatSettingsRow("Providers & models", chatState.modelName ?: "—") {
                    chatSheet = ChatSheet.Models
                    OpenClawModels.refresh(chatState.sessionKey)
                }
                StatusDivider()
                ChatSettingsRow(
                    "Reasoning",
                    chatState.reasoningOptions
                        .firstOrNull { it.id == chatState.reasoningLevel }?.label
                        ?: "Default",
                ) {
                    chatSheet = ChatSheet.Reasoning
                }
                StatusDivider()
                ChatSettingsRow(
                    "Hands-free mode",
                    handsFreeClosedText ?: "Off",
                ) {
                    HandsFreeChat.toggle(islandContext)
                }
            }
                }
                ChatSheet.Models -> {
                    ModelsPickerContent(
                        selectedModelRef = chatState.modelRef,
                        isSettingModel = chatState.isSettingModel,
                        errorText = chatState.error,
                        onSelectDefault = {
                            OpenClawChat.setSessionModel(null)
                        },
                        onSelectModel = { entry ->
                            OpenClawChat.setSessionModel(entry.ref, entry.name)
                        },
                    )
                }
                ChatSheet.Reasoning -> {
                    ReasoningPickerContent(
                        selectedId = chatState.reasoningLevel,
                        options = chatState.reasoningOptions,
                        isSetting = chatState.isSettingReasoning,
                        errorText = chatState.error,
                        onSelectDefault = {
                            OpenClawChat.setSessionReasoning(null)
                            chatSheet = ChatSheet.Menu
                        },
                        onSelect = { option ->
                            OpenClawChat.setSessionReasoning(option.id)
                            chatSheet = ChatSheet.Menu
                        },
                    )
                }
                ChatSheet.None -> Unit
            }
        }

        // Gateway edit/rename sheets.
        BottomSheetScaffold(
            visible = gateSheet != GateSheet.None,
            title = when (gateSheet) {
                GateSheet.Edit -> "Edit gateway"
                GateSheet.Rename -> "Rename gateway"
                GateSheet.None -> ""
            },
            onClose = { gateSheet = GateSheet.None },
        ) {
            when (gateSheet) {
                GateSheet.Rename -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        GatewayField("Name", renameText, "Home Gateway") { renameText = it }
                        Spacer(Modifier.height(12.dp))
                        GatewayButton(
                            "Save",
                            Color.White.copy(alpha = 0.12f),
                            Color.White,
                            Modifier.fillMaxWidth(),
                        ) {
                            OpenClawPrefs.setGatewayName(islandContext, renameText.trim().ifEmpty { OpenClawPrefs.DEFAULT_NAME })
                            gateSheet = GateSheet.None
                        }
                    }
                }
                GateSheet.Edit -> {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        GatewayField("Gateway URL", editUrl, "ws://<your-mac-ip>:18789") { editUrl = it }
                        Spacer(Modifier.height(10.dp))
                        GatewayField("Token", editToken, "Gateway token") { editToken = it }
                        Spacer(Modifier.height(12.dp))
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            GatewayButton(
                                "Save",
                                Color.White.copy(alpha = 0.12f),
                                Color.White,
                                Modifier.weight(1f),
                            ) {
                                val url = editUrl.trim().ifEmpty { OpenClawPrefs.DEFAULT_URL }
                                OpenClawPrefs.setUrl(islandContext, url)
                                OpenClawPrefs.setToken(islandContext, editToken.trim())
                                // A changed URL/token must not present
                                // the old device token: connect falls
                                // back to the shared token and the
                                // gateway mints a fresh one.
                                if (url != gatewayUrl.trim() ||
                                    editToken.trim() != gatewayToken.trim()
                                ) {
                                    OpenClawPrefs.clearDeviceToken(islandContext)
                                }
                                OpenClawClient.reconnect(islandContext)
                                gateSheet = GateSheet.None
                            }
                            GatewayButton(
                                "Cancel",
                                Color.White.copy(alpha = 0.12f),
                                Color.White,
                                Modifier.weight(1f),
                            ) { gateSheet = GateSheet.None }
                        }
                    }
                }
                GateSheet.None -> Unit
            }
        }
    }
}

@Composable
private fun PageDot(
    near: Float,
    onClick: () -> Unit,
) {
    // 16×20dp touch target, dots grouped close together (owner
    // request). Visual: a 5dp-wide pill that stretches a little
    // wider (5→13dp) and brightens as its page nears (owner
    // request: selected dot a little more wider).
    Box(
        modifier = Modifier
            .size(width = 16.dp, height = 20.dp)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
            ) { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            Modifier
                .size(width = (5f + 8f * near).dp, height = 5.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(Color.White.copy(alpha = 0.35f + 0.65f * near)),
        )
    }
}

@Composable
private fun PageHeader(title: String) {
    // Title only (owner: no "OpenClaw" subtitle on the
    // History page top).
    Text(
        text = title,
        color = Color.White,
        style = TextStyle(
            fontFamily = IslandSans,
            fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp,
        ),
    )
}

/**
 * Closed pill, split around the screen camera: the pill sits
 * centered at the top edge, so its middle is over the camera
 * cutout. Nothing is drawn across the center — the left
 * segment (weight 1.15) and the right segment (weight 0.85)
 * each show one different thing, with an empty camera gap
 * between them.
 */
/** Cluster of small pixel cubes shown instead of a single dot when work finishes; shades slowly cycle. */
@Composable
private fun PixelCluster() {
    // 3x3 pixel blob (corners off), shades vary per cube.
    val pattern = listOf(
        listOf(false, true, false),
        listOf(true, true, true),
        listOf(false, true, true),
    )
    val alphas = listOf(
        listOf(0f, 0.75f, 0f),
        listOf(0.55f, 1f, 0.8f),
        listOf(0f, 0.65f, 0.9f),
    )
    val transition = rememberInfiniteTransition(label = "pixelColor")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(6_000, easing = LinearEasing)),
        label = "pixelColorPhase",
    )
    val deep = Color(0xFF1E9E4A)
    val mint = Color(0xFF7CF2A0)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        pattern.forEachIndexed { row, cells ->
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                cells.forEachIndexed { col, on ->
                    // Slow per-cube colour cycle: deep -> bright -> mint -> back.
                    val phase = (t + (row * 3 + col) * 0.09f) % 1f
                    val cubeColor = when {
                        phase < 0.5f -> androidx.compose.ui.graphics.lerp(
                            deep, mint, phase * 2f,
                        )
                        else -> androidx.compose.ui.graphics.lerp(
                            mint, deep, (phase - 0.5f) * 2f,
                        )
                    }
                    Box(
                        Modifier
                            .size(3.5.dp)
                            .clip(RoundedCornerShape(1.dp))
                            .background(
                                if (on) {
                                    cubeColor.copy(alpha = alphas[row][col])
                                } else {
                                    Color.Transparent
                                },
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompactFace(
    morphAlpha: Float,
    workingTitle: String?,
    showDone: Boolean,
    modifier: Modifier = Modifier,
) {
    // Just two views: idle (Zoo branding left, connection status
    // right) and live (what the agent is doing on the left,
    // blinking working animation on the right). When a response
    // finishes, a green dot + "Done" stays until the island opens.
    BoxWithConstraints(modifier) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // LEFT of the camera: the primary state.
            Row(
                modifier = Modifier.weight(1.2f),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    workingTitle != null -> {
                        LoadingSquiggle()
                    }
                    showDone -> {
                        PixelCluster()
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = "Done",
                            color = Color.White.copy(alpha = 0.45f),
                            maxLines = 1,
                            style = TextStyle(
                                fontFamily = IslandSans,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                    else -> {
                        Icon(
                            painter = painterResource(R.drawable.ic_zoo_mark),
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(17.dp),
                        )
                        Spacer(Modifier.width(7.dp))
                        Text(
                            text = "Zoo",
                            color = Color.White,
                            maxLines = 1,
                            style = TextStyle(
                                fontFamily = IslandSans,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                }
            }

            // Camera cutout zone: keep the pill's center empty.
            Spacer(Modifier.width(26.dp))

            // RIGHT of the camera: status detail.
            Row(
                modifier = Modifier.weight(0.8f),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                when {
                    workingTitle != null -> {
                        Text(
                            text = "Working",
                            color = Color.White.copy(alpha = 0.85f),
                            textAlign = TextAlign.End,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = TextStyle(
                                fontFamily = IslandSans,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp,
                            ),
                        )
                        Spacer(Modifier.width(5.dp))
                        WorkingBlinkDots()
                    }
                    showDone -> PaperPlaneLoading()
                    else -> PaperPlaneLoading()
                }
            }
        }
    }
}

/**
 * The attached paper-plane loading loop, recreated faithfully in
 * Compose from the SVG's own path data (Android cannot play SMIL
 * animations): exact three-tone plane facets and cloud shapes,
 * following the SVG's motion path, rotation and 2.94s loop.
 * Shown on the right of the closed pill while idle.
 */
@Composable
private fun PaperPlaneLoading(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "paperPlane")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_940, easing = LinearEasing)),
        label = "paperPlaneLoop",
    )
    val facet0 = remember {
        androidx.compose.ui.graphics.Path().apply {
            moveTo(4.00f, 17.04f)
            cubicTo(4.00f, 17.04f, 96.00f, 3.00f, 96.00f, 3.00f)
            cubicTo(96.00f, 3.00f, 51.98f, 67.00f, 51.98f, 67.00f)
            cubicTo(51.98f, 67.00f, 28.79f, 42.84f, 28.79f, 42.84f)
            cubicTo(28.79f, 42.84f, 92.71f, 4.63f, 92.71f, 4.63f)
            cubicTo(92.71f, 4.63f, 20.09f, 34.35f, 20.09f, 34.35f)
            cubicTo(20.09f, 34.35f, 4.00f, 17.04f, 4.00f, 17.04f)
        }
    }
    val facet1 = remember {
        androidx.compose.ui.graphics.Path().apply {
            moveTo(22.59f, 59.82f)
            cubicTo(22.59f, 59.82f, 20.09f, 34.35f, 20.09f, 34.35f)
            cubicTo(20.09f, 34.35f, 92.71f, 4.63f, 92.71f, 4.63f)
            cubicTo(92.71f, 4.63f, 28.79f, 42.84f, 28.79f, 42.84f)
            cubicTo(28.79f, 42.84f, 22.59f, 59.82f, 22.59f, 59.82f)
        }
    }
    val facet2 = remember {
        androidx.compose.ui.graphics.Path().apply {
            moveTo(35.63f, 49.97f)
            cubicTo(35.63f, 49.97f, 22.59f, 59.82f, 22.59f, 59.82f)
            cubicTo(22.59f, 59.82f, 28.79f, 42.84f, 28.79f, 42.84f)
            cubicTo(28.79f, 42.84f, 35.63f, 49.97f, 35.63f, 49.97f)
        }
    }

    val cloudPath = remember {
        androidx.compose.ui.graphics.Path().apply {
            moveTo(93.01f, 27.97f)
            cubicTo(92.56f, 27.97f, 92.13f, 28.01f, 91.70f, 28.08f)
            cubicTo(91.70f, 28.04f, 91.71f, 28.01f, 91.71f, 27.97f)
            cubicTo(91.71f, 21.33f, 85.45f, 15.94f, 77.73f, 15.94f)
            cubicTo(76.71f, 15.94f, 75.72f, 16.04f, 74.77f, 16.21f)
            cubicTo(72.71f, 6.98f, 63.28f, 0.00f, 51.95f, 0.00f)
            cubicTo(40.48f, 0.00f, 30.96f, 7.15f, 29.06f, 16.55f)
            cubicTo(27.68f, 16.16f, 26.20f, 15.94f, 24.66f, 15.94f)
            cubicTo(16.94f, 15.94f, 10.68f, 21.33f, 10.68f, 27.97f)
            cubicTo(10.68f, 28.29f, 10.70f, 28.60f, 10.73f, 28.91f)
            cubicTo(9.64f, 28.32f, 8.37f, 27.97f, 6.99f, 27.97f)
            cubicTo(3.13f, 27.97f, 0.00f, 30.66f, 0.00f, 33.98f)
            cubicTo(0.00f, 37.31f, 3.13f, 40.00f, 6.99f, 40.00f)
            cubicTo(6.99f, 40.00f, 93.01f, 40.00f, 93.01f, 40.00f)
            cubicTo(96.87f, 40.00f, 100.00f, 37.31f, 100.00f, 33.98f)
            cubicTo(100.00f, 30.66f, 96.87f, 27.97f, 93.01f, 27.97f)
        }
    }
    // Vertical offset along the SVG motion path, sampled by
    // travelled-distance fraction (animateMotion keyPoints lookup).
    val motionYTable = remember {
        floatArrayOf(0.0f, -1.36f, -2.72f, -4.09f, -5.45f, -6.81f, -8.17f, -9.53f, -10.9f, -12.26f, -13.62f, -13.9f, -12.54f, -11.17f, -9.81f, -8.45f, -7.09f, -5.73f, -4.36f, -3.0f, -1.64f, -0.28f, 1.08f, 2.45f, 3.81f, 5.17f, 6.53f, 7.89f, 9.26f, 10.62f, 11.98f, 13.34f, 14.7f, 16.07f, 17.43f, 18.79f, 19.07f, 17.71f, 16.34f, 14.98f, 13.62f, 12.26f, 10.9f, 9.53f, 8.17f, 6.81f, 5.45f, 4.09f, 2.72f, 1.36f, -0.0f)
    }
    fun motionY(travel: Float): Float {
        val scaled = travel.coerceIn(0f, 1f) * 50f
        val index = scaled.toInt().coerceAtMost(49)
        val frac = scaled - index
        return motionYTable[index] * (1f - frac) + motionYTable[index + 1] * frac
    }
    fun travelAt(time: Float): Float = when {
        time < 0.299f -> time / 0.299f * 0.212f
        time < 0.748f -> 0.212f + (time - 0.299f) / 0.449f * 0.5f
        time < 0.993f -> 0.712f + (time - 0.748f) / 0.245f * 0.28f
        else -> 0.992f
    }
    fun rotationAt(time: Float): Float = when {
        time < 0.524f -> time / 0.524f * 35f
        time < 0.993f -> 35f + (time - 0.524f) / 0.469f * (0.927f - 35f)
        else -> 0.927f
    }
    Canvas(modifier.width(36.dp).height(24.dp)) {
        val dyPx = motionY(travelAt(t)) * (size.height / 70f)
        val cloudW = 30.dp.toPx()
        val cloudH = 13.dp.toPx()
        // Cloud 1 drifts right and fades (SVG opacity track).
        val alpha1 = when {
            t < 0.306f -> t / 0.306f
            t < 0.694f -> 1f
            t < 0.993f -> 1f - (t - 0.694f) / 0.299f * 0.98f
            else -> 0.02f
        } * 0.32f
        val cloud1X = size.width * (-0.55f + t * 1.15f)
        withTransform({
            translate(cloud1X, size.height * 0.52f)
            scale(cloudW / 100f, cloudH / 40f)
        }) {
            drawPath(cloudPath, Color(0xFFD0D2D3).copy(alpha = alpha1))
        }
        // Cloud 2 drifts left behind the plane at half opacity.
        val alpha2 = when {
            t < 0.259f -> t / 0.259f * 0.5f
            t < 0.599f -> 0.5f
            t < 0.816f -> 0.5f * (1f - (t - 0.599f) / 0.217f)
            else -> 0f
        } * 0.6f
        val cloud2X = size.width * (1.05f - t * 1.15f)
        withTransform({
            translate(cloud2X, size.height * 0.30f)
            scale(cloudW * 0.8f / 100f, cloudH * 0.8f / 40f)
        }) {
            drawPath(cloudPath, Color(0xFFD0D2D3).copy(alpha = alpha2))
        }
        withTransform({
            translate(0f, dyPx)
            rotate(rotationAt(t), Offset(size.width / 2f, size.height / 2f))
            scale(size.width / 100f, size.height / 70f)
        }) {
            drawPath(facet0, Color(0xFF5D68F9))
            drawPath(facet1, Color(0xFF474BD8))
            drawPath(facet2, Color(0xFF3931AC))
        }
    }
}

/**
 * The attached pink scribble loading line, recreated in Compose:
 * the same path (cropped to its squiggle), gradient stroke, with
 * a dash-draw loop like the SVG's stroke-dash animation.
 */
@Composable
private fun LoadingSquiggle(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "loadingSquiggle")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(2_000, easing = LinearEasing)),
        label = "squiggleDraw",
    )
    val path = remember {
        androidx.compose.ui.graphics.Path().apply {
        moveTo(-104.57f, 20.70f)
        cubicTo(-104.57f, 20.70f, 1.45f, 21.11f, 2.75f, 20.86f)
        cubicTo(8.67f, 19.74f, 15.84f, 17.84f, 18.67f, 14.56f)
        cubicTo(21.49f, 11.29f, 25.21f, 0.98f, 21.41f, 0.98f)
        cubicTo(16.89f, 0.98f, 15.84f, 19.25f, 21.74f, 19.31f)
        cubicTo(25.54f, 19.35f, 26.59f, 14.20f, 28.82f, 14.20f)
        cubicTo(29.01f, 14.20f, 28.93f, 14.15f, 28.93f, 14.15f)
        cubicTo(28.93f, 14.15f, 27.86f, 14.51f, 27.86f, 14.44f)
        cubicTo(25.62f, 15.63f, 25.90f, 19.31f, 29.49f, 19.31f)
        cubicTo(34.67f, 19.31f, 33.70f, 13.66f, 31.43f, 13.66f)
        cubicTo(29.33f, 13.66f, 30.22f, 17.63f, 34.26f, 17.63f)
        cubicTo(37.58f, 17.63f, 38.38f, 13.66f, 41.29f, 13.66f)
        cubicTo(43.64f, 13.66f, 43.96f, 14.36f, 43.96f, 14.36f)
        cubicTo(43.96f, 14.36f, 43.79f, 13.67f, 41.34f, 13.67f)
        cubicTo(38.11f, 13.67f, 37.23f, 17.11f, 37.82f, 18.12f)
        cubicTo(38.46f, 19.23f, 40.34f, 19.85f, 42.26f, 18.00f)
        cubicTo(43.07f, 17.22f, 42.99f, 15.95f, 42.99f, 15.95f)
        cubicTo(42.99f, 15.95f, 43.08f, 17.33f, 43.64f, 18.25f)
        cubicTo(44.77f, 20.13f, 47.43f, 18.82f, 48.32f, 17.88f)
        cubicTo(49.03f, 17.13f, 51.27f, 13.68f, 53.62f, 13.68f)
        cubicTo(53.62f, 13.67f, 53.88f, 13.71f, 53.88f, 13.71f)
        cubicTo(53.88f, 13.71f, 53.46f, 13.69f, 53.46f, 13.69f)
        cubicTo(53.16f, 13.71f, 49.68f, 14.60f, 49.68f, 17.18f)
        cubicTo(49.68f, 18.45f, 50.71f, 19.09f, 51.60f, 19.09f)
        cubicTo(53.58f, 19.09f, 54.64f, 17.15f, 54.71f, 17.08f)
        cubicTo(56.44f, 15.32f, 61.50f, 2.50f, 57.54f, 2.50f)
        cubicTo(53.90f, 2.50f, 53.90f, 14.36f, 55.92f, 17.02f)
        cubicTo(56.35f, 17.58f, 57.21f, 19.04f, 58.59f, 19.04f)
        cubicTo(60.24f, 19.04f, 63.37f, 17.28f, 63.37f, 12.87f)
        cubicTo(63.37f, 11.49f, 61.98f, 19.55f, 65.17f, 19.55f)
        cubicTo(68.89f, 19.55f, 71.31f, 13.23f, 72.65f, 13.23f)
        cubicTo(73.98f, 13.23f, 72.85f, 18.96f, 73.37f, 18.96f)
        cubicTo(73.90f, 18.96f, 76.97f, 13.91f, 79.23f, 13.91f)
        cubicTo(81.09f, 13.91f, 78.75f, 19.31f, 81.37f, 19.31f)
        cubicTo(86.59f, 19.31f, 84.81f, 13.77f, 90.14f, 13.77f)
        cubicTo(91.47f, 13.77f, 92.48f, 14.50f, 92.48f, 14.50f)
        cubicTo(92.48f, 14.50f, 91.27f, 13.77f, 90.14f, 13.77f)
        cubicTo(86.18f, 13.77f, 84.03f, 18.31f, 87.80f, 19.12f)
        cubicTo(88.36f, 19.25f, 91.35f, 18.68f, 91.35f, 15.73f)
        cubicTo(91.35f, 14.58f, 91.23f, 26.38f, 91.23f, 29.41f)
        cubicTo(91.23f, 31.70f, 88.12f, 34.93f, 86.46f, 31.91f)
        cubicTo(85.66f, 30.44f, 87.27f, 25.61f, 90.02f, 23.44f)
        cubicTo(92.13f, 21.77f, 96.78f, 16.20f, 97.25f, 15.46f)
        cubicTo(97.45f, 15.14f, 211.72f, 15.30f, 211.72f, 15.30f)
        }
    }
    val pathLength = remember(path) {
        androidx.compose.ui.graphics.PathMeasure().apply {
            setPath(path, false)
        }.length
    }
    Canvas(
        modifier
            .width(64.dp)
            .height(22.dp)
            .offset(y = 3.dp),
    ) {
        val brush = Brush.horizontalGradient(
            colors = listOf(
                Color(0xFFFB8282),
                Color(0xFFFB7CAA),
                Color(0xFFFB76D1),
            ),
            startX = 0f,
            endX = 100f,
        )
        withTransform({
            scale(size.width / 100f, size.height / 36f)
        }) {
            drawPath(
                path = path,
                brush = brush,
                style = androidx.compose.ui.graphics.drawscope.Stroke(
                    width = 3.2f,
                    cap = androidx.compose.ui.graphics.StrokeCap.Round,
                    join = androidx.compose.ui.graphics.StrokeJoin.Round,
                    pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
                        floatArrayOf(pathLength * 0.45f, pathLength * 0.55f),
                        phase = -t * pathLength,
                    ),
                ),
            )
        }
    }
}

/** Blinking dots on the right of the closed pill while the agent works. */
@Composable
private fun WorkingBlinkDots() {
    val transition = rememberInfiniteTransition(label = "workingBlink")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "workingBlinkPhase",
    )
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for (i in 0..2) {
            val phase = 0.5f + 0.5f * sin(t * 12.566f - i * 1.1f)
            Box(
                Modifier
                    .size(6.dp)
                    .clip(CircleShape)
                    .background(Color(0xFF30D158).copy(alpha = 0.3f + phase * 0.7f)),
            )
        }
    }
}

@Composable
private fun ChatHeader(
    title: String,
    onNewChat: () -> Unit,
    onMore: () -> Unit,
    showNewChat: Boolean = true,
    showTitle: Boolean = true,
) {
    // Title top-left; 3-dots (settings popup) and + (new chat)
    // circles top-right, like the official app's chat actions.
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showTitle) {
            Text(
                text = title,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                ),
                modifier = Modifier.weight(1f),
            )
        } else {
            Spacer(Modifier.weight(1f))
        }
        Box(
            modifier = Modifier
                .size(26.dp)
                .clickable { onMore() },
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_dots_vertical),
                contentDescription = "Chat settings",
                tint = Color.White,
                modifier = Modifier.size(20.dp),
            )
        }
        if (showNewChat) {
            Spacer(Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(CircleShape)
                    .background(Color.White)
                    .clickable { onNewChat() },
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_plus),
                    contentDescription = "New chat",
                    tint = Color.Black,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun MessageBubble(message: ChatUiMessage) {
    val annotated = remember(message.text) { parseChatMarkdown(message.text) }
    if (message.isUser) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            Box(
                Modifier
                    .widthIn(max = 300.dp)
                    .clip(RoundedCornerShape(20.dp))
                    .background(Color.White.copy(alpha = 0.16f))
                    .padding(horizontal = 14.dp, vertical = 10.dp),
            ) {
                Text(
                    text = annotated,
                    color = Color.White,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 14.sp,
                        lineHeight = 19.sp,
                    ),
                )
            }
        }
    } else {
        // AI replies are plain text — no bubble.
        Row(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = annotated,
                color = Color.White,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                ),
                modifier = Modifier.padding(end = 12.dp),
            )
        }
    }
}

/** Plain spinner shown where the reply will land, down by the input. */
@Composable
private fun LoadingBubble() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(110.dp),
        contentAlignment = Alignment.BottomStart,
    ) {
        CircularProgressIndicator(
            modifier = Modifier.size(18.dp),
            color = Color.White.copy(alpha = 0.85f),
            strokeWidth = 2.dp,
        )
    }
}

@Composable
private fun VoiceDotsColumn(modifier: Modifier = Modifier) {
    val level by HandsFreeChat.audioLevel.collectAsStateWithLifecycle()
    val transition = rememberInfiniteTransition(label = "voiceDots")
    val t by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1_600, easing = LinearEasing)),
        label = "voiceWave",
    )
    Canvas(modifier.width(26.dp).height(150.dp)) {
        val top = 8.dp.toPx()
        val bottom = size.height - top
        val centerX = size.width / 2f
        val spacing = 18.dp.toPx()
        val count = maxOf(5, ((bottom - top) / spacing).toInt() + 1)
        val step = (bottom - top) / (count - 1).coerceAtLeast(1)
        val center = (count - 1) / 2f
        for (i in 0 until count) {
            val dist = abs(i - center) / center.coerceAtLeast(1f)
            val envelope = 1f - dist * 0.55f
            val wave = 0.5f + 0.5f * sin(t * 12.566f + i * 0.6f)
            val amp = (0.12f + level * 1.8f) * envelope * (0.55f + 0.45f * wave)
            val alpha = (0.25f + amp * 0.75f).coerceIn(0f, 1f)
            // Dots stretch wider/longer the louder the voice is (like
            // a real mic meter), merging toward a solid bar at peaks,
            // so it is obvious the island is hearing you.
            val dotWidth = minOf((3.5f + amp * 8f).dp.toPx(), size.width * 0.72f)
            val dotHeight = minOf((3f + amp * 30f).dp.toPx(), spacing * 1.7f)
            val y = top + i * step
            drawRoundRect(
                color = Color.White.copy(alpha = alpha),
                topLeft = Offset(centerX - dotWidth / 2f, y - dotHeight / 2f),
                size = Size(dotWidth, dotHeight),
                cornerRadius = CornerRadius(dotWidth / 2f, dotWidth / 2f),
            )
        }
    }
}

@Composable
private fun ChatFace(
    draft: String,
    onDraftChange: (String) -> Unit,
    background: ImageBitmap?,
    title: String,
    onNewChat: () -> Unit,
    onMore: () -> Unit,
    messages: List<ChatUiMessage>,
    streamingText: String,
    showLoading: Boolean,
    chatLoaded: Boolean,
    canSend: Boolean,
    sendError: String?,
    onSend: () -> Unit,
    onRetry: () -> Unit,
    handsFreeOn: Boolean = false,
    modifier: Modifier = Modifier,
) {
    Box(modifier) {
        if (background != null) {
            Image(
                bitmap = background,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
            )
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.48f)),
            )
        }
        Column(
            Modifier
                .fillMaxSize()
                .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
        ) {
            ChatHeader(
                title = title,
                onNewChat = onNewChat,
                onMore = onMore,
                showNewChat = !handsFreeOn,
                showTitle = !handsFreeOn,
            )
            if (sendError != null) {
                Spacer(Modifier.height(8.dp))
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(Color(0xFFFF453A).copy(alpha = 0.14f))
                        .clickable { onRetry() }
                        .padding(horizontal = 12.dp, vertical = 9.dp),
                ) {
                    Text(
                        text = "$sendError  ·  Tap to retry",
                        color = Color(0xFFFF8A80),
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                        ),
                    )
                }
            }
            // While waiting for the reply, the loading bubble sits in
            // the list where the assistant's text will stream in.
            val showResponseLoading = showLoading && streamingText.isEmpty()
            val itemCount = messages.size +
                (if (streamingText.isNotEmpty()) 1 else 0) +
                (if (showResponseLoading) 1 else 0)
            val listState = rememberLazyListState()
            LaunchedEffect(itemCount, streamingText.length) {
                if (itemCount > 0) {
                    listState.scrollToItem(itemCount - 1)
                }
            }
            if (messages.isEmpty() && streamingText.isEmpty() && !showResponseLoading) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = when {
                            chatLoaded -> "No messages yet"
                            canSend -> "Loading chat…"
                            else -> "Not connected — connect in the Zoo app"
                        },
                        color = Color.White.copy(alpha = 0.55f),
                        textAlign = TextAlign.Center,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 14.sp,
                        ),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        // Keep AI text clear of the right-side voice dots.
                        .padding(top = 10.dp, end = if (handsFreeOn) 34.dp else 0.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp),
                ) {
                    items(messages, key = { it.id }) { message ->
                        MessageBubble(message)
                    }
                    if (streamingText.isNotEmpty()) {
                        item(key = "streaming") {
                            MessageBubble(ChatUiMessage("streaming", false, streamingText))
                        }
                    }
                    if (showResponseLoading) {
                        item(key = "loading") {
                            LoadingBubble()
                        }
                    }
                }
            }
            if (!handsFreeOn) {
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .padding(horizontal = 10.dp, vertical = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    value = draft,
                    onValueChange = onDraftChange,
                    singleLine = true,
                    textStyle = TextStyle(
                        color = Color.White,
                        fontFamily = IslandSans,
                        fontSize = 14.sp,
                    ),
                    cursorBrush = SolidColor(Color.White),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        Box {
                            if (draft.isEmpty()) {
                                Text(
                                    text = "Message OpenClaw…",
                                    color = Color.White.copy(alpha = 0.45f),
                                    style = TextStyle(
                                        fontFamily = IslandSans,
                                        fontSize = 14.sp,
                                    ),
                                )
                            }
                            inner()
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                val sendEnabled = draft.isNotBlank() && canSend
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(
                            if (sendEnabled) Color.White else Color.White.copy(alpha = 0.25f),
                        )
                        .clickable(enabled = sendEnabled) { onSend() },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "↑",
                        color = if (sendEnabled) {
                            Color.Black
                        } else {
                            Color.White.copy(alpha = 0.6f)
                        },
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp,
                        ),
                    )
                }
            }
            }
        }
        if (handsFreeOn) {
            VoiceDotsColumn(
                Modifier
                    .align(Alignment.CenterEnd)
                    .padding(end = 4.dp),
            )
        }
    }
}

private fun formatUpdatedAgo(updatedAt: Long): String {
    if (updatedAt <= 0L) return ""
    val diff = System.currentTimeMillis() - updatedAt
    return when {
        diff < 60_000L -> "just now"
        diff < 3_600_000L -> "${diff / 60_000L}m ago"
        diff < 86_400_000L -> "${diff / 3_600_000L}h ago"
        else -> "${diff / 86_400_000L}d ago"
    }
}

@Composable
private fun TaskCard(
    task: TaskRow,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            // Title with the last-updated time at its end
            // (owner request), e.g. "Main chat · 5m ago".
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = task.title,
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 15.sp,
                    ),
                    modifier = Modifier.weight(1f, fill = false),
                )
                val timeAgo = formatUpdatedAgo(task.updatedAt)
                if (timeAgo.isNotEmpty()) {
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = "· $timeAgo",
                        color = Color.White.copy(alpha = 0.5f),
                        maxLines = 1,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 11.sp,
                        ),
                    )
                }
            }
            val subtitle = task.modelName?.takeIf { it.isNotEmpty() } ?: ""
            if (subtitle.isNotEmpty()) {
                Spacer(Modifier.height(2.dp))
                Text(
                    text = subtitle,
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 12.sp,
                    ),
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Box(
            Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(
                    if (task.isRunning) {
                        Color(0xFF30D158).copy(alpha = 0.18f)
                    } else {
                        Color.White.copy(alpha = 0.12f)
                    },
                )
                .padding(horizontal = 10.dp, vertical = 5.dp),
        ) {
            Text(
                text = task.statusText,
                color = if (task.isRunning) {
                    Color(0xFF30D158)
                } else {
                    Color.White.copy(alpha = 0.75f)
                },
                maxLines = 1,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 11.sp,
                ),
            )
        }
    }
}

@Composable
private fun ProviderChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.12f))
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 8.dp),
    ) {
        Text(
            text = label,
            color = if (selected) Color.Black else Color.White,
            maxLines = 1,
            style = TextStyle(
                fontFamily = IslandSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            ),
        )
    }
}

@Composable
private fun ModelRow(
    entry: ModelEntry,
    selected: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onClick() }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = entry.name,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 15.sp,
                ),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = entry.ref,
                color = Color.White.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = IslandMono,
                    fontSize = 11.sp,
                ),
            )
        }
        if (entry.isFree) {
            Box(
                Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color(0xFF30D158).copy(alpha = 0.18f))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(
                    text = "Free",
                    color = Color(0xFF30D158),
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 10.sp,
                    ),
                )
            }
            Spacer(Modifier.width(6.dp))
        }
        if (selected) {
            Text(
                text = "✓",
                color = Color.White,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                ),
            )
        }
    }
}

@Composable
private fun ModelsPickerContent(
    selectedModelRef: String?,
    isSettingModel: Boolean,
    errorText: String?,
    onSelectDefault: () -> Unit,
    onSelectModel: (ModelEntry) -> Unit,
) {
    val modelsState by OpenClawModels.state.collectAsStateWithLifecycle()
    var query by rememberSaveable { mutableStateOf("") }
    var providerFilter by rememberSaveable { mutableStateOf("all") }

    val providers = remember(modelsState.models) {
        modelsState.models
            .map { it.provider to it.providerName }
            .distinct()
            .sortedBy { it.second.lowercase() }
    }
    val filtered = remember(modelsState.models, query, providerFilter) {
        modelsState.models.filter { entry ->
            (providerFilter == "all" || entry.provider == providerFilter) &&
                (query.isBlank() ||
                    entry.name.contains(query, ignoreCase = true) ||
                    entry.id.contains(query, ignoreCase = true) ||
                    entry.providerName.contains(query, ignoreCase = true))
        }
    }
    val defaultEntry = modelsState.models.firstOrNull { it.isDefaultTag }

    Column(Modifier.fillMaxWidth()) {
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.12f))
                .padding(horizontal = 12.dp, vertical = 10.dp),
        ) {
            BasicTextField(
                value = query,
                onValueChange = { query = it },
                singleLine = true,
                textStyle = TextStyle(
                    color = Color.White,
                    fontFamily = IslandSans,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box {
                        if (query.isEmpty()) {
                            Text(
                                text = "Search models…",
                                color = Color.White.copy(alpha = 0.45f),
                                style = TextStyle(
                                    fontFamily = IslandSans,
                                    fontSize = 14.sp,
                                ),
                            )
                        }
                        inner()
                    }
                },
            )
        }
        Spacer(Modifier.height(10.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ProviderChip("All providers", providerFilter == "all") { providerFilter = "all" }
            providers.forEach { (provider, name) ->
                ProviderChip(name, providerFilter == provider) { providerFilter = provider }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (isSettingModel) {
            Row(
                modifier = Modifier.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    color = Color.White.copy(alpha = 0.85f),
                    strokeWidth = 2.dp,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Setting model…",
                    color = Color.White.copy(alpha = 0.7f),
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 13.sp,
                    ),
                )
            }
        }
        if (errorText != null) {
            Text(
                text = errorText,
                color = Color(0xFFFF8A80),
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 13.sp,
                    lineHeight = 17.sp,
                ),
                modifier = Modifier.padding(vertical = 6.dp),
            )
        }
        ChatSettingsRow("Default model", defaultEntry?.name ?: "Gateway default") {
            onSelectDefault()
        }
        StatusDivider()
        when {
            modelsState.loading && modelsState.models.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(vertical = 28.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Color.White.copy(alpha = 0.85f),
                        strokeWidth = 2.dp,
                    )
                }
            }
            modelsState.error != null && modelsState.models.isEmpty() -> {
                Text(
                    text = modelsState.error!!,
                    color = Color(0xFFFF8A80),
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                    ),
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            filtered.isEmpty() -> {
                Text(
                    text = if (modelsState.models.isEmpty()) {
                        "No models loaded."
                    } else {
                        "No models match."
                    },
                    color = Color.White.copy(alpha = 0.55f),
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 13.sp,
                    ),
                    modifier = Modifier.padding(vertical = 16.dp),
                )
            }
            else -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp),
                ) {
                    items(filtered, key = { it.ref }) { entry ->
                        ModelRow(
                            entry = entry,
                            selected = entry.ref == selectedModelRef,
                        ) { onSelectModel(entry) }
                        StatusDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun ReasoningPickerContent(
    selectedId: String?,
    options: List<com.zoo.openclaw.ReasoningOption>,
    isSetting: Boolean,
    errorText: String?,
    onSelectDefault: () -> Unit,
    onSelect: (com.zoo.openclaw.ReasoningOption) -> Unit,
) {
    Column(
        Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState()),
    ) {
        ReasoningRow(
            label = "Default",
            subtitle = "Gateway / model default",
            selected = selectedId == null,
            enabled = !isSetting,
            onClick = onSelectDefault,
        )
        StatusDivider()
        options.forEach { option ->
            ReasoningRow(
                label = option.label,
                subtitle = option.id,
                selected = option.id == selectedId,
                enabled = !isSetting,
            ) { onSelect(option) }
            StatusDivider()
        }
        if (errorText != null) {
            Text(
                text = errorText,
                color = Color(0xFFFF8A80),
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                ),
                modifier = Modifier.padding(top = 10.dp),
            )
        }
    }
}

@Composable
private fun ReasoningRow(
    label: String,
    subtitle: String,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled) { onClick() }
            .padding(vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                text = label,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 15.sp,
                ),
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = subtitle,
                color = Color.White.copy(alpha = 0.5f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = TextStyle(
                    fontFamily = IslandMono,
                    fontSize = 11.sp,
                ),
            )
        }
        if (selected) {
            Text(
                text = "✓",
                color = Color.White,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 17.sp,
                ),
            )
        }
    }
}

@Composable
private fun ChatSettingsRow(
    label: String,
    value: String?,
    labelColor: Color = Color.White,
    onClick: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(enabled = onClick != null) { onClick?.invoke() }
            .padding(vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            color = labelColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = TextStyle(
                fontFamily = IslandSans,
                fontSize = 15.sp,
            ),
            modifier = Modifier.weight(1f),
        )
        if (value != null) {
            Text(
                text = value,
                color = Color.White.copy(alpha = 0.55f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.End,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontSize = 13.sp,
                ),
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun StatusDivider() {
    Box(
        Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.White.copy(alpha = 0.08f)),
    )
}

/**
 * History page: lists all agent sessions (chat history).
 * Reuses TaskCard for the row UI.
 */
@Composable
private fun HistoryFace(
    tasks: List<TaskRow>,
    loading: Boolean,
    error: String?,
    onRefresh: () -> Unit,
    onTaskClick: (TaskRow) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                PageHeader("History")
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.White.copy(alpha = 0.12f))
                    .clickable { onRefresh() }
                    .padding(horizontal = 14.dp, vertical = 9.dp),
            ) {
                Text(
                    text = "Refresh",
                    color = Color.White,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                    ),
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        when {
            loading && tasks.isEmpty() -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp),
                        color = Color.White.copy(alpha = 0.85f),
                        strokeWidth = 2.dp,
                    )
                }
            }
            tasks.isNotEmpty() -> {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 4.dp),
                ) {
                    items(tasks, key = { it.key + "|" + (it.agentId ?: "") }) { task ->
                        TaskCard(task) { onTaskClick(task) }
                    }
                }
            }
            error != null -> {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = error,
                        color = Color(0xFFFF8A80),
                        textAlign = TextAlign.Center,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 13.sp,
                            lineHeight = 17.sp,
                        ),
                    )
                }
            }
            else -> {
                Column(
                    Modifier
                        .fillMaxWidth()
                        .weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Spacer(Modifier.weight(1f))
                    Text(
                        text = "No history yet",
                        color = Color.White.copy(alpha = 0.65f),
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 14.sp,
                        ),
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Your chat sessions will appear here.",
                        color = Color.White.copy(alpha = 0.5f),
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 13.sp,
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

/**
 * Gateway page: connection status, gateway list, and controls.
 * Colorful cards with clear labels as requested.
 */
@Composable
private fun GatewayFace(
    gatewayName: String,
    gatewayUrl: String,
    connectionSummary: String,
    statusSummary: String,
    pairingRequestId: String?,
    isActiveConnection: Boolean,
    onReconnect: () -> Unit,
    onDisconnect: () -> Unit,
    onToggleConnection: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onRename: () -> Unit,
    onForget: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .padding(start = 20.dp, end = 20.dp, top = 18.dp, bottom = 16.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        // Settings-style header (Hugeicons Settings01 as an SVG
        // vector drawable, tinted like the rest of the island).
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(38.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(Color.White.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_settings),
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier.size(20.dp),
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    text = "Gateway",
                    color = Color.White,
                    maxLines = 1,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 17.sp,
                    ),
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = gatewayName,
                    color = Color.White.copy(alpha = 0.55f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontSize = 12.sp,
                    ),
                )
            }
        }
        Spacer(Modifier.height(14.dp))

        // Connection status card. Neutral colors only (owner:
        // no colored accents on this page), white like the rest
        // of the island; dimmer when disconnected.
        val connectionColor = when {
            connectionSummary == "Disconnected" -> Color.White.copy(alpha = 0.55f)
            else -> Color.White
        }
        GatewayCard(
            title = "Connection",
            subtitle = gatewayName,
            status = connectionSummary,
            statusColor = connectionColor,
            iconRes = R.drawable.ic_wifi,
            accentColor = connectionColor,
        ) {
            // Connect/Disconnect toggle, right-aligned under the
            // status chip.
            Spacer(Modifier.weight(1f))
            Switch(
                checked = isActiveConnection,
                onCheckedChange = onToggleConnection,
                modifier = Modifier.padding(end = 4.dp),
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = Color.White.copy(alpha = 0.35f),
                    uncheckedThumbColor = Color.White.copy(alpha = 0.6f),
                    uncheckedTrackColor = Color.White.copy(alpha = 0.15f),
                ),
            )
        }
        Spacer(Modifier.height(10.dp))

        if (statusSummary == "Pairing required") {
            PairingApprovalCard(pairingRequestId)
            Spacer(Modifier.height(10.dp))
        }

        // Actions row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            GatewayButton("Reconnect", Color.White.copy(alpha = 0.12f), Color.White, iconRes = R.drawable.ic_refresh) {
                onReconnect()
            }
            GatewayButton("Disconnect", Color.White.copy(alpha = 0.12f), Color.White, iconRes = R.drawable.ic_power) {
                onDisconnect()
            }
            GatewayButton("Rename", Color.White.copy(alpha = 0.12f), Color.White, iconRes = R.drawable.ic_tag) {
                onRename()
            }
        }
        Spacer(Modifier.height(14.dp))

        // Gateway details card
        GatewayCard(
            title = "Gateway",
            subtitle = gatewayUrl,
            status = statusSummary,
            statusColor = when {
                statusSummary == "Not connected" -> Color.White.copy(alpha = 0.55f)
                else -> Color.White
            },
            iconRes = R.drawable.ic_router,
            accentColor = Color.White,
        ) {
            GatewayButton("Edit", Color.White.copy(alpha = 0.12f), Color.White, Modifier.weight(1f), iconRes = R.drawable.ic_pencil_edit) {
                onEdit()
            }
            GatewayButton("Forget", Color.White.copy(alpha = 0.12f), Color.White, Modifier.weight(1f), iconRes = R.drawable.ic_delete) {
                onForget()
            }
        }
    }
}

@Composable
private fun GatewayCard(
    title: String,
    subtitle: String,
    status: String,
    statusColor: Color,
    iconRes: Int,
    accentColor: Color = Color.White,
    content: @Composable RowScope.() -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(20.dp))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(20.dp))
            .background(Color.White.copy(alpha = 0.08f))
            .padding(16.dp),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    modifier = Modifier
                        .size(38.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accentColor.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        painter = painterResource(iconRes),
                        contentDescription = null,
                        tint = accentColor,
                        modifier = Modifier.size(20.dp),
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = title,
                        color = Color.White,
                        maxLines = 1,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 16.sp,
                        ),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        color = Color.White.copy(alpha = 0.55f),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontSize = 12.sp,
                        ),
                    )
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .background(statusColor.copy(alpha = 0.18f))
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                ) {
                    Text(
                        text = status,
                        color = statusColor,
                        maxLines = 1,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 11.sp,
                        ),
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                content()
            }
        }
    }
}

@Composable
private fun GatewayButton(
    label: String,
    backgroundColor: Color,
    textColor: Color,
    modifier: Modifier = Modifier,
    iconRes: Int? = null,
    onClick: () -> Unit,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .background(backgroundColor)
            .clickable { onClick() }
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (iconRes != null) {
                Icon(
                    painter = painterResource(iconRes),
                    contentDescription = null,
                    tint = textColor,
                    modifier = Modifier.size(14.dp),
                )
                Spacer(Modifier.width(6.dp))
            }
            Text(
                text = label,
                color = textColor,
                style = TextStyle(
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 12.sp,
                ),
            )
        }
    }
}

@Composable
private fun GatewayField(
    label: String,
    value: String,
    placeholder: String,
    onValueChange: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = label,
            color = Color.White.copy(alpha = 0.65f),
            style = TextStyle(
                fontFamily = IslandSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 12.sp,
            ),
        )
        Spacer(Modifier.height(6.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(14.dp))
                .background(Color.White.copy(alpha = 0.10f))
                .padding(horizontal = 14.dp, vertical = 12.dp),
        ) {
            BasicTextField(
                value = value,
                onValueChange = onValueChange,
                singleLine = true,
                textStyle = TextStyle(
                    color = Color.White,
                    fontFamily = IslandSans,
                    fontSize = 14.sp,
                ),
                cursorBrush = SolidColor(Color.White),
                modifier = Modifier.fillMaxWidth(),
                decorationBox = { inner ->
                    Box {
                        if (value.isEmpty()) {
                            Text(
                                text = placeholder,
                                color = Color.White.copy(alpha = 0.35f),
                                style = TextStyle(
                                    fontFamily = IslandSans,
                                    fontSize = 14.sp,
                                ),
                            )
                        }
                        inner()
                    }
                },
            )
        }
    }
}

