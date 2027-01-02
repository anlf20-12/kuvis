package com.t.kuvis

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.ShapeDrawable
import android.graphics.drawable.shapes.OvalShape
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.util.Calendar
import java.util.Locale
import kotlin.random.Random

private const val WRAP = android.view.ViewGroup.LayoutParams.WRAP_CONTENT

/**
 * 다누 그림 홈 화면.
 * 그림(572×1024) 안의 위치를 그림 기준 좌표로 정해 두고, 화면 크기에 맞춰 바꿔 씀.
 */
object SceneSpots {
    /** 고정줄 1~5번 자리 (그림 459×1024 기준) */
    val apps = listOf(
        RectF(110f, 485f, 235f, 645f),   // 1 안긴 흰 토끼 → 성경
        RectF(5f, 398f, 150f, 565f),     // 2 강아지 → 전화
        RectF(0f, 698f, 105f, 800f),     // 3 노란 오리 → 네이버 지도
        RectF(338f, 590f, 452f, 708f),   // 4 갈색 토끼 → 카메라
        RectF(372f, 728f, 459f, 872f)    // 5 오른쪽 아래 흰 토끼 → Claude
    )
    val names = listOf("안긴 흰 토끼", "강아지", "노란 오리", "갈색 토끼", "아래 흰 토끼")
    val board = RectF(335f, 450f, 445f, 512f)
    val face = RectF(168f, 385f, 300f, 500f)
    /** 뒤쪽 집 (누르면 웨일, 꾹 눌러 바꾸기) */
    val house = RectF(285f, 262f, 425f, 368f)
    /** 달 자리 (누르면 날씨 앱) */
    val moon = RectF(250f, 75f, 360f, 185f)

    /** 날씨 코드 + 낮/밤 → 그림 이름 */
    fun key(w: WInfo?, fromApp: String? = null): String {
        // T 날씨 앱 위젯에 쓰인 글자가 있으면 그걸 먼저 (비·눈은 밤에도 그대로)
        if (fromApp == "rain" || fromApp == "snow") return fromApp
        if (fromApp != null) return if (isNight(w)) "night" else fromApp
        val c = w?.code ?: 0
        if (c in 51..67 || c in 80..82 || c in 95..99) return "rain"
        if (c in 71..77 || c == 85 || c == 86) return "snow"
        if (isNight(w)) return "night"
        // 기상청 '흐림'에 가깝게: 날씨 코드(흐림·안개)뿐 아니라 구름 양이 60% 넘어도 흐린 그림
        val cloudy = c == 3 || c == 45 || c == 48 || (w?.cloud ?: -1) >= 50
        return if (cloudy) "cloudy" else "clear"
    }

    private fun isNight(w: WInfo?): Boolean {
        if (w != null && w.isDay >= 0 && System.currentTimeMillis() - w.fetched < 45 * 60_000L) return w.isDay == 0
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        return h < 6 || h >= 18
    }
}

/** 화면 전체에 깔리는 그림 (웃는 얼굴로 바뀌기, 다른 장에서는 살짝 어둡게) */
class SceneBackground(ctx: Context) : View(ctx) {
    private val cache = HashMap<String, Bitmap?>()
    var key = "clear"; private set
    private var base: Bitmap? = null
    private var smile: Bitmap? = null
    private var filler: Bitmap? = null
    var smileAlpha = 0f
        set(v) { field = v; invalidate() }
    var dim = 0f
        set(v) { field = v; invalidate() }

