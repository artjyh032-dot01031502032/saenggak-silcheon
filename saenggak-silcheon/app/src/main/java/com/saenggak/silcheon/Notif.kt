package com.saenggak.silcheon

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

object Notif {
    const val CHANNEL = "silcheon_alarm"

    fun createChannel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val ch = NotificationChannel(CHANNEL, "실천 알림", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "정한 시간에 할 일을 알려 드려요"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 700, 300, 700, 300, 700)
            setSound(
                sound,
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(ch)
    }

    fun nid(itemId: String) = itemId.hashCode()

    fun show(c: Context, alarmId: String, title: String, text: String) {
        createChannel(c)
        val itemId = alarmId.substringBefore(':')
        val isDue = alarmId.endsWith(":due")
        val open = PendingIntent.getActivity(
            c, nid(itemId),
            Intent(c, MainActivity::class.java)
                .putExtra(MainActivity.EXTRA_FROM_ALARM, true)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val b = NotificationCompat.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_mic)
            .setColor(0xFF16856B.toInt())
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setAutoCancel(true)
        if (isDue) {
            b.addAction(0, "실천했어요", action(c, itemId, text, ActionReceiver.DONE))
            b.addAction(0, "10분 뒤 다시", action(c, itemId, text, ActionReceiver.SNOOZE))
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try { NotificationManagerCompat.from(c).notify(nid(itemId), b.build()) } catch (_: SecurityException) {}
    }

    private fun action(c: Context, itemId: String, text: String, act: String): PendingIntent =
        PendingIntent.getBroadcast(
            c, (itemId + act).hashCode(),
            Intent(c, ActionReceiver::class.java).setAction(act).putExtra("itemId", itemId).putExtra("text", text),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
