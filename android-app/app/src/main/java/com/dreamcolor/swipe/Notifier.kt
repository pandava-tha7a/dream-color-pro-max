package com.dreamcolor.swipe

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.Build

object Notifier {
    private const val CHANNEL_ID = "gesture_debug_v2"
    private const val NOTIF_ID = 3

    fun gesture(context: Context, text: String) {
        try {
            val nm = context.getSystemService(NotificationManager::class.java) ?: return
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(CHANNEL_ID, "Gesture status", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "Shows detected gestures and action result"
                nm.createNotificationChannel(ch)
            }
            val n = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_menu_camera)
                .setContentTitle("Doom Scroller")
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setPriority(Notification.PRIORITY_HIGH)
                .setCategory(Notification.CATEGORY_STATUS)
                .setAutoCancel(true)
                .setTimeoutAfter(6000L)
                .build()
            nm.notify(NOTIF_ID, n)
        } catch (_: Exception) {
        }
    }
}
