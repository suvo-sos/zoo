package com.zoo.island

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.zoo.R
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.min

private val SheetEase = CubicBezierEasing(0.32f, 0.72f, 0f, 1f)
private val SheetBg = Color.Black
private val SheetFg = Color.White

/**
 * The shared bottom-sheet behavior carried over from Zoo Claw:
 * slide up 500ms / out 320ms with cubic-bezier(0.32,0.72,0,1),
 * grabber drag follows the finger downward only, dismiss past
 * 90dp else spring back. The sheet is only composed while
 * opening/open/closing (`contentVisible` gating) — a settled-closed
 * sheet must not linger invisibly at the bottom edge, where it
 * would block touches and flicker on window resizes. Slide starts
 * at exactly one sheet-height below the bottom edge, never a
 * hardcoded pixel guess.
 *
 * Zoo has no sheets yet; this stays as the scaffold the OpenClaw
 * sheets (chat input, task actions) will be built on.
 */
@Composable
internal fun BottomSheetScaffold(
    visible: Boolean,
    title: String,
    onClose: () -> Unit,
    onBack: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()
    // Display (screen) metrics, NOT LocalConfiguration: in the
    // overlay the configuration follows the window, which grows
    // when a sheet opens — a window-based width made the sheet
    // jump sideways mid-animation. Display metrics never change.
    val displayMetrics = LocalContext.current.resources.displayMetrics
    val sheetWidth = min(432f, displayMetrics.widthPixels / displayMetrics.density - 16f).dp

    val screenHeightPx = displayMetrics.heightPixels.toFloat()
    val offset = remember { Animatable(screenHeightPx) }
    var heightPx by remember { mutableStateOf(0f) }
    var contentVisible by remember { mutableStateOf(false) }
    // No visual dim (owner request from Zoo): the backdrop below is
    // a fully transparent tap-catcher only, so the page behind
    // stays bright and tapping outside still dismisses the sheet.
    val backdropAlpha by animateFloatAsState(
        targetValue = 0f,
        animationSpec = tween(350),
        label = "sheet-backdrop",
    )
    var dragY by remember { mutableStateOf(0f) }
    var dragActive by remember { mutableStateOf(false) }
    var slideJob by remember { mutableStateOf<Job?>(null) }
    val dismissThresholdPx = with(density) { 90.dp.toPx() }

    fun endDrag(dismiss: Boolean) {
        dragActive = false
        val from = dragY
        slideJob?.cancel()
        slideJob = scope.launch {
            // Snap offset to the drag distance BEFORE zeroing dragY:
            // zeroing first caused a one-frame jump (Zoo glitch fix).
            offset.snapTo(from)
            dragY = 0f
            if (dismiss) {
                onClose()
            } else {
                offset.animateTo(0f, tween(500, easing = SheetEase))
            }
        }
    }

    LaunchedEffect(visible) {
        slideJob?.cancel()
        slideJob = launch {
            if (visible) {
                contentVisible = true
                val startPx = withTimeoutOrNull(300) {
                    snapshotFlow { heightPx }.first { it > 0f }
                } ?: screenHeightPx
                offset.snapTo(minOf(startPx, screenHeightPx))
                offset.animateTo(0f, tween(500, easing = SheetEase))
            } else {
                offset.animateTo(
                    targetValue = if (heightPx > 0f) heightPx else screenHeightPx,
                    animationSpec = tween(320, easing = SheetEase),
                )
                contentVisible = false
            }
        }
    }

    Box(modifier.fillMaxSize()) {
        if (contentVisible) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = backdropAlpha))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                    ) { onClose() },
            )
        }

        if (contentVisible) {
            Column(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .width(sheetWidth)
                    .graphicsLayer { translationY = offset.value + dragY }
                    .onGloballyPositioned { heightPx = it.size.height.toFloat() }
                    .clip(RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp))
                    .background(SheetBg)
                    .navigationBarsPadding()
                    .imePadding()
                    .padding(start = 20.dp, end = 20.dp, top = 6.dp, bottom = 18.dp),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(28.dp)
                        .pointerInput(visible) {
                            detectVerticalDragGestures(
                                onDragStart = {
                                    if (visible) {
                                        slideJob?.cancel()
                                        dragActive = true
                                        dragY = offset.value
                                        scope.launch { offset.snapTo(0f) }
                                    }
                                },
                                onDragEnd = {
                                    if (dragActive) endDrag(dragY > dismissThresholdPx)
                                },
                                onDragCancel = {
                                    if (dragActive) endDrag(dragY > dismissThresholdPx)
                                },
                                onVerticalDrag = { change, amount ->
                                    if (dragActive) {
                                        change.consume()
                                        dragY = (dragY + amount).coerceAtLeast(0f)
                                    }
                                },
                            )
                        },
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        Modifier
                            .size(width = 40.dp, height = 5.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(SheetFg.copy(alpha = 0.32f)),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = title,
                        color = SheetFg,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 17.sp,
                        ),
                    )
                    Spacer(Modifier.weight(1f))
                    // Back/close on a big visible circle disc.
                    Box(
                        modifier = Modifier
                            .size(44.dp)
                            .clip(CircleShape)
                            .background(Color.White.copy(alpha = 0.12f))
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) { (onBack ?: onClose)() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_arrow_left),
                            contentDescription = "Back",
                            tint = SheetFg,
                            modifier = Modifier.size(22.dp),
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                content()
            }
        }
    }
}
