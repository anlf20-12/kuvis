package com.t.danutoy

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.media.AudioAttributes
import android.media.SoundPool
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import java.util.Calendar
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

/** 다누 놀이: 그림 속 친구를 누르면 그 친구만 웃고 콩 튀어 오름 */
class ToyActivity : Activity() {
    private lateinit var toy: ToyView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        if (Build.VERSION.SDK_INT >= 28) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        toy = ToyView(this)
        setContentView(toy)
        hideBars()
    }

    override fun onResume() { super.onResume(); toy.refreshScene(); toy.onResumed(); hideBars() }

    override fun onPause() { toy.onPaused(); super.onPause() }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) hideBars()
    }

    override fun onDestroy() { toy.release(); super.onDestroy() }

    private fun hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
            window.insetsController?.let {
                it.hide(WindowInsets.Type.systemBars())
                it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = (View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION)
        }
    }
}

/**
 * 누를 수 있는 친구. 자리는 그림(459×1024) 기준.
 * night: true=밤 그림에서만, false=낮 그림에서만, null=둘 다
 */
private class Friend(
    val id: String, val rect: RectF, val marks: List<String>, val colors: IntArray, val pitch: Float,
    val night: Boolean? = null,
    /** 몇 번째 배경 (0, 1, 2) */
    val scene: Int = 0,
    /** true: 스티커가 늘 배경 위에 붙어 있고 누르면 웃는 얼굴로 바뀜 / false: 그림 속 친구, 누르면 웃는 스티커가 튀어나옴 */
    val resident: Boolean = false,
    /** true: 숨은 친구 — rect는 숨은 곳(바구니·모래성 등), 누르면 거기서 까꿍 튀어나옴 */
    val hidden: Boolean = false,
)

/** 배경: 1 사파리, 2 바닷가, 3 농장, 4 다누 그림(낮/밤, null), 5 공룡. 번호는 0부터 */
private val SCENE_BG = listOf<String?>("safari", "beach", "farm", null, "dino")
/** 다누 그림(낮/밤) 배경 번호 */
private const val DANU = 3

private val PINK = intArrayOf(Color.rgb(244, 143, 177), Color.rgb(240, 98, 146), Color.rgb(255, 171, 190), Color.rgb(239, 83, 80))
private val GOLD = intArrayOf(Color.rgb(255, 236, 140), Color.rgb(255, 213, 79), Color.rgb(255, 248, 200))
private val SKY = intArrayOf(Color.rgb(129, 212, 250), Color.rgb(179, 229, 252), Color.rgb(255, 255, 255))
private val SPRING = intArrayOf(Color.rgb(255, 213, 79), Color.rgb(174, 213, 129), Color.rgb(244, 143, 177), Color.rgb(129, 212, 250))

/** 친구별 소리 (assets/sfx/<이름>.wav, 전부 새로 합성한 소리) */
private val SOUND = mapOf(
    "danu" to "sparkle", "bunny_hug" to "boing", "dog" to "bark", "duck" to "quack", "bunny_brown" to "boing",
    "bunny_white" to "boing", "moon" to "sparkle", "cloud" to "chime",
    "kitten" to "meow", "squirrel" to "chitter", "butterfly" to "sparkle", "hedgehog" to "sniff", "owl" to "hoot",
    "giraffe" to "slide", "zebra" to "neigh", "elephant" to "trumpet", "lion" to "roar", "monkey" to "monkey",
    "hippo" to "grunt", "meerkat" to "squeak", "parrot" to "tweet", "tiger" to "roar_small",
    "gull" to "gull", "whale" to "whale", "fish" to "bubbles", "crab" to "snap", "turtle" to "boop",
    "octopus" to "bubbles", "hermit" to "clicks", "dolphin" to "tweet", "seahorse" to "bubbles",
    "cloud_farm" to "chime", "calf" to "moo", "piglet" to "oink", "lamb" to "baa", "hen" to "cluck", "chick" to "peep",
    "bunny_hay" to "boing", "mouse" to "squeak", "pony" to "neigh", "frog" to "ribbit", "sparrow" to "tweet",
    "trex" to "dino_roar", "trike" to "stomp", "brachio" to "honk", "stego" to "dino_small", "ptero" to "screech",
    "hatchling" to "crack", "ankylo" to "stomp", "pachy" to "boing", "raptor" to "dino_small",
)

