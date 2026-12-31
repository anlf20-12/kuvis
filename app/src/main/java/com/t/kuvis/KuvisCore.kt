package com.t.kuvis

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** 설정값 (모든 화면이 같이 씀) */
class Prefs(ctx: Context) {
    val p: SharedPreferences = ctx.getSharedPreferences("kuvis", Context.MODE_PRIVATE)
    val key get() = p.getString("key", "") ?: ""
    /** "auto" = 간단한 명령은 Haiku, 나머지는 Sonnet */
    val model get() = p.getString("model", "claude-haiku-5-5") ?: "claude-haiku-5-5"
    val rate get() = p.getFloat("rate", 1.1f)
    val useSearch get() = p.getBoolean("search", true)
    var loop: Boolean
        get() = p.getBoolean("loop", true)
        set(v) { p.edit().putBoolean("loop", v).apply() }
    val extra get() = p.getString("extra", "") ?: ""
    val engine get() = p.getString("engine", "") ?: ""
    val voice get() = p.getString("voice", "") ?: ""
    val pitch get() = p.getFloat("pitch", 1.0f)
    /** 대화 창의 스피커 버튼: 소리로 읽기 켜기/끄기 */
    var speak: Boolean
        get() = p.getBoolean("speak", true)
        set(v) { p.edit().putBoolean("speak", v).apply() }
}

/**
 * 쿠비스 두뇌: 음성 인식 → Claude(도구 사용 반복) → 문장 단위 음성 출력.
 * 화면(KuvisPanel)과 Activity 하나에 붙어서 돈다.
 */
class KuvisCore(private val act: Activity, private val panel: KuvisPanel, private val listener: Listener) {

    interface Listener {
        /** 대화가 멈춤. ended=true 이면 대화가 끝난 것(그만, 다른 앱으로 이동 등) */
        fun onIdle(ended: Boolean)
    }

    private val main = Handler(Looper.getMainLooper())
    val prefs = Prefs(act)
    val phone = PhoneTools(act)

    var state = "idle"; private set
    private var recognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var startWhenReady = false
    private var utterSeq = 0
    private var pendingUtter = 0
    private var streamDone = false

    private val history = mutableListOf<Pair<String, String>>()
    private val maxHistory = 24

    private var gen = 0
    private var conn: HttpURLConnection? = null
    private var turnText = StringBuilder()
    private var turnActive = false
    private var needSpace = false
    private var turnModel = "claude-sonnet-5-5"

    /** 간단한 명령인지 대충 가늠 (짧고 명령어가 들어 있음) */
    private fun pickModel(userText: String): String {
        val m = prefs.model
        if (m != "auto") return m
        val t = userText.replace(" ", "")
        val simple = t.length <= 30 && Regex("(켜|꺼|알람|타이머|열어|넣어|추가|메모|할일|완료|끝났|일정|볼륨|손전등|배터리|날씨|비와|몇시|전화|문자|숨겨|옮겨|보여|틀어|지워)").containsMatchIn(t)
        return if (simple) "claude-haiku-5-5" else "claude-sonnet-5-5"
    }
    private var splitter = Splitter { }
    var askingPermission = false; private set
    /** 대화 창이 가려졌을 때(다른 앱·알림창) 다시 듣기를 멈춤 */
    var halted = false; private set
    private var listenRetries = 0
    /** 못 알아들은 말·쿠비스에게 한 말이 아닌 것이 이어진 횟수 (3번이면 창 닫기) */
    private var misses = 0
    private var heardSpeech = false
    /** 지금 대화 창의 답 글이 turnText 어디서부터인지 (도구 줄이 끼면 새 답 글이 시작됨) */
    private var viewBase = 0
    private var sentOffset = 0
    private val utterRanges = HashMap<String, Triple<Int, Int, Int>>()
    /** 이번에 창을 연 뒤의 대화가 history 어디서부터인지. 그 앞은 이미 끝난 일이라 참고만 */
    private var sessionStart = 0
    /** 쿠비스가 말하는 동안에도 듣기 (T가 끼어들면 멈춤) */
    private var bargeMode = false
    private var bargeRetries = 0
    private var lastPartial = ""
    private val endpoint = Runnable {
        // 말이 0.9초 멈추면 기다리지 않고 바로 끝냄 (구글 인식기는 더 오래 기다림)
        if (state == "listening" && !bargeMode && lastPartial.isNotBlank()) try { recognizer?.stopListening() } catch (_: Exception) {}
    }

