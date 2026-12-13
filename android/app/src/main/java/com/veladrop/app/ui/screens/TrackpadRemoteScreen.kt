package com.veladrop.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Keyboard
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material.icons.rounded.TouchApp
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.VolumeDown
import androidx.compose.material.icons.rounded.VolumeOff
import androidx.compose.material.icons.rounded.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.net.ContinuityClient
import com.veladrop.app.protocol.ContinuityInputEvent
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.haptics.VelaHaptics
import com.veladrop.app.ui.theme.HmosTheme
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Full monochrome Cool Slate-Obsidian Wireless Trackpad, Keyboard & Media Remote (Milestone 10.6b).
 * Zero video stream, zero idle background overhead when closed.
 */
@Composable
fun TrackpadRemoteScreen(
    target: DeviceRecord,
    continuityClient: ContinuityClient,
    haptics: VelaHaptics,
    onClose: () -> Unit,
) {
    val palette = HmosTheme.colors
    BackHandler(onBack = onClose)
    var sensitivity by remember { mutableFloatStateOf(1.45f) }
    var showKeyboardBar by remember { mutableStateOf(false) }
    var showSpeedBar by remember { mutableStateOf(false) }
    var typedText by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf<String?>(null) }

    val session = remember(target.deviceId) {
        continuityClient.openTrackpadSession(target) { err ->
            statusText = err
        }
    }
    DisposableEffect(session) {
        onDispose { session.close() }
    }

    fun sendKey(key: String, mods: List<String> = emptyList()) {
        haptics.hoverTick()
        statusText = null
        session.sendImmediate(ContinuityInputEvent(kind = "key", key = key, mods = mods))
    }

    fun sendMedia(action: String) {
        haptics.hoverTick()
        statusText = null
        session.sendImmediate(ContinuityInputEvent(kind = "media", media = action))
    }

    fun submitTypedText() {
        val text = typedText
        if (text.isEmpty()) return
        haptics.hoverTick()
        statusText = null
        session.sendImmediate(ContinuityInputEvent(kind = "text", text = text))
        typedText = ""
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding()
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Slim Header bar
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                modifier = Modifier.weight(1f),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(palette.card)
                        .border(0.8.dp, palette.hairline, RoundedCornerShape(10.dp)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.TouchApp,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Trackpad",
                        color = palette.textPrimary,
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = statusText ?: target.name,
                        color = palette.textSecondary,
                        fontSize = 11.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                RemoteIconPill(
                    icon = Icons.Rounded.Keyboard,
                    contentDesc = "Keyboard",
                    active = showKeyboardBar,
                    onClick = { showKeyboardBar = !showKeyboardBar },
                )
                RemoteIconPill(
                    icon = Icons.Rounded.Tune,
                    contentDesc = "Pointer Speed",
                    active = showSpeedBar,
                    onClick = { showSpeedBar = !showSpeedBar },
                )
                RemoteIconPill(
                    icon = Icons.Rounded.Lock,
                    contentDesc = "Lock PC",
                    active = false,
                    onClick = {
                        haptics.suctionThud()
                        session.sendImmediate(ContinuityInputEvent(kind = "lock"))
                    },
                )
                RemoteIconPill(
                    icon = Icons.Rounded.Close,
                    contentDesc = "Close",
                    active = false,
                    onClick = onClose,
                )
            }
        }

        // Thin non-intrusive Media strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(palette.card)
                .border(0.8.dp, palette.hairline, RoundedCornerShape(12.dp))
                .padding(horizontal = 6.dp, vertical = 3.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            MediaControlButton(Icons.Rounded.SkipPrevious, "Previous") { sendMedia("prev") }
            MediaControlButton(Icons.Rounded.PlayArrow, "Play/Pause") { sendMedia("play_pause") }
            MediaControlButton(Icons.Rounded.SkipNext, "Next") { sendMedia("next") }
            Box(
                modifier = Modifier
                    .width(1.dp)
                    .height(16.dp)
                    .background(palette.hairline),
            )
            MediaControlButton(Icons.Rounded.VolumeDown, "Vol -") { sendMedia("vol_down") }
            MediaControlButton(Icons.Rounded.VolumeOff, "Mute") { sendMedia("mute") }
            MediaControlButton(Icons.Rounded.VolumeUp, "Vol +") { sendMedia("vol_up") }
        }

        // Optional collapsible Speed bar (hidden by default to maximize thumb trackpad area)
        if (showSpeedBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(palette.card)
                    .border(0.8.dp, palette.hairline, RoundedCornerShape(12.dp))
                    .padding(horizontal = 12.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Speed ${(sensitivity * 100).roundToInt()}%",
                    color = palette.textSecondary,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                )
                Slider(
                    value = sensitivity,
                    onValueChange = { sensitivity = it },
                    valueRange = 0.6f..2.6f,
                    modifier = Modifier
                        .weight(1f)
                        .height(32.dp),
                    colors = SliderDefaults.colors(
                        thumbColor = palette.pearlBg,
                        activeTrackColor = palette.pearlBg,
                        inactiveTrackColor = palette.hairline,
                    ),
                )
            }
        }

        // Collapsible live text input bar
        if (showKeyboardBar) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(palette.pillSurface)
                    .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BasicTextField(
                    value = typedText,
                    onValueChange = { typedText = it },
                    singleLine = true,
                    textStyle = TextStyle(color = palette.textPrimary, fontSize = 14.sp),
                    cursorBrush = SolidColor(palette.textPrimary),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = { submitTypedText() }),
                    modifier = Modifier.weight(1f),
                    decorationBox = { inner ->
                        if (typedText.isEmpty()) {
                            Text(
                                text = "Type text to send to PC...",
                                color = palette.textMuted,
                                fontSize = 13.5.sp,
                            )
                        }
                        inner()
                    },
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(9.dp))
                        .background(palette.textPrimary)
                        .clickable { submitTypedText() },
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Send,
                        contentDescription = "Send text",
                        tint = palette.background,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
        }

        // Precision multi-touch trackpad surface
        var accumX = remember { 0f }
        var accumY = remember { 0f }
        var scrollAccumX = remember { 0f }
        var scrollAccumY = remember { 0f }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(22.dp))
                .background(palette.card)
                .border(1.dp, palette.quietGlassBorder, RoundedCornerShape(22.dp))
                .pointerInput(target.deviceId, sensitivity) {
                    awaitPointerEventScope {
                        var maxPointers = 0
                        var downAtMs = 0L
                        var totalTravel = 0f
                        var lastTapUpMs = 0L
                        var draggingLeft = false

                        while (true) {
                            val event = awaitPointerEvent()
                            val active = event.changes.filter { it.pressed }
                            val count = active.size

                            if (event.type == PointerEventType.Press && maxPointers == 0) {
                                downAtMs = System.currentTimeMillis()
                                totalTravel = 0f
                                maxPointers = count
                                accumX = 0f
                                accumY = 0f
                                scrollAccumX = 0f
                                scrollAccumY = 0f
                                if (count == 1 && (downAtMs - lastTapUpMs) in 1L..240L) {
                                    draggingLeft = true
                                    session.sendImmediate(
                                        ContinuityInputEvent(kind = "click", button = "left", action = "down"),
                                    )
                                }
                            } else if (count > maxPointers) {
                                maxPointers = count
                            }

                            if (event.type == PointerEventType.Move && count > 0) {
                                if (count == 1 && maxPointers == 1) {
                                    val c = active[0]
                                    val dx = c.position.x - c.previousPosition.x
                                    val dy = c.position.y - c.previousPosition.y
                                    val speed = hypot(dx.toDouble(), dy.toDouble()).toFloat()
                                    totalTravel += speed
                                    val accel = (1f + (speed / 28f).coerceAtMost(1.8f)) * sensitivity
                                    accumX += dx * accel
                                    accumY += dy * accel
                                    val ix = accumX.roundToInt()
                                    val iy = accumY.roundToInt()
                                    if (ix != 0 || iy != 0) {
                                        accumX -= ix
                                        accumY -= iy
                                        session.enqueueMove(ix, iy)
                                    }
                                    c.consume()
                                } else if (count >= 2) {
                                    var avgDx = 0f
                                    var avgDy = 0f
                                    for (c in active) {
                                        avgDx += c.position.x - c.previousPosition.x
                                        avgDy += c.position.y - c.previousPosition.y
                                        c.consume()
                                    }
                                    avgDx /= count
                                    avgDy /= count
                                    totalTravel += hypot(avgDx.toDouble(), avgDy.toDouble()).toFloat()
                                    scrollAccumX += avgDx * 2.2f
                                    scrollAccumY += avgDy * 3.0f
                                    val sx = scrollAccumX.roundToInt()
                                    val sy = scrollAccumY.roundToInt()
                                    if (abs(sx) >= 12 || abs(sy) >= 12) {
                                        scrollAccumX -= sx
                                        scrollAccumY -= sy
                                        // Natural scroll direction mapping to Win32 WHEEL_DELTA
                                        session.enqueueScroll(sx, sy)
                                    }
                                }
                            }

                            if (count == 0 && maxPointers > 0) {
                                val elapsed = System.currentTimeMillis() - downAtMs
                                if (draggingLeft) {
                                    draggingLeft = false
                                    session.sendImmediate(
                                        ContinuityInputEvent(kind = "click", button = "left", action = "up"),
                                    )
                                } else if (elapsed < 240L && totalTravel < 18f) {
                                    if (maxPointers >= 2) {
                                        haptics.hoverTick()
                                        session.sendImmediate(
                                            ContinuityInputEvent(kind = "click", button = "right", action = "tap"),
                                        )
                                    } else {
                                        haptics.hoverTick()
                                        lastTapUpMs = System.currentTimeMillis()
                                        session.sendImmediate(
                                            ContinuityInputEvent(kind = "click", button = "left", action = "tap"),
                                        )
                                    }
                                }
                                maxPointers = 0
                            }
                        }
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = "1-finger move or tap click",
                    color = palette.textMuted,
                    fontSize = 12.sp,
                )
                Text(
                    text = "2-finger scroll or tap right-click",
                    color = palette.textMuted,
                    fontSize = 11.sp,
                )
            }
        }

        // Physical Left / Right click buttons
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(palette.pillSurface)
                    .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(13.dp))
                    .clickable {
                        haptics.hoverTick()
                        session.sendImmediate(ContinuityInputEvent(kind = "click", button = "left", action = "tap"))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("Left Click", color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(42.dp)
                    .clip(RoundedCornerShape(13.dp))
                    .background(palette.pillSurface)
                    .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(13.dp))
                    .clickable {
                        haptics.hoverTick()
                        session.sendImmediate(ContinuityInputEvent(kind = "click", button = "right", action = "tap"))
                    },
                contentAlignment = Alignment.Center,
            ) {
                Text("Right Click", color = palette.textPrimary, fontSize = 12.5.sp, fontWeight = FontWeight.Medium)
            }
        }

        // Quick shortcut bar (horizontally scrollable, slim footer)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            ShortcutChip("Esc") { sendKey("escape") }
            ShortcutChip("Tab") { sendKey("tab") }
            ShortcutChip("Bksp") { sendKey("backspace") }
            ShortcutChip("Enter") { sendKey("enter") }
            ShortcutChip("Ctrl+C") { sendKey("c", listOf("ctrl")) }
            ShortcutChip("Ctrl+V") { sendKey("v", listOf("ctrl")) }
            ShortcutChip("Ctrl+Z") { sendKey("z", listOf("ctrl")) }
            ShortcutChip("Alt+Tab") { sendKey("tab", listOf("alt")) }
            ShortcutChip("Space") { sendKey("space") }
        }
    }
}

@Composable
private fun RemoteIconPill(
    icon: ImageVector,
    contentDesc: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) palette.pearlBg else palette.pillSurface)
            .border(0.8.dp, palette.hairline, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = if (active) palette.pearlInk else palette.textPrimary,
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun MediaControlButton(
    icon: ImageVector,
    contentDesc: String,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(9.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = contentDesc,
            tint = palette.textPrimary,
            modifier = Modifier.size(18.dp),
        )
    }
}

@Composable
private fun ShortcutChip(
    label: String,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(9.dp))
            .background(palette.pillSurface)
            .border(0.8.dp, palette.hairline, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 6.dp),
    ) {
        Text(
            text = label,
            color = palette.textPrimary,
            fontSize = 11.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
