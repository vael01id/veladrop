package com.veladrop.app.data

import android.content.Context
import java.io.BufferedInputStream
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.GZIPInputStream

/**
 * Offline streaming lookup for Google Play supported device marketing names
 * (`assets/device_models.tsv.gz`). Runs 100% locally with zero permissions,
 * zero network calls, zero Hidden APIs, and zero SELinux getprop denials.
 */
object DeviceModelCatalog {
    const val ASSET_NAME = "device_models.tsv.gz"

    fun lookup(context: Context, model: String?): String? {
        val target = model?.trim().orEmpty()
        if (target.isEmpty()) return null
        return runCatching {
            context.assets.open(ASSET_NAME).use { stream ->
                lookupModelName(stream, target)
            }
        }.getOrNull()
    }

    fun lookupModelName(inputStream: InputStream, model: String?): String? {
        val targetKey = model?.trim()?.uppercase(Locale.US).orEmpty()
        if (targetKey.isEmpty()) return null
        return GZIPInputStream(BufferedInputStream(inputStream, 8 * 1024)).use { gz ->
            BufferedReader(InputStreamReader(gz, StandardCharsets.UTF_8), 8 * 1024).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val tabIdx = line.indexOf('\t')
                    if (tabIdx <= 0 || tabIdx >= line.length - 1) continue
                    val lineKey = line.substring(0, tabIdx)
                    val cmp = lineKey.compareTo(targetKey)
                    if (cmp == 0) {
                        return line.substring(tabIdx + 1).trim().takeIf { it.isNotEmpty() }
                    }
                    if (cmp > 0) {
                        // Catalog is lexicographically sorted by uppercase model key
                        break
                    }
                }
                null
            }
        }
    }
}
