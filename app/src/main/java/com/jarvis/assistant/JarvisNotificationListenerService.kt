package com.jarvis.assistant

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class JarvisNotificationListenerService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        NotificationReplyManager.onNotificationPosted(
            key = sbn?.key,
            pkg = sbn?.packageName,
            notification = sbn?.notification
        )
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        NotificationReplyManager.onNotificationRemoved(sbn?.key)
    }
}
