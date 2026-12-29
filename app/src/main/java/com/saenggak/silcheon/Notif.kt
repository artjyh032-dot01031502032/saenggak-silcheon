package com.saenggak.silcheon

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat

object Notif {
    /**
     * 알림 자체는 소리 없이 띄우고, 소리(벨 → 목소리)는 AlarmService 가 순서대로 냅니다.
     * 예전 채널(silcheon_alarm)은 휴대폰 알람 벨소리가 길게 울려 목소리를 가렸기 때문에 지웁니다.
     */
    const val CHANNEL = "silcheon_alarm_v2"
    private const val OLD_CHANNEL = "silcheon_alarm"

    fun createChannel(c: Context) {
        val nm = c.getSystemService(NotificationManager::class.java) ?: return
        nm.deleteNotificationChannel(OLD_CHANNEL)
        if (nm.getNotificationChannel(CHANNEL) != null) return
        val ch = NotificationChannel(CHANNEL, "실천 알림", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "정한 시간에 할 일을 알려 드려요"
            setSound(null, null)          // 소리는 앱이 직접 냅니다
            enableVibration(false)        // 진동도 앱이 벨과 함께 냅니다
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
        }
        nm.createNotificationChannel(ch)
    }

    fun nid(itemId: String) = itemId.hashCode()

    fun build(c: Context, alarmId: String, title: String, text: String, short: String = ""): Notification {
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
            .setSilent(true)
            .setContentIntent(open)
            .setFullScreenIntent(open, true)
            .setDeleteIntent(action(c, itemId, text, ActionReceiver.QUIET, short)) // 알림을 밀어서 지우면 소리도 멈춤
            .setAutoCancel(true)
        if (isDue) {
            b.addAction(0, "실천했어요", action(c, itemId, text, ActionReceiver.DONE, short))
            b.addAction(0, "10분 뒤 다시", action(c, itemId, text, ActionReceiver.SNOOZE, short))
        }
        b.addAction(0, if (isDue) "소리 끄기" else "확인", action(c, itemId, text, ActionReceiver.QUIET, short))
        return b.build()
    }

    private fun action(c: Context, itemId: String, text: String, act: String, short: String = ""): PendingIntent =
        PendingIntent.getBroadcast(
            c, (itemId + act).hashCode(),
            Intent(c, ActionReceiver::class.java).setAction(act).putExtra("itemId", itemId).putExtra("text", text).putExtra("short", short),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
}
