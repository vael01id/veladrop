package com.veladrop.app.net

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.nfc.NdefMessage
import android.nfc.NdefRecord
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.tech.IsoDep
import android.nfc.tech.Ndef
import android.nfc.tech.NdefFormatable
import android.os.Build
import android.util.Log
import com.veladrop.app.protocol.DeviceRecord
import com.veladrop.app.service.NfcHceProtocol
import kotlinx.serialization.Serializable
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.Locale

@Serializable
data class NfcPeerDescriptor(
    val v: Int = 1,
    val deviceId: String,
    val name: String,
    val kind: String = "phone",
    val lanIp: String = "",
    val tailscaleIp: String = "",
    val httpPort: Int = 3103,
)

enum class NfcStatus(val label: String) {
    READY("Ready"),
    NFC_OFF("NFC Off"),
    UNAVAILABLE("Unavailable"),
}

/**
 * Pure JVM-testable codec for passive NFC sticker & deep-link URIs:
 * vela://pair?id=<deviceId>&name=<urlEnc>&ip=<lanIp>&ts=<tailscaleIp>&port=<httpPort>&kind=<pc|phone>
 */
object NfcPairUriCodec {
    private const val PREFIX = "vela://pair"

    fun buildPairUri(
        deviceId: String,
        name: String,
        lanIp: String = "",
        tailscaleIp: String = "",
        httpPort: Int = 3102,
        kind: String = "pc",
    ): String {
        val parts = mutableListOf<String>()
        parts += "id=${enc(deviceId.trim())}"
        parts += "name=${enc(name.trim().ifBlank { "Vela Device" })}"
        if (lanIp.isNotBlank()) parts += "ip=${enc(lanIp.trim())}"
        if (tailscaleIp.isNotBlank()) parts += "ts=${enc(tailscaleIp.trim())}"
        parts += "port=${httpPort.coerceIn(1, 65535)}"
        parts += "kind=${enc(kind.trim().lowercase(Locale.US).ifBlank { "pc" })}"
        return "$PREFIX?${parts.joinToString("&")}"
    }

    fun buildPairUri(device: DeviceRecord): String = buildPairUri(
        deviceId = device.deviceId,
        name = device.name,
        lanIp = device.lanIp,
        tailscaleIp = device.tailscaleIp,
        httpPort = if (device.httpPort in 1..65535) device.httpPort else if (device.kind == "phone") 3103 else 3102,
        kind = device.kind,
    )

    fun parsePairUri(rawUri: String?): NfcPeerDescriptor? {
        val trimmed = rawUri?.trim() ?: return null
        if (!trimmed.lowercase(Locale.US).startsWith(PREFIX)) return null
        val qIdx = trimmed.indexOf('?')
        if (qIdx < 0 || qIdx >= trimmed.lastIndex) return null
        val query = trimmed.substring(qIdx + 1)
        val params = HashMap<String, String>()
        for (pair in query.split('&')) {
            if (pair.isBlank()) continue
            val eq = pair.indexOf('=')
            val key = (if (eq >= 0) pair.substring(0, eq) else pair).lowercase(Locale.US).trim()
            val value = if (eq >= 0) dec(pair.substring(eq + 1)) else ""
            if (key.isNotEmpty()) params[key] = value
        }
        val id = params["id"]?.trim().orEmpty()
        if (id.isEmpty()) return null
        val kind = params["kind"]?.trim()?.lowercase(Locale.US)?.ifBlank { "pc" } ?: "pc"
        val defaultPort = if (kind == "phone") 3103 else 3102
        val port = params["port"]?.toIntOrNull()?.takeIf { it in 1..65535 } ?: defaultPort
        val name = params["name"]?.trim()?.ifBlank { "Vela Device" } ?: "Vela Device"
        val ip = params["ip"]?.trim().orEmpty().takeIf { NetworkUtils.isValidIpv4(it) }.orEmpty()
        val ts = params["ts"]?.trim().orEmpty().takeIf { NetworkUtils.isValidIpv4(it) }.orEmpty()
        return NfcPeerDescriptor(
            v = 1,
            deviceId = id,
            name = name,
            kind = kind,
            lanIp = ip,
            tailscaleIp = ts,
            httpPort = port,
        )
    }

    private fun enc(s: String): String = URLEncoder.encode(s, "UTF-8")
    private fun dec(s: String): String = runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)
}

/**
 * 100% optionally-active NFC Reader Mode & Sticker Writer (IsoDep HCE + NDEF URI).
 * Gracefully no-ops on devices without NFC hardware or when NFC is switched off.
 */
object NfcProximityManager {
    private const val TAG = "VelaNfc"

