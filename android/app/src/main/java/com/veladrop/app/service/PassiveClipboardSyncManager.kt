package com.veladrop.app.service

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.veladrop.app.VelaApp
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
import java.util.Locale

/**
 * Pure JVM-testable clipboard image validation, MIME normalization, and SHA-256 echo-loop guard.
 */
class ClipboardSyncEchoGuard(
    private val windowMs: Long = 8_000L,
) {
    private var lastIncomingHash: String? = null
    private var lastIncomingTs: Long = 0L
    private var lastIncomingUri: String? = null
    private var lastBroadcastHash: String? = null

    @Synchronized
    fun recordIncoming(hash: String, uriString: String? = null, nowMs: Long = System.currentTimeMillis()) {
        if (hash.isNotBlank()) {
            lastIncomingHash = hash
            lastBroadcastHash = hash
        }
        if (!uriString.isNullOrBlank()) {
            lastIncomingUri = uriString
        }
        lastIncomingTs = nowMs
    }

    @Synchronized
    fun shouldSkipOutgoingUri(uriString: String?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (uriString.isNullOrBlank()) return false
        return uriString == lastIncomingUri && (nowMs - lastIncomingTs) < windowMs
    }

    @Synchronized
    fun shouldSkipOutgoingHash(hash: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (hash.isBlank()) return true
        if (hash == lastIncomingHash && (nowMs - lastIncomingTs) < windowMs) return true
        if (hash == lastBroadcastHash) return true
        return false
    }

    @Synchronized
    fun markBroadcast(hash: String) {
        if (hash.isNotBlank()) lastBroadcastHash = hash
    }

    companion object {
        fun normalizeImageMime(rawMime: String?): String? {
            val clean = rawMime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
            return when {
                clean == "image/png" -> "image/png"
                clean == "image/jpeg" || clean == "image/jpg" -> "image/jpeg"
                clean == "image/webp" -> "image/webp"
                clean.startsWith("image/") -> clean
                else -> null
            }
        }

        fun extensionForImageMime(mime: String): String = when (mime.lowercase(Locale.US)) {
            "image/jpeg", "image/jpg" -> "jpg"
            "image/webp" -> "webp"
            else -> "png"
        }

        fun isWithinImageCap(sizeBytes: Int): Boolean =
            sizeBytes in 1..ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES
    }
}

/**
 * 100% Universal Non-Root 2-Way Text + Image Clipboard Sync Manager with SHA-256 echo-loop guard.
 * Uses only standard Android ClipboardManager + ContentResolver APIs — zero root required.
 */
