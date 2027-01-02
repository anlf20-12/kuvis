package com.t.kuvis

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 쿠비스 자동 백업 (T 2027-01-02, 옛 폰 화면 고장으로 자료를 잃은 뒤)
 * 쿠비스 설정 파일 전부(메모·할 일·폴더·홈 배치·가계부 직접 추가 내역·맡은 돈 묶음·설명 등)를
 * 가계부 시트 연결(Apps Script) 주소로 보내 개인 '가계부' 시트의 '쿠비스백업' 탭에 저장.
 * 비밀번호·API 키 같은 건 빼고 보냄. 6시간에 한 번 + 가계부 ⚙의 '지금 백업'.
 * 되살리기는 같은 주소에서 받아 와 설정 파일에 다시 씀 → 쿠비스 다시 켜기.
 */
object CloudBackup {
    private const val PREF = "backup_state"
    private val SKIP_FILES = setOf("sheet_sync", PREF)
    private val SECRET = Regex("api|key|token|secret|password|passwd|pin", RegexOption.IGNORE_CASE)

    fun last(ctx: Context): String = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).getString("last", "") ?: ""

    private fun prefNames(ctx: Context): List<String> =
        File(ctx.applicationInfo.dataDir, "shared_prefs").listFiles()?.filter { it.name.endsWith(".xml") }
            ?.map { it.name.removeSuffix(".xml") }?.filter { it !in SKIP_FILES } ?: emptyList()

    fun dump(ctx: Context): JSONObject {
        val out = JSONObject()
        for (n in prefNames(ctx)) {
            val o = JSONObject()
            for ((k, v) in ctx.getSharedPreferences(n, Context.MODE_PRIVATE).all) {
                if (SECRET.containsMatchIn(k)) continue
                val e = when (v) {
                    is String -> JSONArray().put("s").put(v)
                    is Int -> JSONArray().put("i").put(v)
                    is Long -> JSONArray().put("l").put(v)
                    is Float -> JSONArray().put("f").put(v.toDouble())
                    is Boolean -> JSONArray().put("b").put(v)
                    is Set<*> -> JSONArray().put("set").put(JSONArray(v.map { it.toString() }))
                    else -> null
                } ?: continue
                o.put(k, e)
            }
            out.put(n, o)
        }
        return out
    }

    private fun apply(ctx: Context, data: JSONObject): Int {
        var n = 0
        for (file in data.keys()) {
            if (file in SKIP_FILES) continue
            val o = data.getJSONObject(file)
            val ed = ctx.getSharedPreferences(file, Context.MODE_PRIVATE).edit()
            for (k in o.keys()) {
                val e = o.getJSONArray(k)
                when (e.getString(0)) {
                    "s" -> ed.putString(k, e.getString(1))
                    "i" -> ed.putInt(k, e.getInt(1))
                    "l" -> ed.putLong(k, e.getLong(1))
                    "f" -> ed.putFloat(k, e.getDouble(1).toFloat())
                    "b" -> ed.putBoolean(k, e.getBoolean(1))
                    "set" -> { val a = e.getJSONArray(1); ed.putStringSet(k, (0 until a.length()).map { a.getString(it) }.toSet()) }
                }
                n++
            }
            ed.commit()
        }
        return n
    }

    /** 시트 주소로 보내고 JSON 답 받기 (Apps Script는 302로 넘겨줌) */
    fun call(ctx: Context, body: JSONObject): JSONObject {
        val url = SheetSync.url(ctx)
        if (url.isBlank()) throw IllegalStateException("가계부 ⚙ '구글 시트 연결'에 주소를 먼저 넣어 주세요")
        var c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.instanceFollowRedirects = false
        c.connectTimeout = 15000; c.readTimeout = 60000
        c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        var code = c.responseCode; var hops = 0
        while (code in 300..399 && hops < 4) {
            c = URL(c.getHeaderField("Location")).openConnection() as HttpURLConnection
            c.connectTimeout = 15000; c.readTimeout = 60000
            code = c.responseCode; hops++
        }
        val txt = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
        val o = try { JSONObject(txt) } catch (_: Exception) { throw IllegalStateException("시트 답이 이상해요 ($code)") }
        if (!o.optBoolean("ok")) throw IllegalStateException("시트가 거절했어요: " + o.optString("err", code.toString()))
        return o
    }

    fun backupNow(ctx: Context): String {
        val data = dump(ctx).toString()
        call(ctx, JSONObject().put("action", "backup").put("data", data))
        val msg = SimpleDateFormat("M/d HH:mm", Locale.KOREAN).format(Date()) + " 백업함 (" + (data.length / 1024) + "KB)"
        ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putString("last", msg).putLong("at", System.currentTimeMillis()).apply()
        return msg
    }

    /** 홈에 돌아올 때: 6시간 넘었으면 조용히 백업 */
    fun maybe(ctx: Context) {
        val app = ctx.applicationContext
        if (SheetSync.url(app).isBlank()) return
        val at = app.getSharedPreferences(PREF, Context.MODE_PRIVATE).getLong("at", 0)
        if (System.currentTimeMillis() - at < 6 * 3600_000L) return
        app.getSharedPreferences(PREF, Context.MODE_PRIVATE).edit().putLong("at", System.currentTimeMillis()).apply()
        Thread { try { backupNow(app) } catch (_: Exception) {} }.start()
    }

    /** 백업에서 되살리기 — 반환: (몇 개, 언제 백업) */
    fun restore(ctx: Context): Pair<Int, String> {
        val o = call(ctx, JSONObject().put("action", "restore"))
        val data = o.optString("data")
        if (data.isBlank()) throw IllegalStateException("시트에 백업이 아직 없어요")
        return apply(ctx, JSONObject(data)) to o.optString("at")
    }

    /**
     * 구글 시트('돈메모' 탭 = 지부·캠퍼스, '가계부' 시트 = 개인)에 있는 내역을 가계부로 되살리기.
     * 이미 있는 id(도우미가 받은 것·직접 추가한 것)는 건너뜀. 직접 추가 내역으로 들어가지만 '현금' 표시는 안 붙음.
     */
    fun importFromSheet(ctx: Context, have: Set<String>): Int {
        val o = call(ctx, JSONObject().put("action", "rows"))
        val acct = mapOf("지부" to "jibu", "캠퍼스" to "gundi", "개인" to "kb")
        val p = ctx.getSharedPreferences("money_manual", Context.MODE_PRIVATE)
        val list = try { JSONArray(p.getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        val seen = HashSet(have)
        for (i in 0 until list.length()) seen.add(list.getJSONObject(i).optString("id"))
        val f = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.KOREAN)
        var n = 0
        for (key in listOf("dsm", "personal")) {
            val rows = o.optJSONArray(key) ?: continue
            for (i in 0 until rows.length()) {
                val r = rows.getJSONObject(i)
                val id = r.optString("id"); if (id.isBlank() || id in seen) continue
                val a = acct[r.optString("acct")] ?: continue
                val tm = r.optString("time").let { if (it.length == 5) "$it:00" else it.ifBlank { "00:00:00" } }
                val t = try { f.parse(r.optString("date") + " " + tm)?.time } catch (_: Exception) { null } ?: continue
                val e = JSONObject().put("id", id).put("time", t).put("manual", true).put("bankSeed", true)
                    .put("acct", a).put("dir", if (r.optString("dir") == "입금") "in" else "out")
                    .put("amount", r.optLong("amount")).put("place", r.optString("place")).put("raw", "구글 시트에서 되살림")
                r.optString("memo").takeIf { it.isNotBlank() }?.let { e.put("memo", it) }
                r.optString("sub").takeIf { it.isNotBlank() }?.let { e.put("sub", it) }
                if (r.has("balance") && r.optString("balance").isNotBlank()) e.put("balance", r.optLong("balance"))
                list.put(e); seen.add(id); n++
            }
        }
        p.edit().putString("list", list.toString()).apply()
        return n
    }
}