    fun getStatus(context: Context): NfcStatus {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(context) }.getOrNull()
            ?: return NfcStatus.UNAVAILABLE
        return if (runCatching { adapter.isEnabled }.getOrDefault(false)) {
            NfcStatus.READY
        } else {
            NfcStatus.NFC_OFF
        }
    }

    fun enableReaderMode(
        activity: Activity,
        onPeerDiscovered: (peer: NfcPeerDescriptor, viaHce: Boolean) -> Unit,
        onTagForWrite: ((Tag) -> Unit)? = null,
    ) {
        val adapter = runCatching { NfcAdapter.getDefaultAdapter(activity) }.getOrNull() ?: return
        if (!runCatching { adapter.isEnabled }.getOrDefault(false)) return

        val flags = NfcAdapter.FLAG_READER_NFC_A or
            NfcAdapter.FLAG_READER_NFC_B or
            NfcAdapter.FLAG_READER_NFC_F or
            NfcAdapter.FLAG_READER_NFC_V

        runCatching {
            adapter.enableReaderMode(
                activity,
                { tag ->
                    if (tag == null) return@enableReaderMode
                    if (onTagForWrite != null) {
                        onTagForWrite(tag)
                        return@enableReaderMode
                    }
                    // 1. Try Android <-> Android HCE IsoDep SELECT AID first (<4cm)
                    val hcePeer = readHcePeer(tag)
                    if (hcePeer != null) {
                        onPeerDiscovered(hcePeer, true)
                        return@enableReaderMode
                    }
                    // 2. Fallback: Passive NDEF NFC Sticker (vela://pair?...)
                    val stickerPeer = readNdefStickerPeer(tag)
                    if (stickerPeer != null) {
                        onPeerDiscovered(stickerPeer, false)
                    }
                },
                flags,
                null,
            )
        }.onFailure { err ->
            Log.w(TAG, "enableReaderMode skipped: ${err.message}")
        }
    }

    fun disableReaderMode(activity: Activity) {
        runCatching {
            NfcAdapter.getDefaultAdapter(activity)?.disableReaderMode(activity)
        }
    }

    fun writePairUriToTag(tag: Tag, pairUri: String): Result<Unit> = runCatching {
        val record = NdefRecord.createUri(pairUri)
        val message = NdefMessage(arrayOf(record))
        val msgBytes = message.toByteArray()

        val ndef = Ndef.get(tag)
        if (ndef != null) {
            ndef.connect()
            try {
                if (!ndef.isWritable) {
                    throw IllegalStateException("NFC sticker is read-only")
                }
                if (ndef.maxSize < msgBytes.size) {
                    throw IllegalStateException("Sticker too small (${ndef.maxSize}B < ${msgBytes.size}B)")
                }
                ndef.writeNdefMessage(message)
            } finally {
                runCatching { ndef.close() }
            }
            return@runCatching
        }

        val formatable = NdefFormatable.get(tag)
        if (formatable != null) {
            formatable.connect()
            try {
                formatable.format(message)
            } finally {
                runCatching { formatable.close() }
            }
            return@runCatching
        }

        throw IllegalStateException("Tag does not support NDEF")
    }

    fun extractPairDescriptorFromIntent(intent: Intent?): NfcPeerDescriptor? {
        if (intent == null) return null
        intent.dataString?.let { raw ->
            NfcPairUriCodec.parsePairUri(raw)?.let { return it }
        }
        if (intent.action == NfcAdapter.ACTION_NDEF_DISCOVERED) {
            val rawMsgs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES, NdefMessage::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableArrayExtra(NfcAdapter.EXTRA_NDEF_MESSAGES)
            }
            rawMsgs?.forEach { msg ->
                val ndefMsg = msg as? NdefMessage ?: return@forEach
                extractDescriptorFromNdefMessage(ndefMsg)?.let { return it }
            }
        }
        return null
    }

    private fun readHcePeer(tag: Tag): NfcPeerDescriptor? {
        val isoDep = IsoDep.get(tag) ?: return null
        return runCatching {
            isoDep.connect()
            isoDep.timeout = 2_000
            val response = isoDep.transceive(NfcHceProtocol.SELECT_AID_APDU)
            NfcHceProtocol.parseSelectResponse(response)
        }.onFailure { err ->
            Log.d(TAG, "IsoDep HCE probe skipped: ${err.message}")
        }.also {
            runCatching { isoDep.close() }
        }.getOrNull()
    }

    private fun readNdefStickerPeer(tag: Tag): NfcPeerDescriptor? {
        val ndef = Ndef.get(tag) ?: return null
        return runCatching {
            val cached = ndef.cachedNdefMessage
            if (cached != null) {
                extractDescriptorFromNdefMessage(cached)?.let { return@runCatching it }
            }
            ndef.connect()
            try {
                val msg = ndef.ndefMessage ?: return@runCatching null
                extractDescriptorFromNdefMessage(msg)
            } finally {
                runCatching { ndef.close() }
            }
        }.onFailure { err ->
            Log.d(TAG, "NDEF read skipped: ${err.message}")
        }.getOrNull()
    }

    private fun extractDescriptorFromNdefMessage(msg: NdefMessage): NfcPeerDescriptor? {
        for (rec in msg.records) {
            val uriStr = rec.toUri()?.toString() ?: continue
            NfcPairUriCodec.parsePairUri(uriStr)?.let { return it }
        }
        return null
    }
}
