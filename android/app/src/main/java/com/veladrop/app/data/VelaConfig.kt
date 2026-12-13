package com.veladrop.app.data

import android.content.Context
import android.os.Build
import android.provider.Settings
import com.veladrop.app.BuildConfig
import com.veladrop.app.protocol.PairedDeviceRecord
import com.veladrop.app.protocol.ProtocolConstants
import kotlinx.serialization.encodeToString
import java.util.UUID
import java.util.concurrent.TimeUnit

class VelaConfig(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val json = ProtocolConstants.json
    private val cachedDefaultDeviceName: String by lazy { computeDefaultDeviceName() }

    val deviceId: String
        get() {
            val existing = prefs.getString(KEY_DEVICE_ID, null)?.takeIf { it.isNotBlank() }
            if (existing != null) return existing
            val generated = "android-${UUID.randomUUID().toString().replace("-", "").take(8)}"
            prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
            return generated
        }

    var deviceName: String
        get() = resolveSavedOrDefaultDeviceName(
            saved = prefs.getString(KEY_DEVICE_NAME, null),
            isCustom = prefs.getBoolean(KEY_DEVICE_NAME_CUSTOM, false),
            defaultResolved = cachedDefaultDeviceName,
            manufacturer = Build.MANUFACTURER,
            model = Build.MODEL,
            device = Build.DEVICE,
        )
        set(value) {
            val cleaned = value.trim().take(48)
            prefs.edit()
                .putString(KEY_DEVICE_NAME, cleaned)
                .putBoolean(KEY_DEVICE_NAME_CUSTOM, cleaned.isNotEmpty())
                .apply()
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

    var autoCheckUpdates: Boolean
        get() = prefs.getBoolean(KEY_AUTO_CHECK_UPDATES, true)
        set(value) {
            prefs.edit().putBoolean(KEY_AUTO_CHECK_UPDATES, value).apply()
        }

    var lastUpdateCheckAt: Long
        get() = prefs.getLong(KEY_LAST_UPDATE_CHECK_AT, 0L)
        set(value) {
            prefs.edit().putLong(KEY_LAST_UPDATE_CHECK_AT, value).apply()
        }

    var dismissedUpdateVersion: String
        get() = prefs.getString(KEY_DISMISSED_UPDATE_VERSION, null)?.trim().orEmpty()
        set(value) {
            prefs.edit().putString(KEY_DISMISSED_UPDATE_VERSION, value.trim()).apply()
        }

    var soundEnabled: Boolean
        get() = prefs.getBoolean(KEY_SOUND_ENABLED, DEFAULT_SOUND_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_SOUND_ENABLED, value).apply()
        }

    var soundVolume: Int
        get() = clampSoundVolume(prefs.getInt(KEY_SOUND_VOLUME, DEFAULT_SOUND_VOLUME))
        set(value) {
            prefs.edit().putInt(KEY_SOUND_VOLUME, clampSoundVolume(value)).apply()
        }

    var clipboardSoundEnabled: Boolean
        get() = prefs.getBoolean(KEY_CLIPBOARD_SOUND_ENABLED, DEFAULT_CLIPBOARD_SOUND_ENABLED)
        set(value) {
            prefs.edit().putBoolean(KEY_CLIPBOARD_SOUND_ENABLED, value).apply()
        }

    var mirrorNotificationsEnabled: Boolean
        get() = prefs.getBoolean(KEY_MIRROR_NOTIFICATIONS_ENABLED, false)
        set(value) {
            prefs.edit().putBoolean(KEY_MIRROR_NOTIFICATIONS_ENABLED, value).apply()
        }

    var wirelessAdbOptIn: Boolean
        get() = prefs.getBoolean(KEY_WIRELESS_ADB_OPT_IN, false)
        set(value) {
            prefs.edit().putBoolean(KEY_WIRELESS_ADB_OPT_IN, value).apply()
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

    private fun computeDefaultDeviceName(): String {
        val resolver = appContext.contentResolver
        val mfg = Build.MANUFACTURER.orEmpty()
        val mdl = Build.MODEL.orEmpty()
        val dev = Build.DEVICE.orEmpty()

        val globalName = runCatching {
            Settings.Global.getString(resolver, Settings.Global.DEVICE_NAME)
        }.getOrNull()
        val miuiName = runCatching {
            Settings.System.getString(resolver, "miui_device_name")
        }.getOrNull()

        // Fast path: if Layer 1 already has a human-readable name, skip /system/bin/getprop entirely!
        val layer1 = listOfNotNull(
            globalName?.trim()?.takeIf { it.isNotEmpty() },
            miuiName?.trim()?.takeIf { it.isNotEmpty() },
        ).firstOrNull { !isRawModelName(it, mfg, mdl, dev) }
        if (layer1 != null) {
            return layer1.take(42)
        }

        val resolvedOffline = loadCachedOrResolveOfflineModelName(mfg, mdl, dev)
        val bluetoothName = runCatching {
            Settings.Secure.getString(resolver, "bluetooth_name")
        }.getOrNull()
        return resolveFriendlyDeviceName(
            globalDeviceName = globalName,
            marketProps = listOf(resolvedOffline.getpropName),
            bluetoothName = bluetoothName,
            manufacturer = mfg,
            model = mdl,
            miuiDeviceName = miuiName,
            device = dev,
            catalogModelName = resolvedOffline.catalogName,
        )
    }

    private data class OfflineModelLookup(
        val catalogName: String?,
        val getpropName: String?,
    )

    private fun loadCachedOrResolveOfflineModelName(
        manufacturer: String,
        model: String,
        device: String,
    ): OfflineModelLookup {
        val fp = Build.FINGERPRINT?.trim().orEmpty()
        val cacheKey = if (fp.isNotEmpty()) "$CATALOG_CACHE_VERSION:$fp" else ""
        if (cacheKey.isNotEmpty() &&
            prefs.getString(KEY_CACHED_MARKET_FP, null) == cacheKey &&
            prefs.contains(KEY_CACHED_MARKET_NAME)
        ) {
            val cached = prefs.getString(KEY_CACHED_MARKET_NAME, null)?.takeIf { it.isNotBlank() }
            return OfflineModelLookup(catalogName = cached, getpropName = null)
        }

        // Layer 2: Offline Google Play Device Model Catalog (zero SELinux denials on Android 8-15)
        val catalogHit = DeviceModelCatalog.lookup(appContext, model)
            ?.takeIf { !isRawModelName(it, manufacturer, model, device) }

        // Layer 3: /system/bin/getprop OEM marketname fallback ONLY if catalog missed
        var getpropHit: String? = null
        if (catalogHit == null) {
            var fallbackProp: String? = null
            for (key in MARKET_NAME_SYSTEM_PROPS) {
                val value = readSystemPropertyViaGetprop(key) ?: continue
                if (!isRawModelName(value, manufacturer, model, device)) {
                    getpropHit = value
                    break
                } else if (fallbackProp == null) {
                    fallbackProp = value
                }
            }
            if (getpropHit == null) getpropHit = fallbackProp
        }

        val resolved = catalogHit ?: getpropHit
        if (cacheKey.isNotEmpty()) {
            prefs.edit()
                .putString(KEY_CACHED_MARKET_FP, cacheKey)
                .putString(KEY_CACHED_MARKET_NAME, resolved.orEmpty())
                .apply()
        }
        return OfflineModelLookup(catalogName = catalogHit, getpropName = getpropHit)
    }

    private fun readSystemPropertyViaGetprop(key: String): String? = runCatching {
        val proc = ProcessBuilder("/system/bin/getprop", key)
            .redirectErrorStream(true)
            .start()
        try {
            val finished = proc.waitFor(GETPROP_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            if (!finished) {
                proc.destroyForcibly()
                return@runCatching null
            }
            proc.inputStream.bufferedReader().use { it.readText() }
                .lineSequence()
                .firstOrNull()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
        } finally {
            runCatching { proc.destroy() }
        }
    }.getOrNull()

    companion object {
        private const val PREFS_NAME = "vela_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_DEVICE_NAME = "device_name"
        private const val KEY_DEVICE_NAME_CUSTOM = "device_name_custom"
        private const val KEY_CACHED_MARKET_FP = "cached_market_name_fingerprint"
        private const val KEY_CACHED_MARKET_NAME = "cached_market_name_value"
        private const val CATALOG_CACHE_VERSION = "catalog-v1"
        private const val GETPROP_TIMEOUT_MS = 400L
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
        private const val KEY_AUTO_CHECK_UPDATES = "auto_check_updates"
        private const val KEY_LAST_UPDATE_CHECK_AT = "last_update_check_at"
        private const val KEY_DISMISSED_UPDATE_VERSION = "dismissed_update_version"
        private const val KEY_SOUND_ENABLED = "sound_enabled"
        private const val KEY_SOUND_VOLUME = "sound_volume"
        private const val KEY_CLIPBOARD_SOUND_ENABLED = "clipboard_sound_enabled"
        private const val KEY_MIRROR_NOTIFICATIONS_ENABLED = "mirror_notifications_enabled"
        private const val KEY_WIRELESS_ADB_OPT_IN = "wireless_adb_opt_in"
        private const val KEY_PAIRED_DEVICES = "paired_devices_json"
        const val DEFAULT_SOUND_ENABLED = true
        const val DEFAULT_SOUND_VOLUME = 40
        const val DEFAULT_CLIPBOARD_SOUND_ENABLED = false
        const val DEFAULT_DROP_DIR = "/storage/emulated/0/Download/Vela"
        const val GALLERY_DIR = "/storage/emulated/0/Pictures/Vela"
        const val MOVIES_DIR = "/storage/emulated/0/Movies/Vela"

        private val MARKET_NAME_SYSTEM_PROPS = listOf(
            "ro.product.marketname",
            "ro.product.odm.marketname",
            "ro.product.vendor.marketname",
            "ro.product.system.marketname",
            "ro.product.vendor_dlkm.marketname",
            "ro.vendor.oplus.market.name",
            "ro.oppo.market.name",
            "ro.vivo.market.name",
            "ro.config.marketing_name",
        )

        private val RAW_MODEL_CODE_REGEX = Regex(
            "^(?:[A-Z]{1,4}[-_ ]?[0-9]{3,5}(?:[-_]?[A-Z0-9]{1,5})?|[0-9]{4}[A-Z]{2,5}[0-9A-Z]{2,6}|[A-Z][0-9]{4}[A-Z][0-9]{2}[A-Z0-9]{1,3}|RMX[0-9]{4}|CPH[0-9]{4}|V[0-9]{4}[A-Z]?|SM-[A-Z0-9]{4,8}|2[0-9]{3}[A-Z0-9]{5,8})$",
            RegexOption.IGNORE_CASE,
        )

        internal fun isRawModelName(
            candidate: String,
            manufacturer: String,
            model: String,
            device: String = "",
        ): Boolean {
            val c = candidate.trim()
            if (c.isEmpty()) return true
            val m = model.trim()
            if (m.isNotEmpty() && c.equals(m, ignoreCase = true)) return true
            val mfg = manufacturer.trim()
            if (mfg.isNotEmpty() && m.isNotEmpty() && c.equals("$mfg $m", ignoreCase = true)) return true
            val dev = device.trim()
            if (dev.isNotEmpty()) {
                if (c.equals(dev, ignoreCase = true)) return true
                if (mfg.isNotEmpty() && c.equals("$mfg $dev", ignoreCase = true)) return true
            }
            if (' ' !in c && RAW_MODEL_CODE_REGEX.matches(c)) return true
            if (mfg.isNotEmpty() && c.startsWith("$mfg ", ignoreCase = true)) {
                val rest = c.substring(mfg.length).trim()
                if (rest.isNotEmpty() && ' ' !in rest && RAW_MODEL_CODE_REGEX.matches(rest)) return true
            }
            return false
        }

        internal fun resolveSavedOrDefaultDeviceName(
            saved: String?,
            isCustom: Boolean,
            defaultResolved: String,
            manufacturer: String?,
            model: String?,
            device: String? = null,
        ): String {
            val trimmed = saved?.trim().orEmpty()
            if (trimmed.isNotEmpty()) {
                if (isCustom) return trimmed
                if (!isRawModelName(trimmed, manufacturer.orEmpty(), model.orEmpty(), device.orEmpty())) {
                    return trimmed
                }
            }
            return defaultResolved
        }

        internal fun formatLegacyManufacturerModel(manufacturer: String?, model: String?): String {
            val mdl = model?.trim().orEmpty()
            val mfg = manufacturer?.trim().orEmpty()
            if (mdl.isEmpty()) return "Android Phone"
            return if (mfg.isNotEmpty() && !mdl.startsWith(mfg, ignoreCase = true)) {
                "${mfg.replaceFirstChar { it.uppercase() }} $mdl".take(42)
            } else {
                mdl.take(42)
            }
        }

        fun resolveFriendlyDeviceName(
            globalDeviceName: String?,
            marketProps: List<String?>,
            bluetoothName: String?,
            manufacturer: String?,
            model: String?,
            miuiDeviceName: String? = null,
            device: String? = null,
            catalogModelName: String? = null,
        ): String {
            val mfg = manufacturer?.trim().orEmpty()
            val mdl = model?.trim().orEmpty()
            val dev = device?.trim().orEmpty()
            val global = globalDeviceName?.trim().orEmpty()
            val miui = miuiDeviceName?.trim().orEmpty()
            val catalog = catalogModelName?.trim().orEmpty()
            val bt = bluetoothName?.trim().orEmpty()

            // Layer 1: User-customized or human-readable DEVICE_NAME / MIUI miui_device_name
            if (global.isNotEmpty() && !isRawModelName(global, mfg, mdl, dev)) {
                return global.take(42)
            }
            if (miui.isNotEmpty() && !isRawModelName(miui, mfg, mdl, dev)) {
                return miui.take(42)
            }

            // Layer 2: Offline Google Play Device Model Catalog
            if (catalog.isNotEmpty() && !isRawModelName(catalog, mfg, mdl, dev)) {
                return catalog.take(42)
            }

            // Layer 3: Read-only OEM marketing name system properties (via /system/bin/getprop)
            val nonBlankMarket = marketProps.mapNotNull { it?.trim()?.takeIf { s -> s.isNotEmpty() } }
            val cleanMarket = nonBlankMarket.firstOrNull { !isRawModelName(it, mfg, mdl, dev) }
                ?: nonBlankMarket.firstOrNull()
            if (!cleanMarket.isNullOrBlank()) {
                return cleanMarket.take(42)
            }

            // Layer 4: Bluetooth device name fallback (Android 8-11), then raw/legacy fallback
            if (bt.isNotEmpty() && !isRawModelName(bt, mfg, mdl, dev)) {
                return bt.take(42)
            }
            if (global.isNotEmpty()) {
                return global.take(42)
            }
            if (miui.isNotEmpty()) {
                return miui.take(42)
            }
            return formatLegacyManufacturerModel(mfg, mdl)
        }

        fun shouldShowSetupCard(
            hasOverlayPermission: Boolean,
            hasBatteryExemption: Boolean,
            setupCardDismissed: Boolean,
        ): Boolean = !setupCardDismissed && (!hasOverlayPermission || !hasBatteryExemption)

        fun clampSoundVolume(volume: Int): Int = volume.coerceIn(0, 100)
    }
}
