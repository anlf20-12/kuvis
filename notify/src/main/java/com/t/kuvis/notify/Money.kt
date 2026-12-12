package com.t.kuvis.notify

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import kotlin.math.abs

/**
 * 돈 메모: KB 알림(국민은행 입출금·체크카드)을 받아 내역으로 저장하고,
 * 바로 "메모 남길까요?" 알림을 띄운다. 메모는 알림에서 바로 쓰거나 쿠비스 '돈 메모' 화면에서 쓴다.
 * 저장은 이 도우미 앱 안(SharedPreferences, JSON)에 하고, 쿠비스 본체는 HelperProvider로 읽고 쓴다.
 */
object Money {
    private const val PREF = "money"
    private const val KEY_LIST = "list"
    private const val KEY_SEEN = "seen"
    private const val MAX = 3000
    const val CH = "money_memo"
    const val CH_GAP = "money_gap"
    const val ACTION_MEMO = "com.t.kuvis.notify.MONEY_MEMO"
    const val ACTION_LATER = "com.t.kuvis.notify.MONEY_LATER"
    const val INPUT_KEY = "memo"

    /** KB 앱들 (스타뱅킹, 국민카드, KB Pay 등) */
    fun isKb(pkg: String) = pkg.startsWith("com.kbstar") || pkg.startsWith("com.kbcard")
    fun isKakao(pkg: String) = pkg.startsWith("com.kakaobank")

    /** 등록한 통장(카카오뱅크 등): [{id, name, match}] — match는 알림에서 찾을 글자(끝번호·통장 이름), 쉼표로 여러 개 */
    /** 기본 통장: 카카오뱅크 군디(끝번호 0938) — T가 따로 넣지 않아도 되게 */
    const val DEFAULT_ACCOUNTS = "[{\"id\":\"gundi\",\"name\":\"군디\",\"bank\":\"kakao\",\"match\":\"0938\"}]"
    fun accountsJson(ctx: Context): String =
        prefs(ctx).getString("accounts", null)?.takeIf { it != "[]" } ?: DEFAULT_ACCOUNTS
    fun setAccounts(ctx: Context, json: String) { prefs(ctx).edit().putString("accounts", JSONArray(json).toString()).apply() }

    /** 알림 글자에 맞는 통장 (없으면 null = 내 통장이 아님 → 저장 안 함) */
    /** bank: "kakao" 또는 "kb". 국민은행은 계좌 끝자리가 '***438'처럼 * 바로 뒤에 있을 때만 (금액 숫자와 헷갈리지 않게) */
    private fun matchAccount(ctx: Context, raw: String, bank: String = "kakao"): JSONObject? {
        val a = try { JSONArray(accountsJson(ctx)) } catch (_: Exception) { return null }
        val flat = raw.replace(" ", "")
        for (i in 0 until a.length()) {
            val acc = a.getJSONObject(i)
            if (acc.optString("bank", "kakao") != bank) continue
            if (bank == "kb") {
                val hit = acc.optString("match").split(",").map { it.trim() }.filter { it.length >= 2 }
                    .any { m -> Regex("\\*[-\\s]?" + Regex.escape(m) + "(?!\\d)").containsMatchIn(raw) }
                if (hit) return acc else continue
            }
            val keys = acc.optString("match").split(",").map { it.trim().replace(" ", "") }.filter { it.length >= 2 }
            if (keys.any { flat.contains(it) }) return acc
        }
        return null
    }

    private val lock = Any()

