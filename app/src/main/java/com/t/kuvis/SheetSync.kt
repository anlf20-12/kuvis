package com.t.kuvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 돈 메모 → 구글 시트 'DSM 통장장부'의 '돈메모' 탭 (T 2026-12-18)
 * 지부(국민 438)·캠퍼스(군디, 카카오 0938)는 'DSM 통장장부'의 '돈메모' 탭, 개인 통장은 따로 '가계부' 시트로.
 * 시트에 붙은 Apps Script 웹앱 주소(비밀 열쇠 포함)는 휴대폰에만 저장 — 코드·저장소에는 절대 안 적음.
 * 바뀐 줄만 보냄(내용 지문 비교). 메모를 나중에 쓰거나 고치면 같은 id 줄이 고쳐짐.
 */
object SheetSync {
    private const val PREF = "sheet_sync"
    /** 쿠비스 통장 id → 시트에 적을 이름 */
    private val SEND = mapOf("jibu" to "지부", "gundi" to "캠퍼스", "kb" to "개인")
    /** 개인 통장은 DSM 장부와 완전히 따로, 새 구글 시트 '가계부'로 (T 2026-12-21) */
    private fun book(acct: String) = if (acct == "kb") "personal" else "dsm"

    fun url(ctx: Context): String = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("url", "") ?: ""
    fun setUrl(ctx: Context, u: String) {
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("url", u.trim()).putString("sent", "{}").apply()
    }
    fun lastResult(ctx: Context): String = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", "") ?: ""

    @Volatile private var running = false
    private var lastRun = 0L

    /** 조용히 보내기 (홈 화면 돌아올 때·돈 메모 열 때·메모 고칠 때). 30초에 한 번까지, force면 바로 */
    fun pushQuietly(ctx: Context, force: Boolean = false, done: ((String) -> Unit)? = null) {
        val app = ctx.applicationContext
        if (url(app).isBlank()) return
        val now = System.currentTimeMillis()
        if (running || (!force && now - lastRun < 30_000)) return
        running = true; lastRun = now
        Thread {
            val r = try { push(app) } catch (e: Exception) { "실패: ${e.message ?: e}" }
            app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit()
                .putString("last", SimpleDateFormat("M/d HH:mm", Locale.KOREAN).format(Date()) + " · " + r).apply()
            running = false
            done?.let { cb -> android.os.Handler(android.os.Looper.getMainLooper()).post { cb(r) } }
        }.start()
    }

    private fun items(ctx: Context): List<JSONObject> {
        MoneyBills.seedCampusOnce(ctx)
        val out = mutableListOf<JSONObject>()
        if (NotifyHelper.version(ctx) >= 1) try {
            val a = JSONArray(NotifyHelper.moneyList(ctx)); for (i in 0 until a.length()) out.add(a.getJSONObject(i))
        } catch (_: Exception) {}
        try {
            val a = JSONArray(ctx.getSharedPreferences("money_manual", Context.MODE_PRIVATE).getString("list", "[]"))
            for (i in 0 until a.length()) out.add(a.getJSONObject(i))
        } catch (_: Exception) {}
        MoneyBills.fillBalance(ctx, "gundi", out)
        return out.filter { it.optString("acct", "kb") in SEND && it.has("amount") && it.optString("id").isNotBlank() }
    }

    private fun push(ctx: Context): String {
        val sp = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)
        val sent = try { JSONObject(sp.getString("sent", "{}")) } catch (_: Exception) { JSONObject() }
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN); val tf = SimpleDateFormat("HH:mm", Locale.KOREAN)
        val rows = JSONArray(); val marks = mutableMapOf<String, String>()
        for (e in items(ctx)) {
            val t = Date(e.optLong("time"))
            val row = JSONObject()
                .put("id", e.optString("id"))
                .put("date", df.format(t)).put("time", tf.format(t))
                .put("acct", SEND[e.optString("acct", "kb")])
                .put("book", book(e.optString("acct", "kb")))
                .put("dir", if (e.optString("dir") == "in") "입금" else "출금")
                .put("amount", e.optLong("amount"))
                .put("place", e.optString("place"))
                .put("memo", e.optString("memo"))
                .put("sub", e.optString("sub"))
                .put("balance", if (e.has("balance")) e.optLong("balance").toString() else "")
            val mark = row.toString().hashCode().toString()
            if (sent.optString(row.getString("id")) == mark) continue
            rows.put(row); marks[row.getString("id")] = mark
            if (rows.length() >= 200) break
        }
        if (rows.length() == 0) return "보낼 것 없음"
        val c = URL(url(ctx)).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.instanceFollowRedirects = true
        c.connectTimeout = 15000; c.readTimeout = 30000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { it.write(JSONObject().put("items", rows).toString().toByteArray()) }
        var code = c.responseCode
        var conn = c
        // Apps Script는 응답을 다른 주소로 넘겨줌(302) — POST 뒤라 GET으로 따라감
        var hops = 0
        while (code in 300..399 && hops < 3) {
            val loc = conn.getHeaderField("Location") ?: break
            conn = URL(loc).openConnection() as HttpURLConnection
            conn.connectTimeout = 15000; conn.readTimeout = 30000
            code = conn.responseCode; hops++
        }
        val body = try { conn.inputStream.bufferedReader().readText() } catch (_: Exception) { "" }
        val ok = code == 200 && try { JSONObject(body).optBoolean("ok") } catch (_: Exception) { false }
        if (!ok) return "실패(${code})"
        for ((k, v) in marks) sent.put(k, v)
        sp.edit().putString("sent", sent.toString()).apply()
        return "${rows.length()}줄 보냄"
    }
}