/** 배경 음악 (assets/bgm/<이름>.ogg) — 다누 그림은 낮/밤 따로 */
private fun bgmFor(scene: Int, night: Boolean) = SCENE_BG[scene] ?: if (night) "danu_night" else "danu_day"

/** 먼저 쓴 친구가 먼저 잡힘 (겹치는 곳은 앞에 있는 친구 우선) */
private val FRIENDS = listOf(
    Friend("danu", RectF(168f, 380f, 300f, 500f), listOf("♥"), PINK, 1.0f, scene = DANU),
    Friend("bunny_hug", RectF(110f, 495f, 235f, 645f), listOf("♥", "✿"), PINK, 1.3f, scene = DANU),
    Friend("dog", RectF(5f, 398f, 155f, 570f), listOf("♪", "♫"), SPRING, 0.8f, scene = DANU),
    Friend("duck", RectF(0f, 690f, 108f, 800f), listOf("♪", "♫"), GOLD, 1.6f, scene = DANU),
    Friend("bunny_brown", RectF(338f, 585f, 455f, 708f), listOf("♥", "✿"), PINK, 1.15f, scene = DANU),
    Friend("bunny_white", RectF(370f, 728f, 459f, 875f), listOf("♥", "✿"), PINK, 1.4f, scene = DANU),
    Friend("moon", RectF(255f, 80f, 355f, 175f), listOf("✦", "★", "✧"), GOLD, 0.7f, night = true, scene = DANU),
    Friend("cloud", RectF(245f, 20f, 420f, 215f), listOf("✦", "☁"), SKY, 0.9f, night = false, scene = DANU),
    // 5번 공룡 마을 (붙어 있는 친구)
    Friend("ptero", RectF(40f, 90f, 190f, 190f), listOf("✦", "♪"), PINK, 1f, scene = 4, resident = true),
    Friend("brachio", RectF(170f, 560f, 330f, 700f), listOf("♥", "✿"), SKY, 1f, scene = 4, resident = true),
    Friend("trex", RectF(20f, 660f, 160f, 800f), listOf("★", "♥"), GOLD, 1f, scene = 4, resident = true),
    Friend("trike", RectF(270f, 700f, 430f, 810f), listOf("♥", "✦"), SKY, 1f, scene = 4, resident = true),
    Friend("stego", RectF(110f, 800f, 300f, 900f), listOf("✿", "♪"), GOLD, 1f, scene = 4, resident = true),
    // 5번 숨은 공룡
    Friend("hatchling", RectF(25f, 505f, 200f, 640f), listOf("♥", "✦"), SKY, 1f, scene = 4, hidden = true),
    Friend("ankylo", RectF(280f, 470f, 459f, 625f), listOf("★", "♥"), PINK, 1f, scene = 4, hidden = true),
    Friend("pachy", RectF(0f, 340f, 120f, 500f), listOf("♪", "✦"), GOLD, 1f, scene = 4, hidden = true),
    Friend("raptor", RectF(340f, 820f, 459f, 960f), listOf("★", "♪"), GOLD, 1f, scene = 4, hidden = true),
    // 4번 다누 그림 숨은 친구
    Friend("kitten", RectF(330f, 515f, 459f, 610f), listOf("♥", "✦"), PINK, 1.35f, hidden = true, scene = DANU),
    Friend("squirrel", RectF(0f, 0f, 190f, 230f), listOf("✦", "♪"), GOLD, 1.5f, hidden = true, scene = DANU),
    Friend("butterfly", RectF(0f, 810f, 120f, 990f), listOf("✿", "✦"), SPRING, 1.7f, hidden = true, scene = DANU),
    Friend("hedgehog", RectF(330f, 375f, 459f, 445f), listOf("♥", "✿"), PINK, 1.25f, hidden = true, scene = DANU),
    Friend("owl", RectF(285f, 262f, 425f, 368f), listOf("★", "✧"), GOLD, 0.75f, hidden = true, scene = DANU),
    // 1번 사파리 (붙어 있는 친구)
    Friend("giraffe", RectF(150f, 240f, 265f, 470f), listOf("♪", "✦"), GOLD, 0.95f, scene = 0, resident = true),
    Friend("zebra", RectF(15f, 545f, 175f, 665f), listOf("♪", "♫"), SKY, 1.1f, scene = 0, resident = true),
    Friend("elephant", RectF(215f, 640f, 395f, 770f), listOf("♥", "✦"), SKY, 0.6f, scene = 0, resident = true),
    Friend("lion", RectF(40f, 700f, 185f, 830f), listOf("♥", "★"), GOLD, 0.75f, scene = 0, resident = true),
    Friend("monkey", RectF(310f, 800f, 420f, 900f), listOf("♪", "♫"), SPRING, 1.55f, scene = 0, resident = true),
    // 1번 사파리 숨은 친구
    Friend("hippo", RectF(0f, 470f, 230f, 540f), listOf("♥", "✦"), PINK, 0.7f, scene = 0, hidden = true),
    Friend("meerkat", RectF(240f, 415f, 459f, 620f), listOf("♪", "✦"), GOLD, 1.5f, scene = 0, hidden = true),
    Friend("parrot", RectF(285f, 280f, 459f, 405f), listOf("♪", "♫"), PINK, 1.65f, scene = 0, hidden = true),
    Friend("tiger", RectF(0f, 860f, 140f, 990f), listOf("★", "♥"), GOLD, 0.85f, scene = 0, hidden = true),
    // 2번 바닷가 (스티커가 늘 붙어 있음)
    Friend("gull", RectF(40f, 250f, 170f, 370f), listOf("♪", "✦"), SKY, 1.5f, scene = 1, resident = true),
    Friend("whale", RectF(230f, 420f, 430f, 545f), listOf("✦", "♥"), SKY, 0.6f, scene = 1, resident = true),
    Friend("fish", RectF(40f, 455f, 170f, 545f), listOf("♪", "✿"), GOLD, 1.7f, scene = 1, resident = true),
    Friend("crab", RectF(20f, 680f, 180f, 790f), listOf("♪", "♥"), PINK, 1.3f, scene = 1, resident = true),
    Friend("turtle", RectF(200f, 770f, 380f, 890f), listOf("♥", "✿"), SPRING, 0.85f, scene = 1, resident = true),
    // 2번 숨은 친구
    Friend("octopus", RectF(290f, 665f, 425f, 745f), listOf("♥", "✦"), PINK, 0.9f, scene = 1, hidden = true),
    Friend("hermit", RectF(15f, 730f, 95f, 790f), listOf("♪", "✦"), GOLD, 1.6f, scene = 1, hidden = true),
    Friend("dolphin", RectF(170f, 540f, 330f, 600f), listOf("✦", "♪"), SKY, 1.1f, scene = 1, hidden = true),
    Friend("seahorse", RectF(382f, 768f, 445f, 822f), listOf("✦", "♥"), GOLD, 1.45f, scene = 1, hidden = true),
    // 3번 농장
    Friend("cloud_farm", RectF(260f, 60f, 420f, 185f), listOf("✦", "☁"), SKY, 0.9f, scene = 2, resident = true),
    Friend("calf", RectF(25f, 470f, 175f, 630f), listOf("♪", "♥"), SPRING, 0.7f, scene = 2, resident = true),
    Friend("piglet", RectF(195f, 600f, 315f, 715f), listOf("♥", "✿"), PINK, 1.2f, scene = 2, resident = true),
    Friend("lamb", RectF(35f, 690f, 175f, 815f), listOf("♥", "✿"), PINK, 1.05f, scene = 2, resident = true),
    Friend("hen", RectF(310f, 720f, 415f, 835f), listOf("♪", "♫"), GOLD, 1.45f, scene = 2, resident = true),
    Friend("chick", RectF(185f, 790f, 275f, 895f), listOf("♪", "♥"), GOLD, 1.8f, scene = 2, resident = true),
    // 3번 숨은 친구
    Friend("bunny_hay", RectF(330f, 600f, 455f, 695f), listOf("♥", "✿"), PINK, 1.3f, scene = 2, hidden = true),
    Friend("mouse", RectF(355f, 455f, 420f, 512f), listOf("♪", "✦"), GOLD, 1.9f, scene = 2, hidden = true),
    Friend("pony", RectF(300f, 300f, 385f, 372f), listOf("♪", "♥"), SPRING, 0.8f, scene = 2, hidden = true),
    Friend("frog", RectF(0f, 880f, 120f, 1000f), listOf("♪", "✦"), SPRING, 1.2f, scene = 2, hidden = true),
    Friend("sparrow", RectF(365f, 270f, 425f, 350f), listOf("♪", "♫"), SKY, 1.75f, scene = 2, hidden = true),
)