    init {
        // 요금 줄이기: 한 번만 기본을 Haiku로 (나중에 T가 다시 고르면 그대로 둠)
        if (!prefs.p.getBoolean("modelMig1", false)) prefs.p.edit().putString("model", "claude-haiku-5-5").putBoolean("modelMig1", true).apply()
        loadHistory()
        sessionStart = history.size
        panel.greet()
        panel.micBtn.setOnClickListener { tap() }
        panel.onSend = { t -> interrupt(); handleUser(t) }
        panel.setBtn.setOnClickListener { interrupt(); setState("idle"); SettingsActivity.open(act) }
        panel.setSpeaker(prefs.speak)
        panel.speakerBtn.setOnClickListener {
            prefs.speak = !prefs.speak
            panel.setSpeaker(prefs.speak)
            if (!prefs.speak && state == "speaking") {
                stopSpeaking()
                if (streamDone) finishTurn()
            }
        }
        panel.setModel(modelName(prefs.model))
        panel.modelBtn.setOnClickListener { chooseModel() }

        val onInit = TextToSpeech.OnInitListener { st ->
            if (st == TextToSpeech.SUCCESS) {
                tts?.language = Locale.KOREAN
                // 설정에서 고른 목소리
                try { tts?.voices?.firstOrNull { it.name == prefs.voice }?.let { tts?.voice = it } } catch (_: Exception) {}
                // 한 번만: 목소리를 아직 안 골랐으면 가장 자연스러운(고음질·온라인) 한국어 목소리로
                if (prefs.voice.isBlank() && !prefs.p.getBoolean("voiceAuto1", false)) try {
                    val best = tts?.voices?.filter { it.locale.language == "ko" &&
                        it.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) != true }
                        ?.sortedWith(compareByDescending<android.speech.tts.Voice> { it.quality }
                            .thenByDescending { it.isNetworkConnectionRequired })?.firstOrNull()
                    if (best != null) { tts?.voice = best; prefs.p.edit().putString("voice", best.name).putFloat("rate", 1.0f).apply() }
                    prefs.p.edit().putBoolean("voiceAuto1", true).apply()
                } catch (_: Exception) {}
                ttsReady = true
                // 대답 목소리를 '비서' 소리로 (T 2026-12-11 '목소리가 작아')
                try { tts?.setAudioAttributes(android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_ASSISTANT)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build()) } catch (_: Exception) {}
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) {
                        val r = utterRanges[id ?: ""] ?: return
                        main.post { if (r.third == viewBase && r.first - r.third >= 0) panel.highlight(r.first - r.third, r.second - r.third) }
                    }
                    override fun onDone(id: String?) { main.post { utterFinished() } }
                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) { main.post { utterFinished() } }
                })
            } else {
                main.post { panel.showError("음성 출력(TTS)을 쓸 수 없어요. 쿠비스 설정 > 목소리에서 다른 엔진을 골라 주세요.") }
            }
            if (startWhenReady) { startWhenReady = false; main.post { start() } }
        }
        tts = if (prefs.engine.isBlank()) TextToSpeech(act, onInit) else TextToSpeech(act, onInit, prefs.engine)
    }

    private val modelIds = listOf("auto", "claude-haiku-5-5", "claude-sonnet-5-5", "claude-opus-5-5")
    private fun modelName(id: String) = when (id) {
        "claude-haiku-5-5" -> "Haiku"; "claude-sonnet-5-5" -> "Sonnet"; "claude-opus-5-5" -> "Opus"; else -> "자동"
    }

    private fun chooseModel() {
        val names = arrayOf("자동 — 간단한 건 Haiku, 나머지는 Sonnet", "Haiku — 가장 빠르고 저렴", "Sonnet — 균형", "Opus — 가장 똑똑, 비쌈")
        AlertDialog.Builder(act, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setSingleChoiceItems(names, modelIds.indexOf(prefs.model).coerceAtLeast(0)) { d, w ->
                prefs.p.edit().putString("model", modelIds[w]).apply()
                panel.setModel(modelName(modelIds[w]))
                d.dismiss()
            }
            .show()
    }

    /** 대화 창이 가려짐: 하던 것 멈추고 기다림 */
    fun halt() { halted = true; interrupt(); voiceBoost(false); setState("idle") }

    /** 다시 보임: 바로 듣기 */
    fun unhalt() { if (!halted) return; halted = false; if (!askingPermission) start() }

    // =====================================================================
    // 바깥에서 부르는 것
    fun start() {
        if (prefs.key.isBlank()) { SettingsActivity.open(act); return }
        halted = false
        listenRetries = 0
        misses = 0
        Earcon.ready(act)
        startListening()
    }

    /** TTS 준비가 끝나면 바로 듣기 (측면 버튼으로 열었을 때) */
    fun startSoon() { if (ttsReady) start() else startWhenReady = true }

    fun tap() {
        when (state) {
            "listening" -> recognizer?.stopListening()
            "speaking", "thinking" -> { interrupt(); startListening() }
            else -> start()
        }
    }

    fun destroy() {
        interrupt()
        recognizer?.destroy(); recognizer = null
        tts?.shutdown()
    }

    fun onPermissionsResult(code: Int, results: IntArray) {
        askingPermission = false
        if (code == 2 && results.isNotEmpty() && results.all { it == PackageManager.PERMISSION_GRANTED }) {
            speakQuick("허용됐어요. 다시 말씀해 주세요.")
        }
        if (code == 1 && hasMic()) start()
    }

    // =====================================================================
    private fun setState(s: String, msg: String? = null) {
        state = s
        panel.setState(s, msg)
    }

    private fun goIdle(msg: String? = null, ended: Boolean = false) {
        setState("idle", msg)
        listener.onIdle(ended)
    }

    private fun hasMic() = act.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    // =====================================================================
    // 음성 인식 — 쿠비스가 '디지털 어시스턴트'가 되면 기본 인식기가 쿠비스로 바뀌므로 구글 인식기를 직접 고른다
    private fun makeRecognizer(): SpeechRecognizer? {
        val services = act.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
            .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
            .filter { it.packageName != act.packageName }
        val pick = services.firstOrNull { it.packageName == "com.google.android.googlequicksearchbox" }
            ?: services.firstOrNull { it.packageName.contains("google") }
            ?: services.firstOrNull()
            ?: return null
        return SpeechRecognizer.createSpeechRecognizer(act, pick)
    }

    private fun startListening(barge: Boolean = false) {
        if (!hasMic()) {
            if (barge) return
            askingPermission = true
            act.requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 1)
            return
        }
        if (!barge) stopSpeaking()
        bargeMode = barge
        main.removeCallbacks(endpoint)
        lastPartial = ""
        try { recognizer?.destroy() } catch (_: Exception) {}
        val r = makeRecognizer()
        if (r == null) {
            panel.showError("음성 인식 엔진이 없어요. Play 스토어에서 'Google' 앱을 설치·업데이트해 주세요.")
            goIdle()
            return
        }
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) { listenRetries = 0; if (!bargeMode) panel.setReady(true) }
            override fun onBeginningOfSpeech() { heardSpeech = true }
            override fun onRmsChanged(rmsdB: Float) { if (state == "listening" && !bargeMode) panel.setLevel(rmsdB) }
            override fun onBufferReceived(buffer: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(eventType: Int, params: Bundle?) {}
            override fun onPartialResults(b: Bundle?) {
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()
                if (t.isNullOrBlank()) return
                if (bargeMode) {
                    // 쿠비스 자기 목소리가 마이크로 들어온 것이면 무시, T 목소리면 바로 멈추고 들음
                    if (isEcho(t) || t.replace(" ", "").length < 2) return
                    bargeIn()
                }
                lastPartial = t
                panel.setInterim(t)
                main.removeCallbacks(endpoint); main.postDelayed(endpoint, 900)
            }
            override fun onResults(b: Bundle?) {
                main.removeCallbacks(endpoint)
                if (bargeMode) {
                    val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    if (t.isNotEmpty() && !isEcho(t)) { bargeIn(); handleUser(t) }
                    else if (state == "speaking") main.postDelayed({ if (state == "speaking" && bargeMode) startListening(barge = true) }, 200)
                    return
                }
                if (state != "listening") return
                val t = b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty().trim()
                    .ifEmpty { lastPartial.trim() }
                if (t.isNotEmpty()) handleUser(t) else relisten(250)
            }
            override fun onError(error: Int) {
                main.removeCallbacks(endpoint)
                if (bargeMode) {
                    // 말하는 동안 듣기는 조용히 다시 (몇 번까지만)
                    if (state == "speaking" && ++bargeRetries <= 6) main.postDelayed({ if (state == "speaking" && bargeMode) startListening(barge = true) }, 400)
                    return
                }
                if (state != "listening") return
                // 끊겼어도 들은 말이 있으면 그걸로
                if (lastPartial.isNotBlank() && (error == SpeechRecognizer.ERROR_NO_MATCH || error == SpeechRecognizer.ERROR_SPEECH_TIMEOUT || error == 11 || error == SpeechRecognizer.ERROR_CLIENT)) {
                    val t = lastPartial.trim(); lastPartial = ""; handleUser(t); return
                }
                when (error) {
                    // 말이 없으면 꺼지지 않고 계속 기다림
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> relisten(250)
                    // 말소리는 났는데 글로 못 바꿈
                    SpeechRecognizer.ERROR_NO_MATCH -> if (heardSpeech && countMiss()) Unit else relisten(250)
                    // 4 서버, 11 연결 끊김(SERVER_DISCONNECTED), 5 클라이언트, 8 바쁨 → 인식기를 새로 만들어 다시
                    SpeechRecognizer.ERROR_CLIENT, SpeechRecognizer.ERROR_RECOGNIZER_BUSY, SpeechRecognizer.ERROR_SERVER, 11, 10, 13 ->
                        if (++listenRetries <= 4) relisten(900L * listenRetries)
                        else goIdle("마이크가 잠깐 멈췄어요. 마이크를 눌러 주세요")
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> goIdle("마이크 권한을 허용해 주세요")
                    SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT ->
                        goIdle("인터넷 연결을 확인해 주세요")
                    else -> { ErrorLog.add(act, "음성 인식 오류", "code=$error"); goIdle("음성 인식이 멈췄어요 ($error). 마이크를 눌러 주세요") }
                }
            }
        })
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "ko-KR")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, 800L)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, 700L)
            putExtra(RecognizerIntent.EXTRA_CALLING_PACKAGE, act.packageName)
        }
        heardSpeech = false
        lastListenStart = System.currentTimeMillis()
        if (!barge) { setState("listening"); panel.setReady(false) }
        r.startListening(intent)
    }

    /** T가 쿠비스 말 중간에 끼어듦: 읽기와 답 받기를 멈추고 듣기로 */
    private fun bargeIn() {
        if (!bargeMode) return
        bargeMode = false
        interrupt(keepListening = true)
        panel.replyDone()
        setState("listening")
    }

    /** 들린 말이 쿠비스가 방금 읽은 답과 비슷하면 (스피커 소리가 마이크로 들어온 것) */
    private fun isEcho(heard: String): Boolean {
        fun norm(x: String) = x.filter { it.isLetterOrDigit() }
        val h = norm(heard); val said = norm(turnText.toString())
        if (h.length < 2 || said.isEmpty()) return said.isNotEmpty() && h.length < 2
        val pairs = (0 until h.length - 1).map { h.substring(it, it + 2) }
        val hit = pairs.count { said.contains(it) }
        return hit >= pairs.size * 0.5
    }

    /** 조용히 다시 듣기 (다시 시작할 때 나는 '띵' 소리는 잠깐 줄임) */
    private fun relisten(delay: Long) {
        main.postDelayed({
            if (halted || state != "listening" || askingPermission) return@postDelayed
            muteBeep(true)
            startListening()
            main.postDelayed({ muteBeep(false) }, 700)
        }, delay)
    }

    private var savedVol = -1
    private fun muteBeep(on: Boolean) {
        try {
            val am = act.getSystemService(android.media.AudioManager::class.java)
            if (on) {
                if (am.isMusicActive || savedVol >= 0) return
                savedVol = am.getStreamVolume(android.media.AudioManager.STREAM_MUSIC)
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, 0, 0)
            } else if (savedVol >= 0) {
                am.setStreamVolume(android.media.AudioManager.STREAM_MUSIC, savedVol, 0); savedVol = -1
            }
        } catch (_: Exception) {}
    }

    private fun stopListening() {
        try { recognizer?.cancel() } catch (_: Exception) {}
    }

    // =====================================================================
    // 음성 출력
    private fun cleanForSpeech(t: String): String =
        t.replace(Regex("```[\\s\\S]*?```"), " 코드는 화면에 적어 두었어요. ")
            .replace(Regex("\\[(.*?)\\]\\(.*?\\)"), "$1")
            .replace(Regex("https?://\\S+"), "")
            .replace(Regex("[*#_`>|~]"), "")
            .replace(Regex("\\s+"), " ")
            .trim()

    private fun enqueueSpeech(sentence: String, start: Int = -1, end: Int = -1) {
        val s = cleanForSpeech(sentence)
        if (!s.any { it.isLetterOrDigit() }) return
        if (s.isEmpty() || !ttsReady || !prefs.speak) return
        muteBeep(false)
        val first = state != "speaking"
        if (first) setState("speaking")
        pendingUtter++
        tts?.setSpeechRate(prefs.rate)
        tts?.setPitch(prefs.pitch)
        val id = "u${utterSeq++}"
        if (start >= 0) utterRanges[id] = Triple(start, end, viewBase)
        voiceBoost(true)
        tts?.speak(s, TextToSpeech.QUEUE_ADD, loud, id)
        // 말하는 동안에도 들어서 T가 끼어들 수 있게
        if (first && !halted) { bargeRetries = 0; startListening(barge = true) }
    }

    private fun utterFinished() {
        if (pendingUtter > 0) pendingUtter--
        if (pendingUtter == 0 && streamDone) finishTurn()
    }

    private fun stopSpeaking() {
        pendingUtter = 0
        try { tts?.stop() } catch (_: Exception) {}
    }

    private fun speakQuick(t: String) {
        if (!ttsReady || !prefs.speak) return
        muteBeep(false)
        stopSpeaking()
        tts?.setSpeechRate(prefs.rate)
        tts?.setPitch(prefs.pitch)
        voiceBoost(true)
        tts?.speak(t, TextToSpeech.QUEUE_FLUSH, loud, "quick")
    }

    // 말할 때 소리 키우기: 미디어 소리가 70%보다 작으면 말하는 동안만 70%로, 끝나면 원래대로
    private val loud = android.os.Bundle().apply { putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f) }
    private var boostSaved = -1; private var boostSet = -1
    private fun voiceBoost(on: Boolean) {
        try {
            val am = act.getSystemService(android.media.AudioManager::class.java)
            val st = android.media.AudioManager.STREAM_MUSIC
            if (on) {
                if (boostSaved >= 0) return
                val max = am.getStreamMaxVolume(st); val cur = am.getStreamVolume(st)
                val want = (max * 0.7f).toInt()
                if (cur in 1 until want) { boostSaved = cur; boostSet = want; am.setStreamVolume(st, want, 0) }
            } else if (boostSaved >= 0) {
                // T가 그사이 소리를 직접 바꿨으면 건드리지 않음
                if (am.getStreamVolume(st) == boostSet) am.setStreamVolume(st, boostSaved, 0)
                boostSaved = -1; boostSet = -1
            }
        } catch (_: Exception) {}
    }

    private fun finishTurn() {
        if (state != "speaking" && state != "thinking") return
        voiceBoost(false)
        streamDone = false
        panel.replyDone()
        bargeMode = false
        val perms = synchronized(phone.pendingPerms) { phone.pendingPerms.toTypedArray().also { phone.pendingPerms.clear() } }
        val launches = synchronized(phone.pendingLaunches) { phone.pendingLaunches.toList().also { phone.pendingLaunches.clear() } }
        if (perms.isNotEmpty()) {
            setState("idle")
            askingPermission = true
            act.requestPermissions(perms, 2)
            return
        }
        if (launches.isNotEmpty()) {
            var leaves = false
            for ((i, l) in launches) {
                try { act.startActivity(i); if (l) leaves = true }
                catch (e: Exception) { panel.showError("실행하지 못했어요: ${e.message}") }
            }
            if (leaves) { goIdle(ended = true); return }
        }
        // 대화 창이 열려 있는 동안은 계속 들음 (X를 눌러야 끝남)
        // 답 읽기가 끝나면 잠깐 쉬었다가 다시 듣기 (바로 켜면 인식기 연결이 끊기는 일이 있음)
        if (halted) goIdle() else {
            setState("listening")
            main.postDelayed({
                if (!halted && state == "listening" && !askingPermission && recognizerIdle()) { muteBeep(true); startListening(); main.postDelayed({ muteBeep(false) }, 700) }
            }, 450)
        }
    }

    private var lastListenStart = 0L
    private fun recognizerIdle() = System.currentTimeMillis() - lastListenStart > 300

    /** 3번 이어지면 창을 닫음. 닫았으면 true */
    private fun countMiss(): Boolean {
        if (++misses >= 3) { misses = 0; goIdle(ended = true); return true }
        return false
    }

    // =====================================================================
    // 사용자 말
    private fun handleUser(text: String) {
        val t = text.trim()
        if (Regex("^(그만|됐어|대화 ?끝|끝내자|고마워|잘 ?자)[.!]?$").matches(t)) {
            panel.showUser(t)
            goIdle("대화를 멈췄어요", ended = true)
            return
        }
        if (Regex("^새 ?대화[.!]?$").matches(t)) { newChat(); speakQuick("새 대화를 시작할게요."); return }
        if (prefs.key.isBlank()) { SettingsActivity.open(act); return }
        history.add("user" to t)
        panel.showUser(t)
        askClaude()
    }

    fun newChat() {
        interrupt()
        history.clear(); sessionStart = 0; saveHistory(); panel.clear(); setState("idle")
    }

    fun interrupt(keepListening: Boolean = false) {
        gen++
        val c = conn; conn = null
        if (c != null) Thread { try { c.disconnect() } catch (_: Exception) {} }.start()
        if (turnActive) {
            turnActive = false
            val partial = turnText.toString()
            if (partial.isNotBlank()) {
                history.add("assistant" to "$partial …(중단됨)")
            } else {
                if (history.isNotEmpty() && history.last().first == "user") history.removeAt(history.size - 1)
            }
            saveHistory()
        }
        stopSpeaking()
        if (!keepListening) stopListening()
        streamDone = false
    }

    // =====================================================================
    // Claude
    /** 매번 같은 설명 (요청 사이에 캐시로 재사용돼 요금이 줄어듦) */
    private val staticPrompt = listOf(
        "너는 T의 음성 비서 '쿠비스'다. T의 안드로이드 휴대폰 홈 화면이자 비서이고, 답은 소리로 읽힌다.",
        "한국어로 말하듯 아주 짧게(보통 한 문장). 목록·마크다운·이모지·URL 금지. T를 가끔만 'T'라고 부른다.",
        "음성 인식이라 잘못 들린 단어는 뜻을 짐작한다. 정말 모호할 때만 되묻는다.",
        "시키는 일은 도구로 바로 한다. 도구 전후로 설명하지 않는다. 일이 잘되면 아무 글도 쓰지 말고 끝낸다(화면에 ✓만 뜸). 안 됐을 때만 이유를 한 문장으로. 질문에는 짧게 답한다.",
        "T가 쿠비스에게 하는 말이 아닌 것 같으면(옆 사람과의 대화, TV 소리, 혼잣말, 뜻 없는 소리) 도구를 쓰지 말고 '…' 한 글자만 답한다.",
        "전화·문자·답장 보내기, 일정·할 일·메모 지우기는 먼저 무엇을 할지 말하고 '할까요?'로 확인받는다. 그 밖의 추가·완료·알람·타이머·앱 열기·손전등은 바로 한다.",
        "홈 화면 3장: 왼쪽 달력(calendar), 가운데 다누 그림(home, 그림 속 동물이 고정 앱, 칠판이 시계), 오른쪽 할 일·메모·제자훈련 시간표(memo). 해야 할 일은 todo, 기억해 둘 글은 memo, 일정은 캘린더, 제자훈련 칸은 timetable 도구.",
        "날씨는 get_weather 먼저. 쿠비스 설정은 open_kuvis_settings, TTS 엔진은 open_settings page=tts.",
        "성경 구절은 개역개정 본문이 확실할 때만 인용하고, 아니면 장절과 요약만.",
        "T가 '기억해 줘'라고 하거나 앞으로 알아야 할 사실을 말하면 remember, 잊어 달라면 forget."
    ).joinToString("\n")

    private fun systemBlocks(): JSONArray {
        val fmt = SimpleDateFormat("yyyy년 M월 d일 EEEE a h시 m분", Locale.KOREAN)
        fmt.timeZone = TimeZone.getTimeZone("Asia/Seoul")
        val dyn = mutableListOf("현재 시각: ${fmt.format(Date())} (한국).")
        if (prefs.extra.isNotBlank()) dyn.add("T가 알려 둔 것: ${prefs.extra}")
        val mem = Store(act).memory()
        if (mem.isNotEmpty()) dyn.add("T에 대해 기억하는 것(필요할 때만):\n" + mem.joinToString("\n") { "- $it" })
        val past = history.take(sessionStart.coerceAtMost(history.size)).takeLast(10)
        if (past.isNotEmpty()) dyn.add("조금 전 대화 (이미 끝난 일이다. 다시 하거나 다시 말하지 말고, T가 그 얘기를 이어서 물을 때만 참고):\n" +
            past.joinToString("\n") { (r, c) -> (if (r == "user") "T: " else "쿠비스: ") + c.replace("\n", " ").take(160) })
        return JSONArray()
            .put(JSONObject().put("type", "text").put("text", staticPrompt).put("cache_control", JSONObject().put("type", "ephemeral")))
            .put(JSONObject().put("type", "text").put("text", dyn.joinToString("\n")))
    }

    private fun startMessages(): JSONArray {
        // 이번 창에서 한 대화만 주고받음 (앞 창의 일은 시스템 설명에 '끝난 일'로만 넣음 → 날씨를 다시 띄우는 일 없게)
        val recent = history.drop(sessionStart.coerceAtMost(history.size)).takeLast(maxHistory).toMutableList()
        while (recent.isNotEmpty() && recent.first().first != "user") recent.removeAt(0)
        val msgs = JSONArray()
        for ((r, c) in recent) msgs.put(JSONObject().put("role", r).put("content", c))
        return msgs
    }

    private fun requestBody(msgs: JSONArray): String {
        val tools = phone.definitions()
        if (prefs.useSearch) {
            tools.put(
                JSONObject()
                    .put("type", "web_search_20250305")
                    .put("name", "web_search")
                    .put("max_uses", 3)
                    .put("user_location", JSONObject()
                        .put("type", "approximate").put("city", "Gunsan")
                        .put("country", "KR").put("timezone", "Asia/Seoul"))
            )
        }
        return JSONObject()
            .put("model", turnModel)
            .put("max_tokens", 800)
            .put("system", systemBlocks())
            .put("messages", msgs)
            .put("tools", tools)
            .put("stream", true)
            .toString()
    }

    private class StreamResult(val content: JSONArray, val stopReason: String)

    private fun streamOnce(msgs: JSONArray, myGen: Int, apiKey: String): StreamResult? {
        val body = requestBody(msgs)
        val cc = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        main.post { if (gen == myGen) conn = cc }
        try {
            cc.requestMethod = "POST"
            cc.doOutput = true
            cc.connectTimeout = 15000
            cc.readTimeout = 90000
            cc.setRequestProperty("content-type", "application/json")
            cc.setRequestProperty("x-api-key", apiKey)
            cc.setRequestProperty("anthropic-version", "2023-06-01")
            cc.outputStream.use { it.write(body.toByteArray(Charsets.UTF_8)) }
            val code = cc.responseCode
            if (code != 200) {
                val raw = cc.errorStream?.bufferedReader(Charsets.UTF_8)?.readText().orEmpty()
                val m = try { JSONObject(raw).optJSONObject("error")?.optString("message") } catch (_: Exception) { null }
                throw RuntimeException("HTTP $code ${m ?: ""}")
            }
            val blocks = sortedMapOf<Int, JSONObject>()
            val partial = HashMap<Int, StringBuilder>()
            var stop = "end_turn"
            val reader = cc.inputStream.bufferedReader(Charsets.UTF_8)
            while (true) {
                if (gen != myGen) return null
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val j = try { JSONObject(line.substring(5).trim()) } catch (_: Exception) { continue }
                when (j.optString("type")) {
                    "message_start" -> {
                        val u = j.optJSONObject("message")?.optJSONObject("usage")
                        if (u != null) Usage.add(act, turnModel, u.optLong("input_tokens") + u.optLong("cache_read_input_tokens") + u.optLong("cache_creation_input_tokens"), 0)
                    }
                    "content_block_start" -> {
                        val idx = j.getInt("index")
                        val b = JSONObject(j.getJSONObject("content_block").toString())
                        blocks[idx] = b
                        val t = b.optString("type")
                        if (t == "server_tool_use") main.post { if (gen == myGen && state != "speaking") setState("thinking", "검색 중…") }
                        if (t == "tool_use") {
                            val label = phone.label(b.optString("name"))
                            main.post {
                                if (gen == myGen) {
                                    panel.addTool(label)
                                    viewBase = turnText.length
                                    if (state != "speaking") setState("thinking", label)
                                }
                            }
                        }
                    }
                    "content_block_delta" -> {
                        val idx = j.getInt("index")
                        val b = blocks[idx] ?: continue
                        val d = j.optJSONObject("delta") ?: continue
                        when (d.optString("type")) {
                            "text_delta" -> {
                                val t = d.optString("text")
                                b.put("text", b.optString("text") + t)
                                main.post { if (gen == myGen) appendSpoken(t) }
                            }
                            "input_json_delta" ->
                                partial.getOrPut(idx) { StringBuilder() }.append(d.optString("partial_json"))
                            // 모델이 답하기 전에 생각한 내용: 다음 요청에 그대로 돌려줘야 함
                            "thinking_delta" -> b.put("thinking", b.optString("thinking") + d.optString("thinking"))
                            "signature_delta" -> b.put("signature", b.optString("signature") + d.optString("signature"))
                            "citations_delta" -> {
                                val arr = b.optJSONArray("citations") ?: JSONArray().also { b.put("citations", it) }
                                d.optJSONObject("citation")?.let { arr.put(it) }
                            }
                        }
                    }
                    "content_block_stop" -> {
                        val idx = j.getInt("index")
                        val sb = partial.remove(idx)
                        if (sb != null && sb.isNotBlank()) {
                            blocks[idx]?.put("input", try { JSONObject(sb.toString()) } catch (_: Exception) { JSONObject() })
                        }
                    }
                    "message_delta" -> {
                        j.optJSONObject("usage")?.let { u -> Usage.add(act, turnModel, 0, u.optLong("output_tokens")) }
                        val sr = j.optJSONObject("delta")?.optString("stop_reason") ?: ""
                        if (sr.isNotBlank() && sr != "null") stop = sr
                    }
                    "error" -> throw RuntimeException(j.optJSONObject("error")?.optString("message") ?: "API 오류")
                }
            }
            val content = JSONArray()
            for (b in blocks.values) {
                val bt = b.optString("type")
                if (bt == "text" && b.optString("text").isBlank()) continue
                // 내용이 빈 생각 블록은 다시 보내면 거절되므로 뺌
                if (bt == "thinking" && (b.optString("thinking").isBlank() || b.optString("signature").isBlank())) continue
                content.put(b)
            }
            return StreamResult(content, stop)
        } finally {
            try { cc.disconnect() } catch (_: Exception) {}
        }
    }

    private fun appendSpoken(raw: String) {
        val t = raw.replace("**", "")
        if (turnText.isNotEmpty() && t.isNotEmpty() && needSpace) {
            turnText.append(' '); splitter.push(" ")
        }
        needSpace = false
        turnText.append(t)
        panel.showReply(turnText.substring(viewBase.coerceAtMost(turnText.length)).trimStart())
        splitter.push(t)
    }

    private fun askClaude() {
        stopSpeaking()
        setState("thinking")
        streamDone = false
        val myGen = ++gen
        val apiKey = prefs.key
        turnModel = pickModel(history.lastOrNull { it.first == "user" }?.second ?: "")
        val msgs = startMessages()

        turnText = StringBuilder()
        turnActive = true
        needSpace = false
        viewBase = 0; sentOffset = 0; utterRanges.clear()
        splitter = Splitter { s ->
            val st = sentOffset; sentOffset += s.length
            if (gen == myGen) {
                // 답 글 앞의 빈칸을 잘라서 보여 주므로 그만큼 맞춤
                val lead = turnText.substring(viewBase.coerceAtMost(turnText.length)).let { it.length - it.trimStart().length }
                enqueueSpeech(s, st - lead, st + s.length - lead)
            }
        }
        phone.pendingLaunches.clear()
        phone.pendingPerms.clear()

        Thread {
            var err: String? = null
            try {
                var rounds = 0
                while (rounds++ < 10) {
                    val r = streamOnce(msgs, myGen, apiKey) ?: return@Thread
                    msgs.put(JSONObject().put("role", "assistant").put("content", r.content))
                    if (r.stopReason == "pause_turn") continue
                    if (r.stopReason != "tool_use") break
                    val results = JSONArray()
                    for (k in 0 until r.content.length()) {
                        val b = r.content.getJSONObject(k)
                        if (b.optString("type") != "tool_use") continue
                        val res = JSONObject().put("type", "tool_result").put("tool_use_id", b.optString("id"))
                        try {
                            res.put("content", phone.execute(b.optString("name"), b.optJSONObject("input") ?: JSONObject()))
                        } catch (e: Exception) {
                            if (e !is SecurityException) ErrorLog.add(act, "도구 실패: ${b.optString("name")}", (e.message ?: e.toString()) + "\n입력: " + (b.optJSONObject("input")?.toString()?.take(500) ?: ""))
                            res.put("content", "실패: " + (e.message ?: e.toString())).put("is_error", true)
                        }
                        results.put(res)
                    }
                    if (gen != myGen) return@Thread
                    main.post { if (gen == myGen) needSpace = true }
                    msgs.put(JSONObject().put("role", "user").put("content", results))
                }
            } catch (e: Exception) {
                err = e.message ?: e.toString()
            }
            val finalErr = err
            main.post { onStreamEnd(myGen, finalErr) }
        }.start()
    }

    private fun onStreamEnd(myGen: Int, err: String?) {
        if (gen != myGen) return
        conn = null
        turnActive = false
        if (err != null && turnText.isBlank()) {
            if (history.isNotEmpty() && history.last().first == "user") history.removeAt(history.size - 1)
            val msg = when {
                err.contains("401") -> "API 키가 맞지 않아요. 설정에서 확인해 주세요."
                err.contains("429") -> "요청이 너무 많거나 한도에 걸렸어요. 잠시 후 다시 해 주세요."
                err.contains("credit", true) || err.contains("balance", true) ->
                    "API 크레딧이 부족해요. console.anthropic.com에서 충전해 주세요."
                err.contains("Unable to resolve host") || err.contains("timeout", true) -> "인터넷 연결을 확인해 주세요."
                else -> "오류: $err"
            }
            panel.showError(msg)
            ErrorLog.add(act, "Claude 호출 실패 ($turnModel)", err)
            speakQuick(msg.substringBefore("."))
            goIdle()
            return
        }
        if (err != null) ErrorLog.add(act, "Claude 답 중간 오류 ($turnModel)", err)
        splitter.flush()
        var full = turnText.toString()
        if (full.isNotBlank() && !full.any { it.isLetterOrDigit() }) {
            // 쿠비스에게 한 말이 아니라고 모델이 판단 → 조용히 넘기고 셈
            if (history.isNotEmpty() && history.last().first == "user") history.removeAt(history.size - 1)
            saveHistory()
            panel.dropLive()
            if (countMiss()) return
            streamDone = true
            if (pendingUtter == 0) finishTurn()
            return
        }
        misses = 0
        // 일이 잘되면 말없이 끝냄 (화면에만 표시)
        if (full.isBlank()) { full = "됐어요."; panel.showReply("✓ 했어요") }
        history.add("assistant" to full)
        saveHistory()
        streamDone = true
        if (pendingUtter == 0) finishTurn()
    }

    // =====================================================================
    private fun saveHistory() {
        val arr = JSONArray()
        for ((r, c) in history.takeLast(60)) arr.put(JSONObject().put("role", r).put("content", c))
        prefs.p.edit().putString("history", arr.toString()).putLong("historyAt", System.currentTimeMillis()).apply()
    }

    /** 화면은 매번 새로 시작하지만, 앞 대화 흐름은 이어서 기억함 (6시간 넘게 쉬었으면 새 흐름) */
    private fun loadHistory() {
        history.clear()
        if (System.currentTimeMillis() - prefs.p.getLong("historyAt", 0L) > 6 * 3600_000L) return
        try {
            val arr = JSONArray(prefs.p.getString("history", "[]"))
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                history.add(o.getString("role") to o.getString("content"))
            }
        } catch (_: Exception) {}
    }
}

