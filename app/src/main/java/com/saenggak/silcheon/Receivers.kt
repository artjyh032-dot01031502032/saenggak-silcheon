package com.saenggak.silcheon

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import org.json.JSONObject

/** 예약한 시간이 되면 실행됩니다. */
class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val id = i.getStringExtra("id") ?: return
        AlarmStore.remove(c, id)
        // 반복 알림이면 앱을 열지 않아도 다음 알릴 날(공휴일·주말 규칙 지켜서) 같은 시간에 다시 예약
        val mode = i.getStringExtra("repm") ?: ""
        if (mode.isNotEmpty()) {
            val off = i.getLongExtra("off", 0L)
            val next = Holidays.next(mode, i.getLongExtra("at", System.currentTimeMillis()), off)
            AlarmStore.add(
                c, JSONObject().put("id", id).put("at", next).put("rep", mode).put("off", off)
                    .put("text", i.getStringExtra("text") ?: "").put("title", i.getStringExtra("title") ?: "생기실")
                    .put("short", i.getStringExtra("short") ?: "")
            )
        }
        // 소리(벨 → 목소리, 반복)와 알림은 AlarmService 가 맡습니다.
        try {
            AlarmService.start(c, id, i.getStringExtra("title") ?: "생기실", i.getStringExtra("text") ?: "", i.getStringExtra("short") ?: "")
        } catch (e: Exception) {
            // 서비스를 시작할 수 없는 드문 경우: 소리 없는 알림이라도 띄웁니다.
            try {
                androidx.core.app.NotificationManagerCompat.from(c).notify(
                    Notif.nid(id.substringBefore(':')),
                    Notif.build(c, id, i.getStringExtra("title") ?: "생기실", i.getStringExtra("text") ?: "")
                )
            } catch (_: SecurityException) {}
        }
        // 앱을 보고 있으면 큰 글씨 알림 화면도 바로 띄웁니다.
        val act = MainActivity.current
        if (act != null && MainActivity.resumed) act.js("window.nativeTick&&nativeTick()")
    }
}

/** 알림의 "실천했어요" / "10분 뒤 다시" 버튼. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val DONE = "com.saenggak.silcheon.DONE"
        const val SNOOZE = "com.saenggak.silcheon.SNOOZE"
        const val QUIET = "com.saenggak.silcheon.QUIET"
    }

    override fun onReceive(c: Context, i: Intent) {
        val itemId = i.getStringExtra("itemId") ?: return
        if (i.action == QUIET) {
            // 소리만 멈추고 알림은 남겨 둡니다 (나중에 "실천했어요"를 누를 수 있게).
            AlarmService.instance?.quiet(keepNotification = true)
            return
        }
        if (i.action != DONE) AlarmService.instance?.quiet(keepNotification = false)
        NotificationManagerCompat.from(c).cancel(Notif.nid(itemId))
        when (i.action) {
            DONE -> {
                AlarmStore.addPending(c, itemId, "done")
                Widget.markDone(c, itemId)
                AlarmService.praise(c)
            }
            SNOOZE -> {
                AlarmStore.addPending(c, itemId, "snooze")
                AlarmStore.add(
                    c, JSONObject()
                        .put("id", "$itemId:due")
                        .put("at", System.currentTimeMillis() + 10 * 60_000L)
                        .put("text", i.getStringExtra("text") ?: "")
                        .put("short", i.getStringExtra("short") ?: "")
                        .put("title", "다시 알려 드려요")
                )
            }
        }
        MainActivity.current?.js("window.nativeResume&&nativeResume()")
    }
}

/** 휴대폰을 다시 켜거나 앱을 업데이트한 뒤 알람을 다시 등록합니다. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == Intent.ACTION_BOOT_COMPLETED || i.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            AlarmStore.rescheduleAll(c)
        }
    }
}
