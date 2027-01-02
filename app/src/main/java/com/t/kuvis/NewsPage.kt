package com.t.kuvis

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale

/**
 * 홈 맨 왼쪽 장: 오늘의 이슈 뉴스 10개 (T 2026-12-31)
 * 구글 뉴스 한국 주요 뉴스(RSS) → 기사마다 대표 사진(og:image) + 제목·언론사·몇 시간 전.
 * 배치: 맨 위 큰 사진 1개 → 반반 2개 → 나머지는 작은 사진 줄. 사진을 못 가져오면 회색 칸에 언론사 이름.
 * 누르면 쿠비스 안의 작은 브라우저 창(NewsWebActivity) — 뒤로가기면 그 창만 닫힘.
 */
class NewsPage(home: HomeActivity) : Page(home) {
    class News(val title: String, val source: String, var link: String, val time: Long, var image: String = "")

    private val ui = Handler(Looper.getMainLooper())
    private var news: List<News> = emptyList()
    private var fetchedAt = 0L
    private var loading = false
    private val cacheFile = File(home.cacheDir, "news.json")
    private val imgDir = File(home.cacheDir, "news_img").apply { mkdirs() }

    init {
        loadCache()
        refresh()
    }

    /** 장이 보일 때 부름: 1시간 넘었으면 새로 받음 */
    fun onShown() { if (System.currentTimeMillis() - fetchedAt > 60 * 60_000L) fetch() }

    override fun refresh() {
        body.removeAllViews()
        val head = LinearLayout(home).apply { gravity = Gravity.BOTTOM; setPadding(home.dp(10), home.dp(8), home.dp(10), home.dp(10)) }
        head.addView(home.txt("오늘의 이슈", 21f, Color.WHITE, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(home.txt(when {
            loading -> "받는 중…"
            fetchedAt > 0 -> "⟳ " + SimpleDateFormat("H:mm", Locale.KOREAN).format(fetchedAt) + " 새로 받음"
            else -> "⟳ 받기"
        }, 12f, C.dim).apply { setOnClickListener { fetch() }; setPadding(home.dp(8), home.dp(4), 0, home.dp(4)) })
        body.addView(head)
        if (news.isEmpty()) {
            body.addView(home.txt(if (loading) "뉴스를 받고 있어요…" else "뉴스를 못 받았어요. 인터넷을 확인하고 ⟳를 눌러 주세요.", 14f, C.dim).apply { setPadding(home.dp(12), home.dp(20), home.dp(12), 0) })
            return
        }
        val w = home.resources.displayMetrics.widthPixels
        news.getOrNull(0)?.let { body.addView(big(it, (w * 0.5f).toInt()), lp(0)) }
        if (news.size > 1) {
            val row = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
            for ((i, n) in news.drop(1).take(2).withIndex())
                row.addView(half(n, (w * 0.24f).toInt()), LinearLayout.LayoutParams(0, -2, 1f).apply { if (i == 0) rightMargin = home.dp(5) else leftMargin = home.dp(5) })
            body.addView(row, lp(10))
        }
        for (n in news.drop(3)) body.addView(line(n), lp(10))
        body.addView(View(home), LinearLayout.LayoutParams(-1, home.dp(24)))
    }

    private fun cardBox() = LinearLayout(home).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(Color.argb(225, 29, 32, 41), home.dpf(16f))
        clipToOutline = true
    }

    private fun meta(n: News) = n.source + " · " + ago(n.time)
    private fun ago(t: Long): String {
        if (t <= 0) return ""
        val m = (System.currentTimeMillis() - t) / 60_000
        return when { m < 60 -> "${maxOf(m, 1)}분 전"; m < 24 * 60 -> "${m / 60}시간 전"; m < 48 * 60 -> "어제"; else -> "${m / 1440}일 전" }
    }

    private fun photo(n: News, h: Int, radiusTopOnly: Boolean = true): View {
        val f = FrameLayout(home).apply { setBackgroundColor(Color.rgb(52, 58, 72)) }
        f.addView(home.txt(n.source, 12f, C.dim, gravity = Gravity.CENTER), FrameLayout.LayoutParams(-1, -1))
        val iv = ImageView(home).apply { scaleType = ImageView.ScaleType.CENTER_CROP }
        f.addView(iv, FrameLayout.LayoutParams(-1, -1))
        imageFile(n)?.takeIf { it.exists() }?.let { file -> BitmapFactory.decodeFile(file.path)?.let { iv.setImageBitmap(it) } }
        f.layoutParams = LinearLayout.LayoutParams(-1, h)
        return f
    }

    private fun big(n: News, h: Int) = cardBox().apply {
        addView(photo(n, h))
        addView(LinearLayout(home).apply {
            orientation = LinearLayout.VERTICAL; setPadding(home.dp(12), home.dp(10), home.dp(12), home.dp(12))
            addView(home.txt(n.title, 16f, Color.WHITE, bold = true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END; setLineSpacing(0f, 1.15f) })
            addView(home.txt(meta(n), 11.5f, C.dim).apply { setPadding(0, home.dp(5), 0, 0) })
        })
        setOnClickListener { open(n) }
    }

    private fun half(n: News, h: Int) = cardBox().apply {
        addView(photo(n, h))
        addView(LinearLayout(home).apply {
            orientation = LinearLayout.VERTICAL; setPadding(home.dp(9), home.dp(7), home.dp(9), home.dp(9))
            addView(home.txt(n.title, 13f, Color.WHITE, bold = true).apply { maxLines = 3; ellipsize = TextUtils.TruncateAt.END })
            addView(home.txt(meta(n), 11f, C.dim).apply { setPadding(0, home.dp(3), 0, 0) })
        })
        setOnClickListener { open(n) }
    }

    private fun line(n: News) = LinearLayout(home).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        background = rounded(Color.argb(225, 29, 32, 41), home.dpf(14f))
        setPadding(home.dp(8), home.dp(8), home.dp(10), home.dp(8))
        val ph = photo(n, home.dp(60)).apply { clipToOutline = true; background = rounded(Color.rgb(52, 58, 72), home.dpf(10f)) }
        addView(ph, LinearLayout.LayoutParams(home.dp(80), home.dp(60)))
        addView(LinearLayout(home).apply {
            orientation = LinearLayout.VERTICAL; setPadding(home.dp(10), 0, 0, 0)
            addView(home.txt(n.title, 13.5f, Color.WHITE, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END })
            addView(home.txt(meta(n), 11f, C.dim).apply { setPadding(0, home.dp(3), 0, 0) })
        }, LinearLayout.LayoutParams(0, -2, 1f))
        setOnClickListener { open(n) }
    }

