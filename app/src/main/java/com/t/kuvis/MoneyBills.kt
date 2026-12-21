package com.t.kuvis

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 돈 메모의 통장(계좌)과 '꼭 보낼 돈'.
 * - 통장: KB(기본, id "kb") + 카카오뱅크 군디(끝번호 0938, 기본으로 들어 있음) + 직접 등록한 통장
 * - 꼭 보낼 돈: [{id, acct, name, amount, who, start:"yyyy-MM", paidMonths:["yyyy-MM",…]}]
 *   **달마다** 확인(날짜 상관없음). 처음 넣은 달부터 이번 달까지 달마다 보냈는지 보고,
 *   안 보낸 채 달이 넘어가면 그 달도 '안 보냄'으로 계속 남음.
 *   보냈는지: 그 통장에서 같은 금액(+받는 사람 글자) 출금 → 가장 오래된 안 보낸 달부터 채움. 손으로 '보냈어요'도 가능
 */
object MoneyBills {
    private const val PREF = "money_manual"
    private const val CH = "money_bills"
    val ymFmt = SimpleDateFormat("yyyy-MM", Locale.KOREAN)
    private val DEFAULT = JSONObject().put("id", "gundi").put("name", "군디").put("bank", "kakao").put("match", "0938")
    /** 국민은행 두 번째 통장 (T 2026-12-10): 지부, 계좌 끝 438. 원래 통장(끝 217, 체크카드 결제 포함)은 id "kb" 이름 '개인' */
    private val JIBU = JSONObject().put("id", "jibu").put("name", "지부").put("bank", "kb").put("match", "438")

    fun kbName(ctx: Context): String = sp(ctx).getString("kbName", "개인") ?: "개인"

    /** KB 알림 원문에 이 통장 끝자리가 있는지 (예: 751902-**-***438). 금액 속 숫자와 헷갈리지 않게 '*' 바로 뒤 끝자리만 */
    fun kbMatches(raw: String, match: String): Boolean =
        match.split(",").map { it.trim() }.filter { it.length >= 2 }.any { m -> Regex("\\*[-\\s]?" + Regex.escape(m) + "(?!\\d)").containsMatchIn(raw) }

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    /**
     * 잔액이 알림에 안 오는 통장(카카오 군디=캠퍼스)은 기준 잔액에서 이어 계산 (T 2026-12-18).
     * 기준 = (그 시각, 그 시각 거래 뒤 잔액). 기본값: 12/18 13:39 이경민 −84,400 뒤 203,976원 (T 카카오뱅크 화면).
     * 계산한 잔액엔 balCalc=true. 알림에 잔액이 있는 통장은 건드리지 않음.
     */
    fun anchor(ctx: Context, acct: String): Pair<Long, Long>? {
        val v = sp(ctx).getString("anchor_$acct", null) ?: if (acct == "gundi") "1797568756542,203976" else return null
        val p = v.split(","); return try { p[0].toLong() to p[1].toLong() } catch (_: Exception) { null }
    }
    fun setAnchor(ctx: Context, acct: String, time: Long, bal: Long) { sp(ctx).edit().putString("anchor_$acct", "$time,$bal").apply() }

