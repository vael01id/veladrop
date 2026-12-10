package com.veladrop.app.net

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.veladrop.app.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.Locale

data class ReleaseAsset(
    val name: String,
    val size: Long,
    val downloadUrl: String,
)

data class ReleaseInfo(
    val tagName: String,
    val version: String,
    val name: String,
    val htmlUrl: String,
    val publishedAt: String,
    val apkAsset: ReleaseAsset?,
    val checksumsAsset: ReleaseAsset?,
)

sealed interface UpdateCheckResult {
    data class UpdateAvailable(val release: ReleaseInfo) : UpdateCheckResult
    data class UpToDate(val currentVersion: String, val latestVersion: String) : UpdateCheckResult
    data class Error(val message: String) : UpdateCheckResult
}

sealed interface ApkDownloadResult {
    data class Verified(
        val file: File,
        val sha256: String,
        val verifiedByChecksums: Boolean,
    ) : ApkDownloadResult

    data class Error(val message: String) : ApkDownloadResult
}

sealed interface ApkInstallLaunchResult {
    data object Launched : ApkInstallLaunchResult
    data object NeedsPermission : ApkInstallLaunchResult
    data class Error(val message: String) : ApkInstallLaunchResult
}

/**
 * Lightweight zero-telemetry release checker and SHA-256 verified APK downloader.
 * Zero background polling, zero extra Gradle dependencies, strictly HTTPS.
 */
object UpdateManager {
    const val LATEST_RELEASE_URL = "https://usevela.pages.dev/api/latest-release"
    const val AUTO_CHECK_INTERVAL_MS = 86_400_000L
    const val UPDATES_CACHE_DIR = "updates"

    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 10_000
    private const val DOWNLOAD_READ_TIMEOUT_MS = 20_000
    private const val STREAM_BUFFER_BYTES = 65_536
    private const val MAX_JSON_BYTES = 512 * 1024
    private const val MAX_CHECKSUMS_BYTES = 256 * 1024
    private const val MAX_REDIRECTS = 5
    private const val PROGRESS_EMIT_INTERVAL_MS = 120L

    private val SEMVER_REGEX = Regex("^[vV]?(\\d+)\\.(\\d+)\\.(\\d+)(?:[-+][0-9A-Za-z.-]+)?$")
    private val SHA256_LINE_REGEX = Regex("^\\s*([0-9a-fA-F]{64})\\s+(.+?)\\s*$")