/** 스트리밍 글자를 문장 단위로 잘라 바로 읽게 함. 숫자 사이 마침표(3.5)는 자르지 않음. */
class Splitter(private val onSentence: (String) -> Unit) {
    private val buf = StringBuilder()

    fun push(t: String) {
        buf.append(t)
        while (true) {
            val i = findCut()
            if (i < 0) break
            val s = buf.substring(0, i + 1)
            buf.delete(0, i + 1)
            if (s.isNotBlank()) onSentence(s)
        }
    }

    fun flush() {
        if (buf.isNotBlank()) onSentence(buf.toString())
        buf.setLength(0)
    }

    private fun findCut(): Int {
        for (i in 0 until buf.length - 1) {
            val ch = buf[i]
            if (ch == '\n') return i
            if ((ch == '.' || ch == '!' || ch == '?' || ch == '…') && buf[i + 1].isWhitespace()) return i
        }
        // 첫 문장이 길면 쉼표에서 먼저 끊어 읽기 시작을 앞당김
        if (buf.length >= 36) {
            val c = buf.lastIndexOf(", ", 60)
            if (c in 12 until buf.length - 1) return c
        }
        return -1
    }
}

/** 이번 달 모델별 토큰 사용량 */
object Usage {
    private fun month() = SimpleDateFormat("yyyy-MM", Locale.KOREA).format(Date())

