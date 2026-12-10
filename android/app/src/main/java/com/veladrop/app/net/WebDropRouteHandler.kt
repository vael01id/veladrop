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
) {
    private fun extractDropToken(headers: Map<String, String>, query: String): String? =
        headerAny(headers, ProtocolConstants.HEADER_DROP_TOKEN)
            ?: extractProvidedToken(headers, query)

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
        val stream = runCatching {
            when {
                item.file != null && item.file.exists() -> FileInputStream(item.file)
                item.uri != null -> context.contentResolver.openInputStream(item.uri)
                else -> null
            }
        }.getOrNull()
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
}
