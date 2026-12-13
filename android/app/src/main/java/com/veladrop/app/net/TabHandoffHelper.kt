package com.veladrop.app.net

import kotlinx.serialization.Serializable
import java.net.URI

/**
 * Pure Kotlin helper for 10.5 Real-Time Browser Tab Handoff.
 * Zero idle overhead: validates http(s) URLs, sanitizes titles, and enforces 10m TTL.
 */
object TabHandoffHelper {
    const val TAB_TTL_MS: Long = 10L * 60L * 1000L
    const val MAX_URL_LEN: Int = 2048
    const val MAX_TITLE_LEN: Int = 160
    const val MAX_BROWSER_LEN: Int = 32

    fun sanitizeUrl(raw: String): Pair<String, String>? {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_URL_LEN) return null
        if (trimmed.any { it.code < 0x20 || it.code == 0x7f }) return null
        val lower = trimmed.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) return null
        val uri = runCatching { URI(trimmed) }.getOrNull()
        if (uri != null) {
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            val cleanUri = runCatching {
                URI(scheme, null, host, uri.port, uri.rawPath, uri.rawQuery, uri.rawFragment).toASCIIString()
            }.getOrNull() ?: trimmed
            if (cleanUri.length > MAX_URL_LEN) return null
            return cleanUri to host
        }
        val url = runCatching { java.net.URL(trimmed) }.getOrNull() ?: return null
        val scheme = url.protocol?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = url.host?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.length > MAX_URL_LEN) return null
        return trimmed to host
    }

    fun sanitizeTitle(raw: String, fallbackHost: String): String {
        val collapsed = buildString {
            var prevSpace = true
            for (ch in raw) {
                if (ch.code < 0x20 || ch.code == 0x7f) continue
                if (ch.isWhitespace()) {
                    if (!prevSpace) {
                        append(' ')
                        prevSpace = true
                    }
                } else {
                    append(ch)
                    prevSpace = false
                }
                if (length >= MAX_TITLE_LEN) break
            }
        }.trim()
        return collapsed.ifEmpty { fallbackHost.take(MAX_TITLE_LEN) }
    }

    fun sanitizeBrowser(raw: String): String {
        val clean = raw.trim()
            .filter { it.isLetterOrDigit() || it == ' ' || it == '-' || it == '_' || it == '.' }
            .take(MAX_BROWSER_LEN)
            .trim()
        return clean.ifEmpty { "Browser" }
    }

    fun buildRemoteRecord(
        fromId: String,
        fromName: String,
        payload: TabHandoffPayload,
        nowMs: Long = System.currentTimeMillis(),
    ): RemoteTabHandoff? {
        if (payload.cleared) return null
        val (url, host) = sanitizeUrl(payload.url) ?: return null
        val title = sanitizeTitle(payload.title, host)
        val browser = sanitizeBrowser(payload.browser)
        return RemoteTabHandoff(
            fromId = fromId,
            fromName = fromName.ifBlank { "PC" },
            url = url,
            title = title,
            host = host,
            browser = browser,
            updatedAt = nowMs,
            expiresAt = nowMs + TAB_TTL_MS,
        )
    }

    fun isActive(record: RemoteTabHandoff?, nowMs: Long = System.currentTimeMillis()): Boolean {
        return record != null && nowMs < record.expiresAt
    }
}

@Serializable
data class TabHandoffPayload(
    val url: String = "",
    val title: String = "",
    val browser: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val cleared: Boolean = false,
)

data class RemoteTabHandoff(
    val fromId: String,
    val fromName: String,
    val url: String,
    val title: String,
    val host: String,
    val browser: String,
    val updatedAt: Long,
    val expiresAt: Long,
)
