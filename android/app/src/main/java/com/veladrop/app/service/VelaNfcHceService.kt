package com.veladrop.app.service

import android.nfc.cardemulation.HostApduService
import android.os.Bundle
import android.util.Log
import com.veladrop.app.VelaApp
import com.veladrop.app.net.NetworkUtils
import com.veladrop.app.net.NfcPeerDescriptor
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.serialization.encodeToString
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure, JVM-testable ISO 7816-4 APDU protocol for Vela NFC HCE (AID F056454C4144524F50).
 * SELECT AID replies with compact UTF-8 JSON peer descriptor + 90 00.
 */
object NfcHceProtocol {
    val AID_BYTES: ByteArray = hexToBytes(ProtocolConstants.NFC_HCE_AID)
    val SW_OK: ByteArray = byteArrayOf(0x90.toByte(), 0x00.toByte())
    val SW_NOT_FOUND: ByteArray = byteArrayOf(0x6A.toByte(), 0x82.toByte())
    val SW_INS_NOT_SUPPORTED: ByteArray = byteArrayOf(0x6D.toByte(), 0x00.toByte())

    val SELECT_AID_APDU: ByteArray = ByteArray(5 + AID_BYTES.size + 1).apply {
        this[0] = 0x00.toByte() // CLA
        this[1] = 0xA4.toByte() // INS = SELECT
        this[2] = 0x04.toByte() // P1 = select by DF name (AID)
        this[3] = 0x00.toByte() // P2
        this[4] = AID_BYTES.size.toByte() // Lc = 9
        System.arraycopy(AID_BYTES, 0, this, 5, AID_BYTES.size)
        this[5 + AID_BYTES.size] = 0x00.toByte() // Le = 256
    }

    fun hexToBytes(hex: String): ByteArray {
        val clean = hex.trim()
        require(clean.length % 2 == 0) { "Invalid hex length" }
        return ByteArray(clean.length / 2) { i ->
            clean.substring(i * 2, i * 2 + 2).toInt(16).toByte()
        }
    }

    fun isSelectVelaAid(commandApdu: ByteArray?): Boolean {
        if (commandApdu == null || commandApdu.size < 5 + AID_BYTES.size) return false
        if (commandApdu[0] != 0x00.toByte() ||
            commandApdu[1] != 0xA4.toByte() ||
            commandApdu[2] != 0x04.toByte() ||
            commandApdu[3] != 0x00.toByte()
        ) {
            return false
        }
        val lc = commandApdu[4].toInt() and 0xFF
        if (lc != AID_BYTES.size || commandApdu.size < 5 + lc) return false
        for (i in AID_BYTES.indices) {
            if (commandApdu[5 + i] != AID_BYTES[i]) return false
        }
        return true
    }

    fun buildSelectResponse(descriptor: NfcPeerDescriptor): ByteArray {
        val jsonBytes = ProtocolConstants.json.encodeToString(descriptor).toByteArray(Charsets.UTF_8)
        return ByteArray(jsonBytes.size + 2).apply {
            System.arraycopy(jsonBytes, 0, this, 0, jsonBytes.size)
            this[jsonBytes.size] = SW_OK[0]
            this[jsonBytes.size + 1] = SW_OK[1]
        }
    }

    fun parseSelectResponse(responseApdu: ByteArray?): NfcPeerDescriptor? {
        if (responseApdu == null || responseApdu.size < 4) return null
        val n = responseApdu.size
        if (responseApdu[n - 2] != SW_OK[0] || responseApdu[n - 1] != SW_OK[1]) return null
        val jsonStr = String(responseApdu, 0, n - 2, Charsets.UTF_8).trim()
        if (jsonStr.isEmpty()) return null
        return runCatching {
            ProtocolConstants.json.decodeFromString<NfcPeerDescriptor>(jsonStr)
        }.getOrNull()?.takeIf { it.deviceId.isNotBlank() }
    }

    fun handleCommandApdu(
        commandApdu: ByteArray?,
        descriptorProvider: () -> NfcPeerDescriptor,
    ): ByteArray {
        if (commandApdu == null || commandApdu.size < 4) return SW_INS_NOT_SUPPORTED
        if (commandApdu[1] != 0xA4.toByte()) return SW_INS_NOT_SUPPORTED
        if (!isSelectVelaAid(commandApdu)) return SW_NOT_FOUND
        return buildSelectResponse(descriptorProvider())
    }
}

/**
 * Android NFC Host Card Emulation service for zero-tap Android <-> Android Touch-to-Pair & Touch-to-Share.
 * Responds to SELECT AID F056454C4144524F50 with this device's compact JSON network descriptor + 90 00.
 */
class VelaNfcHceService : HostApduService() {
    override fun processCommandApdu(commandApdu: ByteArray?, extras: Bundle?): ByteArray {
        markRecentHceTouch()
        return runCatching {
            val response = NfcHceProtocol.handleCommandApdu(commandApdu) {
                val app = application as? VelaApp
                val cfg = app?.config
                NfcPeerDescriptor(
                    v = 1,
                    deviceId = cfg?.deviceId.orEmpty(),
                    name = cfg?.deviceName ?: "Android Phone",
                    kind = cfg?.deviceKind ?: "phone",
                    lanIp = NetworkUtils.detectLanIp(),
                    tailscaleIp = NetworkUtils.detectTailscaleIp(),
                    httpPort = cfg?.httpPort ?: 3103,
                )
            }
            if (NfcHceProtocol.isSelectVelaAid(commandApdu)) {
                markRecentHceTouch()
                Log.i(TAG, "HCE SELECT AID served (${response.size}B)")
            }
            response
        }.getOrElse { err ->
            Log.w(TAG, "HCE APDU error: ${err.message}")
            NfcHceProtocol.SW_NOT_FOUND
        }
    }

    override fun onDeactivated(reason: Int) {
        Log.d(TAG, "HCE deactivated (reason=$reason)")
    }

    companion object {
        private const val TAG = "VelaHce"
        private val lastHceTouchMs = AtomicLong(0L)

        @Volatile
        var lastTouchedAtMs: Long = 0L
            private set

        fun markRecentHceTouch(nowMs: Long = System.currentTimeMillis()) {
            lastHceTouchMs.set(nowMs)
            lastTouchedAtMs = nowMs
        }

        fun wasTouchedRecently(
            windowMs: Long = 2_500L,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            val prev = lastHceTouchMs.get().takeIf { it > 0L } ?: lastTouchedAtMs
            return prev > 0L && (nowMs - prev) in 0L..windowMs
        }
    }
}