    private var scale = 1f
    private var left0 = 0f
    private var top0 = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val fadePaint = Paint().apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN) }
    private val topLight = HashMap<String, Boolean>()

    init { setKey("clear") }

    private fun load(name: String): Bitmap? = cache.getOrPut(name) {
        try { context.assets.open("scene/$name.webp").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }
    }

    fun setKey(k: String) {
        if (k == key && base != null) return
        key = k
        base = load(k)
        smile = load("smile_$k")
        // 위쪽 빈자리: 그림 맨 윗줄 색을 가로로 부드럽게 펴서 위로 늘림 (네모난 얼룩 없이)
        filler = base?.let { b ->
            val band = Bitmap.createBitmap(b, 0, 0, b.width, (b.height * 0.03f).toInt().coerceAtLeast(2))
            val tiny = Bitmap.createScaledBitmap(Bitmap.createScaledBitmap(band, 48, 1, true), 16, 1, true)
            Bitmap.createScaledBitmap(tiny, 64, 1, true)
        }
        base?.let { b ->
            if (!topLight.containsKey(k)) {
                val s = Bitmap.createScaledBitmap(Bitmap.createBitmap(b, 0, 0, b.width, (b.height * 0.08f).toInt()), 8, 2, true)
                var lum = 0f
                for (x in 0 until 8) for (y in 0 until 2) {
                    val c = s.getPixel(x, y)
                    lum += (0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)) / 255f
                }
                topLight[k] = lum / 16f > 0.55f
            }
        }
        layoutImage(); invalidate()
    }

    /** 위쪽(상태 표시줄 자리)이 밝은지 — 어둡게 덮인 정도까지 셈 */
    /** 상태 표시줄 뒤에는 늘 살짝 어두운 그늘을 깔고 흰 글씨를 씀 (어떤 그림이어도 시간·배터리가 보이게) */
    fun topIsLight(): Boolean = false
    private val scrimPaint = Paint()

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) { super.onSizeChanged(w, h, ow, oh); layoutImage() }

    private fun layoutImage() {
        val b = base ?: return
        val w = width.toFloat(); val h = height.toFloat()
        if (w <= 0 || h <= 0) return
        // 그림(9:20)이 화면 비율과 거의 같아서 꽉 채움 (넘치는 만큼만 가운데 기준으로 잘림)
        scale = maxOf(w / b.width, h / b.height)
        val dw = b.width * scale; val dh = b.height * scale
        left0 = (w - dw) / 2f
        top0 = (h - dh) / 2f
    }

    /** 그림 좌표 → 이 뷰 좌표 */
    fun mapRect(r: RectF): RectF = RectF(left0 + r.left * scale, top0 + r.top * scale, left0 + r.right * scale, top0 + r.bottom * scale)

    /** 이 뷰 좌표 → 그림 좌표 */
    fun toImage(x: Float, y: Float): Pair<Float, Float> = ((x - left0) / scale) to ((y - top0) / scale)

    override fun onDraw(c: Canvas) {
        val b = base ?: run { c.drawColor(Color.rgb(30, 34, 40)); return }
        val w = width.toFloat(); val h = height.toFloat()
        val dst = RectF(left0, top0, left0 + b.width * scale, top0 + b.height * scale)
        drawImages(c, b, dst)
        val sh = context.dpf(90f)
        scrimPaint.shader = LinearGradient(0f, 0f, 0f, sh, Color.argb(110, 0, 0, 0), Color.TRANSPARENT, Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w, sh, scrimPaint)
        if (dim > 0f) c.drawColor(Color.argb((dim * 255).toInt(), 0, 0, 0))
    }

    private fun drawImages(c: Canvas, b: Bitmap, dst: RectF) {
        paint.alpha = 255
        c.drawBitmap(b, null, dst, paint)
        val s = smile
        if (s != null && smileAlpha > 0f) {
            paint.alpha = (smileAlpha * 255).toInt()
            c.drawBitmap(s, null, dst, paint)
            paint.alpha = 255
        }
    }
}

/** 효과음 (휴대폰이 소리 모드일 때만) */
object SceneSounds {
    private var pool: SoundPool? = null
    private var pop = 0
    private var tok = 0
    private fun init(ctx: Context) {
        if (pool != null) return
        pool = SoundPool.Builder().setMaxStreams(3).setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()).build().also { p ->
            try { pop = p.load(ctx.assets.openFd("scene/pop.wav"), 1) } catch (_: Exception) {}
            try { tok = p.load(ctx.assets.openFd("scene/tok.wav"), 1) } catch (_: Exception) {}
        }
    }
    fun prepare(ctx: Context) = init(ctx)
    private fun play(ctx: Context, id: Int, vol: Float) {
        init(ctx)
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (am.ringerMode != AudioManager.RINGER_MODE_NORMAL || id == 0) return
        pool?.play(id, vol, vol, 1, 0, 1f)
    }
    fun pop(ctx: Context) = play(ctx, pop, 0.7f)
    fun tok(ctx: Context) = play(ctx, tok, 0.5f)
}

