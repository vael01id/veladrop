package com.veladrop.app

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CameraAlt
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Contrast
import androidx.compose.material.icons.rounded.RotateRight
import androidx.compose.material.icons.rounded.Send
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.ui.screens.ContinuitySketchScreen
import com.veladrop.app.ui.theme.HmosTheme
import com.veladrop.app.ui.theme.VelaTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Lightweight Continuity Camera host activity (Milestone 10.2a).
 * Uses stock system ACTION_IMAGE_CAPTURE via FileProvider (zero third-party camera/ML bloat)
 * and deletes temporary capture files immediately on send/cancel (0 MB residual idle footprint).
 */
class ContinuityCaptureActivity : ComponentActivity() {
    private val app: VelaApp get() = application as VelaApp

    private var captureMode: String = MODE_PHOTO
    private var targetDeviceId: String = ""
    private var requestId: String = ""
    private var tempFile: File? = null
    private var tempUri: Uri? = null

    private var rawBitmap by mutableStateOf<Bitmap?>(null)
    private var documentClean by mutableStateOf(false)
    private var rotationDeg by mutableIntStateOf(0)
    private var sending by mutableStateOf(false)
    private var errorText by mutableStateOf<String?>(null)

    private val cameraLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val file = tempFile
        if (!ok || file == null || !file.exists() || file.length() <= 0L) {
            cleanupTemp()
            finish()
            return@registerForActivityResult
        }
        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) { decodeOrientedBitmap(file) }
            if (loaded == null) {
                app.showToast("Failed to read captured image")
                cleanupTemp()
                finish()
            } else {
                rawBitmap = loaded
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )
        captureMode = intent.getStringExtra(EXTRA_MODE)?.lowercase()?.takeIf {
            it == MODE_PHOTO || it == MODE_DOCUMENT || it == MODE_SKETCH
        } ?: MODE_PHOTO
        targetDeviceId = intent.getStringExtra(EXTRA_TARGET_ID).orEmpty()
        requestId = intent.getStringExtra(EXTRA_REQUEST_ID).orEmpty()
        documentClean = captureMode == MODE_DOCUMENT

        val target = resolveTarget()
        if (target == null) {
            app.showToast("No paired PC available")
            finish()
            return
        }

        if (savedInstanceState == null && captureMode != MODE_SKETCH) {
            launchSystemCamera()
        }

        setContent {
            VelaTheme {
                if (captureMode == MODE_SKETCH) {
                    ContinuitySketchScreen(
                        target = target,
                        sending = sending,
                        errorText = errorText,
                        onSendPng = { pngBytes -> sendSketchPng(target, pngBytes) },
                        onClose = {
                            cleanupTemp()
                            finish()
                        },
                    )
                } else {
                    CapturePreviewHost(
                        target = target,
                        mode = captureMode,
                        bitmap = rawBitmap,
                        documentClean = documentClean,
                        rotationDeg = rotationDeg,
                        sending = sending,
                        errorText = errorText,
                        onToggleDocumentClean = { documentClean = !documentClean },
                        onRotate = { rotationDeg = (rotationDeg + 90) % 360 },
                        onRetake = {
                            rawBitmap = null
                            rotationDeg = 0
                            errorText = null
                            launchSystemCamera()
                        },
                        onSend = { sendCapturedPhoto(target) },
                        onCancel = {
                            cleanupTemp()
                            finish()
                        },
                    )
                }
            }
        }
    }

    override fun onDestroy() {
        cleanupTemp()
        super.onDestroy()
    }

    private fun resolveTarget(): DeviceRecord? {
        val devices = app.repository.devices.value
        if (targetDeviceId.isNotBlank()) {
            devices.firstOrNull { it.deviceId == targetDeviceId && it.paired }?.let { return it }
        }
        return devices.firstOrNull { it.paired && it.online && it.kind.equals("pc", ignoreCase = true) }
            ?: devices.firstOrNull { it.paired && it.kind.equals("pc", ignoreCase = true) }
    }

    private fun launchSystemCamera() {
        cleanupTemp()
        val dir = File(cacheDir, "continuity_capture").apply { mkdirs() }
        val file = File(dir, "capture_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "${packageName}.fileprovider", file)
        tempFile = file
        tempUri = uri
        runCatching {
            cameraLauncher.launch(uri)
        }.onFailure { err ->
            app.showToast("Camera unavailable: ${err.message ?: "error"}")
            cleanupTemp()
            finish()
        }
    }

    private fun sendCapturedPhoto(target: DeviceRecord) {
        val base = rawBitmap ?: return
        if (sending) return
        sending = true
        errorText = null
        val applyClean = documentClean
        val deg = rotationDeg
        lifecycleScope.launch {
            val bytes = withContext(Dispatchers.IO) {
                val processed = renderProcessedBitmap(base, deg, applyClean)
                val out = ByteArrayOutputStream()
                processed.compress(Bitmap.CompressFormat.JPEG, 90, out)
                if (processed !== base) processed.recycle()
                out.toByteArray()
            }
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val prefix = if (captureMode == MODE_DOCUMENT || applyClean) "Vela-Scan" else "Vela-Photo"
            val filename = "$prefix-$stamp.jpg"
            val effectiveMode = if (applyClean) MODE_DOCUMENT else MODE_PHOTO
            val res = app.continuityClient.uploadContinuityCapture(
                target = target,
                mode = effectiveMode,
                filename = filename,
                mime = "image/jpeg",
                bytes = bytes,
                requestId = requestId,
            )
            sending = false
            res.onSuccess {
                app.haptics.suctionThud()
                app.showToast("Sent to ${target.name} & copied to clipboard")
                cleanupTemp()
                finish()
            }.onFailure { err ->
                errorText = err.message ?: "Send failed"
            }
        }
    }

    private fun sendSketchPng(target: DeviceRecord, pngBytes: ByteArray) {
        if (sending || pngBytes.isEmpty()) return
        sending = true
        errorText = null
        lifecycleScope.launch {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            val filename = "Vela-Sketch-$stamp.png"
            val res = app.continuityClient.uploadContinuityCapture(
                target = target,
                mode = MODE_SKETCH,
                filename = filename,
                mime = "image/png",
                bytes = pngBytes,
                requestId = requestId,
            )
            sending = false
            res.onSuccess {
                app.haptics.suctionThud()
                app.showToast("Sketch sent to ${target.name} clipboard")
                finish()
            }.onFailure { err ->
                errorText = err.message ?: "Send failed"
            }
        }
    }

    private fun cleanupTemp() {
        runCatching { tempFile?.delete() }
        tempFile = null
        tempUri = null
    }

    companion object {
        const val EXTRA_MODE = "mode"
        const val EXTRA_TARGET_ID = "target_id"
        const val EXTRA_REQUEST_ID = "request_id"
        const val MODE_PHOTO = "photo"
        const val MODE_DOCUMENT = "document"
        const val MODE_SKETCH = "sketch"
        private const val MAX_EDGE_PX = 2400

        fun createIntent(
            context: Context,
            mode: String,
            targetId: String = "",
            requestId: String = "",
        ): Intent = Intent(context, ContinuityCaptureActivity::class.java).apply {
            putExtra(EXTRA_MODE, mode)
            putExtra(EXTRA_TARGET_ID, targetId)
            putExtra(EXTRA_REQUEST_ID, requestId)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        }

        private fun decodeOrientedBitmap(file: File): Bitmap? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / sample > MAX_EDGE_PX) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val bmp = BitmapFactory.decodeFile(file.absolutePath, opts) ?: return null
            val exifDeg = runCatching {
                when (ExifInterface(file.absolutePath).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL,
                )) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }
            }.getOrDefault(0)
            if (exifDeg == 0) return bmp
            val m = Matrix().apply { postRotate(exifDeg.toFloat()) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            return rotated
        }

        private fun renderProcessedBitmap(source: Bitmap, rotateDeg: Int, docClean: Boolean): Bitmap {
            var working = source
            if (rotateDeg % 360 != 0) {
                val m = Matrix().apply { postRotate(rotateDeg.toFloat()) }
                working = Bitmap.createBitmap(source, 0, 0, source.width, source.height, m, true)
            }
            if (!docClean) return working

            val out = Bitmap.createBitmap(working.width, working.height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(out)
            val sat = ColorMatrix().apply { setSaturation(0f) }
            val contrast = 1.48f
            val translate = (-0.5f * contrast + 0.5f) * 255f + 16f
            val highContrast = ColorMatrix(
                floatArrayOf(
                    contrast, 0f, 0f, 0f, translate,
                    0f, contrast, 0f, 0f, translate,
                    0f, 0f, contrast, 0f, translate,
                    0f, 0f, 0f, 1f, 0f,
                ),
            )
            sat.postConcat(highContrast)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(sat)
            }
            canvas.drawBitmap(working, 0f, 0f, paint)
            if (working !== source) working.recycle()
            return out
        }
    }
}