    private fun open(n: News) {
        home.startActivity(Intent(home, NewsWebActivity::class.java).putExtra("url", n.link).putExtra("title", n.source))
    }

    // ------------------------------------------------------------ 받기
    private fun imageFile(n: News): File? = if (n.image.isBlank()) null else File(imgDir, n.image.hashCode().toString() + ".jpg")

    private fun loadCache() {
        try {
            val o = JSONObject(cacheFile.readText())
            fetchedAt = o.optLong("at")
            val a = o.getJSONArray("news")
            news = (0 until a.length()).map { val j = a.getJSONObject(it); News(j.getString("t"), j.optString("s"), j.getString("l"), j.optLong("time"), j.optString("img")) }
        } catch (_: Exception) {}
    }

    private fun saveCache() {
        try {
            val a = JSONArray()
            news.forEach { a.put(JSONObject().put("t", it.title).put("s", it.source).put("l", it.link).put("time", it.time).put("img", it.image)) }
            cacheFile.writeText(JSONObject().put("at", fetchedAt).put("news", a).toString())
        } catch (_: Exception) {}
    }

    fun fetch() {
        if (loading) return
        loading = true; refresh()
        Thread {
            val got = try { rss() } catch (_: Exception) { emptyList() }
            ui.post {
                loading = false
                if (got.isNotEmpty()) { news = got; fetchedAt = System.currentTimeMillis(); saveCache() }
                refresh()
            }
            if (got.isEmpty()) return@Thread
            // 사진: 4개씩 한꺼번에, 한 번 찾은 기사 주소·사진은 저장해 두고 다시 안 찾음 (T 2027-01-02 '더 빠르게')
            val known = loadKnown()
            for (n in got) known.optJSONObject(n.link)?.let { k -> n.image = k.optString("img"); k.optString("real").takeIf { it.isNotBlank() }?.let { n.link = it } }
            ui.post { saveCache(); refresh() }
            val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
            for (n in got) {
                if (n.image.isNotBlank() && imageFile(n)?.exists() == true) continue
                pool.execute {
                    val orig = n.link
                    try {
                        val real = realUrl(n.link)
                        if (real != null) {
                            n.link = real
                            val img = ogImage(real)
                            if (img != null) { n.image = img; download(img, imageFile(n)!!) }
                        }
                        synchronized(known) { known.put(orig, JSONObject().put("real", n.link).put("img", n.image)) }
                    } catch (_: Exception) {}
                    ui.post { saveCache(); refresh() }
                }
            }
            pool.shutdown()
            try { pool.awaitTermination(90, java.util.concurrent.TimeUnit.SECONDS) } catch (_: Exception) {}
            saveKnown(known)
        }.start()
    }