/** 첫 장: 그림 속 대상을 누르면 앱, 칠판에는 시계 */
class ScenePage(private val home: HomeActivity, private val bg: SceneBackground) : FrameLayout(home) {
    private val clockBox = LinearLayout(home).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER }
    private val time: TextClock
    private val date: TextClock
    private var downX = 0f
    private var downY = 0f
    private var longFired = false
    private val longPress = Runnable { longFired = true; onLong(downX, downY) }
    private var smileAnim: ValueAnimator? = null
    private val week = WeekWeatherView(home)
    /** 맨 아랫칸 (T 2026-12-09 확정): 5칸 중 2번째 = 전화, 4번째 = 카메라. 그림에 맞춰 새로 그린 아이콘(C: 어두운 유리 동그라미 + 흰 선). 꾹 누르면 연결 앱 바꾸기 */
    private val dockRow = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER }
    private val phoneIcon = SceneIcon(home, SceneIcon.PHONE)
    private val camIcon = SceneIcon(home, SceneIcon.CAMERA)

    fun setWeek(w: WInfo?) = week.set(w)

    /** 아랫칸 아이콘이 열 앱 (꾹 눌러 바꾼 것 → 없으면 휴대폰 기본 전화/카메라) */
    private fun dockPkg(which: String): String? {
        Prefs(home).p.getString("sceneDock_$which", null)?.let { return it }
        val pm = home.packageManager
        val have = home.apps.map { it.pkg }.toSet()
        return if (which == "phone") {
            val dial = pm.resolveActivity(android.content.Intent(android.content.Intent.ACTION_DIAL), 0)?.activityInfo?.packageName
            listOf(dial, "com.samsung.android.dialer", "com.google.android.dialer").firstOrNull { it != null && it in have }
        } else {
            val cam = pm.resolveActivity(android.content.Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA), 0)?.activityInfo?.packageName
            listOf(cam, "com.sec.android.app.camera", "com.google.android.GoogleCamera").firstOrNull { it != null && it in have }
        }
    }

    private fun tapDock(which: String) {
        SceneSounds.tok(home); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val pkg = dockPkg(which)
        // 전화: 빈 키패드로 열기 (그냥 열면 에이닷 등이 지난번에 누른 숫자를 되살림) — 그 앱이 못 받으면 그냥 열기
        if (pkg != null && which == "phone") postDelayed({
            val dial = android.content.Intent(android.content.Intent.ACTION_DIAL, android.net.Uri.parse("tel:")).setPackage(pkg)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP)
            if (dial.resolveActivity(home.packageManager) != null) try { home.startActivity(dial) } catch (_: Exception) { home.launch(pkg) } else home.launch(pkg)
        }, 120)
        else if (pkg != null) postDelayed({ home.launch(pkg) }, 120)
        else if (which == "camera") postDelayed({ home.safeStart(android.content.Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }, 120)
        else postDelayed({ home.safeStart(android.content.Intent(android.content.Intent.ACTION_DIAL).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }, 120)
    }

    fun refreshDock() { phoneIcon.invalidate(); camIcon.invalidate() }

    private fun pickDock(which: String, name: String) {
        if (home.apps.isEmpty()) return
        val list = home.apps.sortedWith(compareBy(java.text.Collator.getInstance(Locale.KOREAN)) { it.label })
        android.app.AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("$name 아이콘을 누르면 열 앱")
            .setItems(list.map { it.label }.toTypedArray()) { _, k ->
                Prefs(home).p.edit().putString("sceneDock_$which", list[k].pkg).apply()
                android.widget.Toast.makeText(home, "$name → ${list[k].label}", android.widget.Toast.LENGTH_SHORT).show()
            }
            .setNeutralButton("기본으로") { _, _ -> Prefs(home).p.edit().remove("sceneDock_$which").apply() }
            .show()
    }

    init {
        val chalk = ClockFonts.get(home, "DoHyeon-Regular.ttf", android.graphics.Typeface.DEFAULT)
        val chalkColor = Color.argb(235, 246, 243, 234)
        time = TextClock(home).apply {
            format12Hour = "h:mm"; format24Hour = "HH:mm"; textLocale = Locale.KOREAN
            typeface = chalk; setTextColor(chalkColor); includeFontPadding = false; maxLines = 1; gravity = Gravity.CENTER
            setShadowLayer(home.dpf(2f), 0f, 0f, Color.argb(90, 255, 255, 255))
        }
        date = TextClock(home).apply {
            format12Hour = "M월 d일 E"; format24Hour = "M월 d일 E"; textLocale = Locale.KOREAN
            typeface = chalk; setTextColor(Color.argb(200, 246, 243, 234)); includeFontPadding = false; maxLines = 1; gravity = Gravity.CENTER
        }
        clockBox.addView(time, LinearLayout.LayoutParams(WRAP, WRAP))
        clockBox.addView(date, LinearLayout.LayoutParams(WRAP, WRAP))
        addView(clockBox, LayoutParams(0, 0))
        // 왼쪽 위 나뭇잎 자리: 5일 날씨(오전·오후 + 최저/최고) — 누르면 날씨 앱
        week.setOnClickListener { SceneSounds.tok(home); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); WeatherApp.open(home) }
        addView(week, LayoutParams(WRAP, WRAP).apply {
            leftMargin = home.dp(14)
            val sb = home.resources.getIdentifier("status_bar_height", "dimen", "android")
            topMargin = (if (sb > 0) home.resources.getDimensionPixelSize(sb) else home.dp(24)) + home.dp(6)
        })
        // 아랫칸: 다섯 칸 중 2·4번째에 전화·카메라 (나머지 칸은 비어 있고 표시 없음)
        for (k in 0 until 5) {
            val v: View = when (k) { 1 -> phoneIcon; 3 -> camIcon; else -> View(home) }
            dockRow.addView(v, LinearLayout.LayoutParams(0, home.dp(58), 1f))
        }
        phoneIcon.setOnClickListener { tapDock("phone") }
        camIcon.setOnClickListener { tapDock("camera") }
        phoneIcon.setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); pickDock("phone", "전화"); true }
        camIcon.setOnLongClickListener { performHapticFeedback(HapticFeedbackConstants.LONG_PRESS); pickDock("camera", "카메라"); true }
        addView(dockRow, LayoutParams(android.view.ViewGroup.LayoutParams.MATCH_PARENT, home.dp(76), Gravity.BOTTOM).apply {
            val nb = home.resources.getIdentifier("navigation_bar_height", "dimen", "android")
            bottomMargin = (if (nb > 0) home.resources.getDimensionPixelSize(nb) else 0) + home.dp(10)
        })
        clipChildren = false
        SceneSounds.prepare(home)
        // 배경 그림 크기가 정해지거나 바뀔 때 시계·날씨 자리를 다시 잡음 — 처음에 크기 0이라 시계가 안 보이던 것 (T 2026-12-28)
        bg.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or_, ob ->
            if (r - l != or_ - ol || b - t != ob - ot) post { placeClock(); requestLayout() }
        }
    }

    /** 홈으로 돌아올 때 등: 시계 칸 크기가 0이면 다시 잡기 */
    fun ensureClock() {
        post { placeClock(); requestLayout() }
        postDelayed({ if (clockBox.width == 0 || clockBox.height == 0) { placeClock(); requestLayout() } }, 600)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        placeClock()
        super.onLayout(changed, l, t, r, b)
    }


    /** 배경 그림 좌표(화면 전체) → 이 장 안의 좌표 */
    private fun offset(): Pair<Float, Float> {
        val a = IntArray(2); val p = IntArray(2)
        bg.getLocationOnScreen(a); getLocationOnScreen(p)
        // 장을 넘기는 중이면 그만큼 밀린 것도 셈 (translationX는 이미 위치에 들어 있음)
        return (a[0] - p[0]).toFloat() to (a[1] - p[1]).toFloat()
    }

    fun placeClock() {
        val (ox, oy) = offset()
        // 주간 날씨: 5줄 묶음의 가운데를 그림 속 달 가운데 높이에 (상태 표시줄 위로는 안 올라감)
        if (week.measuredHeight > 0) {
            val sbId = home.resources.getIdentifier("status_bar_height", "dimen", "android")
            // 최소 높이(상태 표시줄 + 6dp)는 '화면' 기준 → 이 장 기준으로 바꿀 때 oy만큼 (장이 상태 표시줄 아래에서 시작해도 맞게)
            val minTop = ((if (sbId > 0) home.resources.getDimensionPixelSize(sbId) else home.dp(24)) + home.dp(6) + oy).toInt()
            val moon = bg.mapRect(SceneSpots.moon)
            val top = maxOf(minTop, (moon.centerY() + oy - week.measuredHeight / 2f).toInt())
            val wl = week.layoutParams as LayoutParams
            if (wl.topMargin != top) { wl.topMargin = top; week.layoutParams = wl }
        }
        val r = bg.mapRect(SceneSpots.board)
        val lp = clockBox.layoutParams as LayoutParams
        val w = r.width().toInt(); val h = r.height().toInt()
        if (lp.width != w || lp.height != h || lp.leftMargin != (r.left + ox).toInt() || lp.topMargin != (r.top + oy).toInt()) {
            lp.width = w; lp.height = h; lp.leftMargin = (r.left + ox).toInt(); lp.topMargin = (r.top + oy).toInt()
            clockBox.layoutParams = lp
            time.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fitSize(time, "12:88", w * 0.86f, h * 0.56f))
            date.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, fitSize(date, "12월 28일 일", w * 0.8f, h * 0.2f))
        }
    }

    private fun fitSize(v: TextView, sample: String, maxW: Float, maxH: Float): Float {
        val p = Paint(v.paint).apply { textSize = maxH }
        val tw = p.measureText(sample)
        return (if (tw > maxW) maxH * maxW / tw else maxH).coerceAtLeast(home.dpf(8f))
    }

    /** 이 장 좌표 → 그림 좌표 */
    private fun img(x: Float, y: Float): Pair<Float, Float> {
        val (ox, oy) = offset()
        return bg.toImage(x - ox, y - oy)
    }

    private fun hit(x: Float, y: Float): String? {
        val (ix, iy) = img(x, y)
        if (SceneSpots.board.contains(ix, iy)) return "board"
        if (SceneSpots.face.contains(ix, iy)) return "face"
        SceneSpots.apps.forEachIndexed { i, r -> if (r.contains(ix, iy)) return "app$i" }
        if (SceneSpots.moon.contains(ix, iy)) return "sky"
        if (SceneSpots.house.contains(ix, iy)) return "house"
        return null
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x; downY = e.y; longFired = false
                if (hit(e.x, e.y) == null) return false
                postDelayed(longPress, android.view.ViewConfiguration.getLongPressTimeout().toLong())
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                if (Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) > home.dpf(12f)) removeCallbacks(longPress)
            }
            MotionEvent.ACTION_UP -> {
                removeCallbacks(longPress)
                if (!longFired && Math.hypot((e.x - downX).toDouble(), (e.y - downY).toDouble()) < home.dpf(12f)) onTap(e.x, e.y)
            }
            MotionEvent.ACTION_CANCEL -> removeCallbacks(longPress)
        }
        return true
    }

    private fun onTap(x: Float, y: Float) {
        val h = hit(x, y) ?: return
        when {
            h == "face" -> { SceneSounds.pop(home); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); smileNow() }
            h == "board" -> { SceneSounds.tok(home); ripple(SceneSpots.board); ClockMenu.show(home) }
            h == "sky" -> { SceneSounds.tok(home); performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY); WeatherApp.open(home) }
            h == "house" -> {
                SceneSounds.tok(home)
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                ripple(SceneSpots.house)
                val pkg = home.sceneExtraApp("house")
                if (pkg == null) home.pickSceneExtra("house", "집") else postDelayed({ home.launch(pkg) }, 140)
            }
            h.startsWith("app") -> {
                val i = h.removePrefix("app").toInt()
                SceneSounds.tok(home)
                performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                ripple(SceneSpots.apps[i])
                val pkg = home.sceneApp(i)
                if (pkg == null) home.pickSceneApp(i) else postDelayed({ home.launch(pkg) }, 140)
            }
        }
    }

    private fun onLong(x: Float, y: Float) {
        val h = hit(x, y) ?: return
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        if (h.startsWith("app")) home.pickSceneApp(h.removePrefix("app").toInt())
        if (h == "house") home.pickSceneExtra("house", "집")
        if (h == "sky") {
            // 달을 꾹 누르면: 날씨 앱 위젯에서 읽은 글자와 고른 그림 보여 주기 (확인용)
            val c = WeatherReader.condition()
            val t = WeatherReader.lastTexts.joinToString(" · ").ifBlank { "(날씨 앱 위젯 글자를 못 읽음 — 인터넷 날씨 사용 중)" }
            android.app.AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("날씨 앱에서 읽은 글자")
                .setMessage("$t\n\n→ 지금 그림: " + when (bg.key) { "clear" -> "맑음"; "cloudy" -> "흐림"; "rain" -> "비"; "snow" -> "눈"; else -> "밤" } +
                    (if (c == null) " (인터넷 날씨 기준)" else ""))
                .setPositiveButton("확인", null).show()
        }
    }

    /** 누른 대상이 살짝 커지는 느낌 (부드러운 빛 번짐) */
    private fun ripple(r: RectF) {
        val (ox, oy) = offset()
        val m = bg.mapRect(r)
        val size = maxOf(m.width(), m.height()) * 1.05f
        val v = View(home).apply {
            background = ShapeDrawable(OvalShape()).apply {
                paint.shader = RadialGradient(size / 2, size / 2, size / 2,
                    intArrayOf(Color.argb(120, 255, 255, 255), Color.argb(50, 255, 250, 235), Color.TRANSPARENT), floatArrayOf(0f, 0.55f, 1f), Shader.TileMode.CLAMP)
            }
            alpha = 0f; scaleX = 0.7f; scaleY = 0.7f
        }
        addView(v, LayoutParams(size.toInt(), size.toInt()).apply {
            leftMargin = (m.centerX() + ox - size / 2).toInt(); topMargin = (m.centerY() + oy - size / 2).toInt()
        })
        v.animate().alpha(1f).scaleX(1.08f).scaleY(1.08f).setDuration(130).withEndAction {
            v.animate().alpha(0f).scaleX(1.2f).scaleY(1.2f).setDuration(260).withEndAction { removeView(v) }.start()
        }.start()
    }

    /** 다누가 웃고 하트가 뿅 */
    fun smileNow() {
        smileAnim?.cancel()
        smileAnim = ValueAnimator.ofFloat(bg.smileAlpha, 1f).apply {
            duration = 160
            addUpdateListener { bg.smileAlpha = it.animatedValue as Float }
            start()
        }
        removeCallbacks(unsmile); postDelayed(unsmile, 1300)
        hearts()
        // (T 2026-12-08: 그림이 위아래로 흔들리는 게 싫다고 해서 '살짝 튀어 오르기'는 뺌)
    }

    private val unsmile = Runnable {
        smileAnim?.cancel()
        smileAnim = ValueAnimator.ofFloat(bg.smileAlpha, 0f).apply {
            duration = 320
            addUpdateListener { bg.smileAlpha = it.animatedValue as Float }
            start()
        }
    }

    private fun hearts() {
        val (ox, oy) = offset()
        val f = bg.mapRect(SceneSpots.face)
        val colors = intArrayOf(Color.rgb(244, 143, 177), Color.rgb(240, 98, 146), Color.rgb(255, 171, 190), Color.rgb(239, 83, 80))
        repeat(9) { n ->
            val t = TextView(home).apply {
                text = "♥"; setTextColor(colors[n % colors.size])
                textSize = 14f + Random.nextFloat() * 14f
                setShadowLayer(home.dpf(6f), 0f, 0f, Color.argb(120, 255, 200, 210))
                alpha = 0f
            }
            val cx = f.centerX() + ox + (Random.nextFloat() - 0.5f) * f.width() * 2.6f
            val cy = f.centerY() + oy + (Random.nextFloat() - 0.3f) * f.height() * 1.6f
            addView(t, LayoutParams(WRAP, WRAP).apply { leftMargin = cx.toInt(); topMargin = cy.toInt() })
            t.scaleX = 0.4f; t.scaleY = 0.4f
            t.animate().setStartDelay(n * 60L).alpha(0.95f).scaleX(1f).scaleY(1f).translationY(-home.dpf(18f)).setDuration(260)
                .withEndAction {
                    t.animate().setStartDelay(500).alpha(0f).translationY(-home.dpf(46f)).setDuration(520).withEndAction { removeView(t) }.start()
                }.start()
        }
    }
}