    fun parseSemver(raw: String): Triple<Int, Int, Int>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val match = SEMVER_REGEX.matchEntire(trimmed) ?: return null
        val major = match.groupValues[1].toIntOrNull() ?: return null
        val minor = match.groupValues[2].toIntOrNull() ?: return null
        val patch = match.groupValues[3].toIntOrNull() ?: return null
        return Triple(major, minor, patch)
    }

    fun isNewerVersion(current: String, latest: String): Boolean {
        val cur = parseSemver(current) ?: return false
        val lat = parseSemver(latest) ?: return false
        if (lat.first != cur.first) return lat.first > cur.first
        if (lat.second != cur.second) return lat.second > cur.second
        return lat.third > cur.third
    }

    fun parseSha256Sums(content: String, targetFileName: String): String? {
        val normalizedTarget = normalizeChecksumFileName(targetFileName)
        if (normalizedTarget.isEmpty()) return null

        var basenameFallback: String? = null
        for (rawLine in content.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val match = SHA256_LINE_REGEX.matchEntire(line) ?: continue
            val hash = match.groupValues[1].lowercase(Locale.ROOT)
            val entryName = normalizeChecksumFileName(match.groupValues[2])
            if (entryName == normalizedTarget) {
                return hash
            }
            val entryBase = entryName.replace('\\', '/').substringAfterLast('/')
            if (basenameFallback == null && entryBase == normalizedTarget) {
                basenameFallback = hash
            }
        }
        return basenameFallback
    }

    fun selectAndroidApkAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
        val valid = assets.filter { it.name.isNotBlank() && it.downloadUrl.isNotBlank() }
        val preferred = valid.firstOrNull { asset ->
            val lower = asset.name.trim().lowercase(Locale.ROOT)
            lower.startsWith("vela-") && lower.endsWith("-android.apk")
        }
        if (preferred != null) return preferred
        return valid.firstOrNull { asset ->
            asset.name.trim().lowercase(Locale.ROOT).endsWith(".apk")
        }
    }

    fun findChecksumsAsset(assets: List<ReleaseAsset>): ReleaseAsset? {
        return assets.firstOrNull { asset ->
            asset.name.trim().equals("SHA256SUMS.txt", ignoreCase = true) &&
                asset.downloadUrl.isNotBlank()
        }
    }

    fun shouldAutoCheck(autoEnabled: Boolean, lastCheckedAtMs: Long, nowMs: Long): Boolean {
        if (!autoEnabled) return false
        return (nowMs - lastCheckedAtMs) >= AUTO_CHECK_INTERVAL_MS
    }

    suspend fun checkLatestRelease(currentVersion: String): UpdateCheckResult = withContext(Dispatchers.IO) {
        val userAgent = buildUserAgent(currentVersion)
        var conn: HttpURLConnection? = null
        try {
            conn = openHttpsConnection(
                urlString = LATEST_RELEASE_URL,
                userAgent = userAgent,
                accept = "application/json",
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            val code = conn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return@withContext UpdateCheckResult.Error("Update server returned HTTP $code")
            }
            val body = readBoundedUtf8(conn, MAX_JSON_BYTES)
            val root = JSONObject(body)
            val tagName = root.optString("tag_name", "").trim()
            if (parseSemver(tagName) == null) {
                return@withContext UpdateCheckResult.Error("Invalid release version metadata")
            }
            val normalizedLatest = tagName.removePrefix("v").removePrefix("V")
            val releaseName = root.optString("name", "").trim().ifEmpty { "Vela v$normalizedLatest" }
            val htmlUrl = root.optString("html_url", "").trim()
            val publishedAt = root.optString("published_at", "").trim()
            val assets = parseAssetsArray(root.optJSONArray("assets"))

            if (!isNewerVersion(currentVersion, tagName)) {
                return@withContext UpdateCheckResult.UpToDate(
                    currentVersion = currentVersion.trim().removePrefix("v").removePrefix("V"),
                    latestVersion = normalizedLatest,
                )
            }

            val release = ReleaseInfo(
                tagName = tagName,
                version = normalizedLatest,
                name = releaseName,
                htmlUrl = htmlUrl,
                publishedAt = publishedAt,
                apkAsset = selectAndroidApkAsset(assets),
                checksumsAsset = findChecksumsAsset(assets),
            )
            UpdateCheckResult.UpdateAvailable(release)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: UnknownHostException) {
            UpdateCheckResult.Error("Offline or update host unreachable")
        } catch (_: SocketTimeoutException) {
            UpdateCheckResult.Error("Update check timed out")
        } catch (e: Exception) {
            val detail = e.message?.trim().orEmpty()
            UpdateCheckResult.Error(if (detail.isNotEmpty()) detail else "Update check failed")
        } finally {
            conn?.disconnect()
        }
    }

    suspend fun downloadAndVerifyApk(
        context: Context,
        apkUrl: String,
        apkName: String,
        checksumsUrl: String?,
        onProgress: (downloaded: Long, total: Long, pct: Int) -> Unit,
        onVerifying: () -> Unit = {},
    ): ApkDownloadResult = withContext(Dispatchers.IO) {
        if (!apkUrl.trim().startsWith("https://", ignoreCase = true)) {
            return@withContext ApkDownloadResult.Error("Insecure APK download URL")
        }
        if (checksumsUrl != null && !checksumsUrl.trim().startsWith("https://", ignoreCase = true)) {
            return@withContext ApkDownloadResult.Error("Insecure checksums URL")
        }

        val safeName = sanitizeApkFileName(apkName)
        val updatesDir = File(context.cacheDir, UPDATES_CACHE_DIR)
        if (!updatesDir.exists() && !updatesDir.mkdirs()) {
            return@withContext ApkDownloadResult.Error("Could not prepare update cache")
        }
        cleanStaleUpdates(updatesDir)

        val tempFile = File(updatesDir, "$safeName.part")
        val finalFile = File(updatesDir, safeName)
        val userAgent = buildUserAgent(BuildConfig.VERSION_NAME)

        var apkConn: HttpURLConnection? = null
        try {
            apkConn = openHttpsConnection(
                urlString = apkUrl.trim(),
                userAgent = userAgent,
                accept = "application/vnd.android.package-archive, application/octet-stream",
                readTimeoutMs = DOWNLOAD_READ_TIMEOUT_MS,
            )
            val code = apkConn.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                deleteQuietly(tempFile)
                return@withContext ApkDownloadResult.Error("Download failed (HTTP $code)")
            }

            val totalBytes = apkConn.contentLengthLong
            val digest = MessageDigest.getInstance("SHA-256")
            val buffer = ByteArray(STREAM_BUFFER_BYTES)
            var downloaded = 0L
            var lastPct = -1
            var lastEmitMs = 0L

            onProgress(0L, totalBytes, 0)
            apkConn.inputStream.use { input ->
                FileOutputStream(tempFile).use { output ->
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val read = input.read(buffer)
                        if (read == -1) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        downloaded += read

                        val pct = if (totalBytes > 0L) {
                            ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                        } else {
                            0
                        }
                        val now = System.currentTimeMillis()
                        if (pct != lastPct && (now - lastEmitMs >= PROGRESS_EMIT_INTERVAL_MS || pct == 100)) {
                            lastPct = pct
                            lastEmitMs = now
                            onProgress(downloaded, totalBytes, pct)
                        }
                    }
                    output.fd.sync()
                }
            }
            if (downloaded <= 0L) {
                deleteQuietly(tempFile)
                return@withContext ApkDownloadResult.Error("Downloaded APK is empty")
            }
            onProgress(downloaded, if (totalBytes > 0L) totalBytes else downloaded, 100)

            val actualSha256 = digest.digest().joinToString("") { "%02x".format(it) }
            var verifiedByChecksums = false

            if (!checksumsUrl.isNullOrBlank()) {
                onVerifying()
                currentCoroutineContext().ensureActive()
                val checksumsBody = fetchChecksumsText(checksumsUrl.trim(), userAgent)
                if (checksumsBody == null) {
                    deleteQuietly(tempFile)
                    return@withContext ApkDownloadResult.Error("Failed to download SHA256SUMS.txt")
                }
                val expectedSha256 = parseSha256Sums(checksumsBody, apkName)
                    ?: parseSha256Sums(checksumsBody, safeName)
                if (expectedSha256 == null) {
                    deleteQuietly(tempFile)
                    return@withContext ApkDownloadResult.Error("SHA-256 verification failed")
                }
                val matches = MessageDigest.isEqual(
                    actualSha256.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8),
                    expectedSha256.lowercase(Locale.ROOT).toByteArray(Charsets.UTF_8),
                )
                if (!matches) {
                    deleteQuietly(tempFile)
                    return@withContext ApkDownloadResult.Error("SHA-256 verification failed")
                }
                verifiedByChecksums = true
            }

            if (finalFile.exists()) {
                deleteQuietly(finalFile)
            }
            if (!tempFile.renameTo(finalFile)) {
                deleteQuietly(tempFile)
                return@withContext ApkDownloadResult.Error("Could not finalize downloaded APK")
            }

            ApkDownloadResult.Verified(
                file = finalFile,
                sha256 = actualSha256,
                verifiedByChecksums = verifiedByChecksums,
            )
        } catch (ce: CancellationException) {
            deleteQuietly(tempFile)
            throw ce
        } catch (_: UnknownHostException) {
            deleteQuietly(tempFile)
            ApkDownloadResult.Error("Offline or download host unreachable")
        } catch (_: SocketTimeoutException) {
            deleteQuietly(tempFile)
            ApkDownloadResult.Error("APK download timed out")
        } catch (e: Exception) {
            deleteQuietly(tempFile)
            val detail = e.message?.trim().orEmpty()
            ApkDownloadResult.Error(if (detail.isNotEmpty()) detail else "APK download failed")
        } finally {
            apkConn?.disconnect()
        }
    }

    /**
     * Strictly Just-in-Time APK installer launcher.
     * Checks canRequestPackageInstalls() ONLY when the user taps Install Update.
     */
    fun launchApkInstall(context: Context, apkFile: File): ApkInstallLaunchResult {
        if (!apkFile.isFile) {
            return ApkInstallLaunchResult.Error("Downloaded APK is no longer available")
        }
        return runCatching {
            if (!context.packageManager.canRequestPackageInstalls()) {
                val settingsIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${context.packageName}"),
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(settingsIntent)
                return@runCatching ApkInstallLaunchResult.NeedsPermission
            }

            val apkUri = FileProvider.getUriForFile(
                context,
                "${context.packageName}.fileprovider",
                apkFile,
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(apkUri, "application/vnd.android.package-archive")
                clipData = ClipData.newRawUri(apkFile.name, apkUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(installIntent)
            ApkInstallLaunchResult.Launched
        }.getOrElse { err ->
            ApkInstallLaunchResult.Error(err.message?.takeIf { it.isNotBlank() } ?: "Could not launch installer")
        }
    }

    private fun fetchChecksumsText(urlString: String, userAgent: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = openHttpsConnection(
                urlString = urlString,
                userAgent = userAgent,
                accept = "text/plain, */*",
                readTimeoutMs = READ_TIMEOUT_MS,
            )
            if (conn.responseCode != HttpURLConnection.HTTP_OK) return null
            readBoundedUtf8(conn, MAX_CHECKSUMS_BYTES)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun openHttpsConnection(
        urlString: String,
        userAgent: String,
        accept: String,
        readTimeoutMs: Int,
    ): HttpURLConnection {
        var currentUrl = urlString
        for (hop in 0..MAX_REDIRECTS) {
            val parsed = URL(currentUrl)
            if (!parsed.protocol.equals("https", ignoreCase = true)) {
                throw IOException("Refusing non-HTTPS update URL")
            }
            val conn = (parsed.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = readTimeoutMs
                instanceFollowRedirects = false
                useCaches = false
                setRequestProperty("Accept", accept)
                setRequestProperty("User-Agent", userAgent)
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 ||
                code == 308
            ) {
                val location = conn.getHeaderField("Location")?.trim()
                conn.disconnect()
                if (location.isNullOrEmpty() || hop == MAX_REDIRECTS) {
                    throw IOException("Too many redirects while fetching update")
                }
                currentUrl = URL(parsed, location).toString()
                continue
            }
            return conn
        }
        throw IOException("Too many redirects while fetching update")
    }

    private fun readBoundedUtf8(conn: HttpURLConnection, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        conn.inputStream.use { input ->
            while (true) {
                val read = input.read(buf)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Update response exceeded size limit")
                }
                out.write(buf, 0, read)
            }
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun parseAssetsArray(array: JSONArray?): List<ReleaseAsset> {
        if (array == null) return emptyList()
        val out = ArrayList<ReleaseAsset>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val name = item.optString("name", "").trim()
            val url = item.optString("browser_download_url", "").trim()
            val size = item.optLong("size", 0L).coerceAtLeast(0L)
            if (name.isNotEmpty() && url.isNotEmpty()) {
                out += ReleaseAsset(name = name, size = size, downloadUrl = url)
            }
        }
        return out
    }

    private fun normalizeChecksumFileName(raw: String): String {
        var cleaned = raw.trim()
        if (cleaned.startsWith("*")) {
            cleaned = cleaned.drop(1).trim()
        }
        while (cleaned.startsWith("./") || cleaned.startsWith(".\\")) {
            cleaned = cleaned.drop(2)
        }
        return cleaned
    }

    private fun sanitizeApkFileName(raw: String): String {
        val base = raw.replace('\\', '/').substringAfterLast('/').trim()
        val safe = base.replace(Regex("[^A-Za-z0-9._-]"), "_")
            .trim('.')
            .ifEmpty { "vela-update.apk" }
        return if (safe.endsWith(".apk", ignoreCase = true)) safe else "$safe.apk"
    }

    private fun cleanStaleUpdates(updatesDir: File) {
        updatesDir.listFiles()?.forEach { file ->
            deleteQuietly(file)
        }
    }

    private fun deleteQuietly(file: File) {
        runCatching {
            if (file.exists()) {
                file.deleteRecursively()
            }
        }
    }

    private fun buildUserAgent(version: String): String {
        val cleaned = version.trim().removePrefix("v").removePrefix("V").ifEmpty { "0.0.0" }
        return "Vela-Android/$cleaned"
    }
}
