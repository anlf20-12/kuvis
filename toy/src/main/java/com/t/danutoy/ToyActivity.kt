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

    override fun onResume() { super.onResume(); toy.refreshScene(); hideBars() }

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
private class Friend(val id: String, val rect: RectF, val marks: List<String>, val colors: IntArray, val pitch: Float, val night: Boolean? = null)

private val PINK = intArrayOf(Color.rgb(244, 143, 177), Color.rgb(240, 98, 146), Color.rgb(255, 171, 190), Color.rgb(239, 83, 80))
private val GOLD = intArrayOf(Color.rgb(255, 236, 140), Color.rgb(255, 213, 79), Color.rgb(255, 248, 200))
private val SKY = intArrayOf(Color.rgb(129, 212, 250), Color.rgb(179, 229, 252), Color.rgb(255, 255, 255))
private val SPRING = intArrayOf(Color.rgb(255, 213, 79), Color.rgb(174, 213, 129), Color.rgb(244, 143, 177), Color.rgb(129, 212, 250))

/** 먼저 쓴 친구가 먼저 잡힘 (겹치는 곳은 앞에 있는 친구 우선) */
private val FRIENDS = listOf(
    Friend("danu", RectF(168f, 380f, 300f, 500f), listOf("♥"), PINK, 1.0f),
    Friend("bunny_hug", RectF(110f, 495f, 235f, 645f), listOf("♥", "✿"), PINK, 1.3f),
    Friend("dog", RectF(5f, 398f, 155f, 570f), listOf("♪", "♫"), SPRING, 0.8f),
    Friend("duck", RectF(0f, 690f, 108f, 800f), listOf("♪", "♫"), GOLD, 1.6f),
    Friend("bunny_brown", RectF(338f, 585f, 455f, 708f), listOf("♥", "✿"), PINK, 1.15f),
    Friend("bunny_white", RectF(370f, 728f, 459f, 875f), listOf("♥", "✿"), PINK, 1.4f),
    Friend("moon", RectF(255f, 80f, 355f, 175f), listOf("✦", "★", "✧"), GOLD, 0.7f, night = true),
    Friend("cloud", RectF(245f, 20f, 420f, 215f), listOf("✦", "☁"), SKY, 0.9f, night = false),
    Friend("house", RectF(285f, 262f, 425f, 368f), listOf("✧", "♥"), GOLD, 1.05f),
)

private class Play(val friend: Friend, var start: Long)

class ToyView(ctx: Context) : FrameLayout(ctx) {
    private var night = false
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

    init {
        setWillNotDraw(false)
        clipChildren = false
        try { pop = sounds.load(ctx.assets.openFd("scene/pop.wav"), 1) } catch (_: Exception) {}
        try { tok = sounds.load(ctx.assets.openFd("scene/tok.wav"), 1) } catch (_: Exception) {}
        refreshScene()
    }

    fun release() { sounds.release() }

    private fun loadPng(path: String): Bitmap? =
        try { context.assets.open(path).use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    private fun load(name: String): Bitmap? =
        try { context.assets.open("scene/$name.webp").use { BitmapFactory.decodeStream(it) } } catch (_: Exception) { null }

    /** 시간에 맞춰 낮/밤 그림 (아침 6시~저녁 6시는 낮) */
    fun refreshScene() {
        val h = Calendar.getInstance().get(Calendar.HOUR_OF_DAY)
        val n = h < 6 || h >= 18
        if (n == night && base != null) return
        night = n
        val k = if (n) "night" else "clear"
        base = load(k)
        smileAll = load("all_$k")
        smileDanu = load("smile_$k")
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
        val done = ArrayList<String>()
        for ((id, p) in plays) {
            val t = (now - p.start).toFloat()
            if (t >= TOTAL) { done.add(id); continue }
            val st = stickers[id]
            if (st != null) drawSticker(c, p.friend, st, t) else drawFriend(c, p.friend, t)
        }
        done.forEach { plays.remove(it) }
        if (plays.isNotEmpty()) postInvalidateOnAnimation()
    }

    /** 스티커: 누르면 그 친구의 웃는 스티커가 그 자리에서 뿅 튀어나와 흔들리다 쏙 들어감 */
    private fun drawSticker(c: Canvas, f: Friend, st: Pair<Bitmap, Bitmap?>, t: Float) {
        val bmp = st.second ?: st.first
        val m = mapRect(f.rect)
        val target = maxOf(m.width(), m.height()) * 1.35f
        val fit = target / maxOf(bmp.width, bmp.height)
        val w = bmp.width * fit; val h = bmp.height * fit
        val cx = m.centerX(); val cy = m.centerY() - h * 0.08f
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
        val f = FRIENDS.firstOrNull { (it.night == null || it.night == night) && grow(it.rect).contains(ix, iy) }
        if (f == null) {
            // 빈 곳: 꽃·반짝이 하나 뿅
            play(tok, 0.5f, 0.9f + Random.nextFloat() * 0.6f)
            burst(x, y, listOf("✿", "❀", "✦", "♥"), SPRING, 3, 10f)
            return
        }
        val p = plays[f.id]
        if (p != null) p.start = SystemClock.uptimeMillis() - FADE_IN.toLong() else plays[f.id] = Play(f, SystemClock.uptimeMillis())
        performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        play(pop, 0.8f, f.pitch)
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
    }
}
