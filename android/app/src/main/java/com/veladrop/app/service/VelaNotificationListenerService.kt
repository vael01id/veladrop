package com.veladrop.app.service

import android.app.Notification
import android.app.RemoteInput
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import com.veladrop.app.VelaApp
import com.veladrop.app.protocol.MirroredNotificationPayload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Opt-in Notification & OTP Mirroring + RemoteInput Quick Reply service (Milestone 10.1).
 * Does zero work unless user enables Notification Access AND turns on Mirror Notifications in Vela.
 * Bounded in-memory reply cache (max 32 entries), cleared immediately on unbind/disable.
 */
class VelaNotificationListenerService : NotificationListenerService() {
    private data class ReplyActionHolder(
        val action: Notification.Action,
        val remoteInput: RemoteInput,
        val storedAtMs: Long,
    )

    override fun onListenerConnected() {
        super.onListenerConnected()
        activeInstance = WeakReference(this)
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        replyActions.clear()
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
    }

    override fun onDestroy() {
        replyActions.clear()
        if (activeInstance?.get() === this) {
            activeInstance = null
        }
        super.onDestroy()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        val app = application as? VelaApp ?: return
        if (!app.config.mirrorNotificationsEnabled) {
            if (replyActions.isNotEmpty()) replyActions.clear()
            return
        }
        if (shouldIgnore(item)) return

        val extras = item.notification.extras ?: Bundle.EMPTY
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val bodyText = bigText.ifEmpty {
            extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        }
        if (title.isEmpty() && bodyText.isEmpty()) return

        val appName = resolveAppLabel(item.packageName)
        val otpCode = OtpExtractor.extract(title, bodyText)
        val replyPair = findReplyAction(item.notification)
        if (replyPair != null) {
            pruneReplyCacheIfNeeded()
            replyActions[item.key] = ReplyActionHolder(
                action = replyPair.first,
                remoteInput = replyPair.second,
                storedAtMs = System.currentTimeMillis(),
            )
        }

        val payload = MirroredNotificationPayload(
            id = UUID.randomUUID().toString(),
            key = item.key,
            packageName = item.packageName,
            appName = appName,
            title = title.take(120),
            text = bodyText.take(360),
            timestamp = item.postTime,
            otpCode = otpCode,
            canReply = replyPair != null,
            replyHint = replyPair?.second?.label?.toString()?.take(48),
            dismissed = false,
        )
        broadcastToPairedPcs(app, payload)
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val item = sbn ?: return
        replyActions.remove(item.key)
        val app = application as? VelaApp ?: return
        if (!app.config.mirrorNotificationsEnabled) return
        if (item.packageName == packageName) return

        val payload = MirroredNotificationPayload(
            id = UUID.randomUUID().toString(),
            key = item.key,
            packageName = item.packageName,
            dismissed = true,
        )
        broadcastToPairedPcs(app, payload)
    }

    private fun shouldIgnore(sbn: StatusBarNotification): Boolean {
        if (sbn.packageName == packageName) return true
        val notif = sbn.notification ?: return true
        val flags = notif.flags
        if ((flags and Notification.FLAG_ONGOING_EVENT) != 0) return true
        if ((flags and Notification.FLAG_FOREGROUND_SERVICE) != 0) return true
        if ((flags and Notification.FLAG_GROUP_SUMMARY) != 0) return true
        if ((flags and Notification.FLAG_LOCAL_ONLY) != 0 && notif.category == Notification.CATEGORY_SERVICE) {
            return true
        }
        if (notif.category == Notification.CATEGORY_TRANSPORT || notif.category == Notification.CATEGORY_PROGRESS) {
            return true
        }
        return false
    }

    private fun findReplyAction(notification: Notification): Pair<Notification.Action, RemoteInput>? {
        val actions = notification.actions ?: return null
        for (act in actions) {
            val inputs = act.remoteInputs ?: continue
            val first = inputs.firstOrNull()
            if (first != null && act.actionIntent != null) {
                return act to first
            }
        }
        return null
    }

    private fun resolveAppLabel(pkg: String): String = runCatching {
        val pm = packageManager
        val ai = pm.getApplicationInfo(pkg, 0)
        pm.getApplicationLabel(ai).toString().take(40)
    }.getOrElse { pkg.substringAfterLast('.').replaceFirstChar { c -> c.uppercase() } }

    private fun broadcastToPairedPcs(app: VelaApp, payload: MirroredNotificationPayload) {
        val pcs = app.repository.devices.value.filter {
            it.paired && it.online && it.kind.equals("pc", ignoreCase = true)
        }
        if (pcs.isEmpty()) return
        app.appScope.launch(Dispatchers.IO) {
            for (pc in pcs) {
                app.continuityClient.sendMirroredNotification(pc, payload)
            }
        }
    }

    companion object {
        private const val TAG = "VelaNotifMirror"
        private const val MAX_REPLY_CACHE = 32

        @Volatile
        private var activeInstance: WeakReference<VelaNotificationListenerService>? = null
        private val replyActions = ConcurrentHashMap<String, ReplyActionHolder>()

        private fun pruneReplyCacheIfNeeded() {
            if (replyActions.size < MAX_REPLY_CACHE) return
            val oldestKey = replyActions.entries.minByOrNull { it.value.storedAtMs }?.key
            if (oldestKey != null) replyActions.remove(oldestKey)
        }

        fun clearCache() {
            replyActions.clear()
        }

        fun isAccessGranted(context: Context): Boolean {
            val enabled = Settings.Secure.getString(
                context.contentResolver,
                "enabled_notification_listeners",
            ).orEmpty()
            val expected = ComponentName(context, VelaNotificationListenerService::class.java)
            return enabled.split(':').any { raw ->
                ComponentName.unflattenFromString(raw) == expected || raw.contains(context.packageName)
            }
        }

        fun replyByKey(context: Context, key: String, replyText: String): Boolean {
            val cleaned = replyText.trim()
            if (cleaned.isEmpty()) return false
            val holder = replyActions[key] ?: return false
            return runCatching {
                val fillIn = Intent()
                val bundle = Bundle().apply {
                    putCharSequence(holder.remoteInput.resultKey, cleaned)
                }
                RemoteInput.addResultsToIntent(arrayOf(holder.remoteInput), fillIn, bundle)
                holder.action.actionIntent.send(context, 0, fillIn)
                replyActions.remove(key)
                true
            }.onFailure { err ->
                Log.w(TAG, "Quick reply failed for key=$key: ${err.message}")
            }.getOrDefault(false)
        }

        fun dismissByKey(key: String): Boolean {
            replyActions.remove(key)
            val svc = activeInstance?.get() ?: return false
            return runCatching {
                svc.cancelNotification(key)
                true
            }.getOrDefault(false)
        }
    }
}