private class Play(val friend: Friend, var start: Long)

class ToyView(ctx: Context) : FrameLayout(ctx) {
    private var night = false
    private var sceneIdx = 0
    private var loadedKey = ""
    private val buttons = ArrayList<TextView>()
    private var base: Bitmap? = null
    /** 다 같이 웃는 그림 (제미나이로 만든 것, 있으면) */
    private var smileAll: Bitmap? = null
    /** 다누만 웃는 그림 */
    private var smileDanu: Bitmap? = null

    private var scale = 1f
    private var left0 = 0f
    private var top0 = 0f
    private val dst = RectF()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val maskPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val maskMatrix = Matrix()
    private val plays = LinkedHashMap<String, Play>()
    /** 스티커 (있으면 그림 위에 얹음): sticker/<id>.png 평소, sticker/<id>_smile.png 웃는 얼굴 */
    private val stickers = HashMap<String, Pair<Bitmap, Bitmap?>>()

    private val sounds: SoundPool = SoundPool.Builder().setMaxStreams(6).setAudioAttributes(
        AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build()
    private var pop = 0
    private var tok = 0
    private val sfx = HashMap<String, Int>()
    private var music: android.media.MediaPlayer? = null
    private var musicName = ""
    private var musicOn = context.getSharedPreferences("toy", Context.MODE_PRIVATE).getBoolean("music", true)
    private var resumed = false
    private var musicBtn: TextView? = null
    private var tts: android.speech.tts.TextToSpeech? = null
    private var ttsReady = false

    init {
        setWillNotDraw(false)
        clipChildren = false
        try { pop = sounds.load(ctx.assets.openFd("scene/pop.wav"), 1) } catch (_: Exception) {}
        try { tok = sounds.load(ctx.assets.openFd("scene/tok.wav"), 1) } catch (_: Exception) {}
        tts = android.speech.tts.TextToSpeech(ctx) { st ->
            if (st == android.speech.tts.TextToSpeech.SUCCESS) {
                val r = tts?.setLanguage(java.util.Locale.KOREAN) ?: -1
                ttsReady = r >= 0
                tts?.setPitch(1.7f); tts?.setSpeechRate(1.05f)
            }
        }
        SOUND.values.toSet().forEach { n ->
            try { sfx[n] = sounds.load(ctx.assets.openFd("sfx/$n.wav"), 1) } catch (_: Exception) {}
        }
        refreshScene()
        addButtons()
    }

    /** 아래쪽 1·2·3 동그라미 버튼 */
    private fun addButtons() {
        val d = resources.displayMetrics.density
        val row = android.widget.LinearLayout(context).apply { orientation = android.widget.LinearLayout.HORIZONTAL }
        for (i in SCENE_BG.indices) {
            val b = TextView(context).apply {
                text = "${i + 1}"; gravity = android.view.Gravity.CENTER
                textSize = 20f; setTypeface(typeface, android.graphics.Typeface.BOLD)
                setOnClickListener { setScene(i) }
            }
            row.addView(b, android.widget.LinearLayout.LayoutParams((46 * d).toInt(), (46 * d).toInt()).apply {
                leftMargin = (7 * d).toInt(); rightMargin = (7 * d).toInt()
            })
            buttons.add(b)
        }
        addView(row, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            gravity = android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL
            bottomMargin = (28 * d).toInt()
        })
        styleButtons()
        // 오른쪽 위 작은 음악 켜고 끄기 (부모용)
        musicBtn = TextView(context).apply {
            text = if (musicOn) "♪" else "♪̸"; gravity = android.view.Gravity.CENTER
            textSize = 18f; setTextColor(Color.WHITE)
            setShadowLayer(4f, 0f, 0f, Color.argb(140, 0, 0, 0))
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(Color.argb(70, 0, 0, 0))
            }
            alpha = if (musicOn) 0.9f else 0.35f
            setOnClickListener { toggleMusic() }
        }
        addView(musicBtn, LayoutParams((38 * d).toInt(), (38 * d).toInt()).apply {
            gravity = android.view.Gravity.TOP or android.view.Gravity.END
            topMargin = (36 * d).toInt(); rightMargin = (14 * d).toInt()
        })
    }

    private fun styleButtons() {
        buttons.forEachIndexed { i, b ->
            val on = i == sceneIdx
            b.background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(if (on) Color.argb(235, 255, 255, 255) else Color.argb(110, 255, 255, 255))
                setStroke((2 * resources.displayMetrics.density).toInt(), Color.argb(220, 255, 255, 255))
            }
            b.setTextColor(if (on) Color.rgb(255, 138, 101) else Color.WHITE)
            b.setShadowLayer(if (on) 0f else 4f, 0f, 0f, Color.argb(120, 0, 0, 0))
        }
    }

    private fun setScene(i: Int) {
        if (i == sceneIdx) return
        sceneIdx = i
        play(tok, 0.6f, 1.2f)
        styleButtons()
        refreshScene()
        alpha = 0.4f
        animate().alpha(1f).setDuration(220).start()
    }

    fun release() { sounds.release(); music?.release(); music = null; tts?.shutdown(); tts = null }

    /** 다누 얼굴: "까꿍!" 소리(휴대폰 한국어 음성) + 큰 까꿍 글자 */
    private fun peekaboo(x: Float, y: Float) {
        if (ttsReady) tts?.speak("까꿍!", android.speech.tts.TextToSpeech.QUEUE_FLUSH, null, "peek")
        else sfx["sparkle"]?.let { play(it, 0.9f, 1f) }
        val d = resources.displayMetrics.density
        val t = TextView(context).apply {
            text = "까꿍!"; textSize = 34f; setTextColor(Color.rgb(255, 112, 150))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setShadowLayer(8f * d, 0f, 0f, Color.WHITE); alpha = 0f
        }
        addView(t, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        t.post {
            t.x = (x - t.width / 2f).coerceIn(0f, (width - t.width).toFloat())
            t.y = y - t.height - 30f * d
            t.scaleX = 0.3f; t.scaleY = 0.3f
            t.animate().alpha(1f).scaleX(1.15f).scaleY(1.15f).setDuration(220).withEndAction {
                t.animate().setStartDelay(650).alpha(0f).translationYBy(-30f * d).setDuration(450)
                    .withEndAction { removeView(t) }.start()
            }.start()
        }
    }

    fun onResumed() { resumed = true; updateMusic() }
    fun onPaused() { resumed = false; music?.pause() }

    /** 지금 배경에 맞는 음악을 (켜져 있으면) 작게 반복 재생 */
    private fun updateMusic() {
        val want = bgmFor(sceneIdx, night)
        if (!musicOn || !resumed) { music?.pause(); return }
        if (want != musicName || music == null) {
            music?.release(); music = null; musicName = want
            try {
                val fd = context.assets.openFd("bgm/$want.ogg")
                music = android.media.MediaPlayer().apply {
                    setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_GAME)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
                    setDataSource(fd.fileDescriptor, fd.startOffset, fd.length)
                    fd.close()
                    isLooping = true
                    setVolume(0.35f, 0.35f)
                    prepare()
                }
            } catch (_: Exception) { music = null; return }
        }
        music?.let { if (!it.isPlaying) it.start() }
    }

    private fun toggleMusic() {
        musicOn = !musicOn
        context.getSharedPreferences("toy", Context.MODE_PRIVATE).edit().putBoolean("music", musicOn).apply()
        musicBtn?.alpha = if (musicOn) 0.9f else 0.35f
        musicBtn?.text = if (musicOn) "♪" else "♪̸"
        updateMusic()
    }

    private fun loadPng(path: String): Bitmap? =
        try { context.assets.open(path).use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    private fun load(name: String): Bitmap? =
        try { context.assets.open("scene/$name.webp").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    /** 시간에 맞춰 낮/밤 그림 (아침 6시~저녁 6시는 낮) */
    fun refreshScene() {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        night = h < 6 || h >= 18
        val k = SCENE_BG[sceneIdx] ?: if (night) "night" else "clear"
        if (k == loadedKey && base != null) return
        loadedKey = k
        base = load(k)
        smileAll = if (sceneIdx == DANU) load("all_$k") else null
        smileDanu = if (sceneIdx == DANU) load("smile_$k") else null
        updateMusic()
        if (stickers.isEmpty()) FRIENDS.forEach { f ->
            val a = loadPng("sticker/${f.id}.png") ?: return@forEach
            stickers[f.id] = a to loadPng("sticker/${f.id}_smile.png")
        }
        plays.clear()
        layoutImage(); invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); layoutImage() }

    private fun layoutImage() {
        val b = base ?: return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        scale = maxOf(w / b.width, h / b.height)
        left0 = (w - b.width * scale) / 2f
        top0 = (h - b.height * scale) / 2f
        dst.set(left0, top0, left0 + b.width * scale, top0 + b.height * scale)
    }

    private fun mapRect(r: RectF) = RectF(left0 + r.left * scale, top0 + r.top * scale, left0 + r.right * scale, top0 + r.bottom * scale)

    // ───────── 그리기 ─────────

    override fun onDraw(c: Canvas) {
        val b = base ?: run { c.drawColor(Color.rgb(30, 34, 40)); return }
        paint.alpha = 255
        c.drawBitmap(b, null, dst, paint)
        val now = SystemClock.uptimeMillis()
        for (f in FRIENDS) {
            if (!f.resident || f.scene != sceneIdx) continue
            val st = stickers[f.id] ?: continue
            drawResident(c, f, st, plays[f.id]?.let { (now - it.start).toFloat() })
        }
        val done = ArrayList<String>()
        for ((id, p) in plays) {
            val t = (now - p.start).toFloat()
            if (t >= (if (p.friend.hidden) HIDDEN_TOTAL else TOTAL)) { done.add(id); continue }
            val st = stickers[id]
            if (p.friend.resident) continue
            if (st != null) drawSticker(c, p.friend, st, t) else drawFriend(c, p.friend, t)
        }
        done.forEach { plays.remove(it) }
        if (plays.isNotEmpty()) postInvalidateOnAnimation()
    }

    /** 늘 붙어 있는 스티커: 자리 안에 비율 그대로(발 기준). 누르면 웃는 얼굴로 바뀌고 통통 튐 */
    private fun drawResident(c: Canvas, f: Friend, st: Pair<Bitmap, Bitmap?>, t: Float?) {
        val smiling = t != null && t < HOLD_END && st.second != null
        val bmp = if (smiling) st.second!! else st.first
        val m = mapRect(f.rect)
        val fit = minOf(m.width() / bmp.width, m.height() / bmp.height)
        val w = bmp.width * fit; val h = bmp.height * fit
        val r = RectF(m.centerX() - w / 2, m.bottom - h, m.centerX() + w / 2, m.bottom)
        val k = if (t != null && t < BOUNCE * 1.4f) sin(PI.toFloat() * t / (BOUNCE * 1.4f)) else 0f
        val wig = if (t != null && t in BOUNCE..HOLD_END) 4f * sin(2f * PI.toFloat() * (t - BOUNCE) / 520f) * (1f - (t - BOUNCE) / (HOLD_END - BOUNCE)) else 0f
        c.save()
        c.translate(0f, -h * 0.15f * k)
        c.rotate(wig, r.centerX(), r.bottom)
        c.scale(1f + 0.12f * k, 1f + 0.12f * k, r.centerX(), r.bottom)
        paint.alpha = 255
        c.drawBitmap(bmp, null, r, paint)
        c.restore()
    }

    /** 스티커: 누르면 그 친구의 웃는 스티커가 그 자리에서 뿅 튀어나와 흔들리다 쏙 들어감 */
    private fun drawSticker(c: Canvas, f: Friend, st: Pair<Bitmap, Bitmap?>, t0: Float) {
        // 숨은 친구는 더 오래(약 2.5초) 나와 있음
        val t = if (f.hidden) (if (t0 < POP + 160f) t0 else maxOf(POP + 160f, t0 - (HIDDEN_TOTAL - TOTAL))) else t0
        val bmp = st.second ?: st.first
        val m = mapRect(f.rect)
        val target = if (f.hidden) (maxOf(m.width(), m.height()) * 1.1f).coerceIn(110f * scale, 150f * scale) else maxOf(m.width(), m.height()) * 1.35f
        val fit = target / maxOf(bmp.width, bmp.height)
        val w = bmp.width * fit; val h = bmp.height * fit
        // 숨은 친구는 숨은 곳 위로 쏙 올라옴 (화면 밖으로 안 나가게)
        val cx = (m.centerX()).coerceIn(w / 2, width - w / 2)
        val cy = (if (f.hidden) m.centerY() - h * 0.45f else m.centerY() - h * 0.08f).coerceIn(h / 2, height - h / 2)
        // 크기: 튀어나오며 살짝 넘쳤다가 제자리, 끝에 작아지며 사라짐
        val k = when {
            t < POP -> { val x = t / POP; (1f - (1f - x) * (1f - x)) * 1.15f }
            t < POP + 160f -> 1.15f - 0.15f * ((t - POP) / 160f)
            t < HOLD_END -> 1f
            else -> 1f - 0.6f * ((t - HOLD_END) / (TOTAL - HOLD_END))
        }
        val a = if (t < HOLD_END) 1f else 1f - (t - HOLD_END) / (TOTAL - HOLD_END)
        val wiggle = if (t in POP..HOLD_END) 6f * sin(2f * PI.toFloat() * (t - POP) / 520f) * (1f - (t - POP) / (HOLD_END - POP)) else 0f
        c.save()
        c.rotate(wiggle, cx, cy + h / 2)
        c.scale(k, k, cx, cy + h / 2)
        paint.alpha = (a.coerceIn(0f, 1f) * 255).toInt()
        c.drawBitmap(bmp, null, RectF(cx - w / 2, cy - h / 2, cx + w / 2, cy + h / 2), paint)
        paint.alpha = 255
        c.restore()
    }

    /** 그 친구 자리만 웃는 그림으로 바꾸고(둥글게 번지게), 콩 튀듯 살짝 커졌다 돌아옴 */
    private fun drawFriend(c: Canvas, f: Friend, t: Float) {
        val src = smileAll ?: (if (f.id == "danu") smileDanu else null) ?: base ?: return
        val a = when {
            t < FADE_IN -> t / FADE_IN
            t < HOLD_END -> 1f
            else -> 1f - (t - HOLD_END) / (TOTAL - HOLD_END)
        }.coerceIn(0f, 1f)
        val s = if (t < BOUNCE) 1f + 0.07f * sin(PI.toFloat() * t / BOUNCE) else 1f
        if (src === base && s <= 1.001f) return

        val m = mapRect(f.rect)
        val cx = m.centerX()
        val cy = m.centerY()
        val rx = m.width() * 0.62f
        val ry = m.height() * 0.62f
        // 아래쪽(발)을 기준으로 위로 콩 튀어 오르게
        val py = cy + ry * 0.6f
        val lift = if (t < BOUNCE) -m.height() * 0.06f * sin(PI.toFloat() * t / BOUNCE) else 0f
        val bounds = RectF(cx - rx * 1.15f, cy - ry * 1.15f + lift, cx + rx * 1.15f, cy + ry * 1.15f)
        val sc = c.saveLayer(bounds, null)
        c.translate(0f, lift)
        c.scale(s, s, cx, py)
        paint.alpha = 255
        c.drawBitmap(src, null, dst, paint)
        val alpha = (a * 255).toInt()
        maskPaint.shader = RadialGradient(0f, 0f, 1f,
            intArrayOf(Color.argb(alpha, 0, 0, 0), Color.argb(alpha, 0, 0, 0), Color.argb(0, 0, 0, 0)),
            floatArrayOf(0f, 0.62f, 1f), Shader.TileMode.CLAMP).also {
            maskMatrix.reset(); maskMatrix.setScale(rx, ry); maskMatrix.postTranslate(cx, cy)
            it.setLocalMatrix(maskMatrix)
        }
        c.drawRect(cx - rx * 1.3f, cy - ry * 1.3f, cx + rx * 1.3f, cy + ry * 1.3f, maskPaint)
        c.restoreToCount(sc)
    }

    // ───────── 누르기 ─────────

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val i = e.actionIndex
                tap(e.getX(i), e.getY(i))
            }
        }
        return true
    }

    private fun tap(x: Float, y: Float) {
        val ix = (x - left0) / scale
        val iy = (y - top0) / scale
        // 붙어 있는 스티커는 위에 그려지니 먼저 잡고, 같은 종류끼리는 나중 것(위에 그려진 것) 먼저
        val here = FRIENDS.filter { it.scene == sceneIdx && (it.night == null || it.night == night) }
        val f = (here.filter { it.resident }.reversed() + here.filter { !it.resident })
            .firstOrNull { grow(it.rect).contains(ix, iy) }
        if (f == null) {
            // 빈 곳: 꽃·반짝이 하나 뿅
            play(tok, 0.5f, 0.9f + Random.nextFloat() * 0.6f)
            burst(x, y, listOf("✿", "❀", "✦", "♥"), SPRING, 3, 10f)
            return
        }
        val p = plays[f.id]
        if (p != null) p.start = SystemClock.uptimeMillis() - FADE_IN.toLong() else plays[f.id] = Play(f, SystemClock.uptimeMillis())
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        if (f.id == "danu") peekaboo(x, y) else {
            val snd = sfx[SOUND[f.id]]
            if (snd != null) play(snd, 0.9f, 1f) else play(pop, 0.8f, f.pitch)
        }
        val m = mapRect(f.rect)
        burst(m.centerX(), m.centerY(), f.marks, f.colors, 8, maxOf(m.width(), m.height()) / resources.displayMetrics.density * 0.9f)
        invalidate()
    }

    private fun grow(r: RectF) = RectF(r.left - 6f, r.top - 6f, r.right + 6f, r.bottom + 6f)

    private fun play(id: Int, vol: Float, rate: Float) {
        if (id != 0) sounds.play(id, vol, vol, 1, 0, rate.coerceIn(0.5f, 2f))
    }

    /** 하트·음표·별이 퐁퐁 올라감 */
    private fun burst(cx: Float, cy: Float, marks: List<String>, colors: IntArray, count: Int, spreadDp: Float) {
        if (childCount > 80) return
        val d = resources.displayMetrics.density
        repeat(count) { n ->
            val t = TextView(context).apply {
                text = marks[Random.nextInt(marks.size)]
                setTextColor(colors[Random.nextInt(colors.size)])
                textSize = 16f + Random.nextFloat() * 16f
                setShadowLayer(6f * d, 0f, 0f, Color.argb(130, 255, 255, 255))
                alpha = 0f
            }
            addView(t, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            t.post {
                t.x = cx + (Random.nextFloat() - 0.5f) * spreadDp * d * 2f - t.width / 2f
                t.y = cy + (Random.nextFloat() - 0.6f) * spreadDp * d - t.height / 2f
                t.scaleX = 0.3f; t.scaleY = 0.3f
                t.animate().setStartDelay(n * 45L).alpha(1f).scaleX(1f).scaleY(1f).translationYBy(-22f * d).setDuration(260)
                    .withEndAction {
                        t.animate().setStartDelay(450).alpha(0f).translationYBy(-40f * d).setDuration(560)
                            .withEndAction { removeView(t) }.start()
                    }.start()
            }
        }
    }

    private companion object {
        const val FADE_IN = 170f
        const val HOLD_END = 1500f
        const val TOTAL = 1900f
        const val BOUNCE = 420f
        const val POP = 220f
        const val HIDDEN_TOTAL = 2600f
    }
}
