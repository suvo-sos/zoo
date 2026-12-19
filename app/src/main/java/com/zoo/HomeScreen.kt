package com.zoo

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.zoo.island.IslandPrefs
import com.zoo.island.IslandSans
import com.zoo.island.loadIslandBackgroundBitmap
import com.zoo.island.IslandMono
import com.zoo.openclaw.OpenClawClient
import com.zoo.openclaw.OpenClawConnectionState
import com.zoo.openclaw.OpenClawPrefs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Zoo's main page. The island lives above it (in-app, or the
 * accessibility overlay when that is running); this page only
 * holds the OpenClaw placeholder card, the island-everywhere
 * toggle, and the island appearance settings carried over from
 * Zoo Claw (position/size steppers, background photo).
 */
@Composable
fun HomeScreen(
    modifier: Modifier = Modifier,
    overlayEnabled: Boolean = false,
    onToggleOverlay: (Boolean) -> Unit = {},
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(ZooBg),
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = stableStatusBarTopPadding())
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp),
        ) {
            BrandHeader()
            Spacer(Modifier.height(28.dp))

            SectionLabel("Connection")
            Spacer(Modifier.height(10.dp))
            OpenClawCard()

            Spacer(Modifier.height(24.dp))
            SectionLabel("Island")
            Spacer(Modifier.height(10.dp))
            IslandEverywhereCard(
                overlayEnabled = overlayEnabled,
                onToggleOverlay = onToggleOverlay,
            )
            Spacer(Modifier.height(12.dp))
            IslandSettingsCard()
            Spacer(Modifier.height(12.dp))
            IslandBackgroundCard()
            Spacer(Modifier.height(32.dp))
        }
    }
}

@Composable
private fun BrandHeader() {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 28.dp, start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_zoo_mark),
                contentDescription = null,
                tint = Color.White,
                modifier = Modifier.size(26.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column {
            Text(
                text = "Zoo",
                style = TextStyle(
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.5).sp,
                ),
                color = ZooInk,
            )
            Text(
                text = "Control OpenClaw from your island",
                style = TextStyle(
                    fontSize = 13.sp,
                    fontFamily = IslandSans,
                    fontWeight = FontWeight.Medium,
                ),
                color = ZooInk.copy(alpha = 0.55f),
            )
        }
    }
}

@Composable
private fun SectionLabel(text: String) {
    Text(
        text = text,
        style = TextStyle(
            fontFamily = IslandSans,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
        ),
        color = ZooInk.copy(alpha = 0.45f),
        modifier = Modifier.padding(start = 4.dp),
    )
}

