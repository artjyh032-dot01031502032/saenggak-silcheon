package com.saenggak.silcheon

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.media.ToneGenerator
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener

/**
 * 알림 소리를 순서대로 들려 줍니다.
 *   벨소리 약 2.5초 → 벨 멈춤 → 목소리 안내 → 4초 쉼  (제시간 알림은 3번, 미리 알림은 1번)
 * 목소리가 나오는 동안에는 벨이 울리지 않습니다.
 * "실천했어요 / 10분 뒤 다시 / 소리 끄기 / 알겠어요" 중 아무거나 누르면 바로 멈춥니다.
 *
 * 설정에서 "멜로디 계속"을 고르면 (제시간 알림):
 *   고른 멜로디가 확인할 때까지 계속 울리고, 15초마다 멜로디를 줄이고
 *   "생기실 알림입니다. 지금 바로 확인하세요." 라고 말합니다. (최대 10분)
 */
class AlarmService : Service() {

    companion object {
        @Volatile var instance: AlarmService? = null
        private const val BELL_MS = 2_500L
        private const val PAUSE_MS = 4_000L
        private const val DUE_ROUNDS = 3
        private const val PRAISE_NID = 7_777
        private const val PRAISE_ID = "praise"
        private const val MENT_ID = "ment"
        private const val MENT_EVERY_MS = 15_000L
        private const val MELODY_MAX_MS = 10 * 60_000L

        fun start(c: Context, alarmId: String, title: String, text: String, short: String = "") {
            val i = Intent(c, AlarmService::class.java)
                .putExtra("id", alarmId).putExtra("title", title).putExtra("text", text).putExtra("short", short)
            c.startForegroundService(i)
        }

        /** "잘하셨어요! 실천 완료!" 칭찬 음성. 알림이 울리는 중이면 멈추고 말합니다. */
        fun praise(c: Context) {
            val s = instance
            if (s != null) { s.startPraise(); return }
            try {
                c.startForegroundService(Intent(c, AlarmService::class.java).putExtra("praise", true))
            } catch (_: Exception) {}
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null
    private var tone: ToneGenerator? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var wake: PowerManager.WakeLock? = null
    private var focus: AudioFocusRequest? = null

    private var alarmId = ""
    private var title = ""
    private var text = ""
    private var short = ""
    private var read = "short"
    private var round = 0
    private var rounds = 1
    private var melodyMode = false

    private val alarmAttrs: AudioAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_ALARM)
        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
        .build()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        tts = Voices.create(this) { t ->
            if (t != null) {
                Voices.apply(this, t)
                // 목소리도 "알람 음량"으로 크게 나오게 합니다.
                t.setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {}
                    override fun onDone(utteranceId: String?) { main.post { afterVoice(utteranceId) } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) { main.post { afterVoice(utteranceId) } }
                })
                ttsReady = true
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.getBooleanExtra("praise", false) == true) {
            val n = androidx.core.app.NotificationCompat.Builder(this, Notif.CHANNEL)
                .setSmallIcon(R.drawable.ic_stat_mic).setContentTitle("잘하셨어요! 실천 완료")
                .setSilent(true).build()
            Notif.createChannel(this)
            if (Build.VERSION.SDK_INT >= 29) startForeground(PRAISE_NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            else startForeground(PRAISE_NID, n)
            startPraise()
            return START_NOT_STICKY
        }
        alarmId = intent?.getStringExtra("id") ?: run { stopSelf(); return START_NOT_STICKY }
        title = intent.getStringExtra("title") ?: "생기실"
        text = intent.getStringExtra("text") ?: ""
        short = intent.getStringExtra("short").orEmpty().ifBlank { "할 일" }
        read = Voices.readMode(this)
        rounds = if (alarmId.endsWith(":due")) DUE_ROUNDS else 1

        val itemId = alarmId.substringBefore(':')
        val n = Notif.build(this, alarmId, title, text, short)
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(Notif.nid(itemId), n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(Notif.nid(itemId), n)
        }

        // 앞의 알림이 울리고 있었다면 멈추고 새 알림으로 처음부터 시작
        main.removeCallbacksAndMessages(null)
        stopBell(); tts?.stop()
        melodyMode = alarmId.endsWith(":due") && Voices.style(this) == "melody"
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "silcheon:alarm")
                .apply { acquire(if (melodyMode) MELODY_MAX_MS + 60_000L else 3 * 60_000L) }
        }
        requestFocus()
        round = 0
        if (melodyMode) startMelody() else nextRound()
        return START_NOT_STICKY
    }

    private fun nextRound() {
        if (round >= rounds) { quiet(keepNotification = true); return }
        round++
        playBell()
        // "음악만"이면 멜로디를 조금 더 길게 들려 줍니다.
        main.postDelayed({ stopBell(); speak() }, if (read == "none") 6_000L else BELL_MS)
    }

    /** 확인할 때까지 멜로디를 계속 울리고, 사이사이 안내 멘트를 합니다. */
    private fun startMelody() {
        playBell()
        main.postDelayed({ ment() }, 3_000L)
        main.postDelayed({ quiet(keepNotification = true) }, MELODY_MAX_MS)
    }

    private fun ment() {
        if (!ttsReady) { main.postDelayed({ ment() }, 2_000L); return }
        try { player?.setVolume(0.15f, 0.15f) } catch (_: Exception) {}
        vibrate()
        val words = when (read) {
            "full" -> "생기실 알림입니다. 확인하세요. $text."
            "short" -> "생기실 알림입니다. $short. 확인하세요."
            else -> "생기실 알림입니다. 확인하세요."
        }
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
        tts?.speak(words, TextToSpeech.QUEUE_FLUSH, params, MENT_ID)
    }

    private fun speak() {
        // 알림 때 할 일 읽기 설정: 음악만 / 요점만 / 전부
        val pre = !alarmId.endsWith(":due")
        val words = when (read) {
            "full" -> if (round == 1) "생기실 알림입니다. $title. $text." else "다시 알려 드려요. $text. 하실 시간이에요."
            "short" -> if (pre) "생기실 알림입니다. $title. $short." else if (round == 1) "생기실 알림입니다. $short 시간이에요. 확인하세요." else "다시 알려 드려요. $short 시간이에요."
            else -> if (pre) "생기실 알림입니다. $title. 확인하세요." else "생기실 알림입니다. 확인하세요."
        }
        if (!ttsReady) {
            // 음성 엔진이 아직 준비되지 않았으면 조금 기다렸다가 한 번 더 시도
            main.postDelayed({ if (ttsReady) speak() else afterVoice("r$round") }, 2_000L)
            return
        }
        val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
        tts?.speak(words, TextToSpeech.QUEUE_FLUSH, params, "r$round")
    }

    /** 벨·반복을 멈추고 칭찬 한 마디를 한 뒤 끝냅니다. */
    fun startPraise() {
        main.removeCallbacksAndMessages(null)
        stopBell()
        tts?.stop()
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.cancel()
        round = 0; rounds = 0; melodyMode = false
        requestFocus()
        if (wake == null) {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "silcheon:praise").apply { acquire(30_000L) }
        }
        val say = Runnable {
            val params = Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1.0f) }
            tts?.speak("잘하셨어요! 실천 완료!", TextToSpeech.QUEUE_FLUSH, params, PRAISE_ID)
        }
        if (ttsReady) main.postDelayed(say, 200)
        else main.postDelayed({ if (ttsReady) say.run() else quiet(false) }, 2_000L)
        // 혹시 음성 엔진이 끝을 알려 주지 않아도 10초 뒤에는 정리합니다.
        main.postDelayed({ quiet(false) }, 10_000L)
    }

    private fun afterVoice(id: String?) {
        if (id == PRAISE_ID) { quiet(false); return }
        if (id == MENT_ID) {
            if (!melodyMode) return
            try { player?.setVolume(1f, 1f) } catch (_: Exception) {}
            main.postDelayed({ ment() }, MENT_EVERY_MS)
            return
        }
        if (id != "r$round") return
        main.postDelayed({ nextRound() }, PAUSE_MS)
    }

    private fun playBell() {
        vibrate()
        try {
            val uri = Voices.tuneUri(this)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            player = MediaPlayer().apply {
                setAudioAttributes(alarmAttrs)
                setDataSource(this@AlarmService, uri)
                isLooping = true
                prepare()
                start()
            }
        } catch (e: Exception) {
            player = null
            try {
                tone = ToneGenerator(AudioManager.STREAM_ALARM, 100).also {
                    it.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, BELL_MS.toInt())
                }
            } catch (_: Exception) {}
        }
    }

    private fun stopBell() {
        try { player?.stop() } catch (_: Exception) {}
        player?.release(); player = null
        tone?.release(); tone = null
    }

    private fun vibrate() {
        val v = getSystemService(VIBRATOR_SERVICE) as? Vibrator ?: return
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 700, 300, 700), -1))
    }

    private fun requestFocus() {
        val am = getSystemService(AUDIO_SERVICE) as AudioManager
        focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
            .setAudioAttributes(alarmAttrs).build().also { am.requestAudioFocus(it) }
    }

    /** 소리를 모두 멈춥니다. keepNotification=true 이면 알림은 남겨 두어 나중에 누를 수 있게 합니다. */
    fun quiet(keepNotification: Boolean) {
        melodyMode = false
        main.removeCallbacksAndMessages(null)
        stopBell()
        tts?.stop()
        (getSystemService(VIBRATOR_SERVICE) as? Vibrator)?.cancel()
        focus?.let { (getSystemService(AUDIO_SERVICE) as AudioManager).abandonAudioFocusRequest(it) }
        focus = null
        wake?.let { if (it.isHeld) it.release() }
        wake = null
        stopForeground(if (keepNotification) STOP_FOREGROUND_DETACH else STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        stopBell()
        tts?.shutdown()
        wake?.let { if (it.isHeld) it.release() }
        if (instance === this) instance = null
        super.onDestroy()
    }
}
