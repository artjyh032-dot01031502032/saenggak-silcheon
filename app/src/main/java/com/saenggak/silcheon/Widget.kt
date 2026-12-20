package com.saenggak.silcheon

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 휴대폰 첫 화면(홈 화면)에 놓는 큰 위젯.
 * 다음 할 일, 오늘 실천 수, 크게 누르는 "눌러서 말하기" 버튼을 보여 줍니다.
 */
class SilcheonWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) = Widget.refresh(c)
}

/** 마이크 + "생각실천" 글자만 있는 작은 위젯. 누르면 앱이 열리며 바로 녹음됩니다. */
class MicWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, mgr: AppWidgetManager, ids: IntArray) {
        for (id in ids) draw(c, mgr, id)
    }

    /** 사용자가 위젯 크기를 바꾸면 글자 크기도 맞춰 키웁니다. */
    override fun onAppWidgetOptionsChanged(c: Context, mgr: AppWidgetManager, id: Int, newOptions: android.os.Bundle) =
        draw(c, mgr, id)

    private fun draw(c: Context, mgr: AppWidgetManager, id: Int) {
        val o = mgr.getAppWidgetOptions(id)
        val h = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
        val w = o.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 110)
        val side = minOf(w, h)
        val sp = when {
            side >= 200 -> 26f
            side >= 140 -> 21f
            side >= 90 -> 17f
            else -> 13f
        }
        val v = RemoteViews(c.packageName, R.layout.widget_mic)
        v.setTextViewTextSize(R.id.m_label, android.util.TypedValue.COMPLEX_UNIT_SP, sp)
        v.setOnClickPendingIntent(R.id.m_root, Widget.micIntent(c))
        mgr.updateAppWidget(id, v)
    }
}

object Widget {
    fun micIntent(c: Context): PendingIntent = PendingIntent.getActivity(
        c, 101,
        Intent(c, MainActivity::class.java).putExtra(MainActivity.EXTRA_START_MIC, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun prefs(c: Context) = c.getSharedPreferences("silcheon_widget", Context.MODE_PRIVATE)

    /** 앱 화면에서 할 일이 바뀔 때마다 불립니다. */
    fun save(c: Context, json: String) {
        prefs(c).edit().putString("data", json).apply()
        refresh(c)
    }

    /** 알림에서 "실천했어요"를 누르면 앱을 열기 전에도 위젯에서 빼 줍니다. */
    fun markDone(c: Context, itemId: String) {
        val d = data(c)
        val arr = d.optJSONArray("items") ?: return
        val out = JSONArray()
        var removed = false
        for (i in 0 until arr.length()) arr.getJSONObject(i).let { if (it.optString("id") == itemId) removed = true else out.put(it) }
        if (!removed) return
        d.put("items", out)
        if (d.optString("day") == today()) d.put("done", d.optInt("done") + 1)
        save(c, d.toString())
    }

    private fun data(c: Context): JSONObject =
        try { JSONObject(prefs(c).getString("data", "{}") ?: "{}") } catch (e: Exception) { JSONObject() }

    fun refresh(c: Context) {
        val mgr = AppWidgetManager.getInstance(c)
        val ids = mgr.getAppWidgetIds(ComponentName(c, SilcheonWidget::class.java))
        if (ids.isEmpty()) return
        val v = RemoteViews(c.packageName, R.layout.widget)
        val d = data(c)
        val now = System.currentTimeMillis()

        // 다음 할 일: 지난 일(아직 못 한 일)이 있으면 그것부터, 없으면 가장 가까운 일
        val arr = d.optJSONArray("items") ?: JSONArray()
        var pick: JSONObject? = null
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optLong("due") > 0) { pick = o; break }
        }
        if (pick == null) {
            v.setTextViewText(R.id.w_label, "다음 할 일")
            v.setTextViewText(R.id.w_text, "예정된 일이 없어요")
            v.setTextViewText(R.id.w_when, "생각나면 아래 버튼을 누르세요")
        } else {
            val due = pick.optLong("due")
            v.setTextViewText(R.id.w_label, if (due < now) "아직 못 하신 일" else "다음 할 일")
            v.setTextViewText(R.id.w_text, pick.optString("text"))
            v.setTextViewText(R.id.w_when, whenText(due))
        }
        // 그다음 할 일 2개 + 시간 없는 메모
        val more = mutableListOf<String>()
        var skipped = false
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optLong("due") <= 0) continue
            if (!skipped && o === pick) { skipped = true; continue }
            if (more.size < 2) more.add("· ${o.optString("text")}  (${whenText(o.optLong("due"))})")
        }
        val memos = d.optJSONArray("memos") ?: JSONArray()
        for (i in 0 until memos.length()) if (more.size < 4) more.add("· 메모: ${memos.optString(i)}")
        v.setTextViewText(R.id.w_more, more.joinToString("\n"))
        v.setViewVisibility(R.id.w_more, if (more.isEmpty()) android.view.View.GONE else android.view.View.VISIBLE)

        v.setTextViewText(
            R.id.w_prog,
            if (d.optString("day") == today() && d.optInt("total") > 0) "오늘 ${d.optInt("done")}/${d.optInt("total")}" else ""
        )

        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val open = PendingIntent.getActivity(c, 100, Intent(c, MainActivity::class.java), flags)
        val mic = micIntent(c)
        v.setOnClickPendingIntent(R.id.w_root, open)
        v.setOnClickPendingIntent(R.id.w_mic, mic)
        mgr.updateAppWidget(ids, v)
    }

    private fun today(): String {
        val k = Calendar.getInstance()
        return "%04d-%02d-%02d".format(k.get(Calendar.YEAR), k.get(Calendar.MONTH) + 1, k.get(Calendar.DAY_OF_MONTH))
    }

    private fun whenText(ms: Long): String {
        val k = Calendar.getInstance().apply { timeInMillis = ms }
        val t0 = Calendar.getInstance().apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val k0 = (k.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0) }
        val diff = Math.round((k0.timeInMillis - t0.timeInMillis) / 86_400_000.0).toInt()
        val day = when (diff) {
            0 -> "오늘"; 1 -> "내일"; 2 -> "모레"; -1 -> "어제"
            else -> "${k.get(Calendar.MONTH) + 1}월 ${k.get(Calendar.DAY_OF_MONTH)}일 (${"일월화수목금토"[k.get(Calendar.DAY_OF_WEEK) - 1]})"
        }
        val h = k.get(Calendar.HOUR_OF_DAY); val m = k.get(Calendar.MINUTE)
        val ap = if (h < 12) "오전" else "오후"
        val h12 = if (h % 12 == 0) 12 else h % 12
        return "$day $ap ${h12}시" + if (m > 0) " ${m}분" else ""
    }
}