@Composable
private fun OpenClawCard() {
    val context = LocalContext.current
    val url by OpenClawPrefs.url.collectAsStateWithLifecycle()
    val token by OpenClawPrefs.token.collectAsStateWithLifecycle()
    val connectionState by OpenClawClient.state.collectAsStateWithLifecycle()
    var tokenVisible by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }

    val isConnected = connectionState is OpenClawConnectionState.Connected
    val isBusy = connectionState is OpenClawConnectionState.Connecting ||
        connectionState is OpenClawConnectionState.AwaitingPairing
    val awaitingRequestId = (connectionState as? OpenClawConnectionState.AwaitingPairing)?.requestId

    val statusText = when (val s = connectionState) {
        is OpenClawConnectionState.Connected ->
            if (s.serverVersion.isNotEmpty()) "Connected · gateway ${s.serverVersion}" else "Connected"
        is OpenClawConnectionState.Connecting -> "Connecting…"
        is OpenClawConnectionState.AwaitingPairing -> "Waiting for approval"
        is OpenClawConnectionState.Failed -> s.message
        is OpenClawConnectionState.Disconnected -> "Not connected"
    }
    val statusDot = when (connectionState) {
        is OpenClawConnectionState.Connected -> Color(0xFF30D158)
        is OpenClawConnectionState.Connecting,
        is OpenClawConnectionState.AwaitingPairing -> Color(0xFFFFD60A)
        is OpenClawConnectionState.Failed -> Color(0xFFFF453A)
        is OpenClawConnectionState.Disconnected -> Color.White.copy(alpha = 0.35f)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(28.dp))
            .background(Color(0xFF111111))
            .border(1.dp, Color.White.copy(alpha = 0.08f), RoundedCornerShape(28.dp))
            .padding(horizontal = 20.dp, vertical = 20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Connect to OpenClaw",
                    color = Color.White,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                    ),
                )
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "Link this device to your gateway to chat from the island.",
                    color = Color.White.copy(alpha = 0.6f),
                    style = TextStyle(fontFamily = IslandSans, fontSize = 13.sp, lineHeight = 18.sp),
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(statusDot.copy(alpha = 0.16f))
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(statusDot))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = when (connectionState) {
                            is OpenClawConnectionState.Connected -> "Online"
                            is OpenClawConnectionState.Connecting -> "Connecting"
                            is OpenClawConnectionState.AwaitingPairing -> "Approve"
                            is OpenClawConnectionState.Failed -> "Error"
                            is OpenClawConnectionState.Disconnected -> "Offline"
                        },
                        color = Color.White.copy(alpha = 0.9f),
                        style = TextStyle(fontFamily = IslandSans, fontWeight = FontWeight.SemiBold, fontSize = 11.sp),
                    )
                }
            }
        }

        Spacer(Modifier.height(16.dp))

        // Status detail
        Text(
            text = statusText,
            color = when (connectionState) {
                is OpenClawConnectionState.Failed -> Color(0xFFFF8A80)
                else -> Color.White.copy(alpha = 0.78f)
            },
            style = TextStyle(fontFamily = IslandSans, fontSize = 13.sp, lineHeight = 18.sp),
        )

        Spacer(Modifier.height(16.dp))

        // Connection fields (show when not connected, or when user expands)
        val showFields = !isConnected || showDetails
        if (isConnected && !showDetails) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(Color.White.copy(alpha = 0.06f))
                    .clickable { showDetails = true }
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Gateway",
                        color = Color.White.copy(alpha = 0.5f),
                        style = TextStyle(fontFamily = IslandSans, fontSize = 11.sp),
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = url.ifEmpty { OpenClawPrefs.DEFAULT_URL },
                        color = Color.White.copy(alpha = 0.9f),
                        maxLines = 1,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                        style = TextStyle(fontFamily = IslandMono, fontSize = 12.sp),
                    )
                }
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Edit",
                    color = Color.White.copy(alpha = 0.7f),
                    style = TextStyle(fontFamily = IslandSans, fontWeight = FontWeight.SemiBold, fontSize = 12.sp),
                )
            }
        } else {
            if (isConnected) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Text(
                        text = "Hide details",
                        color = Color.White.copy(alpha = 0.6f),
                        style = TextStyle(fontFamily = IslandSans, fontSize = 12.sp),
                        modifier = Modifier
                            .clip(RoundedCornerShape(8.dp))
                            .clickable { showDetails = false }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
                Spacer(Modifier.height(6.dp))
            }
            Text(
                text = "Gateway URL",
                color = Color.White.copy(alpha = 0.65f),
                style = TextStyle(fontFamily = IslandSans, fontSize = 12.sp),
            )
            Spacer(Modifier.height(6.dp))
            ConnectionField(
                value = url,
                onValueChange = { OpenClawPrefs.setUrl(context, it) },
                placeholder = "ws://<your-mac-ip>:18789",
            )
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "Gateway token",
                    color = Color.White.copy(alpha = 0.65f),
                    style = TextStyle(fontFamily = IslandSans, fontSize = 12.sp),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = if (tokenVisible) "Hide" else "Show",
                    color = Color.White.copy(alpha = 0.7f),
                    style = TextStyle(fontFamily = IslandSans, fontWeight = FontWeight.SemiBold, fontSize = 12.sp),
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { tokenVisible = !tokenVisible }
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
            Spacer(Modifier.height(6.dp))
            ConnectionField(
                value = token,
                onValueChange = { OpenClawPrefs.setToken(context, it) },
                placeholder = "Paste the token from your Mac",
                password = !tokenVisible,
            )
        }

        Spacer(Modifier.height(16.dp))

        // Primary action
        if (isConnected) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                ActionPill(
                    text = "Disconnect",
                    filled = false,
                    enabled = true,
                    onClick = { OpenClawClient.disconnect() },
                )
                ActionPill(
                    text = "Reconnect",
                    filled = true,
                    enabled = true,
                    onClick = { OpenClawClient.reconnect(context) },
                )
            }
        } else {
            ActionPill(
                text = when (connectionState) {
                    is OpenClawConnectionState.Connecting -> "Connecting…"
                    is OpenClawConnectionState.AwaitingPairing -> "Waiting for approval…"
                    else -> "Connect"
                },
                filled = true,
                enabled = !isBusy && url.isNotBlank(),
                onClick = { OpenClawClient.connect(context) },
                modifier = Modifier.fillMaxWidth(),
            )
            if (isBusy) {
                Spacer(Modifier.height(10.dp))
                ActionPill(
                    text = "Cancel",
                    filled = false,
                    enabled = true,
                    onClick = { OpenClawClient.disconnect() },
                )
            }
        }

        // Always show pairing guidance while approval is pending.
        // Some gateway versions omit the request ID, which used to
        // hide this entire section and leave the user stuck.
        if (connectionState is OpenClawConnectionState.AwaitingPairing) {
            Spacer(Modifier.height(14.dp))
            PairingApprovalCard(awaitingRequestId)
        } else if (!isConnected && !isBusy) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = "First time? Tap Connect, then approve this device on your Mac when asked.",
                color = Color.White.copy(alpha = 0.5f),
                style = TextStyle(fontFamily = IslandSans, fontSize = 12.sp, lineHeight = 17.sp),
            )
        }

        Spacer(Modifier.height(16.dp))
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(Color.White.copy(alpha = 0.08f)),
        )
        Spacer(Modifier.height(12.dp))
        PingMonitor(url = url)
    }
}