@Composable
private fun CapturePreviewHost(
    target: DeviceRecord,
    mode: String,
    bitmap: Bitmap?,
    documentClean: Boolean,
    rotationDeg: Int,
    sending: Boolean,
    errorText: String?,
    onToggleDocumentClean: () -> Unit,
    onRotate: () -> Unit,
    onRetake: () -> Unit,
    onSend: () -> Unit,
    onCancel: () -> Unit,
) {
    val palette = HmosTheme.colors
    val previewBitmap = remember(bitmap, rotationDeg, documentClean) {
        if (bitmap == null) null
        else {
            var b = bitmap
            if (rotationDeg % 360 != 0) {
                val m = Matrix().apply { postRotate(rotationDeg.toFloat()) }
                b = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
            }
            if (documentClean) {
                val out = Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888)
                val c = Canvas(out)
                val sat = ColorMatrix().apply { setSaturation(0f) }
                val ct = 1.48f
                val tr = (-0.5f * ct + 0.5f) * 255f + 16f
                sat.postConcat(
                    ColorMatrix(
                        floatArrayOf(
                            ct, 0f, 0f, 0f, tr,
                            0f, ct, 0f, 0f, tr,
                            0f, 0f, ct, 0f, tr,
                            0f, 0f, 0f, 1f, 0f,
                        ),
                    ),
                )
                val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                    colorFilter = ColorMatrixColorFilter(sat)
                }
                c.drawBitmap(b, 0f, 0f, p)
                out
            } else b
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(palette.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column {
                Text(
                    text = if (mode == ContinuityCaptureActivity.MODE_DOCUMENT) "Scan Doc" else "Snap Photo",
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
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(palette.card)
                    .border(0.8.dp, palette.hairline, RoundedCornerShape(10.dp))
                    .clickable(onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.Close, contentDescription = "Close", tint = palette.textPrimary, modifier = Modifier.size(17.dp))
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .clip(RoundedCornerShape(20.dp))
                .background(palette.card)
                .border(0.9.dp, palette.hairline, RoundedCornerShape(20.dp)),
            contentAlignment = Alignment.Center,
        ) {
            if (previewBitmap != null) {
                Image(
                    bitmap = previewBitmap.asImageBitmap(),
                    contentDescription = "Capture preview",
                    contentScale = ContentScale.Fit,
                    modifier = Modifier.fillMaxSize().padding(8.dp),
                )
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    CircularProgressIndicator(
                        color = palette.textPrimary,
                        strokeWidth = 2.dp,
                        modifier = Modifier.size(28.dp),
                    )
                    Spacer(Modifier.height(10.dp))
                    Text("Opening camera...", color = palette.textSecondary, fontSize = 12.5.sp)
                }
            }
        }

        if (!errorText.isNullOrBlank()) {
            Text(errorText, color = palette.error, fontSize = 12.sp)
        }

        // Uniform grouped monochrome bottom toolbar matching Sketch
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
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                CaptureToolChip(
                    label = if (documentClean) "Clean: On" else "Clean",
                    icon = Icons.Rounded.Contrast,
                    active = documentClean,
                    modifier = Modifier.weight(1f),
                    onClick = onToggleDocumentClean,
                )
                CaptureToolChip(
                    label = "Rotate",
                    icon = Icons.Rounded.RotateRight,
                    active = false,
                    onClick = onRotate,
                )
                CaptureToolChip(
                    label = "Retake",
                    icon = Icons.Rounded.CameraAlt,
                    active = false,
                    onClick = onRetake,
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(if (previewBitmap != null && !sending) palette.pearlBg else palette.pillSurface)
                    .clickable(enabled = previewBitmap != null && !sending, onClick = onSend),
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
                            tint = if (previewBitmap != null) palette.pearlInk else palette.textMuted,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Send to ${target.name}",
                            color = if (previewBitmap != null) palette.pearlInk else palette.textMuted,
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
private fun CaptureToolChip(
    label: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val palette = HmosTheme.colors
    Row(
        modifier = modifier
            .height(38.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(if (active) palette.pearlBg else palette.pillSurface)
            .border(0.8.dp, palette.quietGlassBorder, RoundedCornerShape(11.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (active) palette.pearlInk else palette.textPrimary,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = label,
            color = if (active) palette.pearlInk else palette.textPrimary,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
        )
    }
}