    private val knownFile = File(home.cacheDir, "news_known.json")
    private fun loadKnown(): JSONObject = try { JSONObject(knownFile.readText()) } catch (_: Exception) { JSONObject() }
    private fun saveKnown(o: JSONObject) {
        try {
            // 너무 커지지 않게 최근 60개만
            val keys = o.keys().asSequence().toList()
            if (keys.size > 60) keys.take(keys.size - 60).forEach { o.remove(it) }
            knownFile.writeText(o.toString())
        } catch (_: Exception) {}
    }

    private val UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36"

    private fun get(url: String, post: String? = null, follow: Boolean = true, limit: Int = Int.MAX_VALUE): Pair<String, String> {
        var u = url; var hops = 0
        while (true) {
            val c = URL(u).openConnection() as HttpURLConnection
            c.instanceFollowRedirects = false; c.connectTimeout = 10000; c.readTimeout = 15000
            c.setRequestProperty("User-Agent", UA); c.setRequestProperty("Accept-Language", "ko-KR,ko;q=0.9")
            if (post != null) {
                c.requestMethod = "POST"; c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded;charset=UTF-8")
                c.outputStream.use { it.write(post.toByteArray()) }
            }
            val code = c.responseCode
            if (follow && code in 300..399 && hops < 5) { u = URL(URL(u), c.getHeaderField("Location")).toString(); hops++; continue }
            val body = (if (code < 400) c.inputStream else c.errorStream)?.use { ins ->
                if (limit == Int.MAX_VALUE) ins.readBytes().toString(Charsets.UTF_8) else {
                    val buf = java.io.ByteArrayOutputStream(); val b = ByteArray(8192)
                    while (buf.size() < limit) { val r = ins.read(b); if (r < 0) break; buf.write(b, 0, r) }
                    buf.toByteArray().toString(Charsets.UTF_8)
                }
            } ?: ""
            return u to body
        }
    }