@Composable
internal fun PairingApprovalCard(requestId: String?) {
    val context = LocalContext.current
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val approveCommand = requestId?.takeIf { it.isNotBlank() }
        ?.let { "openclaw devices approve $it" }
    val commandToCopy = approveCommand ?: "openclaw devices list"

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(Color(0xFFFFD60A).copy(alpha = 0.12f))
            .border(1.dp, Color(0xFFFFD60A).copy(alpha = 0.25f), RoundedCornerShape(16.dp))
            .padding(14.dp),
    ) {
        Text(
            text = "Approve this device on your Mac",
            color = Color(0xFFFFE082),
            style = TextStyle(fontFamily = IslandSans, fontWeight = FontWeight.SemiBold, fontSize = 13.sp),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = if (approveCommand != null) {
                "Run this command in Terminal. Zoo will reconnect automatically:"
            } else {
                "Zoo is waiting, but the Gateway did not send an approval ID. Run this on your Mac to find the pending request:"
            },
            color = Color.White.copy(alpha = 0.7f),
            style = TextStyle(fontFamily = IslandSans, fontSize = 12.sp, lineHeight = 17.sp),
        )
        Spacer(Modifier.height(8.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(10.dp))
                .background(Color.Black.copy(alpha = 0.35f))
                .clickable {
                    clipboard.setText(androidx.compose.ui.text.AnnotatedString(commandToCopy))
                    android.widget.Toast.makeText(context, "Command copied", android.widget.Toast.LENGTH_SHORT).show()
                }
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = commandToCopy,
                color = Color.White.copy(alpha = 0.92f),
                style = TextStyle(fontFamily = IslandMono, fontSize = 11.sp, lineHeight = 16.sp),
                modifier = Modifier.weight(1f),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "Copy",
                color = Color(0xFFFFD60A),
                style = TextStyle(fontFamily = IslandSans, fontWeight = FontWeight.SemiBold, fontSize = 12.sp),
            )
        }
        if (approveCommand == null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = "If Zoo is listed under Pending, run `openclaw devices approve <requestId>`. If there is no pending request, tap Reconnect.",
                color = Color.White.copy(alpha = 0.62f),
                style = TextStyle(fontFamily = IslandSans, fontSize = 11.sp, lineHeight = 16.sp),
            )
        }
    }
}

