package com.veladrop.app.net

import android.content.ContentResolver
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.util.Base64
import android.util.Size
import android.webkit.MimeTypeMap
import com.veladrop.app.data.VelaConfig
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt

data class SmartDestination(
    val file: File,
    val folderLabel: String,
    val isMedia: Boolean,
    val category: String = "Others",
)

data class SanitizedRelPath(
    val relPath: String,
    val relDir: String,
    val fileName: String,
)

data class SmartDestinationPlan(
    val dirPath: String,
    val safeName: String,
    val folderLabel: String,
    val isMedia: Boolean,
    val category: String,
    val mediaStoreRelPathOverride: String? = null,
)

class ScopedSaveTarget(
    private val context: Context,
    val plan: SmartDestinationPlan,
    val contentUri: Uri?,
    val fallbackFile: File?,
    initialDisplayName: String,
    private val needsMediaScan: Boolean = false,
    private val mimeType: String = "application/octet-stream",
) {
    @Volatile
    var displayName: String = initialDisplayName
        private set

    val savedRef: String
        get() = contentUri?.toString() ?: fallbackFile?.absolutePath.orEmpty()

    val saveDir: String
        get() = plan.dirPath

    val folderLabel: String
        get() = plan.folderLabel

    val isMedia: Boolean
        get() = plan.isMedia

    fun openOutputStream(): OutputStream {
        if (contentUri != null) {
            return context.contentResolver.openOutputStream(contentUri, "w")
                ?: throw IllegalStateException("Unable to open MediaStore output stream")
        }
        val file = fallbackFile ?: throw IllegalStateException("No save target available")
        return FileOutputStream(file)
    }

    fun commit(): String {
        val uri = contentUri
        if (uri != null) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                runCatching { context.contentResolver.update(uri, done, null, null) }
            }
            runCatching {
                context.contentResolver.query(
                    uri,
                    arrayOf(MediaStore.MediaColumns.DISPLAY_NAME),
                    null,
                    null,
                    null,
                )?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val name = cursor.getString(0)
                        if (!name.isNullOrBlank()) displayName = name
                    }
                }
            }
        } else if (needsMediaScan) {
            val fb = fallbackFile
            if (fb != null && fb.exists()) {
                // API 26..28 legacy Downloads path: trigger MediaScanner so received media appears immediately in Gallery
                runCatching {
                    MediaScannerConnection.scanFile(
                        context,
                        arrayOf(fb.absolutePath),
                        arrayOf(mimeType),
                        null,
                    )
                }
            }
        }
        return displayName
    }

    fun discard() {
        val uri = contentUri
        if (uri != null) {
            runCatching { context.contentResolver.delete(uri, null, null) }
        }
        val fb = fallbackFile
        if (fb != null) {
            runCatching { fb.delete() }
        }
    }
}

