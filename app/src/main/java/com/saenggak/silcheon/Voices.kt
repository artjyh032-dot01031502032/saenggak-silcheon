package com.saenggak.silcheon

import android.content.Context
import android.content.Intent
import android.speech.tts.TextToSpeech
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * 알림 목소리 설정.
 * - 구글 음성 엔진이 있으면 그것을 씁니다 (한국어 목소리가 더 자연스럽습니다).
 * - 사용자가 고른 목소리와 목소리 높이(밝기)를 기억해 두고, 앱 화면과 알림 모두에 똑같이 씁니다.
 * - 기본값: 한국어 여성 목소리 + 조금 높고 밝은 톤.
 */
object Voices {
    private const val GOOGLE_TTS = "com.google.android.tts"
    private fun prefs(c: Context) = c.getSharedPreferences("silcheon_voice", Context.MODE_PRIVATE)

    /** 밝기 단계: 보통 1.0, 밝게 1.25, 더 밝게 1.4 (기본: 밝게) */
    fun pitch(c: Context) = prefs(c).getFloat("pitch", 1.25f)
    fun setPitch(c: Context, p: Float) = prefs(c).edit().putFloat("pitch", p.coerceIn(0.8f, 1.5f)).apply()
    fun voiceName(c: Context): String? = prefs(c).getString("voice", null)
    fun setVoiceName(c: Context, name: String) = prefs(c).edit().putString("voice", name).apply()

    /** 알림 방식: "voice" = 벨 → 할 일 읽기 (3번), "melody" = 확인할 때까지 멜로디 + 안내 멘트 */
    fun style(c: Context): String = prefs(c).getString("style", "voice") ?: "voice"
    /** 멜로디: phone(휴대폰 기본 알람음), orgel, chime, bright */
    fun tune(c: Context): String = prefs(c).getString("tune", "phone") ?: "phone"
    /** 알림 때 할 일 읽기: none(음악과 "생기실 알림입니다. 확인하세요."만), short(요점만), full(전부) */
    fun readMode(c: Context): String = prefs(c).getString("read", "short") ?: "short"
    fun setReadMode(c: Context, m: String) = prefs(c).edit().putString("read", m).apply()

    fun setStyle(c: Context, style: String, tune: String) =
        prefs(c).edit().putString("style", style).putString("tune", tune).apply()

    fun tuneUri(c: Context, name: String = tune(c)): android.net.Uri? {
        val raw = when (name) {
            "orgel" -> R.raw.tune_orgel
            "chime" -> R.raw.tune_chime
            "bright" -> R.raw.tune_bright
            else -> 0
        }
        if (raw != 0) return android.net.Uri.parse("android.resource://${c.packageName}/$raw")
        return android.media.RingtoneManager.getActualDefaultRingtoneUri(c, android.media.RingtoneManager.TYPE_ALARM)
            ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)
    }

    /** 구글 음성 엔진이 깔려 있으면 그 엔진으로 TextToSpeech 를 만듭니다. */
    fun create(c: Context, onReady: (TextToSpeech?) -> Unit): TextToSpeech {
        val hasGoogle = c.packageManager
            .queryIntentServices(Intent(TextToSpeech.Engine.INTENT_ACTION_TTS_SERVICE), 0)
            .any { it.serviceInfo.packageName == GOOGLE_TTS }
        var tts: TextToSpeech? = null
        val listener = TextToSpeech.OnInitListener { status ->
            onReady(if (status == TextToSpeech.SUCCESS) tts else null)
        }
        tts = if (hasGoogle) TextToSpeech(c, listener, GOOGLE_TTS) else TextToSpeech(c, listener)
        return tts
    }

    private fun koreanVoices(tts: TextToSpeech) = try {
        tts.voices.orEmpty()
            .filter { it.locale.language == "ko" }
            .filter { !it.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
            .sortedWith(compareBy({ gender(it.name) != "여성" }, { it.isNetworkConnectionRequired }, { it.name }))
    } catch (e: Exception) { emptyList() }

    /** 구글 한국어 목소리 이름으로 여성/남성을 알려 줍니다 (ism·kob 여성, koc·kod 남성). */
    private fun gender(name: String): String {
        val n = name.lowercase()
        return when {
            n.contains("-ism") || n.contains("-kob") || n.contains("female") -> "여성"
            n.contains("-koc") || n.contains("-kod") || n.contains("male") -> "남성"
            else -> ""
        }
    }

    /** 저장된 목소리와 밝기를 적용합니다. */
    fun apply(c: Context, tts: TextToSpeech, name: String? = voiceName(c), pitch: Float = pitch(c)) {
        tts.language = Locale.KOREAN
        val list = koreanVoices(tts)
        val chosen = list.firstOrNull { it.name == name }
            // 처음에는 여성 목소리로 알려진 것을 먼저 고릅니다 (구글 한국어: ism, kob)
            ?: list.firstOrNull { !it.isNetworkConnectionRequired && it.name.contains("ism") }
            ?: list.firstOrNull { !it.isNetworkConnectionRequired && it.name.contains("kob") }
            ?: list.firstOrNull { !it.isNetworkConnectionRequired }
        if (chosen != null) try { tts.voice = chosen } catch (_: Exception) {}
        tts.setPitch(pitch)
        tts.setSpeechRate(1.0f)
    }

    /** 앱 화면의 "목소리 고르기" 목록 */
    fun listJson(c: Context, tts: TextToSpeech?): String {
        val arr = JSONArray()
        if (tts == null) return arr.toString()
        val current = tts.voice?.name
        val count = HashMap<String, Int>()
        koreanVoices(tts).forEach { v ->
            val g = gender(v.name).ifEmpty { "목소리" }
            val n = (count[g] ?: 0) + 1
            count[g] = n
            val label = (if (g == "목소리") "목소리" else "$g 목소리") + " $n" +
                if (v.isNetworkConnectionRequired) " (인터넷 필요, 더 자연스러움)" else ""
            arr.put(
                JSONObject()
                    .put("name", v.name)
                    .put("label", label)
                    .put("selected", v.name == current)
            )
        }
        return arr.toString()
    }
}