@Composable
private fun ActionPill(
    text: String,
    filled: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(999.dp))
            .then(
                if (filled) {
                    Modifier.background(Color.White.copy(alpha = if (enabled) 1f else 0.35f))
                } else {
                    Modifier.border(1.dp, Color.White.copy(alpha = 0.25f), RoundedCornerShape(999.dp))
                },
            )
            .clickable(enabled = enabled) { onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = text,
            color = if (filled) Color.Black else Color.White.copy(alpha = if (enabled) 1f else 0.4f),
            style = TextStyle(
                fontFamily = IslandSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            ),
        )
    }
}

/** TCP connect latency to the gateway host, in ms (null = timeout/unreachable). */
private suspend fun measureGatewayPingMs(url: String): Int? = withContext(Dispatchers.IO) {
    try {
        val uri = URI(url)
        val host = uri.host ?: return@withContext null
        val port = if (uri.port > 0) {
            uri.port
        } else if (uri.scheme == "wss") {
            443
        } else {
            18789
        }
        val start = System.nanoTime()
        Socket().use { it.connect(InetSocketAddress(host, port), 1_500) }
        ((System.nanoTime() - start) / 1_000_000).toInt()
    } catch (_: Exception) {
        null
    }
}

/**
 * Live ping monitor for the connection card's bottom-left: the
 * latest TCP connect latency plus a stock-chart-style sparkline
 * of the last ~2 minutes (one sample every 2s, gaps on timeouts).
 */
