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
        val act = MainActivity.current
        if (act != null && MainActivity.resumed) {
            // 앱을 보고 있으면 화면 안 알림(소리 + 큰 글씨 + 목소리)으로 바로 보여 줍니다.
            act.js("window.nativeTick&&nativeTick()")
            return
        }
        Notif.show(c, id, i.getStringExtra("title") ?: "생각실천", i.getStringExtra("text") ?: "")
    }
}

/** 알림의 "실천했어요" / "10분 뒤 다시" 버튼. */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val DONE = "com.saenggak.silcheon.DONE"
        const val SNOOZE = "com.saenggak.silcheon.SNOOZE"
    }

    override fun onReceive(c: Context, i: Intent) {
        val itemId = i.getStringExtra("itemId") ?: return
        NotificationManagerCompat.from(c).cancel(Notif.nid(itemId))
        when (i.action) {
            DONE -> AlarmStore.addPending(c, itemId, "done")
            SNOOZE -> {
                AlarmStore.addPending(c, itemId, "snooze")
                AlarmStore.add(
                    c, JSONObject()
                        .put("id", "$itemId:due")
                        .put("at", System.currentTimeMillis() + 10 * 60_000L)
                        .put("text", i.getStringExtra("text") ?: "")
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