    // ---------------------------------------------------------------- 저장
    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREF, Context.MODE_PRIVATE)

    fun all(ctx: Context): MutableList<JSONObject> {
        val s = prefs(ctx).getString(KEY_LIST, "[]") ?: "[]"
        val a = try { JSONArray(s) } catch (_: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    private fun save(ctx: Context, list: List<JSONObject>) {
        val a = JSONArray()
        list.sortedBy { it.optLong("time") }.takeLast(MAX).forEach { a.put(it) }
        prefs(ctx).edit().putString(KEY_LIST, a.toString()).apply()
    }

    /** 쿠비스에 넘길 목록: 최신순, 잔액이 안 맞는 곳은 gap=true */
    fun listJson(ctx: Context): String = synchronized(lock) {
        val list = all(ctx).sortedBy { it.optLong("time") }
        val prevBal = HashMap<String, Long>()   // 통장별 마지막 잔액
        for (e in list) {
            e.remove("gap")
            if (!e.has("amount")) continue
            val acct = e.optString("acct", "kb")
            val bal = if (e.has("balance")) e.getLong("balance") else null
            val signed = e.getLong("amount") * (if (e.optString("dir") == "in") 1 else -1)
            val prev = prevBal[acct]
            if (bal != null && prev != null && prev + signed != bal) e.put("gap", true)
            if (bal != null) prevBal[acct] = bal
        }
        JSONArray().apply { list.reversed().forEach { put(it) } }.toString()
    }

    fun setMemo(ctx: Context, id: String, memo: String): Boolean = synchronized(lock) {
        val list = all(ctx)
        val e = list.firstOrNull { it.optString("id") == id } ?: return false
        e.put("memo", memo.trim()); e.remove("auto")
        save(ctx, list)
        true
    }

    /** 내역 일부 고치기 (먼저 쓴 돈·돌려받음 표시 등). 값이 null이면 그 칸을 지움 */
    fun patch(ctx: Context, id: String, json: String): Boolean = synchronized(lock) {
        val list = all(ctx)
        val e = list.firstOrNull { it.optString("id") == id } ?: return false
        val p = try { JSONObject(json) } catch (_: Exception) { return false }
        for (k in p.keys()) { if (p.isNull(k)) e.remove(k) else e.put(k, p.get(k)) }
        save(ctx, list)
        true
    }

    // ---------------------------------------------------------------- 빠른 메모 · 고정 메모
    fun quickJson(ctx: Context): String = prefs(ctx).getString("quick", "[]") ?: "[]"
    fun setQuick(ctx: Context, json: String) { prefs(ctx).edit().putString("quick", JSONArray(json).toString()).apply() }
    /** 빠른 메모 — 수입용 (지출용은 "quick") */
    fun quickInJson(ctx: Context): String = prefs(ctx).getString("quick_in", "[]") ?: "[]"
    fun setQuickIn(ctx: Context, json: String) { prefs(ctx).edit().putString("quick_in", JSONArray(json).toString()).apply() }
    private fun quickIn(ctx: Context): List<String> = try {
        val a = JSONArray(quickInJson(ctx)); List(a.length()) { a.getString(it) }.filter { it.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    /** 고정 메모: "사용처|in" 또는 "사용처|out" → 메모 */
    fun rulesJson(ctx: Context): String = prefs(ctx).getString("rules", "{}") ?: "{}"
    fun setRules(ctx: Context, json: String) { prefs(ctx).edit().putString("rules", JSONObject(json).toString()).apply() }

    private fun quick(ctx: Context): List<String> = try {
        val a = JSONArray(quickJson(ctx)); List(a.length()) { a.getString(it) }.filter { it.isNotBlank() }
    } catch (_: Exception) { emptyList() }

    /** 자동 메모: ① 고정 메모로 정해 둔 것 ② 같은 사용처·방향에 같은 메모가 최근 3번 이어진 것 */
    private fun autoMemo(ctx: Context, list: List<JSONObject>, place: String, dir: String): String? {
        if (place.isBlank()) return null
        try { JSONObject(rulesJson(ctx)).optString("$place|$dir").takeIf { it.isNotBlank() }?.let { return it } } catch (_: Exception) {}
        val last = list.filter { it.optString("place") == place && it.optString("dir") == dir && it.optString("memo").isNotBlank() }
            .sortedByDescending { it.optLong("time") }.take(3).map { it.optString("memo") }
        return if (last.size == 3 && last.distinct().size == 1) last[0] else null
    }

    fun delete(ctx: Context, id: String): Boolean = synchronized(lock) {
        val list = all(ctx)
        val ok = list.removeAll { it.optString("id") == id }
        if (ok) save(ctx, list)
        ok
    }

    // ---------------------------------------------------------------- 알림 받기
    fun onPosted(ctx: Context, sbn: StatusBarNotification) {
        val kakao = isKakao(sbn.packageName)
        if (!isKb(sbn.packageName) && !kakao) return
        val n = sbn.notification
        if ((n.flags and Notification.FLAG_GROUP_SUMMARY) != 0) return
        val e = n.extras
        val title = e.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
        val body = (e.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: e.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        val lines = e.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.joinToString("\n") ?: ""
        val raw = listOf(title, body, lines).filter { it.isNotBlank() }.distinct().joinToString("\n").trim()
        if (raw.isEmpty()) return
        // 돈 얘기가 아닌 알림(광고·로그인 등)은 건너뜀
        if (!Regex("입금|출금|승인|결제|이체|지급|취소|잔액").containsMatchIn(raw)) return
        // '매일 잔액 알림 — 잔액이 490,000원 줄었어요' 같은 하루 요약은 거래가 아님 (T 2026-12-11)
        if (isSummary(raw)) return
        // 카카오뱅크는 등록한 통장(예: 군디)만. 다른 카카오뱅크 계좌 알림은 건너뜀
        val account = if (kakao) (matchAccount(ctx, raw) ?: return) else matchAccount(ctx, raw, "kb")   // KB: 끝자리 맞는 통장(예: 지부 438), 없으면 기본(개인)
        val acct = account?.optString("id") ?: "kb"

        val entry: JSONObject
        synchronized(lock) {
            val sp = prefs(ctx)
            val key = raw.replace(Regex("\\s+"), "").hashCode().toString()
            val seen = (sp.getString(KEY_SEEN, "") ?: "").split(",").filter { it.isNotEmpty() }
            if (key in seen) return   // 같은 알림이 다시 올라온 것
            sp.edit().putString(KEY_SEEN, (seen.takeLast(400) + key).joinToString(",")).apply()

            var p = parse(raw)
            val time = sbn.postTime.takeIf { it > 0 } ?: System.currentTimeMillis()
            val list = all(ctx)
            // 방향을 글자로 모를 때(입출금통지): 같은 통장 직전 잔액과 비교
            if (!p.sure && p.amount != null && p.balance != null) {
                val prev = list.filter { it.optString("acct", "kb") == acct && it.has("balance") && it.optLong("time") < time }
                    .maxByOrNull { it.optLong("time") }?.optLong("balance")
                if (prev != null) {
                    val d = when { prev + p.amount!! == p.balance -> "in"; prev - p.amount!! == p.balance -> "out"; else -> p.dir }
                    p = Parsed(p.amount, d, p.balance, p.place)
                }
            }
            // 같은 거래가 다른 KB 앱에서 또 온 경우(예: 스타뱅킹 + KB Pay) → 하나로 합침
            if (p.amount != null) {
                val dup = list.firstOrNull {
                    it.optString("pkg") != sbn.packageName && it.optString("acct", "kb") == acct && it.has("amount") &&
                        it.getLong("amount") == p.amount && it.optString("dir") == p.dir &&
                        abs(it.optLong("time") - time) < 180_000
                }
                if (dup != null) {
                    if (!dup.has("balance") && p.balance != null) { dup.put("balance", p.balance); save(ctx, list) }
                    return
                }
            }
            entry = JSONObject().apply {
                put("id", "$time-${key.takeLast(6)}")
                put("time", time)
                put("pkg", sbn.packageName)
                put("acct", acct)
                account?.let { put("acctName", it.optString("name")) }
                put("raw", raw)
                put("memo", "")
                p.amount?.let { put("amount", it) }
                put("dir", p.dir)
                p.balance?.let { put("balance", it) }
                if (p.place.isNotBlank()) put("place", p.place)
            }
            if (p.amount != null) autoMemo(ctx, list, p.place, p.dir)?.let { entry.put("memo", it); entry.put("auto", true) }
            list.add(entry)
            save(ctx, list)
        }
        if (entry.has("amount")) askMemo(ctx, entry, auto = entry.optString("memo").takeIf { it.isNotBlank() })
        checkGap(ctx, entry)
    }

    // ---------------------------------------------------------------- 글자 읽기
    class Parsed(val amount: Long?, val dir: String, val balance: Long?, val place: String, val sure: Boolean = true)

    private val NUM = "\\d{1,3}(?:,\\d{3})+|\\d+"

    fun isSummary(raw: String) = Regex("매일\\s*잔액|잔액이\\s*[\\d,]+\\s*원\\s*(줄었|늘었)|계좌별\\s*잔액").containsMatchIn(raw)

    /** 국민은행 기업 '입출금통지' 형식: '…***438 결산이자 376 잔액336,307' → (사용처, 금액). 아니면 null */
    fun notice(raw: String): Pair<String, Long>? {
        if (!raw.contains("통지")) return null
        val m = Regex("\\*{2,}\\d{2,4}\\s+(.+?)\\s+($NUM)\\s*원?\\s*잔액").find(raw) ?: return null
        val amt = num(m.groupValues[2]) ?: return null
        return m.groupValues[1].trim().take(24) to amt
    }

    fun parse(raw: String): Parsed {
        var s = raw
        // 잔액
        var balance: Long? = null
        val bm = Regex("잔액\\s*[:：]?\\s*($NUM)\\s*원?").find(s)
        if (bm != null) { balance = num(bm.groupValues[1]); s = s.replaceRange(bm.range, " ") }
        // 날짜·시간·가린 계좌번호·긴 숫자(계좌) 지우기
        s = s.replace(Regex("\\d{2,4}[./-]\\d{1,2}[./-]\\d{1,2}"), " ")
            .replace(Regex("\\d{1,2}/\\d{1,2}"), " ")
            .replace(Regex("\\d{1,2}:\\d{2}(:\\d{2})?"), " ")
            .replace(Regex("\\S*\\*\\S*"), " ")
            .replace(Regex("(?<![\\d,])\\d{8,}(?![\\d,])"), " ")
            .replace(Regex("\\d{1,2}월\\s*\\d{1,2}일"), " ")
            .replace(Regex("\\(\\s*\\d+\\s*\\)"), " ")  // (1234) 같은 카드 끝번호

        // '입출금통장'의 '출금' 때문에 입금을 출금으로 보지 않게 빼고 봄
        val sd = s.replace("입출금", " ")
        val dir = when {
            Regex("취소").containsMatchIn(sd) -> "in"
            Regex("입금").containsMatchIn(sd) && !Regex("출금").containsMatchIn(sd) -> "in"
            else -> "out"
        }

        // 금액: ① '원'이 붙은 숫자 ② 입금/출금 등 낱말 바로 뒤 숫자 ③ 쉼표 있는 숫자
        var amountMatch = Regex("($NUM)\\s*원").find(s)
        if (amountMatch == null) amountMatch = Regex("(?:입금|출금|승인|결제|이체|지급|취소)\\s*[:：]?\\s*($NUM)").find(s)
        if (amountMatch == null) amountMatch = Regex("(\\d{1,3}(?:,\\d{3})+)").find(s)
        val amount = amountMatch?.groupValues?.get(1)?.let { num(it) }?.takeIf { it > 0 }
        if (amountMatch != null) s = s.replaceRange(amountMatch.range, " ")

        // 쓴 곳: 남은 글자에서 흔한 낱말을 빼고 남은 것
        val place = s.replace(Regex("\\[?KB\\]?|국민은행|국민카드|KB국민|국민체크|스타뱅킹|되었습니다|되었어요|됐습니다|했습니다|입출금|알림|체크카드|신용카드|전자금융|타행|자동이체|입금|출금|승인|결제|이체|지급|취소|일시불|할부|누적|잔액|거래|원|님"), " ")
            .replace(Regex("[\\[\\]()|:：,·\\-]"), " ")
            .replace(Regex("(?<!\\S)\\d+(?!\\S)"), " ")
            .lines().map { it.trim().replace(Regex("\\s+"), " ") }.filter { it.length >= 2 }
            .firstOrNull()?.take(24) ?: ""
        // 카카오뱅크: "입출금통장(0938) → 빚진자들선교회(DSM)" — 출금은 화살표 오른쪽, 입금은 왼쪽이 상대
        var who = place
        Regex("^(.*?)\\s*(?:→|->|➔)\\s*(.*)$", RegexOption.MULTILINE).find(raw)?.let { m ->
            val side = (if (dir == "in") m.groupValues[1] else m.groupValues[2])
                .replace(Regex("\\(\\s*\\d+\\s*\\)"), "").replace(Regex("(…|\\.\\.\\.)$"), "").trim()
            if (side.length >= 2) who = side.take(24)
        }
        // 국민은행 기업 '입출금통지': 사용처는 계좌번호 뒤 ~ 금액 앞, 방향은 글자로 모름(나중에 잔액으로 판단)
        notice(raw)?.let { (pl, amt) ->
            val d = if (Regex("이자|입금|급여|환급|정산|반환").containsMatchIn(pl)) "in" else "out"
            return Parsed(amt, d, balance, pl, sure = false)
        }
        return Parsed(amount, dir, balance, who)
    }

    private fun num(s: String): Long? = s.replace(",", "").toLongOrNull()

    fun won(v: Long): String = DecimalFormat("#,###").format(v) + "원"

    // ---------------------------------------------------------------- 메모 알림
    private fun channels(ctx: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, "돈 메모", NotificationManager.IMPORTANCE_HIGH).apply {
            description = "결제·입금이 들어오면 메모를 남기라고 알려 줘요"
        })
        nm.createNotificationChannel(NotificationChannel(CH_GAP, "빠진 내역", NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = "잔액이 안 맞아서 중간에 빠진 내역이 있을 때"
        })
    }

    private fun openKuvis(ctx: Context): PendingIntent? {
        val i = Intent().setClassName("com.t.kuvis", "com.t.kuvis.MoneyActivity").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return try { PendingIntent.getActivity(ctx, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) } catch (_: Exception) { null }
    }

    private fun builder(ctx: Context, ch: String): Notification.Builder =
        if (Build.VERSION.SDK_INT >= 26) Notification.Builder(ctx, ch) else @Suppress("DEPRECATION") Notification.Builder(ctx)

    fun askMemo(ctx: Context, e: JSONObject, auto: String? = null) {
        channels(ctx)
        val id = e.getString("id")
        val nid = id.hashCode()
        val inn = e.optString("dir") == "in"
        val title = (e.optString("acctName").takeIf { it.isNotBlank() }?.let { "[$it] " } ?: "") + (if (inn) "+" else "−") + won(e.getLong("amount")) + (e.optString("place").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        val memoIntent = Intent(ctx, MoneyReceiver::class.java).setAction(ACTION_MEMO).putExtra("id", id).putExtra("nid", nid)
        val memoPi = PendingIntent.getBroadcast(ctx, nid, memoIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0))
        // 최근에 쓴 메모를 알림에서 바로 고를 수 있게 (직접 입력도 가능)
        // 나간 돈엔 지출 빠른 메모, 들어온 돈엔 수입 빠른 메모 + 같은 방향에 최근 쓴 메모
        val recent = ((if (inn) quickIn(ctx) else quick(ctx)) + all(ctx).sortedByDescending { it.optLong("time") }
            .filter { (it.optString("dir") == "in") == inn }
            .map { it.optString("memo") }.filter { it.isNotBlank() }).distinct().take(5)
        val input = RemoteInput.Builder(INPUT_KEY).setLabel(if (inn) "무슨 돈이에요?" else "어디에 썼어요?")
            .apply { if (recent.isNotEmpty()) setChoices(recent.toTypedArray<CharSequence>()) }
            .setAllowFreeFormInput(true)
            .build()
        val memoAction = Notification.Action.Builder(null, if (auto != null) "바꾸기" else "메모", memoPi).addRemoteInput(input).build()
        val laterPi = PendingIntent.getBroadcast(ctx, nid + 1,
            Intent(ctx, MoneyReceiver::class.java).setAction(ACTION_LATER).putExtra("nid", nid),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val laterAction = Notification.Action.Builder(null, if (auto != null) "좋아요" else "나중에", laterPi).build()
        val n = builder(ctx, CH)
            .setSmallIcon(android.R.drawable.ic_menu_edit)
            .setContentTitle(title)
            .setContentText(auto?.let { "자동 메모: $it" } ?: if (inn) "들어온 돈이에요. 메모를 남겨 주세요" else "메모를 남겨 주세요")
            .setContentIntent(openKuvis(ctx))
            .addAction(memoAction)
            .addAction(laterAction)
            .setAutoCancel(true)
            .setCategory(Notification.CATEGORY_REMINDER)
            .build()
        try { ctx.getSystemService(NotificationManager::class.java).notify(nid, n) } catch (_: SecurityException) {}
    }

    private fun checkGap(ctx: Context, e: JSONObject) {
        if (!e.has("balance") || !e.has("amount")) return
        val arr = JSONArray(listJson(ctx))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("id") == e.optString("id")) {
                if (o.optBoolean("gap")) {
                    channels(ctx)
                    val n = builder(ctx, CH_GAP)
                        .setSmallIcon(android.R.drawable.stat_sys_warning)
                        .setContentTitle("빠진 내역이 있을 수 있어요")
                        .setContentText("잔액이 앞 내역과 안 맞아요. 쿠비스 '돈 메모'에서 확인해 주세요")
                        .setContentIntent(openKuvis(ctx))
                        .setAutoCancel(true)
                        .build()
                    try { ctx.getSystemService(NotificationManager::class.java).notify(7701, n) } catch (_: SecurityException) {}
                }
                return
            }
        }
    }
}

/** 알림의 '메모'·'나중에' 버튼 */
class MoneyReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        val nid = intent.getIntExtra("nid", 0)
        when (intent.action) {
            Money.ACTION_MEMO -> {
                val memo = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(Money.INPUT_KEY)?.toString()?.trim()
                val id = intent.getStringExtra("id") ?: return
                if (!memo.isNullOrEmpty()) Money.setMemo(ctx, id, memo)
                nm.cancel(nid)
            }
            Money.ACTION_LATER -> nm.cancel(nid)
        }
    }
}
