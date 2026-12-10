package com.veladrop.app.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale

internal fun safeEqual(a: String?, b: String?): Boolean {
    if (a.isNullOrBlank() || b.isNullOrBlank()) return false
    return MessageDigest.isEqual(a.toByteArray(Charsets.UTF_8), b.toByteArray(Charsets.UTF_8))
}

internal fun headerAny(headers: Map<String, String>, vararg names: String): String? =
    names.firstNotNullOfOrNull { headers[it.lowercase(Locale.US)]?.takeIf { v -> v.isNotBlank() } }

internal fun readBodyText(
    headers: Map<String, String>,
    input: BufferedInputStream,
    limitBytes: Long = 1_048_576L,
): String {
    val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
    val isChunked = headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true
    val baos = ByteArrayOutputStream()
    if (isChunked) {
        copyChunked(input, baos) {}
    } else if (contentLength > 0L) {
        copyFixed(input, baos, contentLength.coerceAtMost(limitBytes)) {}
    }
    return baos.toString(Charsets.UTF_8.name())
}

internal fun readBodyBoundedOrNull(
    headers: Map<String, String>,
    input: BufferedInputStream,
    maxBytes: Long,
): String? {
    val contentLength = headers["content-length"]?.toLongOrNull() ?: -1L
    val isChunked = headers["transfer-encoding"]?.lowercase(Locale.US)?.contains("chunked") == true
    if (!isChunked && contentLength > maxBytes) {
        return null
    }
    val baos = ByteArrayOutputStream()
    if (isChunked) {
        var total = 0L
        val buf = ByteArray(8192)
        while (true) {
            val line = readAsciiLine(input) ?: break
            val sizeHex = line.substringBefore(';').trim()
            val chunkSize = sizeHex.toLongOrNull(16) ?: break
            if (chunkSize == 0L) {
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (total + chunkSize > maxBytes) return null
            var rem = chunkSize
            while (rem > 0L) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                if (n <= 0) break
                baos.write(buf, 0, n)
                rem -= n
                total += n
            }
            readAsciiLine(input)
        }
    } else if (contentLength > 0L) {
        copyFixed(input, baos, contentLength) {}
    }
    return baos.toString(Charsets.UTF_8.name())
}

internal fun copyFixed(
    input: InputStream,
    out: OutputStream,
    length: Long,
    onProgress: (Long) -> Unit,
): Long = LocalHttpReceiver.copyFixedStrict(input, out, length, onProgress)

internal fun copyChunked(
    input: BufferedInputStream,
    out: OutputStream,
    onProgress: (Long) -> Unit,
): Long = LocalHttpReceiver.copyChunkedStrict(input, out, onProgress)

internal fun readAsciiLine(input: BufferedInputStream): String? =
    LocalHttpReceiver.readAsciiLineStrict(input)

internal fun parseQueryParam(query: String, key: String): String? {
    if (query.isBlank()) return null
    val raw = query.split('&')
        .mapNotNull { kv ->
            val idx = kv.indexOf('=')
            if (idx <= 0) null else kv.substring(0, idx) to kv.substring(idx + 1)
        }
        .firstOrNull { it.first == key }?.second ?: return null
    return runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
}

internal fun writeHtml(out: OutputStream, code: Int, reason: String, html: String) {
    val bytes = html.toByteArray(Charsets.UTF_8)
    val header = buildString {
        append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        append("Content-Type: text/html; charset=utf-8\r\n")
        append("Content-Length: ").append(bytes.size).append("\r\n")
        append("Cache-Control: no-store\r\n")
        append("Connection: close\r\n\r\n")
    }
    out.write(header.toByteArray(Charsets.US_ASCII))
    out.write(bytes)
    out.flush()
}

internal fun writeJson(
    out: OutputStream,
    code: Int,
    reason: String,
    body: String,
    extraHeaders: Map<String, String> = emptyMap(),
    headOnly: Boolean = false,
) {
    val bytes = body.toByteArray(Charsets.UTF_8)
    val header = buildString {
        append("HTTP/1.1 ").append(code).append(' ').append(reason).append("\r\n")
        append("Content-Type: application/json; charset=utf-8\r\n")
        append("Content-Length: ").append(bytes.size).append("\r\n")
        for ((k, v) in extraHeaders) {
            append(k).append(": ").append(v).append("\r\n")
        }
        append("Access-Control-Allow-Origin: *\r\n")
        append("Connection: close\r\n\r\n")
    }
    out.write(header.toByteArray(Charsets.US_ASCII))
    if (!headOnly && bytes.isNotEmpty()) out.write(bytes)
    out.flush()
}

internal fun writeTlsRequired(out: OutputStream, httpsPort: Int) {
    writeJson(
        out,
        426,
        "Upgrade Required",
        """{"ok":false,"error":"tls_required","httpsPort":$httpsPort}""",
    )
}
