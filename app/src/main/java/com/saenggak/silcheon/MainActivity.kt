package com.saenggak.silcheon

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import org.json.JSONObject

/**
 * 생기실 화면(assets/www/index.html)을 WebView로 보여 주고,
 * 음성 인식 · 음성 읽기 · 알람 예약을 안드로이드 기능으로 연결합니다.
 */
class MainActivity : Activity() {

    companion object {
        @Volatile var current: MainActivity? = null
        @Volatile var resumed = false
        const val EXTRA_FROM_ALARM = "fromAlarm"
        const val EXTRA_START_MIC = "startMic"
        const val ACTION_SPEAK = "com.saenggak.silcheon.SPEAK"
        private const val REQ_MIC = 1
        private const val REQ_NOTIF = 2
    }

    private lateinit var web: WebView
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    @Volatile private var startMic = false

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.getBooleanExtra(EXTRA_FROM_ALARM, false) == true) wakeForAlarm()
        startMic = intent?.getBooleanExtra(EXTRA_START_MIC, false) == true || intent?.action == ACTION_SPEAK

        val root = FrameLayout(this)
        root.setBackgroundColor(0xFF16856B.toInt())
        web = WebView(this)
        root.addView(web, FrameLayout.LayoutParams(-1, -1))
        setContentView(root)
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            WindowInsetsCompat.CONSUMED
        }

        web.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            textZoom = 100
        }
        web.webViewClient = WebViewClient()
        web.addJavascriptInterface(Bridge(), "Android")
        web.loadUrl("file:///android_asset/www/index.html")

        Notif.createChannel(this)
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIF)
        }

        tts = Voices.create(this) { t ->
            if (t != null) {
                Voices.apply(this, t)
                ttsReady = true
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (intent.getBooleanExtra(EXTRA_FROM_ALARM, false)) wakeForAlarm()
        if (intent.getBooleanExtra(EXTRA_START_MIC, false) || intent.action == ACTION_SPEAK) startMic = true
    }

    override fun onResume() {
        super.onResume()
        current = this
        resumed = true
        js("window.nativeResume&&nativeResume()")
    }

    override fun onPause() {
        resumed = false
        stopPreviewTune()
        super.onPause()
    }

    override fun onDestroy() {
        if (current === this) current = null
        session = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        tts?.shutdown()
        web.destroy()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        web.evaluateJavascript("window.nativeBack?nativeBack():false") { handled ->
            if (handled != "true") moveTaskToBack(true)
        }
    }

    /** 잠금 화면 위에 알림 화면을 띄우고 화면을 켭니다. */
    private fun wakeForAlarm() {
        if (Build.VERSION.SDK_INT >= 27) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
    }

    fun js(code: String) {
        runOnUiThread { if (!isDestroyed) web.evaluateJavascript(code, null) }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        if (requestCode == REQ_MIC) {
            if (grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED) beginSession()
            else js("__sp.fail('not_granted')")
        }
    }

    // ---------------- 음성 인식 (이어 듣기) ----------------
    // 안드로이드 기본 음성 인식은 몇 초만 조용해도 끝나 버립니다.
    // 그래서 사용자가 버튼을 다시 누르거나 오래 조용할 때까지 자동으로 다시 듣기를 이어 갑니다.
    private val main = Handler(Looper.getMainLooper())
    private var session = false        // 듣기 중인지
    private var userStopped = false    // 사용자가 버튼을 다시 눌렀는지
    private var sessionStart = 0L
    private var lastSpeech = 0L
    private var heardAny = false
    private var lastPartial = ""
    private var readyBuzzed = false       // 이번 구간에서 화면에 보여 준 마지막 글자 (버리지 않으려고 기억)
    private val SILENCE_END_MS = 5_000L    // 말이 끊기고 5초가 지나면 끝
    private val MAX_SESSION_MS = 120_000L  // 한 번에 최대 2분

    private fun beginSession() {
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            js("__sp.fail('unavailable')"); return
        }
        session = true; userStopped = false; heardAny = false; readyBuzzed = false
        sessionStart = System.currentTimeMillis(); lastSpeech = sessionStart
        listen()
    }

    private fun endSession(reason: String) {
        if (!session) return
        session = false
        main.removeCallbacksAndMessages(null)
        recognizer?.cancel()
        flushPartial()
        js("__sp.ok&&__sp.ok();__sp.state('idle','${if (heardAny) reason else "nomatch"}')")
    }

    private fun buzz() {
        try {
            (getSystemService(VIBRATOR_SERVICE) as? android.os.Vibrator)
                ?.vibrate(android.os.VibrationEffect.createOneShot(120, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
        } catch (_: Exception) {}
    }

    /** 확정되지 않은 채 남은 말을 확정된 말로 넘깁니다. (말이 빠지지 않게) */
    private fun flushPartial() {
        val t = lastPartial.trim()
        lastPartial = ""
        if (t.isEmpty()) return
        heardAny = true
        js("__sp.final(${JSONObject.quote(t)},[])")
    }

    /** 한 구간이 끝났을 때: 계속 들을지, 끝낼지 결정합니다. */
    private fun segmentDone() {
        if (!session) return
        val now = System.currentTimeMillis()
        when {
            userStopped -> endSession("stopped")
            now - sessionStart > MAX_SESSION_MS -> endSession("stopped")
            now - lastSpeech > SILENCE_END_MS -> endSession("stopped")
            else -> main.postDelayed({ if (session && !userStopped) listen() }, 30)
        }
    }

    /**
     * 휴대폰에 구글 음성 인식이 있으면 그것을 씁니다.
     * (삼성 등 일부 휴대폰은 기본 음성 인식이 달라 한국어 인식이 부정확할 수 있습니다.)
     */
    private fun googleRecognizer(): SpeechRecognizer? {
        val services = packageManager.queryIntentServices(
            Intent(android.speech.RecognitionService.SERVICE_INTERFACE), 0
        )
        val g = services.firstOrNull { it.serviceInfo.packageName == "com.google.android.googlequicksearchbox" }
            ?: services.firstOrNull { it.serviceInfo.packageName == "com.google.android.tts" }
            ?: return null
        return try {
            SpeechRecognizer.createSpeechRecognizer(
                this, android.content.ComponentName(g.serviceInfo.packageName, g.serviceInfo.name)
            )
        } catch (e: Exception) { null }
    }

    private fun listen(fresh: Boolean = false) {
        lastPartial = ""
        val old = recognizer
        if (old != null && !fresh) {
            try { old.startListening(recognizeIntent()); return } catch (_: Exception) {}
        }
        old?.destroy()
        val r = googleRecognizer() ?: SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                // 처음 들을 준비가 되면 짧게 떨어서 "지금 말씀하세요"를 알려 줍니다.
                if (!readyBuzzed) { readyBuzzed = true; buzz() }
                js("__sp.ok&&__sp.ok();__sp.state('listening')")
            }
            override fun onBeginningOfSpeech() { lastSpeech = System.currentTimeMillis() }
            override fun onPartialResults(partialResults: Bundle?) {
                val t = partialResults?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) return
                lastSpeech = System.currentTimeMillis()
                lastPartial = t
                js("__sp.partial(${JSONObject.quote(t)})")
            }
            override fun onResults(results: Bundle?) {
                handleResults(results)
                segmentDone()
            }
            // 안드로이드 13 이상: 끊지 않고 계속 들으면서 구간마다 글자를 받습니다 (다시 시작하는 틈이 없음)
            override fun onSegmentResults(segmentResults: Bundle) { handleResults(segmentResults) }
            override fun onEndOfSegmentedSession() { flushPartial(); segmentDone() }
            private fun handleResults(results: Bundle?) {
                var list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION).orEmpty()
                    .map { it.trim() }.filter { it.isNotEmpty() }.distinct()
                // 확정된 말이 화면에 보였던 말보다 눈에 띄게 짧으면(중간 말이 빠졌으면) 보였던 말을 먼저 씁니다.
                val lp = lastPartial.trim()
                lastPartial = ""
                if (lp.isNotEmpty() && (list.isEmpty() || lp.replace(" ", "").length >= list[0].replace(" ", "").length + 2)) {
                    list = (listOf(lp) + list).distinct()
                }
                val t = list.firstOrNull()
                if (t != null) {
                    heardAny = true
                    lastSpeech = System.currentTimeMillis()
                    val alts = org.json.JSONArray(list.take(3)).toString()
                    js("__sp.final(${JSONObject.quote(t)},$alts)")
                } else js("__sp.partial('')")
            }
            override fun onError(error: Int) {
                when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> {
                        // 인식기가 포기해도 화면에 보였던 말은 버리지 않습니다.
                        if (lastPartial.isNotBlank()) flushPartial() else js("__sp.partial('')")
                        segmentDone()
                    }
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_CLIENT -> {
                        flushPartial()
                        if (session && !userStopped) main.postDelayed({ if (session && !userStopped) listen(fresh = true) }, 300)
                        else endSession("stopped")
                    }
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                        session = false; js("__sp.fail('not_granted')")
                    }
                    else -> {
                        if (heardAny) endSession("stopped")
                        else { session = false; js("__sp.fail('error_$error')") }
                    }
                }
            }
            override fun onRmsChanged(rmsdB: Float) {}
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
        })
        r.startListening(recognizeIntent())
    }

    private fun recognizeIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, true)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, packageName)
            // 잠깐 쉬어도 끊지 않도록 조용한 시간을 넉넉히 (지원하는 휴대폰에서만 적용)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 4000L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, 2000L)
            // 구글 음성 입력의 받아쓰기 모드 (길게 말해도 덜 끊김)
            putExtra("android.speech.extra.DICTATION_MODE", true)
            if (Build.VERSION.SDK_INT >= 33) {
                // 조용한 시간이 4초 넘을 때까지 한 번에 계속 듣기
                putExtra(RecognizerIntent.EXTRA_SEGMENTED_SESSION, RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS)
            }
        }

    // ---------------- 화면(JS)에서 부르는 기능 ----------------
    inner class Bridge {
        @JavascriptInterface
        fun startListening() = runOnUiThread {
            tts?.stop()
            if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            } else beginSession()
        }

        @JavascriptInterface
        fun stopListening() = runOnUiThread {
            userStopped = true
            recognizer?.stopListening()
            // 마지막 말을 글자로 바꿀 시간을 넉넉히 주고, 3초 뒤에는 반드시 끝냅니다.
            main.postDelayed({ endSession("stopped") }, 3000)
        }

        @JavascriptInterface
        fun speak(text: String) {
            if (ttsReady) tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, "silcheon")
        }

        @JavascriptInterface
        fun stopSpeaking() { tts?.stop() }

        @JavascriptInterface
        fun syncAlarms(json: String) = AlarmStore.sync(this@MainActivity, json)

        @JavascriptInterface
        fun takePending(): String = AlarmStore.takePending(this@MainActivity)

        /** 첫 화면 위젯의 "눌러서 말하기"로 열렸으면 한 번만 true */
        @JavascriptInterface
        fun takeStartMic(): Boolean { val s = startMic; startMic = false; return s }

        @JavascriptInterface
        fun updateWidget(json: String) = Widget.save(this@MainActivity, json)

        @JavascriptInterface
        fun canPinWidget(): Boolean =
            android.appwidget.AppWidgetManager.getInstance(this@MainActivity).isRequestPinAppWidgetSupported

        /** 휴대폰 첫 화면에 위젯을 놓아 달라고 요청합니다 (휴대폰이 확인 창을 띄웁니다). */
        @JavascriptInterface
        fun pinWidget() = runOnUiThread {
            val mgr = android.appwidget.AppWidgetManager.getInstance(this@MainActivity)
            if (mgr.isRequestPinAppWidgetSupported) {
                mgr.requestPinAppWidget(android.content.ComponentName(this@MainActivity, SilcheonWidget::class.java), null, null)
            }
        }

        /** 실천 완료 칭찬 음성 (알람 음량으로 크게) */
        @JavascriptInterface
        fun praise() = runOnUiThread { tts?.stop(); AlarmService.praise(this@MainActivity) }

        /** 휴대폰에 있는 한국어 목소리 목록 */
        @JavascriptInterface
        fun listVoices(): String = if (ttsReady) Voices.listJson(this@MainActivity, tts) else "[]"

        @JavascriptInterface
        fun voicePitch(): Float = Voices.pitch(this@MainActivity)

        /** 목소리를 들어 봅니다 (아직 저장하지 않음). */
        @JavascriptInterface
        fun previewVoice(name: String, pitch: Float) = runOnUiThread {
            val t = tts ?: return@runOnUiThread
            Voices.apply(this@MainActivity, t, name, pitch)
            t.speak("안녕하세요! 약 드실 시간이에요. 오늘도 정말 잘하셨어요!", TextToSpeech.QUEUE_FLUSH, null, "preview")
        }

        @JavascriptInterface
        fun alarmStyle(): String = org.json.JSONObject()
            .put("style", Voices.style(this@MainActivity)).put("tune", Voices.tune(this@MainActivity))
            .put("read", Voices.readMode(this@MainActivity)).toString()

        @JavascriptInterface
        fun setReadMode(m: String) = Voices.setReadMode(this@MainActivity, m)

        @JavascriptInterface
        fun setAlarmStyle(style: String, tune: String) = Voices.setStyle(this@MainActivity, style, tune)

        /** 멜로디를 5초 들려 줍니다 (알람 음량). */
        @JavascriptInterface
        fun previewTune(tune: String) = runOnUiThread { playPreview(tune) }

        @JavascriptInterface
        fun stopPreview() = runOnUiThread { stopPreviewTune() }

        /** 고른 목소리와 밝기를 저장합니다. 알림 목소리에도 똑같이 쓰입니다. */
        @JavascriptInterface
        fun setVoice(name: String, pitch: Float) = runOnUiThread {
            if (name.isNotEmpty()) Voices.setVoiceName(this@MainActivity, name)
            Voices.setPitch(this@MainActivity, pitch)
            tts?.let { Voices.apply(this@MainActivity, it) }
        }

        @JavascriptInterface
        fun pinMicWidget() = runOnUiThread {
            val mgr = android.appwidget.AppWidgetManager.getInstance(this@MainActivity)
            if (mgr.isRequestPinAppWidgetSupported) {
                mgr.requestPinAppWidget(android.content.ComponentName(this@MainActivity, MicWidget::class.java), null, null)
            }
        }

        /** 앱 화면의 알림에서 버튼을 누르면 벨·목소리를 멈추고 알림을 지웁니다. */
        @JavascriptInterface
        fun stopAlarm(itemId: String) = runOnUiThread {
            AlarmService.instance?.quiet(keepNotification = false)
            androidx.core.app.NotificationManagerCompat.from(this@MainActivity).cancel(Notif.nid(itemId))
        }
    }

    private var preview: android.media.MediaPlayer? = null
    private val previewStop = Runnable { stopPreviewTune() }

    private fun playPreview(tune: String) {
        stopPreviewTune()
        val uri = Voices.tuneUri(this, tune) ?: return
        try {
            preview = android.media.MediaPlayer().apply {
                setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_ALARM)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
                )
                setDataSource(this@MainActivity, uri)
                isLooping = true
                prepare(); start()
            }
            window.decorView.postDelayed(previewStop, 5_000L)
        } catch (_: Exception) { stopPreviewTune() }
    }

    private fun stopPreviewTune() {
        window.decorView.removeCallbacks(previewStop)
        try { preview?.stop() } catch (_: Exception) {}
        preview?.release(); preview = null
    }

}