@Composable
private fun PingMonitor(url: String) {
    var samples by remember(url) { mutableStateOf<List<Int?>>(emptyList()) }
    LaunchedEffect(url) {
        samples = emptyList()
        while (true) {
            val ms = measureGatewayPingMs(url)
            samples = (samples + ms).takeLast(60)
            delay(2_000)
        }
    }
    val last = samples.lastOrNull()
    val pingColor = when {
        last == null -> Color(0xFFFF453A)
        last < 80 -> Color(0xFF30D158)
        last < 250 -> Color(0xFFFFD60A)
        else -> Color(0xFFFF453A)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
        Column {
            Text(
                text = "Ping",
                color = Color.White.copy(alpha = 0.55f),
                style = TextStyle(fontFamily = IslandSans, fontSize = 11.sp),
            )
            Text(
                text = when {
                    samples.isEmpty() -> "…"
                    last != null -> "$last ms"
                    else -> "timeout"
                },
                color = pingColor,
                style = TextStyle(
                    fontFamily = IslandMono,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 13.sp,
                ),
            )
        }
        Spacer(Modifier.width(12.dp))
        Canvas(
            Modifier
                .width(150.dp)
                .height(36.dp),
        ) {
            val values = samples.filterNotNull()
            if (values.isEmpty()) {
                drawLine(
                    color = Color.White.copy(alpha = 0.25f),
                    start = Offset(0f, size.height / 2f),
                    end = Offset(size.width, size.height / 2f),
                    strokeWidth = 1.5.dp.toPx(),
                )
                return@Canvas
            }
            val minMs = values.min().toFloat()
            val maxMs = values.max().toFloat()
            val range = maxOf(maxMs - minMs, 20f)
            fun point(index: Int, ms: Int): Offset {
                val x = if (samples.size <= 1) {
                    size.width / 2f
                } else {
                    size.width * index / (samples.size - 1).toFloat()
                }
                val y = size.height - (ms - minMs) / range * (size.height - 6.dp.toPx()) - 3.dp.toPx()
                return Offset(x, y.coerceIn(2.dp.toPx(), size.height - 2.dp.toPx()))
            }
            // Filled area under successful runs.
            var runStart = -1
            fun flushRun(endExclusive: Int) {
                if (runStart < 0 || endExclusive - runStart < 2) return
                val fill = Path()
                for (i in runStart until endExclusive) {
                    val ms = samples[i] ?: continue
                    val p = point(i, ms)
                    if (i == runStart) fill.moveTo(p.x, p.y) else fill.lineTo(p.x, p.y)
                }
                val lastPoint = point(endExclusive - 1, samples[endExclusive - 1]!!)
                fill.lineTo(lastPoint.x, size.height)
                fill.lineTo(point(runStart, samples[runStart]!!).x, size.height)
                fill.close()
                drawPath(fill, pingColor.copy(alpha = 0.15f))
                for (i in runStart until endExclusive - 1) {
                    val a = samples[i] ?: continue
                    val b = samples[i + 1] ?: continue
                    drawLine(
                        color = pingColor,
                        start = point(i, a),
                        end = point(i + 1, b),
                        strokeWidth = 1.8.dp.toPx(),
                    )
                }
            }
            for (i in samples.indices) {
                if (samples[i] == null) {
                    flushRun(i)
                    runStart = -1
                } else if (runStart < 0) {
                    runStart = i
                }
            }
            flushRun(samples.size)
            val lastIndex = samples.indexOfLast { it != null }
            if (lastIndex >= 0) {
                drawCircle(
                    color = pingColor,
                    radius = 3.dp.toPx(),
                    center = point(lastIndex, samples[lastIndex]!!),
                )
            }
        }
    }
}

@Composable
private fun ConnectionField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    password: Boolean = false,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(Color.White.copy(alpha = 0.12f))
            .padding(horizontal = 12.dp, vertical = 10.dp),
    ) {
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            singleLine = true,
            visualTransformation = if (password) {
                PasswordVisualTransformation()
            } else {
                VisualTransformation.None
            },
            textStyle = TextStyle(
                color = Color.White,
                fontFamily = IslandMono,
                fontSize = 13.sp,
            ),
            cursorBrush = SolidColor(Color.White),
            modifier = Modifier.fillMaxWidth(),
            decorationBox = { inner ->
                Box {
                    if (value.isEmpty()) {
                        Text(
                            text = placeholder,
                            color = Color.White.copy(alpha = 0.45f),
                            style = TextStyle(
                                fontFamily = IslandMono,
                                fontSize = 13.sp,
                            ),
                        )
                    }
                    inner()
                }
            },
        )
    }
}

@Composable
private fun IslandEverywhereCard(
    overlayEnabled: Boolean,
    onToggleOverlay: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White)
            .border(1.dp, Color.Black.copy(alpha = 0.07f), RoundedCornerShape(24.dp))
            .padding(horizontal = 18.dp, vertical = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(42.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Color.Black.copy(alpha = 0.05f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_island_pill),
                contentDescription = null,
                tint = ZooInk,
                modifier = Modifier.size(24.dp),
            )
        }
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Show over other apps",
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.SemiBold),
                color = ZooInk,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = "Keep the island visible everywhere. Needs Accessibility access.",
                style = MaterialTheme.typography.bodySmall,
                color = ZooInk.copy(alpha = 0.58f),
                lineHeight = 18.sp,
            )
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = overlayEnabled,
            onCheckedChange = onToggleOverlay,
            colors = SwitchDefaults.colors(
                checkedTrackColor = Color.Black,
                checkedThumbColor = Color.White,
                checkedBorderColor = Color.Transparent,
                uncheckedTrackColor = Color.Black.copy(alpha = 0.12f),
                uncheckedThumbColor = Color.White,
                uncheckedBorderColor = Color.Black.copy(alpha = 0.15f),
            ),
        )
    }
}

