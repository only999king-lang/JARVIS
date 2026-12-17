package com.jarvis.assistant

import android.app.Notification
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService

/** Lets Jarvis read your current notifications. The user must switch this on in Android settings. */
class NotifService : NotificationListenerService() {

    override fun onListenerConnected() {
        instance = this
    }

    override fun onListenerDisconnected() {
        if (instance === this) instance = null
    }

    companion object {
        @Volatile
        var instance: NotifService? = null

        fun enabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            return flat.contains(ctx.packageName)
        }

        /** Short one-line summaries of the newest notifications. */
        fun recent(ctx: Context): List<String> {
            val svc = instance ?: return emptyList()
            val pm = ctx.packageManager
            val active = svc.activeNotifications ?: return emptyList()
            return active
                .filter { it.packageName != ctx.packageName && !it.isOngoing }
                .sortedByDescending { it.postTime }
                .take(6)
                .mapNotNull { sbn ->
                    val e = sbn.notification.extras
                    val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
                    val text = e.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
                    if (title.isBlank() && text.isBlank()) {
                        null
                    } else {
                        val label = try {
                            pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString()
                        } catch (ex: Exception) {
                            sbn.packageName
                        }
                        "$label: $title $text".trim()
                    }
                }
        }
    }
}
