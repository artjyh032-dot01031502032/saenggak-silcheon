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

    /** 밝기 단계: 보통 1.0, 밝게 1.15, 더 밝게 1.3 */
    fun pitch(c: Context) = prefs(c).getFloat("pitch", 1.15f)
    fun setPitch(c: Context, p: Float) = prefs(c).edit().putFloat("pitch", p.coerceIn(0.8f, 1.5f)).apply()
    fun voiceName(c: Context): String? = prefs(c).getString("voice", null)
    fun setVoiceName(c: Context, name: String) = prefs(c).edit().putString("voice", name).apply()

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
            .sortedWith(compareBy({ it.isNetworkConnectionRequired }, { it.name }))
    } catch (e: Exception) { emptyList() }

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
        tts.setSpeechRate(0.95f)
    }

    /** 앱 화면의 "목소리 고르기" 목록 */
    fun listJson(c: Context, tts: TextToSpeech?): String {
        val arr = JSONArray()
        if (tts == null) return arr.toString()
        val current = tts.voice?.name
        koreanVoices(tts).forEachIndexed { i, v ->
            arr.put(
                JSONObject()
                    .put("name", v.name)
                    .put("label", "목소리 ${i + 1}" + if (v.isNetworkConnectionRequired) " (인터넷 필요)" else "")
                    .put("selected", v.name == current)
            )
        }
        return arr.toString()
    }
}
