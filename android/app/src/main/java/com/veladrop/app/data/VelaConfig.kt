package com.veladrop.app.data

import android.content.Context
import android.os.Build
import com.veladrop.app.BuildConfig
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.serialization.encodeToString
import java.util.UUID

class VelaConfig(context: Context) {
    private val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = ProtocolConstants.json

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            if (existing != null) return existing
            val generated = "android-${UUID.randomUUID().toString().replace("-", "").take(8)}"
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    var deviceName: String
        get() = prefs.getString(KEY_DEVICE_NAME, null)?.takeIf { it.isNotBlank() }
            ?: defaultDeviceName()
        set(value) {
            prefs.edit().putString(KEY_DEVICE_NAME, value.trim().take(48)).apply()
        }

    val deviceKind: String get() = "phone"
    val httpPort: Int get() = BuildConfig.LOCAL_HTTP_PORT
    val httpsPort: Int get() = httpPort + ProtocolConstants.HTTPS_PORT_OFFSET
    val accentColor: String get() = "#0A59F7"

    var token: String
        get() = prefs.getString(KEY_TOKEN, null)?.trim().orEmpty()
        set(value) {
            prefs.edit().putString(KEY_TOKEN, value.trim()).apply()
        }

    var lanServer: String
        get() = prefs.getString(KEY_LAN_SERVER, null)?.trim().orEmpty()
        set(value) {
            prefs.edit().putString(KEY_LAN_SERVER, value.trim()).apply()
        }

    var tailscaleServer: String
        get() = prefs.getString(KEY_TS_SERVER, null)?.trim().orEmpty()
        set(value) {
            prefs.edit().putString(KEY_TS_SERVER, value.trim()).apply()
        }

    var dropDirPath: String
        get() = prefs.getString(KEY_DROP_DIR, null)?.takeIf { it.isNotBlank() }
            ?: DEFAULT_DROP_DIR
        set(value) {
            prefs.edit().putString(KEY_DROP_DIR, value.trim()).apply()
        }

    var autoClipboardSync: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CLIPBOARD, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CLIPBOARD, value).apply()
        }

    var autoOpenGallery: Boolean
        get() = prefs.getBoolean(KEY_AUTO_OPEN_GALLERY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_OPEN_GALLERY, value).apply()
        }

    var sortByCategory: Boolean
        get() = prefs.getBoolean(KEY_SORT_BY_CATEGORY, true)
        set(value) {
            prefs.edit().putBoolean(KEY_SORT_BY_CATEGORY, value).apply()
        }

    var bleProximityEnabled: Boolean
        get() = prefs.getBoolean(KEY_BLE_PROXIMITY_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_BLE_PROXIMITY_ENABLED, value).apply()
        }

    var wifiDirectEnabled: Boolean
        get() = prefs.getBoolean(KEY_WIFI_DIRECT_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIFI_DIRECT_ENABLED, value).apply()
        }

    var activeTargetId: String?
        get() = prefs.getString(KEY_ACTIVE_TARGET, null)?.takeIf { it.isNotBlank() }
        set(value) {
            prefs.edit().putString(KEY_ACTIVE_TARGET, value).apply()
        }

    var permissionOnboardingPrompted: Boolean
        get() = prefs.getBoolean(KEY_PERMISSION_ONBOARDING_PROMPTED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_PERMISSION_ONBOARDING_PROMPTED, value).apply()
        }

    var setupCardDismissed: Boolean
        get() = prefs.getBoolean(KEY_SETUP_CARD_DISMISSED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_SETUP_CARD_DISMISSED, value).apply()
        }

    fun loadPairedDevices(): List<PairedDeviceRecord> {
        val raw = prefs.getString(KEY_PAIRED_DEVICES, null) ?: return emptyList()
        return runCatching {
            json.decodeFromString<List<PairedDeviceRecord>>(raw)
        }.getOrDefault(emptyList())
    }

    fun savePairedDevices(list: List<PairedDeviceRecord>) {
        runCatching {
            prefs.edit().putString(KEY_PAIRED_DEVICES, json.encodeToString(list)).apply()
        }
    }

    fun wsUrls(): List<Pair<String, String>> {
        val out = mutableListOf<Pair<String, String>>()
        val lan = lanServer.trim()
        if (lan.isNotEmpty()) {
            out += "LAN" to "ws://$lan${ProtocolConstants.PATH_WS}?token=$token"
        }
        val ts = tailscaleServer.trim()
        if (ts.isNotEmpty()) {
            out += "Relay" to "ws://$ts${ProtocolConstants.PATH_WS}?token=$token"
        }
        return out
    }

    fun vaultUploadUrls(): List<String> {
        val out = mutableListOf<String>()
        val lan = lanServer.trim()
        if (lan.isNotEmpty()) out += "http://$lan${ProtocolConstants.PATH_VAULT_UPLOAD}"
        val ts = tailscaleServer.trim()
        if (ts.isNotEmpty()) out += "http://$ts${ProtocolConstants.PATH_VAULT_UPLOAD}"
        return out
    }

    private fun defaultDeviceName(): String {
        val model = Build.MODEL?.trim().orEmpty()
        val manufacturer = Build.MANUFACTURER?.trim().orEmpty()
        if (model.isEmpty()) return "Android Phone"
        return if (manufacturer.isNotEmpty() && !model.startsWith(manufacturer, ignoreCase = true)) {
            "${manufacturer.replaceFirstChar { it.uppercase() }} $model".take(42)
        } else {
            model.take(42)
        }
    }

    companion object {
        private const val PREFS_NAME = "vela_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_TOKEN = "token"
        private const val KEY_LAN_SERVER = "lan_server"
        private const val KEY_TS_SERVER = "ts_server"
        private const val KEY_DROP_DIR = "drop_dir"
        private const val KEY_AUTO_CLIPBOARD = "auto_clipboard_sync"
        private const val KEY_AUTO_OPEN_GALLERY = "auto_open_gallery"
        private const val KEY_SORT_BY_CATEGORY = "sort_by_category"
        private const val KEY_BLE_PROXIMITY_ENABLED = "ble_proximity_enabled"
        private const val KEY_WIFI_DIRECT_ENABLED = "wifi_direct_enabled"
        private const val KEY_ACTIVE_TARGET = "active_target_id"
        private const val KEY_PERMISSION_ONBOARDING_PROMPTED = "permission_onboarding_prompted"
        private const val KEY_SETUP_CARD_DISMISSED = "setup_card_dismissed"
        private const val KEY_PAIRED_DEVICES = "paired_devices_json"
        const val DEFAULT_DROP_DIR = "/storage/emulated/0/Download/Vela"
        const val GALLERY_DIR = "/storage/emulated/0/Pictures/Vela"
        const val MOVIES_DIR = "/storage/emulated/0/Movies/Vela"

        fun shouldShowSetupCard(
            hasOverlayPermission: Boolean,
            hasBatteryExemption: Boolean,
            setupCardDismissed: Boolean,
        ): Boolean = !setupCardDismissed && (!hasOverlayPermission || !hasBatteryExemption)
    }
}