/**
 * Island geometry settings, carried over unchanged from Zoo Claw:
 * always open, one full-width stepper row per setting (tap −/+,
 * 1dp/0.01× per tap), presets Small/Default/Large, Auto where
 * applicable. Writes use `apply()` in IslandPrefs, so adjusting
 * never blocks the main thread.
 */
@Composable
private fun IslandSettingsCard() {
    val context = LocalContext.current
    val configuration = LocalConfiguration.current
    val topOffset by IslandPrefs.topOffsetDp.collectAsStateWithLifecycle()
    val xOffset by IslandPrefs.xOffsetDp.collectAsStateWithLifecycle()
    val width by IslandPrefs.widthDp.collectAsStateWithLifecycle()
    val scale by IslandPrefs.scale.collectAsStateWithLifecycle()
    val heightScale by IslandPrefs.heightScale.collectAsStateWithLifecycle()
    val radius by IslandPrefs.radiusDp.collectAsStateWithLifecycle()

    val autoWidth = min(432f, configuration.screenWidthDp - 32f)
    // Steppers step from the Auto dock (5dp from the top).
    val autoTopOffset = IslandPrefs.autoTopOffsetDp()
    var expanded by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White)
            .border(1.dp, Color.Black.copy(alpha = 0.07f), RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { expanded = !expanded }
                .padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Position & size",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = ZooInk,
                )
                if (!expanded) {
                    Text(
                        text = "Adjust where the island sits and how big it is",
                        style = MaterialTheme.typography.bodySmall,
                        color = ZooInk.copy(alpha = 0.55f),
                    )
                }
            }
            TextButton(onClick = { IslandPrefs.reset(context) }) {
                Text("Reset", color = Color.Black, style = MaterialTheme.typography.bodySmall)
            }
            Icon(
                painter = painterResource(R.drawable.ic_chevron_down),
                contentDescription = if (expanded) "Collapse" else "Expand",
                tint = ZooInk.copy(alpha = 0.6f),
                modifier = Modifier
                    .size(18.dp)
                    .graphicsLayer { rotationZ = if (expanded) 180f else 0f },
            )
        }

        if (expanded) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                listOf("Small", "Default", "Large").forEach { preset ->
                    Box(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.Black.copy(alpha = 0.06f))
                            .clickable {
                                when (preset) {
                                    "Small" -> {
                                        IslandPrefs.setWidth(context, 300f)
                                        IslandPrefs.setHeightScale(context, 0.85f)
                                        IslandPrefs.setScale(context, 0.9f)
                                    }
                                    "Large" -> {
                                        IslandPrefs.setWidth(context, 420f)
                                        IslandPrefs.setHeightScale(context, 1.1f)
                                        IslandPrefs.setScale(context, 1.05f)
                                    }
                                    else -> {
                                        IslandPrefs.setWidth(context, null)
                                        IslandPrefs.setHeightScale(context, 1f)
                                        IslandPrefs.setScale(context, 1f)
                                    }
                                }
                            }
                            .padding(horizontal = 12.dp, vertical = 7.dp),
                    ) {
                        Text(
                            text = preset,
                            color = ZooInk,
                            style = TextStyle(
                                fontFamily = IslandSans,
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                            ),
                        )
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
            Column(modifier = Modifier.fillMaxWidth().padding(top = 4.dp)) {
                GeometryStepper(
                    label = "Distance from top",
                    valueText = topOffset?.let { "${it.roundToInt()}dp" } ?: "Auto",
                    onMinus = {
                        IslandPrefs.setTopOffset(
                            context,
                            ((topOffset ?: autoTopOffset) - 1f).coerceIn(IslandPrefs.TOP_MIN, IslandPrefs.TOP_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setTopOffset(
                            context,
                            ((topOffset ?: autoTopOffset) + 1f).coerceIn(IslandPrefs.TOP_MIN, IslandPrefs.TOP_MAX),
                        )
                    },
                    onAuto = if (topOffset != null) {
                        { IslandPrefs.setTopOffset(context, null) }
                    } else {
                        null
                    },
                )
                GeometryDivider()
                GeometryStepper(
                    label = "Side position",
                    valueText = when {
                        xOffset > 0.5f -> "+${xOffset.roundToInt()}dp"
                        xOffset < -0.5f -> "${xOffset.roundToInt()}dp"
                        else -> "0dp"
                    },
                    onMinus = {
                        IslandPrefs.setXOffset(
                            context,
                            (xOffset - 1f).coerceIn(IslandPrefs.SIDE_MIN, IslandPrefs.SIDE_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setXOffset(
                            context,
                            (xOffset + 1f).coerceIn(IslandPrefs.SIDE_MIN, IslandPrefs.SIDE_MAX),
                        )
                    },
                )
                GeometryDivider()
                GeometryStepper(
                    label = "Width",
                    valueText = width?.let { "${it.roundToInt()}dp" } ?: "Auto",
                    onMinus = {
                        IslandPrefs.setWidth(
                            context,
                            ((width ?: autoWidth) - 1f).coerceIn(IslandPrefs.WIDTH_MIN, IslandPrefs.WIDTH_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setWidth(
                            context,
                            ((width ?: autoWidth) + 1f).coerceIn(IslandPrefs.WIDTH_MIN, IslandPrefs.WIDTH_MAX),
                        )
                    },
                    onAuto = if (width != null) {
                        { IslandPrefs.setWidth(context, null) }
                    } else {
                        null
                    },
                )
                GeometryDivider()
                GeometryStepper(
                    label = "Height",
                    valueText = String.format(java.util.Locale.US, "%.2f×", heightScale),
                    onMinus = {
                        IslandPrefs.setHeightScale(
                            context,
                            (heightScale - 0.01f).coerceIn(IslandPrefs.HEIGHT_MIN, IslandPrefs.HEIGHT_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setHeightScale(
                            context,
                            (heightScale + 0.01f).coerceIn(IslandPrefs.HEIGHT_MIN, IslandPrefs.HEIGHT_MAX),
                        )
                    },
                )
                GeometryDivider()
                GeometryStepper(
                    label = "Overall size",
                    valueText = String.format(java.util.Locale.US, "%.2f×", scale),
                    onMinus = {
                        IslandPrefs.setScale(
                            context,
                            (scale - 0.01f).coerceIn(IslandPrefs.SCALE_MIN, IslandPrefs.SCALE_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setScale(
                            context,
                            (scale + 0.01f).coerceIn(IslandPrefs.SCALE_MIN, IslandPrefs.SCALE_MAX),
                        )
                    },
                )
                GeometryDivider()
                GeometryStepper(
                    label = "Corner radius",
                    valueText = radius?.let { "${it.roundToInt()}dp" } ?: "Auto",
                    onMinus = {
                        IslandPrefs.setRadius(
                            context,
                            ((radius ?: 32f) - 1f).coerceIn(IslandPrefs.RADIUS_MIN, IslandPrefs.RADIUS_MAX),
                        )
                    },
                    onPlus = {
                        IslandPrefs.setRadius(
                            context,
                            ((radius ?: 32f) + 1f).coerceIn(IslandPrefs.RADIUS_MIN, IslandPrefs.RADIUS_MAX),
                        )
                    },
                    onAuto = if (radius != null) {
                        { IslandPrefs.setRadius(context, null) }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

/**
 * Island expanded-face background photo: pick any image from the
 * device; it fills the expanded island behind a dark scrim.
 * Chosen here in the Zoo app; the island reads the persisted URI
 * in both in-app and overlay instances.
 */
@Composable
private fun IslandBackgroundCard() {
    val context = LocalContext.current
    val backgroundUri by IslandPrefs.backgroundUri.collectAsStateWithLifecycle()
    var preview by remember(backgroundUri) {
        mutableStateOf<ImageBitmap?>(null)
    }
    LaunchedEffect(backgroundUri) {
        preview = backgroundUri?.let { uri ->
            loadIslandBackgroundBitmap(context, uri, maxDimPx = 160)
        }
    }
    val picker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        if (uri != null) {
            // Persistable grant so the photo survives reboot.
            runCatching {
                context.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            }
            IslandPrefs.setBackgroundUri(context, uri.toString())
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Color.White)
            .border(1.dp, Color.Black.copy(alpha = 0.07f), RoundedCornerShape(24.dp))
            .padding(horizontal = 16.dp, vertical = 16.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Island background",
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = ZooInk,
                )
                Spacer(Modifier.height(2.dp))
                Text(
                    text = "Pick a photo for the expanded island",
                    style = MaterialTheme.typography.bodySmall,
                    color = ZooInk.copy(alpha = 0.58f),
                )
            }
            if (preview != null) {
                Image(
                    bitmap = preview!!,
                    contentDescription = "Background preview",
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp)),
                    contentScale = ContentScale.Crop,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black)
                    .clickable { picker.launch(arrayOf("image/*")) }
                    .padding(horizontal = 16.dp, vertical = 10.dp),
            ) {
                Text(
                    text = if (backgroundUri == null) "Choose image" else "Change image",
                    color = Color.White,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 13.sp,
                    ),
                )
            }
            if (backgroundUri != null) {
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(999.dp))
                        .border(1.dp, Color.Black.copy(alpha = 0.15f), RoundedCornerShape(999.dp))
                        .clickable { IslandPrefs.setBackgroundUri(context, null) }
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Remove",
                        color = ZooInk,
                        style = TextStyle(
                            fontFamily = IslandSans,
                            fontWeight = FontWeight.SemiBold,
                            fontSize = 13.sp,
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun GeometryDivider() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(1.dp)
            .background(Color.Black.copy(alpha = 0.07f)),
    )
}

/**
 * One island-geometry row: label on the left, a − / value / +
 * stepper on the right. Each tap applies exactly one change —
 * no drag stream, so the island never recomposes in a burst
 * while a finger moves.
 */
@Composable
private fun GeometryStepper(
    label: String,
    valueText: String,
    onMinus: () -> Unit,
    onPlus: () -> Unit,
    onAuto: (() -> Unit)? = null,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = ZooInk,
            modifier = Modifier.weight(1f),
        )
        if (onAuto != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(Color.Black.copy(alpha = 0.06f))
                    .clickable { onAuto() }
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            ) {
                Text(
                    text = "Auto",
                    color = Color.Black,
                    style = TextStyle(
                        fontFamily = IslandSans,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 12.sp,
                    ),
                )
            }
            Spacer(Modifier.width(10.dp))
        }
        StepperButton("−", onMinus)
        Text(
            text = valueText,
            color = ZooInk,
            textAlign = TextAlign.Center,
            style = TextStyle(
                fontFamily = IslandSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 14.sp,
            ),
            modifier = Modifier.width(72.dp),
        )
        StepperButton("+", onPlus)
    }
}

@Composable
private fun StepperButton(symbol: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(42.dp)
            .clip(CircleShape)
            .background(Color.Black)
            .clickable { onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = symbol,
            color = Color.White,
            style = TextStyle(
                fontFamily = IslandSans,
                fontWeight = FontWeight.SemiBold,
                fontSize = 20.sp,
            ),
        )
    }
}