object NetworkUtils {
    private val IMAGE_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "gif", "bmp", "heic", "heif", "svg", "ico", "avif", "tiff", "tif",
        "arw", "dng", "cr2", "cr3", "nef", "raf", "orf", "rw2", "pef", "srw", "raw",
    )
    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mov", "mkv", "webm", "avi", "m4v", "3gp", "flv", "wmv",
        "mts", "m2ts", "ts", "mpg", "mpeg", "mxf",
    )
    private val AUDIO_EXTENSIONS = setOf(
        "mp3", "wav", "flac", "m4a", "aac", "ogg", "opus", "wma",
    )
    private val DOCUMENT_EXTENSIONS = setOf(
        "pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "md", "csv",
        "json", "xml", "rtf", "odt", "ods", "odp", "epub", "log", "yaml", "yml",
    )
    private val ARCHIVE_EXTENSIONS = setOf(
        "zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "iso",
    )
    private val APP_EXTENSIONS = setOf(
        "apk", "apks", "xapk", "exe", "msi", "msix", "dmg", "deb", "rpm", "appimage",
    )

    fun sha256Hex(text: String): String = sha256HexBytes(text.toByteArray(Charsets.UTF_8))

    fun sha256HexBytes(bytes: ByteArray): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun classifyFileCategory(filename: String, mime: String? = null): String {
        val ext = filename.substringAfterLast('.', "").lowercase(Locale.US)
        val m = mime?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()

        return when {
            ext in IMAGE_EXTENSIONS || m.startsWith("image/") -> "Images"
            ext in VIDEO_EXTENSIONS || m.startsWith("video/") -> "Videos"
            ext in AUDIO_EXTENSIONS || m.startsWith("audio/") -> "Audio"
            ext in DOCUMENT_EXTENSIONS ||
                m.startsWith("text/") ||
                m == "application/pdf" ||
                m == "application/msword" ||
                m == "application/rtf" ||
                m == "application/json" ||
                m == "application/xml" ||
                m.startsWith("application/vnd.openxmlformats-officedocument") ||
                m.startsWith("application/vnd.ms-excel") ||
                m.startsWith("application/vnd.ms-powerpoint") ||
                m.startsWith("application/vnd.oasis.opendocument") -> "Documents"
            ext in ARCHIVE_EXTENSIONS ||
                m == "application/zip" ||
                m == "application/x-zip-compressed" ||
                m == "application/x-rar-compressed" ||
                m == "application/vnd.rar" ||
                m == "application/x-7z-compressed" ||
                m == "application/x-tar" ||
                m == "application/gzip" ||
                m == "application/x-bzip2" ||
                m == "application/x-xz" -> "Archives"
            ext in APP_EXTENSIONS ||
                m == "application/vnd.android.package-archive" ||
                m == "application/x-msdownload" ||
                m == "application/x-msi" -> "Apps"
            else -> "Others"
        }
    }

    fun isMediaFile(filename: String, mime: String?): Boolean {
        val cat = classifyFileCategory(filename, mime)
        return cat == "Images" || cat == "Videos"
    }

    private val EXCLUDED_LAN_IFACE_REGEX = Regex(
        "^(tun|tap|rmnet|ccmni|pdp|ppp|wg|tailscale|v4-|dummy|lo)",
        RegexOption.IGNORE_CASE,
    )
    private val ALLOWED_LAN_IFACE_REGEX = Regex(
        "^(wlan|eth|ap|swlan)",
        RegexOption.IGNORE_CASE,
    )

    fun isGenuineLanInterfaceName(ifaceName: String): Boolean {
        val clean = ifaceName.trim()
        if (clean.isEmpty()) return false
        if (EXCLUDED_LAN_IFACE_REGEX.containsMatchIn(clean)) return false
        return ALLOWED_LAN_IFACE_REGEX.containsMatchIn(clean)
    }

    fun detectLanIp(): String {
        val candidates = mutableListOf<Pair<String, String>>()
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val name = iface.name.lowercase(Locale.US)
                if (!isGenuineLanInterfaceName(name)) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        val ip = addr.hostAddress ?: continue
                        if (!isTailscaleIp(ip) && !ip.startsWith("169.254.")) {
                            candidates += name to ip
                        }
                    }
                }
            }
        }
        return candidates.firstOrNull { it.first.startsWith("wlan") }?.second
            ?: candidates.firstOrNull { it.first.startsWith("eth") }?.second
            ?: candidates.firstOrNull { it.second.startsWith("192.168.") || it.second.startsWith("10.") }?.second
            ?: candidates.firstOrNull()?.second
            ?: ""
    }

    fun detectTailscaleIp(): String {
        runCatching {
            val ifaces = NetworkInterface.getNetworkInterfaces() ?: return ""
            while (ifaces.hasMoreElements()) {
                val iface = ifaces.nextElement()
                if (!iface.isUp || iface.isLoopback) continue
                val addrs = iface.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address) {
                        val ip = addr.hostAddress ?: continue
                        if (isTailscaleIp(ip)) return ip
                    }
                }
            }
        }
        return ""
    }

    fun isValidIpv4(ip: String): Boolean {
        val parts = ip.split(".")
        if (parts.size != 4) return false
        return parts.all { part ->
            part.isNotEmpty() && part.length <= 3 && part.all { it.isDigit() } &&
                (part.toIntOrNull()?.let { it in 0..255 } == true)
        }
    }

    fun isTailscaleIp(ip: String): Boolean {
        if (!isValidIpv4(ip)) return false
        val parts = ip.split(".")
        val first = parts[0].toInt()
        val second = parts[1].toInt()
        return first == 100 && second in 64..127
    }

    fun isGenuineLanIp(ip: String): Boolean {
        val clean = ip.trim()
        if (!isValidIpv4(clean)) return false
        if (isTailscaleIp(clean)) return false
        if (clean == "0.0.0.0" || clean.startsWith("127.") || clean.startsWith("169.254.")) return false
        val parts = clean.split(".")
        val a = parts[0].toInt()
        val b = parts[1].toInt()
        return a == 10 || (a == 192 && b == 168) || (a == 172 && b in 16..31)
    }

    fun parseHostPort(raw: String): Pair<String, Int?>? {
        val cleaned = raw.trim()
            .removePrefix("http://")
            .removePrefix("https://")
            .substringBefore('/')
            .trim()
        if (cleaned.isEmpty() || cleaned.any { it.isWhitespace() }) return null

        val colonIdx = cleaned.indexOf(':')
        val host: String
        val port: Int?
        if (colonIdx >= 0) {
            if (cleaned.indexOf(':', colonIdx + 1) >= 0) return null
            host = cleaned.substring(0, colonIdx).trim()
            val portStr = cleaned.substring(colonIdx + 1).trim()
            val parsedPort = portStr.toIntOrNull() ?: return null
            if (parsedPort !in 1..65535) return null
            port = parsedPort
        } else {
            host = cleaned
            port = null
        }

        if (host.isEmpty()) return null
        val looksNumeric = host.all { it.isDigit() || it == '.' }
        if (looksNumeric) {
            if (!isValidIpv4(host)) return null
        } else {
            val hostRegex = Regex("^[a-zA-Z0-9]([a-zA-Z0-9.-]*[a-zA-Z0-9])?$")
            if (!hostRegex.matches(host) || host.contains("..")) return null
        }
        return host to port
    }

    fun sanitizeFilename(raw: String): String {
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        val base = decoded.substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[\\x00-\\x1F<>:\"|?*]"), "_")
            .trim()
            .trim('.')
        return base.ifEmpty { "beam_${System.currentTimeMillis()}.bin" }.take(180)
    }

    fun encodeHeaderValue(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    fun encodeRelativePathHeader(relPath: String): String =
        relPath.replace('\\', '/')
            .split('/')
            .filter { it.isNotBlank() }
            .joinToString("/") { encodeHeaderValue(it) }

    /**
     * Strict single-URL extractor for Instant Link Handoff.
     * Accepts ONLY a clean single http:// or https:// URL; strictly rejects javascript:,
     * file:, data:, intent:, multi-line text, whitespace, or invalid hosts.
     */
    fun extractSingleHandoffUrl(text: String?): String? {
        val trimmed = text?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return null
        if (trimmed.any { it.isWhitespace() || it.code < 0x20 }) return null
        val uri = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.trim().orEmpty()
        if (host.isEmpty()) return null
        val validHost = host.equals("localhost", ignoreCase = true) ||
            isValidIpv4(host) ||
            (host.contains('.') && !host.startsWith('.') && !host.endsWith('.'))
        if (!validHost) return null
        return trimmed
    }

    fun extractHandoffDomain(url: String): String =
        runCatching { java.net.URI(url).host?.removePrefix("www.").orEmpty() }
            .getOrDefault("")
            .ifBlank { url }

    /**
     * Strict path-traversal sanitizer for X-Vela-Rel-Path.
     * Rejects (returns null) any input containing null bytes, ".." traversal segments,
     * Windows drive letters (e.g. "C:"), or yielding no valid filename.
     * Normalizes backslashes, strips leading/trailing slashes and empty/"." segments.
     */
    fun sanitizeRelativePath(raw: String?): SanitizedRelPath? {
        if (raw.isNullOrBlank()) return null
        if (raw.contains('\u0000')) return null
        val decoded = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
        if (decoded.contains('\u0000')) return null
        val normalized = decoded.replace('\\', '/')
        val rawSegments = normalized.split('/')
        val cleanSegments = ArrayList<String>(rawSegments.size)
        for (seg in rawSegments) {
            val trimmed = seg.trim()
            if (trimmed.isEmpty() || trimmed == ".") continue
            if (trimmed == ".." || trimmed.contains("..")) return null
            if (Regex("^[A-Za-z]:").containsMatchIn(trimmed)) return null
            val cleaned = trimmed
                .replace(Regex("[\\x00-\\x1F<>:\"|?*]"), "_")
                .trim()
                .trim('.')
            if (cleaned.isEmpty() || cleaned == "." || cleaned == "..") return null
            cleanSegments += cleaned.take(120)
        }
        if (cleanSegments.isEmpty()) return null
        val fileName = cleanSegments.last().take(180)
        val relDir = if (cleanSegments.size > 1) cleanSegments.dropLast(1).joinToString("/") else ""
        val relPath = if (relDir.isNotEmpty()) "$relDir/$fileName" else fileName
        return SanitizedRelPath(relPath = relPath, relDir = relDir, fileName = fileName)
    }

    fun planSmartDestination(
        defaultDropDir: String,
        rawName: String,
        mime: String?,
        sortByCategory: Boolean = true,
        relPath: SanitizedRelPath? = null,
    ): SmartDestinationPlan {
        if (relPath != null && relPath.relDir.isNotEmpty()) {
            val safeName = sanitizeFilename(relPath.fileName)
            val category = classifyFileCategory(safeName, mime)
            val isMedia = category == "Images" || category == "Videos"
            val dirPath = "${defaultDropDir.trimEnd('/', '\\')}/${relPath.relDir}"
            val nestedRel = "Download/Vela/${relPath.relDir}/"
            return SmartDestinationPlan(
                dirPath = dirPath,
                safeName = safeName,
                folderLabel = "Download/Vela/${relPath.relDir}",
                isMedia = isMedia,
                category = category,
                mediaStoreRelPathOverride = nestedRel,
            )
        }
        val safeName = sanitizeFilename(relPath?.fileName ?: rawName)
        val category = classifyFileCategory(safeName, mime)
        val isMedia = category == "Images" || category == "Videos"
        val (dirPath, folderLabel) = if (sortByCategory) {
            "${defaultDropDir.trimEnd('/', '\\')}/$category" to "Download/Vela/$category"
        } else {
            defaultDropDir to "Download/Vela"
        }
        return SmartDestinationPlan(
            dirPath = dirPath,
            safeName = safeName,
            folderLabel = folderLabel,
            isMedia = isMedia,
            category = category,
        )
    }

    fun mediaStoreRelativePath(plan: SmartDestinationPlan): String {
        plan.mediaStoreRelPathOverride?.takeIf { it.isNotBlank() }?.let { return it }
        val raw = plan.dirPath.trim().replace('\\', '/').trimEnd('/')
        val extPrefix = "/storage/emulated/0/"
        val rel = when {
            raw == VelaConfig.GALLERY_DIR -> "Pictures/Vela"
            raw == VelaConfig.MOVIES_DIR -> "Movies/Vela"
            raw.startsWith(extPrefix) -> raw.removePrefix(extPrefix)
            else -> "Download/Vela"
        }
        return rel.trimStart('/')
    }

    fun usesScopedMediaStore(sdkInt: Int): Boolean = sdkInt >= Build.VERSION_CODES.Q

    /**
     * Pure planner for API 26..28 (Android 8..9) public Downloads/Vela/... directory path,
     * preserving smart category folders and nested folder-drop relative paths safely.
     */
    fun planLegacyDownloadsDir(
        downloadsRoot: File,
        plan: SmartDestinationPlan,
        relPath: SanitizedRelPath? = null,
    ): File {
        val nestedRelDir = relPath?.relDir?.trim()?.trim('/').orEmpty()
        if (nestedRelDir.isNotEmpty()) {
            return File(downloadsRoot, "Vela/$nestedRelDir")
        }
        val msRel = mediaStoreRelativePath(plan).trim('/')
        val sub = when {
            msRel.equals("Download", ignoreCase = true) -> "Vela"
            msRel.startsWith("Download/", ignoreCase = true) -> msRel.substring("Download/".length).ifBlank { "Vela" }
            msRel.startsWith("Downloads/", ignoreCase = true) -> msRel.substring("Downloads/".length).ifBlank { "Vela" }
            else -> "Vela/${plan.category}"
        }
        return File(downloadsRoot, sub)
    }

    fun openScopedSaveTarget(
        context: Context,
        defaultDropDir: String,
        rawName: String,
        mime: String?,
        sortByCategory: Boolean = true,
        relPath: SanitizedRelPath? = null,
    ): ScopedSaveTarget {
        val plan = planSmartDestination(defaultDropDir, rawName, mime, sortByCategory, relPath)
        val hasNestedDir = relPath != null && relPath.relDir.isNotEmpty()
        val resolvedMime = mime?.takeIf { it.isNotBlank() && it != "application/octet-stream" }
            ?: guessMimeFromName(plan.safeName)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val msRelPath = mediaStoreRelativePath(plan)
            val collection: Uri = MediaStore.Downloads.EXTERNAL_CONTENT_URI
            val mediaUri = runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, plan.safeName)
                    put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, msRelPath)
                    put(MediaStore.MediaColumns.IS_PENDING, 1)
                }
                context.contentResolver.insert(collection, values)
            }.getOrNull()

            if (mediaUri != null) {
                return ScopedSaveTarget(
                    context = context,
                    plan = plan,
                    contentUri = mediaUri,
                    fallbackFile = null,
                    initialDisplayName = plan.safeName,
                    mimeType = resolvedMime,
                )
            }
        } else {
            // API 26..28 (Android 8..9): write directly to public Downloads/Vela/... and MediaScan on commit
            @Suppress("DEPRECATION")
            val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            val legacyDir = planLegacyDownloadsDir(downloadsRoot, plan, relPath)
            if ((legacyDir.exists() || legacyDir.mkdirs()) && legacyDir.canWrite()) {
                val targetFile = resolveUniqueFileInDir(context, legacyDir.absolutePath, plan.safeName)
                return ScopedSaveTarget(
                    context = context,
                    plan = plan.copy(dirPath = legacyDir.absolutePath),
                    contentUri = null,
                    fallbackFile = targetFile,
                    initialDisplayName = targetFile.name,
                    needsMediaScan = true,
                    mimeType = resolvedMime,
                )
            }
        }

        val fallbackBase = File(
            context.getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS) ?: context.filesDir,
            if (hasNestedDir) "Vela/${relPath!!.relDir}" else "Vela",
        ).apply { mkdirs() }
        val fallbackFile = resolveUniqueFileInDir(context, fallbackBase.absolutePath, plan.safeName)
        return ScopedSaveTarget(
            context = context,
            plan = plan,
            contentUri = null,
            fallbackFile = fallbackFile,
            initialDisplayName = fallbackFile.name,
            needsMediaScan = true,
            mimeType = resolvedMime,
        )
    }

    fun resolveSmartDestination(
        context: Context,
        defaultDropDir: String,
        rawName: String,
        mime: String?,
        sortByCategory: Boolean = true,
    ): SmartDestination {
        val plan = planSmartDestination(defaultDropDir, rawName, mime, sortByCategory)
        val file = resolveUniqueFileInDir(context, plan.dirPath, plan.safeName)
        return SmartDestination(
            file = file,
            folderLabel = plan.folderLabel,
            isMedia = plan.isMedia,
            category = plan.category,
        )
    }

    fun resolveUniqueDropFile(context: Context, dropDirPath: String, rawName: String): File =
        resolveUniqueFileInDir(context, dropDirPath, sanitizeFilename(rawName))

    private fun resolveUniqueFileInDir(context: Context, dirPath: String, safeName: String): File {
        val primaryDir = File(dirPath)
        val targetDir = if ((primaryDir.exists() || primaryDir.mkdirs()) && primaryDir.canWrite()) {
            primaryDir
        } else {
            File(context.getExternalFilesDir(null) ?: context.filesDir, "Drop").apply { mkdirs() }
        }
        var candidate = File(targetDir, safeName)
        if (!candidate.exists()) return candidate
        val dot = safeName.lastIndexOf('.')
        val stem = if (dot > 0) safeName.substring(0, dot) else safeName
        val ext = if (dot > 0) safeName.substring(dot) else ""
        var index = 1
        while (candidate.exists()) {
            candidate = File(targetDir, "${stem}_$index$ext")
            index++
        }
        return candidate
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 1024L) return "$bytes B"
        val kb = bytes / 1024.0
        if (kb < 1024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1024.0
        if (mb < 1024.0) return String.format(Locale.US, "%.1f MB", mb)
        return String.format(Locale.US, "%.2f GB", mb / 1024.0)
    }

    fun formatThroughput(mbps: Double): String {
        if (mbps <= 0.05 || mbps.isNaN() || mbps.isInfinite()) return ""
        return if (mbps >= 100.0) {
            String.format(Locale.US, "%.0f MB/s", mbps)
        } else {
            String.format(Locale.US, "%.1f MB/s", mbps)
        }
    }

    fun stripBase64DataPrefix(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val idx = raw.indexOf("base64,")
        return if (idx >= 0) raw.substring(idx + 7).trim() else raw.trim()
    }

    fun resolveUriMetadata(resolver: ContentResolver, uri: Uri): Triple<String, String, Long> {
        var name = "file_${System.currentTimeMillis()}"
        var size = -1L
        runCatching {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val nameIdx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    val sizeIdx = c.getColumnIndex(OpenableColumns.SIZE)
                    if (nameIdx >= 0 && !c.isNull(nameIdx)) name = c.getString(nameIdx)
                    if (sizeIdx >= 0 && !c.isNull(sizeIdx)) size = c.getLong(sizeIdx)
                }
            }
        }
        if (uri.scheme == "file") {
            val f = File(uri.path ?: "")
            if (f.exists()) {
                name = f.name
                size = f.length()
            }
        }
        val mime = resolver.getType(uri) ?: guessMimeFromName(name)
        return Triple(sanitizeFilename(name), mime, max(0L, size))
    }

    const val APK_MIME = "application/vnd.android.package-archive"

    fun isApkFile(filename: String?, mime: String?): Boolean {
        if (mime != null && mime.trim().equals(APK_MIME, ignoreCase = true)) return true
        val cleanName = filename?.trim()?.lowercase(Locale.US).orEmpty()
        return cleanName.endsWith(".apk")
    }

    fun guessMimeFromName(name: String): String {
        val ext = name.substringAfterLast('.', "").lowercase(Locale.US)
        if (ext.isEmpty()) return "application/octet-stream"
        if (ext == "apk") return APK_MIME
        return MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext) ?: "application/octet-stream"
    }

    fun createImageThumbBase64(
        resolver: ContentResolver,
        uri: Uri,
        maxDim: Int = 160,
        quality: Int = 65,
    ): String? = runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxDim && bounds.outHeight / (sample * 2) >= maxDim) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val scale = maxDim.toFloat() / max(decoded.width, decoded.height).coerceAtLeast(1)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                decoded,
                (decoded.width * scale).roundToInt().coerceAtLeast(1),
                (decoded.height * scale).roundToInt().coerceAtLeast(1),
                true,
            ).also { if (it !== decoded) decoded.recycle() }
        } else {
            decoded
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 85), baos)
        bmp.recycle()
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    }.getOrNull()

    /**
     * API 26+ thumbnail loader: uses ContentResolver.loadThumbnail on API 29+ and
     * MediaMetadataRetriever / sampled BitmapFactory decode on API 26..28.
     */
    fun loadCompatThumbnail(
        context: Context,
        uri: Uri,
        maxDim: Int = 168,
        isVideo: Boolean = false,
    ): Bitmap? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val native = runCatching {
                context.contentResolver.loadThumbnail(uri, Size(maxDim, maxDim), null)
            }.getOrNull()
            if (native != null) return native
        }
        val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
        if (isVideo || mime.startsWith("video/")) {
            return runCatching {
                val retriever = MediaMetadataRetriever()
                try {
                    retriever.setDataSource(context, uri)
                    val frame = retriever.getFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                        ?: return null
                    val scale = maxDim.toFloat() / max(frame.width, frame.height).coerceAtLeast(1)
                    if (scale < 1f) {
                        Bitmap.createScaledBitmap(
                            frame,
                            (frame.width * scale).roundToInt().coerceAtLeast(1),
                            (frame.height * scale).roundToInt().coerceAtLeast(1),
                            true,
                        ).also { if (it !== frame) frame.recycle() }
                    } else frame
                } finally {
                    runCatching { retriever.release() }
                }
            }.getOrNull()
        }
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxDim && bounds.outHeight / (sample * 2) >= maxDim) {
                sample *= 2
            }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(
                    it,
                    null,
                    BitmapFactory.Options().apply {
                        inSampleSize = sample
                        inPreferredConfig = Bitmap.Config.RGB_565
                    },
                )
            }
        }.getOrNull()
    }

    fun createMediaMicroThumbBase64(
        context: Context,
        uri: Uri,
        mime: String,
        maxDim: Int = 96,
        quality: Int = 62,
    ): String? {
        if (mime.startsWith("image/")) {
            return createImageThumbBase64(context.contentResolver, uri, maxDim = maxDim, quality = quality)
        }
        if (mime.startsWith("video/")) {
            return runCatching {
                val frame = loadCompatThumbnail(context, uri, maxDim = maxDim, isVideo = true) ?: return null
                val scale = maxDim.toFloat() / max(frame.width, frame.height).coerceAtLeast(1)
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        frame,
                        (frame.width * scale).roundToInt().coerceAtLeast(1),
                        (frame.height * scale).roundToInt().coerceAtLeast(1),
                        true,
                    ).also { if (it !== frame) frame.recycle() }
                } else {
                    frame
                }
                val baos = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(30, 85), baos)
                scaled.recycle()
                Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
            }.getOrNull()
        }
        return null
    }

    fun decodeThumbBase64(b64: String?): Bitmap? {
        val clean = stripBase64DataPrefix(b64) ?: return null
        return runCatching {
            val bytes = Base64.decode(clean, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrNull()
    }

    fun decodeSampledBitmap(path: String, maxDimPx: Int = 192): Bitmap? {
        val f = File(path)
        if (!f.exists() || f.length() <= 0L) return null
        return runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
            var sample = 1
            while (bounds.outWidth / (sample * 2) >= maxDimPx && bounds.outHeight / (sample * 2) >= maxDimPx) {
                sample *= 2
            }
            BitmapFactory.decodeFile(
                path,
                BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.RGB_565
                },
            )
        }.getOrNull()
    }
}