/**
 * 다누 그림 왼쪽 위 5일 날씨 (T 2026-12-08): 판 없이 하얀 윤곽선 날씨 그림(오전·오후) + 'n° / n°'.
 * 요일·'오전/오후' 글씨 없음. 기온은 고정 폭 칸에 오른쪽 맞춤이라 -1°·11°여도 '/' 자리가 같음.
 */
class WeekWeatherView(private val home: HomeActivity) : View(home) {
    private var days: List<WDay> = emptyList()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        color = Color.WHITE; strokeWidth = home.dpf(2f)
        setShadowLayer(home.dpf(3f), 0f, 0f, Color.argb(150, 0, 0, 0))
    }
    private val dot = Paint(line).apply { style = Paint.Style.FILL }
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE; textSize = home.dpf(13f) * home.resources.configuration.fontScale.coerceAtMost(1.15f)
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        setShadowLayer(home.dpf(3f), 0f, 0f, Color.argb(160, 0, 0, 0))
    }
    private val rowH get() = home.dpf(26f)
    private val icon get() = home.dpf(9f)          // 아이콘 반지름
    private val slot get() = txt.measureText("-88°")
    private val slash = " / "

    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null) }   // 선 그림자(빛 번짐)가 모든 기종에서 보이게

    fun set(w: WInfo?) {
        // 오늘보다 지난 날은 빼고 오늘부터 5일 (자정 넘어 새로 받기 전에도 어제가 안 보이게)
        val today = java.time.LocalDate.now().toString()
        val d = w?.days?.filter { it.date >= today }?.take(5) ?: emptyList()
        if (d == days) return
        days = d
        visibility = if (d.isEmpty()) View.GONE else View.VISIBLE
        requestLayout(); invalidate()
    }

    // 줄 앞에 요일(월·화…), 뒤에 살짝 어두운 바탕, 오늘 요일은 금빛 (T 2027-01-03)
    private val dayW get() = home.dpf(22f)
    private val pad get() = home.dpf(6f)
    private val gold = Color.rgb(246, 214, 140)
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(80, 0, 0, 0) }
    private fun tempX0() = pad + dayW + home.dpf(48f)

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        val w = tempX0() + slot * 2 + txt.measureText(slash) + home.dpf(6f) + pad
        val h = rowH * days.size + home.dpf(4f) + pad * 2
        setMeasuredDimension(w.toInt(), h.toInt().coerceAtLeast(1))
    }

    override fun onDraw(c: Canvas) {
        if (days.isEmpty()) return
        c.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), home.dpf(14f), home.dpf(14f), bg)
        val fm = txt.fontMetrics
        val today = java.time.LocalDate.now().toString()
        val x0 = pad + dayW
        days.forEachIndexed { i, d ->
            val cy = pad + rowH * i + rowH / 2f + home.dpf(2f)
            val ty = cy - (fm.ascent + fm.descent) / 2f
            val wd = try { java.time.LocalDate.parse(d.date).dayOfWeek.getDisplayName(java.time.format.TextStyle.SHORT, java.util.Locale.KOREAN) } catch (_: Exception) { "" }
            val isToday = d.date == today
            val old = txt.color
            if (isToday) txt.color = gold
            c.drawText(wd, pad + (dayW - txt.measureText(wd)) / 2f, ty, txt)
            txt.color = old
            draw(c, if (d.am >= 0) d.am else d.code, x0 + home.dpf(12f), cy)
            draw(c, if (d.pm >= 0) d.pm else d.code, x0 + home.dpf(38f), cy)
            val lo = "${Math.round(d.min)}°"; val hi = "${Math.round(d.max)}°"
            var x = tempX0()
            c.drawText(lo, x + slot - txt.measureText(lo), ty, txt)
            x += slot
            c.drawText(slash, x, ty, txt)
            x += txt.measureText(slash)
            c.drawText(hi, x, ty, txt)   // 최고는 '/' 바로 뒤에 붙여서 (T: 벌어져 보이지 않게)
        }
    }

    private fun draw(c: Canvas, code: Int, cx: Float, cy: Float) {
        val r = icon
        when (code) {
            0 -> sun(c, cx, cy, r)
            // 해는 작게 오른쪽 위로 빼서 구름이 햇살을 덮지 않게
            1, 2 -> { sun(c, cx + r * 0.5f, cy - r * 0.5f, r * 0.5f); cloud(c, cx - r * 0.15f, cy + r * 0.25f, r * 0.8f) }
            3 -> cloud(c, cx, cy, r)
            45, 48 -> for (k in -1..1) c.drawLine(cx - r * 0.9f, cy + k * r * 0.5f, cx + r * 0.9f, cy + k * r * 0.5f, line)
            in 71..77, 85, 86 -> {
                cloud(c, cx, cy - r * 0.3f, r * 0.9f)
                for (k in -1..1) c.drawCircle(cx + k * r * 0.5f, cy + r * 0.8f, home.dpf(1.3f), dot)
            }
            in 51..67, in 80..82, in 95..99 -> {
                cloud(c, cx, cy - r * 0.3f, r * 0.9f)
                for (k in -1..1) c.drawLine(cx + k * r * 0.5f, cy + r * 0.55f, cx + k * r * 0.5f - r * 0.2f, cy + r * 1.0f, line)
            }
            else -> cloud(c, cx, cy, r)
        }
    }

    private fun sun(c: Canvas, cx: Float, cy: Float, r: Float) {
        c.drawCircle(cx, cy, r * 0.42f, line)
        for (k in 0 until 8) {
            val a = Math.toRadians(k * 45.0)
            val ca = Math.cos(a).toFloat(); val sa = Math.sin(a).toFloat()
            c.drawLine(cx + ca * r * 0.68f, cy + sa * r * 0.68f, cx + ca * r * 0.98f, cy + sa * r * 0.98f, line)
        }
    }

    private fun cloud(c: Canvas, cx: Float, cy: Float, r: Float) {
        val p = android.graphics.Path()
        val base = cy + r * 0.5f
        p.moveTo(cx + r * 0.55f, base)
        p.lineTo(cx - r * 0.55f, base)
        p.arcTo(RectF(cx - r * 0.95f, cy - r * 0.2f, cx - r * 0.25f, base), 90f, 180f)
        p.arcTo(RectF(cx - r * 0.5f, cy - r * 0.75f, cx + r * 0.4f, cy + r * 0.15f), 200f, 160f)
        p.arcTo(RectF(cx + r * 0.1f, cy - r * 0.35f, cx + r * 0.95f, base), 270f, 180f)
        c.drawPath(p, line)
    }
}


