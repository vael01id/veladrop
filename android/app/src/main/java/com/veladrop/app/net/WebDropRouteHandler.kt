package com.veladrop.app.net

import android.content.Context
import com.veladrop.app.data.VelaConfig
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.BufferedInputStream
import java.io.FileInputStream
import java.io.OutputStream
import java.net.Socket
import java.util.UUID

internal class WebDropRouteHandler(
    private val context: Context,
    private val config: VelaConfig,
    private val webDropManager: WebDropManager,
    private val json: Json,
    private val extractProvidedToken: (Map<String, String>, String) -> String?,
    private val onWebDropUpload: (
        socket: Socket,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream,
    ) -> Unit,
    private val onWebDropClipboard: (
        transferId: String,
        text: String,
    ) -> Unit = { _, _ -> },
) {
    private fun extractDropToken(headers: Map<String, String>, query: String): String? =
        headerAny(
            headers,
            ProtocolConstants.HEADER_DROP_SESSION,
            ProtocolConstants.HEADER_DROP_TOKEN,
        ) ?: extractProvidedToken(headers, query)

    internal fun handleWebDropAuth(
        remoteIp: String,
        headers: Map<String, String>,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        val body = readBodyText(headers, input, 8_192L)
        val parsed = runCatching { json.decodeFromString<WebDropAuthRequest>(body) }.getOrNull()
        val pin = parsed?.pin?.trim().orEmpty()
        when (val res = webDropManager.authenticatePin(remoteIp, pin)) {
            is WebDropAuthResult.Inactive ->
                writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            is WebDropAuthResult.RateLimited ->
                writeJson(output, 429, "Too Many Requests", """{"ok":false,"error":"too_many_attempts"}""")
            is WebDropAuthResult.InvalidPin ->
                writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_pin"}""")
            is WebDropAuthResult.Success -> {
                val resp = WebDropAuthResponse(
                    ok = true,
                    sessionToken = res.sessionToken,
                    deviceName = config.deviceName,
                    sharedFiles = res.files,
                )
                writeJson(output, 200, "OK", json.encodeToString(resp))
            }
        }
    }

    internal fun handleWebDropFiles(
        headers: Map<String, String>,
        query: String,
        output: OutputStream,
    ) {
        if (!webDropManager.isActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            return
        }
        val token = extractDropToken(headers, query)
        if (!webDropManager.validateSessionToken(token)) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_drop_token"}""")
            return
        }
        val resp = WebDropFilesResponse(ok = true, files = webDropManager.listSharedFiles())
        writeJson(output, 200, "OK", json.encodeToString(resp))
    }

    internal fun handleWebDropClipboard(
        remoteIp: String,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        if (!webDropManager.isActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            return
        }
        val token = extractDropToken(headers, query)
        if (!webDropManager.validateSessionToken(token)) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_drop_token"}""")
            return
        }
        if (!webDropManager.allowClipboardRequest(remoteIp)) {
            writeJson(output, 429, "Too Many Requests", """{"ok":false,"error":"rate_limited"}""")
            return
        }
        val rawBody = readBodyBoundedOrNull(headers, input, WebDropManager.MAX_CLIPBOARD_BODY_BYTES)
        if (rawBody == null) {
            writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"payload_too_large"}""")
            return
        }
        val parsed = runCatching { json.decodeFromString<WebDropClipboardRequest>(rawBody) }.getOrNull()
        if (parsed == null) {
            writeJson(output, 400, "Bad Request", """{"ok":false,"error":"invalid_json"}""")
            return
        }
        when (val check = WebDropManager.validateClipboardText(parsed.text)) {
            WebDropClipboardValidation.Empty -> {
                writeJson(output, 400, "Bad Request", """{"ok":false,"error":"empty_text"}""")
            }
            WebDropClipboardValidation.TooLarge -> {
                writeJson(output, 413, "Payload Too Large", """{"ok":false,"error":"payload_too_large"}""")
            }
            is WebDropClipboardValidation.Valid -> {
                val transferId = "wdclip-${UUID.randomUUID().toString().replace("-", "").take(12)}"
                onWebDropClipboard(transferId, check.text)
                val resp = WebDropClipboardResponse(ok = true, length = check.text.length)
                writeJson(output, 200, "OK", json.encodeToString(resp))
            }
        }
    }

    internal fun handleWebDropDownload(
        fileId: String,
        headers: Map<String, String>,
        query: String,
        output: OutputStream,
    ) {
        if (!webDropManager.isActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            return
        }
        val token = extractDropToken(headers, query)
        if (!webDropManager.validateSessionToken(token)) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_drop_token"}""")
            return
        }
        val item = webDropManager.findSharedFile(fileId)
        if (item == null) {
            writeJson(output, 404, "Not Found", """{"ok":false,"error":"file_not_found"}""")
            return
        }
        val stream = openSharedFileStream(item)
        if (stream == null) {
            writeJson(output, 404, "Not Found", """{"ok":false,"error":"file_unreadable"}""")
            return
        }
        stream.use { fis ->
            val safeDisp = item.name.replace("\"", "_")
            val hdr = buildString {
                append("HTTP/1.1 200 OK\r\n")
                append("Content-Type: ").append(item.mime.ifBlank { "application/octet-stream" }).append("\r\n")
                append("Content-Disposition: attachment; filename=\"").append(safeDisp).append("\"\r\n")
                if (item.sizeBytes > 0L) append("Content-Length: ").append(item.sizeBytes).append("\r\n")
                append("Access-Control-Allow-Origin: *\r\n")
                append("Connection: close\r\n\r\n")
            }
            output.write(hdr.toByteArray(Charsets.US_ASCII))
            val buf = ByteArray(65_536)
            while (true) {
                val n = fis.read(buf)
                if (n <= 0) break
                output.write(buf, 0, n)
            }
            output.flush()
        }
    }

    internal fun handleWebDropDownloadAll(
        headers: Map<String, String>,
        query: String,
        output: OutputStream,
    ) {
        if (!webDropManager.isActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            return
        }
        val token = extractDropToken(headers, query)
        if (!webDropManager.validateSessionToken(token)) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_drop_token"}""")
            return
        }
        val shared = webDropManager.snapshotSharedFiles()
        if (shared.isEmpty()) {
            writeJson(output, 404, "Not Found", """{"ok":false,"error":"no_shared_files"}""")
            return
        }
        val sources = shared.map { item ->
            ZipStreamSource(
                name = item.name,
                openStream = { openSharedFileStream(item) },
            )
        }
        val hdr = buildString {
            append("HTTP/1.1 200 OK\r\n")
            append("Content-Type: application/zip\r\n")
            append("Content-Disposition: attachment; filename=\"vela-drop.zip\"\r\n")
            append("Cache-Control: no-store\r\n")
            append("Access-Control-Allow-Origin: *\r\n")
            append("Connection: close\r\n\r\n")
        }
        output.write(hdr.toByteArray(Charsets.US_ASCII))
        output.flush()
        WebDropManager.streamZipEntries(sources, output)
        output.flush()
    }

    internal fun handleWebDropUpload(
        socket: Socket,
        headers: Map<String, String>,
        query: String,
        input: BufferedInputStream,
        output: OutputStream,
    ) {
        if (!webDropManager.isActive()) {
            writeJson(output, 403, "Forbidden", """{"ok":false,"error":"web_drop_inactive"}""")
            return
        }
        val token = extractDropToken(headers, query)
        if (!webDropManager.validateSessionToken(token)) {
            writeJson(output, 401, "Unauthorized", """{"ok":false,"error":"invalid_drop_token"}""")
            return
        }
        onWebDropUpload(socket, headers, input, output)
    }

    private fun openSharedFileStream(item: WebDropSharedFile) = runCatching {
        when {
            item.file != null && item.file.exists() -> FileInputStream(item.file)
            item.uri != null -> context.contentResolver.openInputStream(item.uri)
            else -> null
        }
    }.getOrNull()
}
