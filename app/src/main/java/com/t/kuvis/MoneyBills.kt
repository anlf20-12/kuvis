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
 * - 통장: KB(기본, id "kb") + 직접 등록한 통장(예: 카카오뱅크 군디). 쿠비스 안에 저장하고 도우미에도 알려 줌
 * - 꼭 보낼 돈: 통장마다 [{id, acct, name, amount, who, day, paid:"yyyy-MM"}]
 *   이번 달에 그 통장에서 같은 금액(+받는 사람 글자)이 나가면 자동으로 보냄 ✓, 날짜 지나면 빨강 + 알림
 */
object MoneyBills {
    private const val PREF = "money_manual"
    private const val CH = "money_bills"
    val ymFmt = SimpleDateFormat("yyyy-MM", Locale.KOREAN)

    private fun sp(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    private fun arr(ctx: Context, key: String): MutableList<JSONObject> {
        val a = try { JSONArray(sp(ctx).getString(key, "[]")) } catch (_: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }
    private fun put(ctx: Context, key: String, l: List<JSONObject>) {
        val a = JSONArray(); l.forEach { a.put(it) }
        sp(ctx).edit().putString(key, a.toString()).apply()
    }

    // ------------------------------------------------------------- 통장
    /** 등록한 통장 (KB는 빼고) */
    fun accounts(ctx: Context): MutableList<JSONObject> = arr(ctx, "accounts")
    fun saveAccounts(ctx: Context, l: List<JSONObject>) {
        put(ctx, "accounts", l)
        val a = JSONArray(); l.forEach { a.put(it) }
        NotifyHelper.moneyAccounts(ctx, a.toString())   // 도우미가 카카오뱅크 알림을 고를 때 씀
    }

    // ------------------------------------------------------------- 꼭 보낼 돈
    fun bills(ctx: Context): MutableList<JSONObject> = arr(ctx, "bills")
    fun saveBills(ctx: Context, l: List<JSONObject>) = put(ctx, "bills", l)

    enum class State { PAID, LATER, SOON, LATE }
    class Status(val state: State, val days: Int, val label: String)

    /** 이번 달 마감일 (31일로 정했는데 30일까지인 달이면 30일) */
    private fun dueOf(day: Int): Calendar = Calendar.getInstance().apply {
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.DAY_OF_MONTH, day.coerceIn(1, getActualMaximum(Calendar.DAY_OF_MONTH)))
        set(Calendar.HOUR_OF_DAY, 23); set(Calendar.MINUTE, 59); set(Calendar.SECOND, 59)
    }

    /** 이번 달에 이 비용이 나갔는지: 손으로 '보냈어요' 했거나, 그 통장에서 같은 금액(+받는 사람 글자)이 나감 */
    fun paidBy(b: JSONObject, items: List<JSONObject>): JSONObject? {
        val start = Calendar.getInstance().apply {
            set(Calendar.DAY_OF_MONTH, 1); set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0)
        }.timeInMillis
        val who = b.optString("who").replace(" ", "")
        return items.firstOrNull { e ->
            e.optString("acct", "kb") == b.optString("acct") && e.optString("dir") != "in" &&
                e.optLong("time") >= start && e.optLong("amount") == b.optLong("amount") &&
                (who.isEmpty() || (e.optString("place") + e.optString("raw") + e.optString("memo")).replace(" ", "").contains(who))
        }
    }

    fun status(b: JSONObject, items: List<JSONObject>): Status {
        val ym = ymFmt.format(Date())
        if (b.optString("paid") == ym || paidBy(b, items) != null) return Status(State.PAID, 0, "보냄 ✓")
        val now = Calendar.getInstance()
        val due = dueOf(b.optInt("day", 1))
        val days = ((due.timeInMillis - now.timeInMillis) / 86_400_000L).toInt()
        return when {
            now.after(due) -> {
                val late = ((now.timeInMillis - due.timeInMillis) / 86_400_000L).toInt() + 1
                Status(State.LATE, late, "안 보냄 · ${late}일 지남")
            }
            days <= 3 -> Status(State.SOON, days, if (days == 0) "오늘까지" else "${days}일 남음")
            else -> Status(State.LATER, days, "${due.get(Calendar.DAY_OF_MONTH)}일까지")
        }
    }

    // ------------------------------------------------------------- 알림 (홈 화면이 켜질 때 하루 한 번 확인)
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
                val names = HashMap<String, String>().apply { put("kb", "KB"); accounts(ctx).forEach { put(it.optString("id"), it.optString("name")) } }
                val due = bills.map { it to status(it, all) }.filter { it.second.state == State.LATE || it.second.state == State.SOON }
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
            .setContentTitle(if (late) "꼭 보낼 돈을 아직 안 보냈어요" else "곧 보내야 할 돈이 있어요")
            .setContentText(lines.first())
            .setStyle(android.app.Notification.BigTextStyle().bigText(lines.joinToString("\n")))
            .setColor(if (late) 0xFFEF4444.toInt() else 0xFFFBBF24.toInt())
            .setContentIntent(pi).setAutoCancel(true).build()
        try { nm.notify(7801, n) } catch (_: SecurityException) {}
    }
}
