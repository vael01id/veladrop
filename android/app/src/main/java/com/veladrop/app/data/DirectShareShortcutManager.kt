package com.veladrop.app.data

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import androidx.core.app.Person
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.veladrop.app.ShareBeamActivity
import com.veladrop.app.protocol.DeviceRecord

data class DirectShareTargetSpec(
    val shortcutId: String,
    val deviceId: String,
    val label: String,
    val kind: String,
    val online: Boolean,
    val rank: Int,
)

/**
 * Publishes paired Vela devices as official Android Direct Share targets (top row of System Share Sheet)
 * via ShortcutManagerCompat. Online paired devices always rank first (rank 0..N), deduped by signature
 * so steady-state refreshes do zero redundant Binder IPC.
 */
class DirectShareShortcutManager(private val context: Context) {
    private val syncLock = Any()
    @Volatile
    private var lastSignature: String? = null

    fun syncDevices(
        allDevices: List<DeviceRecord>,
        selfDeviceId: String,
        activeTargetId: String? = null,
    ) {
        val maxSlots = runCatching {
            ShortcutManagerCompat.getMaxShortcutCountPerActivity(context)
        }.getOrDefault(DEFAULT_MAX_SHORTCUTS).coerceIn(1, DEFAULT_MAX_SHORTCUTS)

        val specs = planShortcuts(
            devices = allDevices,
            selfDeviceId = selfDeviceId,
            activeTargetId = activeTargetId,
            maxShortcuts = maxSlots,
        )
        val sig = signatureOf(specs)

        synchronized(syncLock) {
            if (sig == lastSignature) return

            val wantedIds = specs.mapTo(HashSet(specs.size)) { it.shortcutId }
            val existingIds = runCatching {
                ShortcutManagerCompat.getShortcuts(
                    context,
                    ShortcutManagerCompat.FLAG_MATCH_DYNAMIC or ShortcutManagerCompat.FLAG_MATCH_CACHED,
                ).mapNotNull { it.id }
            }.getOrDefault(emptyList())

            val staleIds = existingIds.filter { it.startsWith(SHORTCUT_ID_PREFIX) && it !in wantedIds }
            if (staleIds.isNotEmpty()) {
                runCatching { ShortcutManagerCompat.removeLongLivedShortcuts(context, staleIds) }
            }

            var allOk = true
            for (spec in specs) {
                val ok = runCatching {
                    ShortcutManagerCompat.pushDynamicShortcut(context, buildShortcut(spec))
                }.getOrDefault(false)
                if (!ok) allOk = false
            }
            if (allOk || specs.isEmpty()) {
                lastSignature = sig
            }
        }
    }

    fun reportUsed(deviceId: String) {
        val id = shortcutIdFor(deviceId)
        if (id.isBlank()) return
        runCatching { ShortcutManagerCompat.reportShortcutUsed(context, id) }
    }

    private fun buildShortcut(spec: DirectShareTargetSpec): ShortcutInfoCompat {
        val iconBmp = renderMonochromeDeviceIcon(spec.kind)
        val person = Person.Builder()
            .setName(spec.label)
            .setKey(spec.deviceId)
            .setImportant(spec.online)
            .build()
        val intent = Intent(context, ShareBeamActivity::class.java).apply {
            action = Intent.ACTION_SEND
            putExtra(EXTRA_DIRECT_TARGET_ID, spec.deviceId)
        }
        return ShortcutInfoCompat.Builder(context, spec.shortcutId)
            .setShortLabel(spec.label)
            .setLongLabel("Beam to ${spec.label}")
            .setLongLived(true)
            .setRank(spec.rank)
            .setCategories(setOf(CATEGORY_BEAM_TARGET))
            .setPerson(person)
            .setIcon(IconCompat.createWithBitmap(iconBmp))
            .setIntent(intent)
            .build()
    }

