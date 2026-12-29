package com.saenggak.silcheon

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * 예약된 알람 목록을 기기에 저장하고 AlarmManager 에 등록합니다.
 * 앱이 꺼져 있거나 휴대폰을 다시 켠 뒤에도 알람이 울리도록 합니다.
 * 알림에서 누른 "실천했어요 / 10분 뒤" 는 pending 목록에 모았다가 앱이 열릴 때 화면에 반영합니다.
 */
object AlarmStore {
    private const val ACTION_ALARM = "com.saenggak.silcheon.ALARM"
    private fun prefs(c: Context) = c.getSharedPreferences("silcheon_alarms", Context.MODE_PRIVATE)

    @Synchronized
    fun sync(c: Context, json: String) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        val old = list(c)
        for (i in 0 until old.length()) cancel(c, am, old.getJSONObject(i).getString("id"))
        val arr = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
        val now = System.currentTimeMillis()
        val keep = JSONArray()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optLong("at") < now - 6 * 3600_000L) continue // 너무 오래된 알람은 건너뜀
            schedule(c, am, o)
            keep.put(o)
        }
        prefs(c).edit().putString("list", keep.toString()).apply()
    }

    fun rescheduleAll(c: Context) = sync(c, list(c).toString())

    private fun list(c: Context): JSONArray =
        try { JSONArray(prefs(c).getString("list", "[]")) } catch (e: Exception) { JSONArray() }

    @Synchronized
    fun remove(c: Context, id: String) {
        val arr = list(c); val out = JSONArray()
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") != id) out.put(it) }
        prefs(c).edit().putString("list", out.toString()).apply()
    }

    @Synchronized
    fun add(c: Context, o: JSONObject) {
        val am = c.getSystemService(AlarmManager::class.java) ?: return
        remove(c, o.getString("id"))
        schedule(c, am, o)
        val arr = list(c).put(o)
        prefs(c).edit().putString("list", arr.toString()).apply()
    }

    private fun intent(c: Context, id: String) =
        Intent(c, AlarmReceiver::class.java).setAction(ACTION_ALARM).setData(android.net.Uri.parse("silcheon://alarm/$id"))

    private fun schedule(c: Context, am: AlarmManager, o: JSONObject) {
        val id = o.getString("id")
        val at = maxOf(o.optLong("at"), System.currentTimeMillis() + 2000)
        val pi = PendingIntent.getBroadcast(
            c, id.hashCode(),
            intent(c, id).putExtra("id", id).putExtra("text", o.optString("text")).putExtra("title", o.optString("title")).putExtra("short", o.optString("short"))
                .putExtra("at", o.optLong("at")).putExtra("repm", repMode(o)).putExtra("off", o.optLong("off")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        if (Build.VERSION.SDK_INT < 31 || am.canScheduleExactAlarms()) {
            val show = PendingIntent.getActivity(
                c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            // 알람 시계 방식: 절전 모드에서도 정확한 시간에 울립니다.
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, show), pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** 반복 방식: 예전 목록의 rep=true 는 매일(daily) */
    fun repMode(o: JSONObject): String = when (val r = o.opt("rep")) {
        is String -> r
        true -> "daily"
        else -> ""
    }

    private fun cancel(c: Context, am: AlarmManager, id: String) {
        PendingIntent.getBroadcast(
            c, id.hashCode(), intent(c, id), PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )?.let { am.cancel(it); it.cancel() }
    }

    // ---- 알림 버튼으로 한 일(실천/미루기)을 앱에 전달 ----
    @Synchronized
    fun addPending(c: Context, itemId: String, action: String) {
        val arr = try { JSONArray(prefs(c).getString("pending", "[]")) } catch (e: Exception) { JSONArray() }
        arr.put(JSONObject().put("id", itemId).put("action", action).put("at", System.currentTimeMillis()))
        prefs(c).edit().putString("pending", arr.toString()).apply()
    }

    @Synchronized
    fun takePending(c: Context): String {
        val s = prefs(c).getString("pending", "[]") ?: "[]"
        prefs(c).edit().remove("pending").apply()
        return s
    }
}