    @Synchronized
    fun add(ctx: Context, model: String, input: Long, output: Long) {
        if (input == 0L && output == 0L) return
        val p = Prefs(ctx).p
        val k = "usage_${month()}_$model"
        val o = try { JSONObject(p.getString(k, "{}") ?: "{}") } catch (_: Exception) { JSONObject() }
        o.put("in", o.optLong("in") + input).put("out", o.optLong("out") + output)
        if (input > 0) o.put("calls", o.optLong("calls") + 1)
        p.edit().putString(k, o.toString()).apply()
    }

    /** 사람이 읽을 요약 */
    fun summary(ctx: Context): String {
        val p = Prefs(ctx).p
        val m = month()
        val lines = listOf("claude-haiku-5-5" to "Haiku", "claude-sonnet-5-5" to "Sonnet", "claude-opus-5-5" to "Opus").mapNotNull { (id, name) ->
            val s = p.getString("usage_${m}_$id", null) ?: return@mapNotNull null
            val o = try { JSONObject(s) } catch (_: Exception) { return@mapNotNull null }
            "$name: 호출 ${o.optLong("calls")}번 · 읽은 양 ${"%,d".format(o.optLong("in"))} · 쓴 양 ${"%,d".format(o.optLong("out"))} 토큰"
        }
        return if (lines.isEmpty()) "이번 달(${m}) 아직 사용 기록이 없어요." else "이번 달(${m})\n" + lines.joinToString("\n")
    }
}

/** 들을 준비가 되면 나는 짧은 소리 (구글 '띵' 대신, 미디어 볼륨을 잠깐 줄여도 들리게 알림 소리로) */
object Earcon {
    private var pool: android.media.SoundPool? = null
    private var id = 0
    private var loaded = false
    fun ready(ctx: Context) {
        val p = pool ?: android.media.SoundPool.Builder().setMaxStreams(1).setAudioAttributes(
            android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build().also { sp ->
            pool = sp
            sp.setOnLoadCompleteListener { s, i, st -> if (st == 0) { loaded = true; s.play(i, 0.6f, 0.6f, 1, 0, 1f) } }
            try { id = sp.load(ctx.assets.openFd("scene/ready.wav"), 1) } catch (_: Exception) {}
            return
        }
        if (loaded && id != 0) p.play(id, 0.6f, 0.6f, 1, 0, 1f)
    }
}