    /**
     * 한 번만: 돈 메모가 캠퍼스 알림을 받기 전(12/1~12/8) 빠진 10건을 직접 추가 내역으로 넣음 (T 2026-12-22 '다 넣고').
     * 시트에 Claude가 먼저 넣은 줄과 같은 id라서 시트에 두 번 들어가지 않음. 카카오뱅크 화면 잔액 흐름 확인됨(12/8 끝 595,376).
     */
    fun seedCampusOnce(ctx: Context) {
        if (sp(ctx).getBoolean("seedCamp1208", false)) return
        val p = ctx.getSharedPreferences("money_manual", Context.MODE_PRIVATE)
        val a = try { org.json.JSONArray(p.getString("list", "[]")) } catch (_: Exception) { org.json.JSONArray() }
        val have = (0 until a.length()).map { a.getJSONObject(it).optString("id") }.toSet()
        val z = java.util.TimeZone.getTimeZone("Asia/Seoul")
        fun t(d: Int, h: Int, m: Int, s: Int = 0) = java.util.Calendar.getInstance(z).apply { set(2026, 11, d, h, m, s); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis
        val rows = listOf(
            arrayOf("camp-20261201-1", t(1, 22, 23), "in", 100000L, "이하경", "송은우 목사님 후원"),
            arrayOf("camp-20261202-2", t(2, 11, 40), "out", 100000L, "이하경", "차량"),
            arrayOf("camp-20261207-3", t(7, 16, 31), "out", 100000L, "빚진자들선교회(D.S.M)", "본부 십일조"),
            arrayOf("camp-20261208-4", t(8, 11, 54), "in", 30000L, "11/12 주정헌금", "주정헌금"),
            arrayOf("camp-20261208-5", t(8, 11, 55), "in", 40000L, "11/21 주정헌금", "주정헌금"),
            arrayOf("camp-20261208-6", t(8, 11, 56), "in", 50000L, "11/21 에켐플러스 기타헌금", "기타헌금"),
            arrayOf("camp-20261208-7", t(8, 11, 56, 30), "in", 57500L, "11/26 주정헌금", "주정헌금"),
            arrayOf("camp-20261208-8", t(8, 11, 57), "in", 45000L, "12/2 주정헌금", "주정헌금"),
            arrayOf("camp-20261208-9", t(8, 11, 57, 20), "in", 70000L, "12/2 십일조", "십일조"),
            arrayOf("camp-20261208-10", t(8, 11, 57, 40), "in", 100000L, "12/2 기타헌금", "기타헌금"))
        for (r in rows) if (r[0] as String !in have) a.put(org.json.JSONObject()
            .put("id", r[0]).put("time", r[1]).put("manual", true).put("bankSeed", true)
            .put("dir", r[2]).put("amount", r[3]).put("place", r[4]).put("memo", r[5])
            .put("raw", "카카오뱅크 캠퍼스통장 (나중에 넣음)").put("acct", "gundi"))
        p.edit().putString("list", a.toString()).apply()
        sp(ctx).edit().putBoolean("seedCamp1208", true).apply()
    }

    fun fillBalance(ctx: Context, acct: String, list: List<org.json.JSONObject>) {
        val (aT, aB) = anchor(ctx, acct) ?: return
        val l = list.filter { it.optString("acct", "kb") == acct && it.has("amount") && (!it.has("balance") || it.optBoolean("balCalc")) }
            .sortedBy { it.optLong("time") }
        if (l.isEmpty()) return
        fun signed(e: org.json.JSONObject) = if (e.optString("dir") == "in") e.optLong("amount") else -e.optLong("amount")
        val before = l.filter { it.optLong("time") <= aT }; val after = l.filter { it.optLong("time") > aT }
        var b = aB
        for (e in before.reversed()) { e.put("balance", b); e.put("balCalc", true); b -= signed(e) }
        b = aB
        for (e in after) { b += signed(e); e.put("balance", b); e.put("balCalc", true) }
    }

    private fun arr(ctx: Context, key: String): MutableList<JSONObject> {
        val a = try { JSONArray(sp(ctx).getString(key, "[]")) } catch (_: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }
    private fun put(ctx: Context, key: String, l: List<JSONObject>) {
        val a = JSONArray(); l.forEach { a.put(it) }
        sp(ctx).edit().putString(key, a.toString()).apply()
    }

    // ------------------------------------------------------------- 통장
    /** 등록한 통장 (KB는 빼고). 처음엔 군디(0938)가 기본으로 들어 있음 */
    fun accounts(ctx: Context): MutableList<JSONObject> {
        if (!sp(ctx).contains("accounts")) { put(ctx, "accounts", listOf(JSONObject(DEFAULT.toString()))) }
        // 지부 통장은 한 번만 넣어 둠 (T가 지우면 다시 안 넣음)
        if (!sp(ctx).getBoolean("jibuAdded", false)) {
            val l = arr(ctx, "accounts")
            if (l.none { it.optString("id") == "jibu" }) { l.add(JSONObject(JIBU.toString())); put(ctx, "accounts", l) }
            sp(ctx).edit().putBoolean("jibuAdded", true).apply()
        }
        return arr(ctx, "accounts")
    }
    fun saveAccounts(ctx: Context, l: List<JSONObject>) {
        put(ctx, "accounts", l)
        val a = JSONArray(); l.filter { NotifyHelper.version(ctx) >= 5 || it.optString("bank", "kakao") == "kakao" }.forEach { a.put(it) }
        NotifyHelper.moneyAccounts(ctx, a.toString())   // 도우미가 카카오뱅크 알림을 고를 때 씀
    }

    // ------------------------------------------------------------- 꼭 보낼 돈
    fun bills(ctx: Context): MutableList<JSONObject> = arr(ctx, "bills")
    fun saveBills(ctx: Context, l: List<JSONObject>) = put(ctx, "bills", l)

    enum class State { PAID, NOW, LATE }
    class Status(val state: State, val unpaid: List<String>, val label: String)

    private fun monthStart(ym: String): Long = Calendar.getInstance().apply {
        time = ymFmt.parse(ym) ?: Date(); set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    /** 처음 넣은 달부터 이번 달까지 */
    private fun months(b: JSONObject): List<String> {
        val now = ymFmt.format(Date())
        val start = b.optString("start").ifBlank { now }
        val out = ArrayList<String>()
        val c = Calendar.getInstance().apply { timeInMillis = monthStart(start) }
        while (ymFmt.format(c.time) <= now && out.size < 60) { out.add(ymFmt.format(c.time)); c.add(Calendar.MONTH, 1) }
        return out
    }

    fun paidMonths(b: JSONObject): MutableSet<String> {
        val a = b.optJSONArray("paidMonths") ?: JSONArray()
        return (0 until a.length()).map { a.getString(it) }.toMutableSet()
    }

    /** 안 보낸 달 목록 (오래된 순) */
    fun unpaid(b: JSONObject, items: List<JSONObject>): List<String> {
        val ms = months(b)
        val paid = paidMonths(b)
        val todo = ms.filter { it !in paid }.toMutableList()
        if (todo.isEmpty()) return todo
        val who = b.optString("who").replace(" ", "")
        val pays = items.filter { e ->
            e.optString("acct", "kb") == b.optString("acct") && e.optString("dir") != "in" &&
                e.optLong("time") >= monthStart(ms.first()) && e.optLong("amount") == b.optLong("amount") &&
                (who.isEmpty() || (e.optString("place") + e.optString("raw") + e.optString("memo")).replace(" ", "").contains(who))
        }.sortedBy { it.optLong("time") }
        // 보낸 돈 하나가 그 달 이전의 가장 오래된 안 보낸 달을 채움 (늦게 몰아 보내도 맞춰짐)
        for (p in pays) {
            val pm = ymFmt.format(Date(p.optLong("time")))
            val i = todo.indexOfFirst { it <= pm }
            if (i >= 0) todo.removeAt(i)
            if (todo.isEmpty()) break
        }
        return todo
    }

    fun monthLabel(ym: String) = ym.substring(5).trimStart('0') + "월"

    fun status(b: JSONObject, items: List<JSONObject>): Status {
        val now = ymFmt.format(Date())
        val u = unpaid(b, items)
        return when {
            u.isEmpty() -> Status(State.PAID, u, "이번 달 보냄 ✓")
            u.size == 1 && u[0] == now -> Status(State.NOW, u, "이번 달 아직")
            else -> Status(State.LATE, u, u.joinToString("·") { monthLabel(it) } + " 안 보냄")
        }
    }

    // ------------------------------------------------------------- 알림
    // 지난달부터 안 보낸 게 있으면 매일 한 번 / 이번 달 것만 남았으면 25일부터 매일 한 번
    fun remind(ctx: Context) {
        val bills = bills(ctx)
        if (bills.isEmpty()) return
        val today = SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN).format(Date())
        if (sp(ctx).getString("billsRemindDay", "") == today) return
        Thread {
            try {
                val items: List<JSONObject> = if (NotifyHelper.version(ctx) >= 4) {
                    val a = JSONArray(NotifyHelper.moneyList(ctx)); List(a.length()) { a.getJSONObject(it) }
                } else emptyList()
                val all = items + arr(ctx, "list")
                val names = HashMap<String, String>().apply { put("kb", kbName(ctx)); accounts(ctx).forEach { put(it.optString("id"), it.optString("name")) } }
                val late25 = Calendar.getInstance().get(Calendar.DAY_OF_MONTH) >= 25
                val due = bills.map { it to status(it, all) }
                    .filter { it.second.state == State.LATE || (it.second.state == State.NOW && late25) }
                if (due.isNotEmpty()) notify(ctx, due.map { (b, s) -> "[${names[b.optString("acct")] ?: ""}] ${b.optString("name")} ${String.format("%,d", b.optLong("amount"))}원 · ${s.label}" },
                    due.any { it.second.state == State.LATE })
                sp(ctx).edit().putString("billsRemindDay", today).apply()
            } catch (_: Exception) {}
        }.start()
    }

    private fun notify(ctx: Context, lines: List<String>, late: Boolean) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26)
            nm.createNotificationChannel(NotificationChannel(CH, "꼭 보낼 돈", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(ctx, 0, Intent(ctx, MoneyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val b = if (Build.VERSION.SDK_INT >= 26) android.app.Notification.Builder(ctx, CH)
                else @Suppress("DEPRECATION") android.app.Notification.Builder(ctx)
        val n = b.setSmallIcon(android.R.drawable.stat_sys_warning)
            .setContentTitle(if (late) "지난달 꼭 보낼 돈을 안 보냈어요" else "이번 달 꼭 보낼 돈이 남았어요")
            .setContentText(lines.first())
            .setStyle(android.app.Notification.BigTextStyle().bigText(lines.joinToString("\n")))
            .setColor(0xFFEF4444.toInt())
            .setContentIntent(pi).setAutoCancel(true).build()
        try { nm.notify(7801, n) } catch (_: SecurityException) {}
    }
}
