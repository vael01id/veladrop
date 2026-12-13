package com.veladrop.app.ui.screens

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import android.graphics.Path as AndroidPath
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Draw
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.theme.HmosTheme
import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min

data class SketchStroke(
    val points: List<Offset>,
    val color: Color,
    val widthPx: Float,
)

/**
 * Continuity Sketch & Signature-to-PC (Milestone 10.3).
 * Pure Compose Canvas -> exports tightly cropped transparent PNG directly to PC clipboard & Save Folder.
 */
@Composable
fun ContinuitySketchScreen(
    target: DeviceRecord,
    sending: Boolean,
    errorText: String?,
    onSendPng: (ByteArray) -> Unit,
    onClose: () -> Unit,
) {
    val palette = HmosTheme.colors
    val strokes = remember { mutableStateListOf<SketchStroke>() }
    val activePoints = remember { mutableStateListOf<Offset>() }
    var useBlackInk by remember { mutableStateOf(true) }
    var strokeTier by remember { mutableIntStateOf(1) } // 0=Fine, 1=Medium, 2=Bold
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var densityScale by remember { mutableFloatStateOf(3f) }

    val activeInkColor = if (useBlackInk) Color(0xFF090B0F) else Color(0xFFF1F5F9)
    val previewSurfaceBg = if (useBlackInk) Color(0xFFF1F5F9) else Color(0xFF11141B)
    val guideLineColor = if (useBlackInk) Color(0x22090B0F) else Color(0x22E2E8F0)
    val strokeWidthDp = when (strokeTier) {
        0 -> 3.0f
        2 -> 9.0f
        else -> 5.5f
    }
    val hasInk = strokes.isNotEmpty() || activePoints.isNotEmpty()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        // Minimal Header
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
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
                        imageVector = Icons.Rounded.Draw,
                        contentDescription = null,
                        tint = palette.textPrimary,
                        modifier = Modifier.size(17.dp),
                    )
                }
                Column {
                    Text(
                        text = "Sketch",
                        color = palette.textPrimary,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "To ${target.name}",
                        color = palette.textSecondary,
                        fontSize = 11.5.sp,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.card)
                    .border(0.8.dp, palette.hairline, RoundedCornerShape(10.dp))
                    .clickable(onClick = onClose),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close",
                    tint = palette.textPrimary,
                    modifier = Modifier.size(17.dp),
                )
            }
        }

        // Drawing canvas
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(previewSurfaceBg)
                .border(1.dp, palette.quietGlassBorder, RoundedCornerShape(20.dp))
                .onSizeChanged { canvasSize = it },
        ) {
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(useBlackInk, strokeTier) {
                        densityScale = density
                        detectDragGestures(
                            onDragStart = { start ->
                                activePoints.clear()
                                activePoints.add(start)
                            },
                            onDrag = { change, _ ->
                                change.consume()
                                activePoints.add(change.position)
                            },
                            onDragEnd = {
                                if (activePoints.isNotEmpty()) {
                                    strokes.add(
                                        SketchStroke(
                                            points = activePoints.toList(),
                                            color = activeInkColor,
                                            widthPx = strokeWidthDp * densityScale,
                                        ),
                                    )
                                    activePoints.clear()
                                }
                            },
                            onDragCancel = {
                                activePoints.clear()
                            },
                        )
                    },
            ) {
                // Subtle signature baseline guide (preview only, never exported)
                val baseY = size.height * 0.72f
                drawLine(
                    color = guideLineColor,
                    start = Offset(size.width * 0.08f, baseY),
                    end = Offset(size.width * 0.92f, baseY),
                    strokeWidth = 1.2.dp.toPx(),
                )

                fun drawSmoothStroke(pts: List<Offset>, color: Color, widthPx: Float) {
                    if (pts.isEmpty()) return
                    if (pts.size == 1) {
                        drawCircle(color = color, radius = widthPx * 0.5f, center = pts[0])
                        return
                    }
                    val path = Path().apply {
                        moveTo(pts[0].x, pts[0].y)
                        for (i in 1 until pts.size) {
                            val prev = pts[i - 1]
                            val cur = pts[i]
                            quadraticTo(
                                prev.x,
                                prev.y,
                                (prev.x + cur.x) * 0.5f,
                                (prev.y + cur.y) * 0.5f,
                            )
                        }
                        val last = pts.last()
                        lineTo(last.x, last.y)
                    }
                    drawPath(
                        path = path,
                        color = color,
                        style = Stroke(
                            width = widthPx,
                            cap = StrokeCap.Round,
                            join = StrokeJoin.Round,
                        ),
                    )
                }

                for (s in strokes) {
                    drawSmoothStroke(s.points, s.color, s.widthPx)
                }
                if (activePoints.isNotEmpty()) {
                    drawSmoothStroke(activePoints, activeInkColor, strokeWidthDp * density)
                }
            }

            if (!hasInk) {
                Text(
                    text = "Sign or sketch here",
                    color = if (useBlackInk) Color(0x66090B0F) else Color(0x66F1F5F9),
                    fontSize = 12.5.sp,
                    modifier = Modifier.align(Alignment.Center),
                )
            }
        }

        if (!errorText.isNullOrBlank()) {
            Text(errorText, color = palette.error, fontSize = 12.sp)
        }

        // Uniform grouped monochrome bottom toolbar (Ink, Stroke, Undo, Clear + Send)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(18.dp))
                .background(palette.card)
                .border(0.85.dp, palette.hairline, RoundedCornerShape(18.dp))
                .padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SketchPill(
                        label = "Black",
                        active = useBlackInk,
                        onClick = { useBlackInk = true },
                    )
                    SketchPill(
                        label = "White",
                        active = !useBlackInk,
                        onClick = { useBlackInk = false },
                    )
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    listOf(0 to 6.dp, 1 to 9.dp, 2 to 13.dp).forEach { (tier, dotSize) ->
                        Box(
                            modifier = Modifier
                                .size(32.dp)
                                .clip(RoundedCornerShape(9.dp))
                                .background(if (strokeTier == tier) palette.pearlBg else palette.pillSurface)
                                .border(0.8.dp, palette.hairline, RoundedCornerShape(9.dp))
                                .clickable { strokeTier = tier },
                            contentAlignment = Alignment.Center,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(dotSize)
                                    .clip(CircleShape)
                                    .background(if (strokeTier == tier) palette.pearlInk else palette.textPrimary),
                            )
                        }
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(palette.pillSurface)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(9.dp))
                            .clickable(enabled = strokes.isNotEmpty()) {
                                if (strokes.isNotEmpty()) strokes.removeAt(strokes.lastIndex)
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Rounded.Undo,
                            contentDescription = "Undo",
                            tint = if (strokes.isNotEmpty()) palette.textPrimary else palette.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(palette.pillSurface)
                            .border(0.8.dp, palette.hairline, RoundedCornerShape(9.dp))
                            .clickable(enabled = strokes.isNotEmpty()) {
                                strokes.clear()
                                activePoints.clear()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DeleteOutline,
                            contentDescription = "Clear",
                            tint = if (strokes.isNotEmpty()) palette.textPrimary else palette.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (hasInk && !sending) palette.pearlBg else palette.pillSurface)
                    .clickable(enabled = hasInk && !sending) {
                        val png = exportTransparentSketchPng(strokes.toList(), canvasSize)
                        if (png != null) onSendPng(png)
                    },
                contentAlignment = Alignment.Center,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (sending) {
                        CircularProgressIndicator(
                            color = palette.textPrimary,
                            strokeWidth = 2.dp,
                            modifier = Modifier.size(16.dp),
                        )
                        Text("Sending...", color = palette.textPrimary, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    } else {
                        Icon(
                            imageVector = Icons.Rounded.Send,
                            contentDescription = null,
                            tint = if (hasInk) palette.pearlInk else palette.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Send to ${target.name}",
                            color = if (hasInk) palette.pearlInk else palette.textMuted,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SketchPill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Box(
        modifier = Modifier
            .height(32.dp)
            .clip(RoundedCornerShape(9.dp))
            .background(if (active) palette.pearlBg else palette.pillSurface)
            .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(9.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (active) palette.pearlInk else palette.textPrimary,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}

/**
 * Renders strokes onto a tightly cropped transparent ARGB_8888 PNG with clean padding.
 */
fun exportTransparentSketchPng(
    strokes: List<SketchStroke>,
    canvasSize: IntSize,
): ByteArray? {
    if (strokes.isEmpty()) return null
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var maxStroke = 4f
    for (s in strokes) {
        maxStroke = max(maxStroke, s.widthPx)
        for (p in s.points) {
            minX = min(minX, p.x)
            minY = min(minY, p.y)
            maxX = max(maxX, p.x)
            maxY = max(maxY, p.y)
        }
    }
    if (!minX.isFinite() || !minY.isFinite()) return null

    val pad = max(28f, maxStroke * 1.6f)
    val left = floor((minX - pad).toDouble()).toFloat()
    val top = floor((minY - pad).toDouble()).toFloat()
    val rawW = ceil((maxX - minX + pad * 2f).toDouble()).toInt().coerceAtLeast(64)
    val rawH = ceil((maxY - minY + pad * 2f).toDouble()).toInt().coerceAtLeast(64)
    val maxEdge = max(rawW, rawH).coerceAtLeast(canvasSize.width.coerceAtMost(1).coerceAtLeast(1))
    val scale = if (maxEdge > 2048) 2048f / maxEdge.toFloat() else 1f
    val outW = (rawW * scale).toInt().coerceIn(64, 2048)
    val outH = (rawH * scale).toInt().coerceIn(64, 2048)

    val bmp = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bmp)
    val paint = AndroidPaint(AndroidPaint.ANTI_ALIAS_FLAG).apply {
        style = AndroidPaint.Style.STROKE
        strokeCap = AndroidPaint.Cap.ROUND
        strokeJoin = AndroidPaint.Join.ROUND
    }
    for (s in strokes) {
        if (s.points.isEmpty()) continue
        paint.color = s.color.toArgb()
        paint.strokeWidth = s.widthPx * scale
        if (s.points.size == 1) {
            paint.style = AndroidPaint.Style.FILL
            canvas.drawCircle(
                (s.points[0].x - left) * scale,
                (s.points[0].y - top) * scale,
                (s.widthPx * scale) * 0.5f,
                paint,
            )
            paint.style = AndroidPaint.Style.STROKE
        } else {
            val path = AndroidPath()
            val p0x = (s.points[0].x - left) * scale
            val p0y = (s.points[0].y - top) * scale
            path.moveTo(p0x, p0y)
            for (i in 1 until s.points.size) {
                val prevX = (s.points[i - 1].x - left) * scale
                val prevY = (s.points[i - 1].y - top) * scale
                val curX = (s.points[i].x - left) * scale
                val curY = (s.points[i].y - top) * scale
                path.quadTo(prevX, prevY, (prevX + curX) * 0.5f, (prevY + curY) * 0.5f)
            }
            val last = s.points.last()
            path.lineTo((last.x - left) * scale, (last.y - top) * scale)
            canvas.drawPath(path, paint)
        }
    }

    val out = ByteArrayOutputStream()
    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
    bmp.recycle()
    return out.toByteArray()
}