    private fun rss(): List<News> {
        val (_, xml) = get("https://news.google.com/rss?hl=ko&gl=KR&ceid=KR:ko")
        val out = ArrayList<News>()
        val df = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", Locale.ENGLISH)
        for (m in Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL).findAll(xml)) {
            val it = m.groupValues[1]
            fun tag(t: String) = Regex("<$t[^>]*>(.*?)</$t>", RegexOption.DOT_MATCHES_ALL).find(it)?.groupValues?.get(1)?.let { s -> unesc(s.removePrefix("<![CDATA[").removeSuffix("]]>")).trim() } ?: ""
            val src = tag("source")
            var title = tag("title")
            if (src.isNotBlank() && title.endsWith(" - $src")) title = title.removeSuffix(" - $src")
            val time = try { df.parse(tag("pubDate"))?.time ?: 0L } catch (_: Exception) { 0L }
            val link = tag("link")
            if (title.isNotBlank() && link.isNotBlank()) out.add(News(title, src, link, time))
            if (out.size >= 10) break
        }
        return out
    }

    private fun unesc(s: String) = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'")

    /** 구글 뉴스 링크 → 언론사 기사 주소 (구글이 바꿔 놓은 주소를 풀어 줌). 실패하면 null */
    private fun realUrl(link: String): String? {
        if (!link.contains("news.google.com")) return link
        val id = Regex("/articles/([^?/]+)").find(link)?.groupValues?.get(1) ?: return null
        val (_, page) = get("https://news.google.com/rss/articles/$id")
        val sg = Regex("data-n-a-sg=\"([^\"]+)\"").find(page)?.groupValues?.get(1) ?: return null
        val ts = Regex("data-n-a-ts=\"([^\"]+)\"").find(page)?.groupValues?.get(1) ?: return null
        val inner = "[\"garturlreq\",[[\"X\",\"X\",[\"X\",\"X\"],null,null,1,1,\"US:en\",null,1,null,null,null,null,null,0,1],\"X\",\"X\",1,[1,1,1],1,1,null,0,0,null,0],\"$id\",$ts,\"$sg\"]"
        val req = JSONArray().put(JSONArray().put(JSONArray().put("Fbv4je").put(inner).put(JSONObject.NULL).put("generic"))).toString()
        val (_, res) = get("https://news.google.com/_/DotsSplashUi/data/batchexecute", "f.req=" + URLEncoder.encode(req, "UTF-8"))
        val m = Regex("\\\\\"garturlres\\\\\",\\\\\"(.*?)\\\\\"").find(res) ?: return null
        return m.groupValues[1].replace("\\\\u003d", "=").replace("\\\\u0026", "&").replace("\\\\/", "/")
    }

    private fun ogImage(url: String): String? {
        val (finalUrl, html) = get(url, limit = 96 * 1024)   // 사진 주소는 페이지 앞쪽에 있어서 앞부분만
        val m = Regex("<meta[^>]+(?:property|name)=[\"'](?:og:image|twitter:image)[\"'][^>]*content=[\"']([^\"']+)[\"']", RegexOption.IGNORE_CASE).find(html)
            ?: Regex("<meta[^>]+content=[\"']([^\"']+)[\"'][^>]*(?:property|name)=[\"'](?:og:image|twitter:image)[\"']", RegexOption.IGNORE_CASE).find(html)
            ?: return null
        return URL(URL(finalUrl), unesc(m.groupValues[1])).toString()
    }

    private fun download(url: String, to: File) {
        if (to.exists()) return
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10000; c.readTimeout = 15000; c.setRequestProperty("User-Agent", UA)
        val bytes = c.inputStream.use { it.readBytes() }
        // 큰 사진은 줄여 저장
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, o)
        var s = 1; while (o.outWidth / s > 900) s *= 2
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = s }) ?: return
        to.outputStream().use { bmp.compress(Bitmap.CompressFormat.JPEG, 85, it) }
    }
}

/** 기사 보기 창 — 쿠비스 안에서 열리고, 뒤로가기면 이 창만 닫힘 (쓰던 브라우저에 탭이 안 남음) */
class NewsWebActivity : Activity() {
    private lateinit var web: WebView
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = Color.rgb(18, 20, 26)
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(Color.rgb(18, 20, 26)); fitsSystemWindows = true }
        val bar = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL; setPadding(dp(6), dp(4), dp(6), dp(4)) }
        bar.addView(TextView(this).apply {
            text = "✕"; textSize = 20f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            setPadding(dp(14), dp(6), dp(14), dp(6)); setOnClickListener { finish() }
        })
        bar.addView(TextView(this).apply {
            text = intent.getStringExtra("title") ?: "뉴스"; textSize = 15f; setTextColor(Color.WHITE); maxLines = 1
        }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        root.addView(bar, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(48)))
        web = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, req: WebResourceRequest): Boolean {
                    val s = req.url.scheme ?: return false
                    if (s == "http" || s == "https") return false
                    return true   // 앱 열기 주소(intent:// 등)는 무시
                }
            }
        }
        root.addView(web, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        web.loadUrl(intent.getStringExtra("url") ?: "about:blank")
    }

    @Deprecated("Activity 뒤로가기")
    override fun onBackPressed() {
        finish()   // 뒤로가기 = 이 창만 닫기 (T)
    }

    override fun onDestroy() { try { web.destroy() } catch (_: Exception) {}; super.onDestroy() }
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}