class PassiveClipboardSyncManager(
    private val app: VelaApp,
    private val scope: CoroutineScope,
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cm = app.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    val echoGuard = ClipboardSyncEchoGuard()

    private val localListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (!app.config.autoClipboardSync) return@OnPrimaryClipChangedListener
        syncFromFocusedClipboard(forceManual = false)
    }

    fun start() {
        mainHandler.post {
            runCatching { cm.addPrimaryClipChangedListener(localListener) }
        }
    }

    fun stop() {
        mainHandler.post {
            runCatching { cm.removePrimaryClipChangedListener(localListener) }
        }
    }

    fun applyIncomingClipboard(text: String, hash: String? = null) {
        val computedHash = hash?.takeIf { it.isNotBlank() } ?: NetworkUtils.sha256Hex(text)
        echoGuard.recordIncoming(computedHash)
        mainHandler.post {
            runCatching { cm.setPrimaryClip(ClipData.newPlainText("Vela", text)) }
        }
    }

    fun applyIncomingImageUri(uri: Uri, hash: String? = null, @Suppress("UNUSED_PARAMETER") mime: String = "image/png") {
        echoGuard.recordIncoming(hash.orEmpty(), uriString = uri.toString())
        mainHandler.post {
            runCatching { cm.setPrimaryClip(ClipData.newUri(app.contentResolver, "Vela", uri)) }
        }
    }

    /**
     * Reads text OR image content URI from ClipboardManager (call when an Activity gains focus on Android 10+).
     * If forceManual = true (e.g. notification / QS tile), bypasses echo-repeat guard for the same item.
     */
    fun syncFromFocusedClipboard(
        forceManual: Boolean = false,
        onResult: ((syncedKind: String?, peerNames: List<String>) -> Unit)? = null,
    ) {
        if (!forceManual && !app.config.autoClipboardSync) {
            onResult?.invoke(null, emptyList())
            return
        }
        val clip = runCatching {
            if (!cm.hasPrimaryClip()) null else cm.primaryClip
        }.getOrNull()
        if (clip == null || clip.itemCount == 0) {
            onResult?.invoke(null, emptyList())
            return
        }

        val item = clip.getItemAt(0)
        val uri = item?.uri
        if (uri != null) {
            val descMime = (0 until clip.description.mimeTypeCount)
                .map { clip.description.getMimeType(it) }
                .firstNotNullOfOrNull { ClipboardSyncEchoGuard.normalizeImageMime(it) }
            val resolvedMime = descMime
                ?: ClipboardSyncEchoGuard.normalizeImageMime(runCatching { app.contentResolver.getType(uri) }.getOrNull())

            if (resolvedMime != null) {
                if (!forceManual && echoGuard.shouldSkipOutgoingUri(uri.toString())) {
                    onResult?.invoke(null, emptyList())
                    return
                }
                scope.launch(Dispatchers.IO) {
                    val bytes = readUriBytesCapped(uri, ProtocolConstants.MAX_CLIPBOARD_IMAGE_BYTES)
                    if (bytes == null || !ClipboardSyncEchoGuard.isWithinImageCap(bytes.size)) {
                        onResult?.let { cb -> mainHandler.post { cb(null, emptyList()) } }
                        return@launch
                    }
                    val hash = NetworkUtils.sha256HexBytes(bytes)
                    if (!forceManual && echoGuard.shouldSkipOutgoingHash(hash)) {
                        onResult?.let { cb -> mainHandler.post { cb(null, emptyList()) } }
                        return@launch
                    }
                    echoGuard.markBroadcast(hash)
                    Log.i(TAG, "Clipboard image detected (${bytes.size} B, $resolvedMime) -> syncing to paired peers")
                    val peers = app.transferEngine.broadcastPassiveClipboardImage(bytes, resolvedMime, hash)
                    onResult?.let { cb -> mainHandler.post { cb("image", peers) } }
                }
                return
            }
        }

        val text = runCatching { item?.coerceToText(app)?.toString() }.getOrNull()
        val trimmed = text?.trim().orEmpty()
        if (text.isNullOrBlank() || trimmed.isEmpty() || trimmed.length > 65_536) {
            onResult?.invoke(null, emptyList())
            return
        }

        val hash = NetworkUtils.sha256Hex(text)
        if (!forceManual && echoGuard.shouldSkipOutgoingHash(hash)) {
            onResult?.invoke(null, emptyList())
            return
        }
        echoGuard.markBroadcast(hash)
        Log.i(TAG, "Clipboard text detected (${text.length} chars) -> syncing to paired peers")
        scope.launch(Dispatchers.IO) {
            val peers = app.transferEngine.broadcastPassiveClipboard(text, hash)
            onResult?.let { cb -> mainHandler.post { cb("text", peers) } }
        }
    }

    private fun readUriBytesCapped(uri: Uri, maxBytes: Int): ByteArray? = runCatching {
        app.contentResolver.openInputStream(uri)?.use { input ->
            val baos = ByteArrayOutputStream()
            val buf = ByteArray(16_384)
            var total = 0
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                total += n
                if (total > maxBytes) return null
                baos.write(buf, 0, n)
            }
            baos.toByteArray()
        }
    }.getOrNull()

    companion object {
        private const val TAG = "PassiveClipSync"
    }
}