/** 다누 그림 아랫칸 아이콘 (C안): 어두운 유리 동그라미 + 흰 선으로 그린 옛날 다이얼 전화기 / 카메라 */
class SceneIcon(private val home: HomeActivity, private val kind: Int) : View(home) {
    companion object { const val PHONE = 0; const val CAMERA = 1 }
    private val disc = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 20, 24, 30); setShadowLayer(home.dpf(6f), 0f, home.dpf(2f), Color.argb(90, 0, 0, 0)) }
    private val line = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE; color = Color.WHITE; strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.WHITE }
    init { setLayerType(View.LAYER_TYPE_SOFTWARE, null); contentDescription = if (kind == PHONE) "전화" else "카메라" }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val R = minOf(width, height) / 2f - home.dpf(4f)
        c.drawCircle(cx, cy, R, disc)
        val r = R * 0.6f
        line.strokeWidth = r * 0.13f
        if (kind == PHONE) phone(c, cx, cy + r * 0.05f, r) else camera(c, cx, cy, r)
    }

    private fun phone(c: Canvas, cx: Float, cy: Float, r: Float) {
        // 몸통(사다리꼴) + 다이얼 + 위의 수화기
        val p = android.graphics.Path().apply {
            moveTo(cx - r * 0.5f, cy - r * 0.05f); lineTo(cx + r * 0.5f, cy - r * 0.05f)
            lineTo(cx + r * 0.85f, cy + r * 0.72f); lineTo(cx - r * 0.85f, cy + r * 0.72f); close()
        }
        c.drawPath(p, line)
        c.drawOval(RectF(cx - r * 0.28f, cy + r * 0.12f, cx + r * 0.28f, cy + r * 0.62f), line)
        val w = line.strokeWidth
        line.strokeWidth = w * 1.5f
        c.drawArc(RectF(cx - r * 0.9f, cy - r * 0.75f, cx + r * 0.9f, cy + r * 0.35f), 200f, 140f, false, line)
        line.strokeWidth = w
        for (sx in intArrayOf(-1, 1)) {
            val x = cx + sx * r * 0.83f; val y = cy - r * 0.33f
            c.drawRoundRect(RectF(x - r * 0.2f, y - r * 0.07f, x + r * 0.2f, y + r * 0.17f), r * 0.08f, r * 0.08f, fill)
        }
    }

    private fun camera(c: Canvas, cx: Float, cy: Float, r: Float) {
        c.drawRoundRect(RectF(cx - r * 0.95f, cy - r * 0.55f, cx + r * 0.95f, cy + r * 0.7f), r * 0.25f, r * 0.25f, line)
        c.drawRoundRect(RectF(cx - r * 0.35f, cy - r * 0.8f, cx + r * 0.35f, cy - r * 0.55f), r * 0.1f, r * 0.1f, line)
        c.drawOval(RectF(cx - r * 0.38f, cy - r * 0.25f, cx + r * 0.38f, cy + r * 0.51f), line)
        c.drawCircle(cx + r * 0.65f, cy - r * 0.33f, r * 0.07f, fill)
    }
}