    companion object {
        const val CATEGORY_BEAM_TARGET = "com.veladrop.app.category.BEAM_TARGET"
        const val SHORTCUT_ID_PREFIX = "vela_peer_"
        const val EXTRA_DIRECT_TARGET_ID = "com.veladrop.app.EXTRA_DIRECT_TARGET_ID"
        const val DEFAULT_MAX_SHORTCUTS = 8

        private const val DISC_OBSIDIAN = 0xFF14171E.toInt()
        private const val SCREEN_SLATE = 0xFF1E2330.toInt()
        private const val RIM_HAIRLINE = 0x29FFFFFF
        private const val SILHOUETTE_PEARL = 0xFFF5F7FA.toInt()
        private const val SILHOUETTE_SUBTLE = 0xFFCBD5E1.toInt()

        fun shortcutIdFor(deviceId: String): String {
            val clean = deviceId.trim()
            return if (clean.isEmpty()) "" else "$SHORTCUT_ID_PREFIX$clean"
        }

        fun deviceIdFromShortcutId(shortcutId: String?): String? {
            val raw = shortcutId?.trim().orEmpty()
            if (!raw.startsWith(SHORTCUT_ID_PREFIX)) return null
            return raw.removePrefix(SHORTCUT_ID_PREFIX).takeIf { it.isNotBlank() }
        }

        fun planShortcuts(
            devices: List<DeviceRecord>,
            selfDeviceId: String,
            activeTargetId: String? = null,
            maxShortcuts: Int = DEFAULT_MAX_SHORTCUTS,
        ): List<DirectShareTargetSpec> {
            val cap = maxShortcuts.coerceAtLeast(0)
            if (cap == 0) return emptyList()
            val paired = VelaRepository.sortPairedTargetDevices(devices, selfDeviceId)
            val ordered = VelaRepository.sortQuickTargetDevices(paired, activeTargetId)
            val seen = HashSet<String>(ordered.size)
            val out = ArrayList<DirectShareTargetSpec>(minOf(ordered.size, cap))
            for (dev in ordered) {
                val id = dev.deviceId.trim()
                if (id.isEmpty() || !seen.add(id)) continue
                out += DirectShareTargetSpec(
                    shortcutId = shortcutIdFor(id),
                    deviceId = id,
                    label = dev.name.trim().ifBlank { id },
                    kind = dev.kind.trim().lowercase(java.util.Locale.US),
                    online = dev.online,
                    rank = out.size,
                )
                if (out.size >= cap) break
            }
            return out
        }

        fun signatureOf(specs: List<DirectShareTargetSpec>): String =
            specs.joinToString("|") { "${it.shortcutId}:${it.label}:${it.kind}:${it.online}:${it.rank}" }

        fun resolveDirectTarget(
            shortcutId: String?,
            explicitTargetId: String?,
            peers: List<DeviceRecord>,
        ): DeviceRecord? {
            val targetId = explicitTargetId?.trim()?.takeIf { it.isNotEmpty() }
                ?: deviceIdFromShortcutId(shortcutId)
                ?: return null
            return peers.firstOrNull { it.deviceId == targetId }
        }

        /**
         * Renders a crisp 96x96 Cool Slate-Obsidian monochrome circular device icon
         * (#14171E obsidian disc, rgba(255,255,255,0.16) hairline rim, #F5F7FA silhouette).
         */
        fun renderMonochromeDeviceIcon(kind: String): Bitmap {
            val size = 96
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            val cx = size * 0.5f
            val cy = size * 0.5f
            val radius = size * 0.5f - 1.5f

            val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = DISC_OBSIDIAN
            }
            c.drawCircle(cx, cy, radius, fillPaint)

            val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.4f
                color = RIM_HAIRLINE
            }
            c.drawCircle(cx, cy, radius - 1.2f, rimPaint)

            val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 3.8f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                color = SILHOUETTE_PEARL
            }
            val innerFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = SCREEN_SLATE
            }
            val accentDot = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = SILHOUETTE_SUBTLE
            }

            when (kind.lowercase(java.util.Locale.US)) {
                "phone" -> {
                    val body = RectF(34f, 22f, 62f, 74f)
                    c.drawRoundRect(body, 7f, 7f, innerFill)
                    c.drawRoundRect(body, 7f, 7f, strokePaint)
                    c.drawLine(43f, 66f, 53f, 66f, strokePaint.apply { strokeWidth = 3.0f })
                }
                "server" -> {
                    val top = RectF(26f, 28f, 70f, 44f)
                    val bot = RectF(26f, 52f, 70f, 68f)
                    c.drawRoundRect(top, 5f, 5f, innerFill)
                    c.drawRoundRect(bot, 5f, 5f, innerFill)
                    c.drawRoundRect(top, 5f, 5f, strokePaint)
                    c.drawRoundRect(bot, 5f, 5f, strokePaint)
                    c.drawCircle(34f, 36f, 2.3f, accentDot)
                    c.drawCircle(34f, 60f, 2.3f, accentDot)
                }
                else -> {
                    // Desktop / Laptop crisp monitor + minimal stand
                    val screen = RectF(23f, 26f, 73f, 58f)
                    c.drawRoundRect(screen, 6f, 6f, innerFill)
                    c.drawRoundRect(screen, 6f, 6f, strokePaint)
                    c.drawLine(48f, 58f, 48f, 68f, strokePaint)
                    c.drawLine(36f, 68f, 60f, 68f, strokePaint)
                }
            }
            return bmp
        }
    }
}
