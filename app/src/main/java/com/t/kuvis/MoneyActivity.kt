package com.t.kuvis

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.CheckBox
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 돈 메모: 알림 도우미가 받아 둔 KB 입출금 내역 + 직접 넣은 내역(현금 등)을 보고 메모를 남기는 화면.
 * KB 내역·메모·빠른 메모·고정 메모는 도우미 앱 안에, 직접 넣은 내역은 쿠비스 안(money_manual)에 저장.
 *
 * 맡은 돈(group): 청소년부처럼 남의 돈으로 먼저 쓰거나 먼저 받은 돈. 합계에서 빠지고
 * 묶음마다 (들어온 돈 − 나간 돈)으로 받을 돈 / 남은 돈 / 정산 끝을 보여 준다. 순서 상관없음.
 */
class MoneyActivity : Activity() {

    companion object {
        private const val PREF = "money_manual"
        private const val NEED_HELPER = 4
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, MoneyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    // 아무것도 안 고른 게 전체(ALL). 칩은 '메모 없음'과 T가 쓴 메모들만, 입금만/출금만은 위 수입·지출 칸, 맡은 돈은 그 칸 (T 2026-12-22)
    private enum class Filter(val label: String) { ALL("전체"), EMPTY("메모 없음"), IN("입금만"), OUT("출금만"), GROUP("맡은 돈"), MEMO("메모") }
    private var memoFilter: String? = null
    private lateinit var scroll: ScrollView
    private val dayHeads = mutableListOf<Pair<Long, View>>()   // (그날 0시, 날짜 줄)

    private lateinit var box: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var tabBar: LinearLayout
    private var tab = 0   // 0 내역, 1 한눈에, 2 달력
    private lateinit var subChips: LinearLayout
    private lateinit var subWrap: View
    private var subFilter: String? = null   // 분류 안의 '세부' (T 2026-12-28)
    private lateinit var listBox: LinearLayout
    private var filter = Filter.ALL
    private var groupFilter: String? = null
    private var query = ""
    private var items: List<JSONObject> = emptyList()      // 지금 고른 통장 것만
    private var allItems: List<JSONObject> = emptyList()   // 모든 통장
    private var acct = "kb"                                // 지금 보는 통장 (kb 또는 등록한 통장 id)
    private var quick: List<String> = emptyList()      // 빠른 메모 — 지출용 (도우미 "quick")
    private var quickIn: List<String> = emptyList()    // 빠른 메모 — 수입용 (T 2026-12-09: 지출·수입 따로)
    private fun saveQuickIn() {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("quick_in", JSONArray(quickIn).toString()).apply()
        if (NotifyHelper.version(this) >= 5) NotifyHelper.moneyQuickIn(this, JSONArray(quickIn).toString())
    }
    private var rules = JSONObject()
    private var helperOk = false
    private val wonFmt = DecimalFormat("#,###")
    private val dayFmt = SimpleDateFormat("M월 d일 (E)", Locale.KOREAN)
    private val timeFmt = SimpleDateFormat("a h:mm", Locale.KOREAN)

    private val red = Color.parseColor("#F87171")
    private val dash = Color.parseColor("#FBBF24")
    private val violet = Color.parseColor("#A78BFA")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = C.bg
        window.navigationBarColor = C.bg
        scroll = ScrollView(this).apply { setBackgroundColor(C.bg); fitsSystemWindows = true }
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(44 + 24))   // 아래 버튼 줄에 가려지지 않게
        }
        scroll.addView(box)
        // 아래 버튼 줄 [내역] [한눈에] [달력] — 얇게, 늘 떠 있음 (T 2026-12-28)
        tabBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; setBackgroundColor(C.panel)
            setPadding(dp(8), dp(2), dp(8), dp(2))
        }
        val root = android.widget.FrameLayout(this).apply { setBackgroundColor(C.bg); fitsSystemWindows = true }
        scroll.fitsSystemWindows = false
        root.addView(scroll, android.widget.FrameLayout.LayoutParams(-1, -1))
        root.addView(tabBar, android.widget.FrameLayout.LayoutParams(-1, dp(44), Gravity.BOTTOM))
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        load()
        SheetSync.pushQuietly(this)
    }

    // ------------------------------------------------------------------ 읽기 · 저장
    private fun manual(): MutableList<JSONObject> {
        val a = try { JSONArray(getSharedPreferences(PREF, MODE_PRIVATE).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    private fun saveManual(l: List<JSONObject>) {
        val a = JSONArray(); l.forEach { a.put(it) }
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("list", a.toString()).apply()
        SheetSync.pushQuietly(this, force = true)
    }

    /** 내역 일부 고치기 (null 값은 지움) — 직접 넣은 건 쿠비스 안, KB 건 도우미 */
    private fun patch(e: JSONObject, p: JSONObject): Boolean {
        if (e.optBoolean("manual")) {
            val l = manual()
            val m = l.firstOrNull { it.optString("id") == e.optString("id") } ?: return false
            for (k in p.keys()) { if (p.isNull(k)) m.remove(k) else m.put(k, p.get(k)) }
            saveManual(l); return true
        }
        return NotifyHelper.moneyPatch(this, e.optString("id"), p.toString()).also { if (it) SheetSync.pushQuietly(this, force = true) }
    }

    private fun load() {
        val v = NotifyHelper.version(this)
        var helperErr: String? = null
        val kb: List<JSONObject> = if (v >= NEED_HELPER) try {
            val a = JSONArray(NotifyHelper.moneyList(this)); List(a.length()) { a.getJSONObject(it) }
        } catch (e: Exception) { helperErr = e.message ?: e.toString(); emptyList() } else emptyList()
        helperOk = v >= NEED_HELPER && helperErr == null
        if (helperOk) {
            quick = try { val a = JSONArray(NotifyHelper.moneyQuick(this)); List(a.length()) { a.getString(it) } } catch (_: Exception) { emptyList() }
            quickIn = try { val a = JSONArray(getSharedPreferences(PREF, MODE_PRIVATE).getString("quick_in", "[]")); List(a.length()) { a.getString(it) } } catch (_: Exception) { emptyList() }
            if (v >= 5) NotifyHelper.moneyQuickIn(this, JSONArray(quickIn).toString())
            rules = try { JSONObject(NotifyHelper.moneyRules(this)) } catch (_: Exception) { JSONObject() }
        }
        if (helperOk) {
            val a = JSONArray(); MoneyBills.accounts(this).filter { v >= 5 || it.optString("bank", "kakao") == "kakao" }.forEach { a.put(it) }
            NotifyHelper.moneyAccounts(this, a.toString())
            // 국민은행 통장이 여럿(개인 217·지부 438): 'KB'로 들어온 내역 중 원문에 다른 통장 끝자리가 있으면 그 통장으로 옮김 (도우미 옛 버전도 바로잡힘)
            fixKbAccounts(kb)
            fixHelperItems(kb)
        }
        MoneyBills.seedCampusOnce(this)
        acct = getSharedPreferences(PREF, MODE_PRIVATE).getString("curAcct", "kb") ?: "kb"
        if (acct != "kb" && MoneyBills.accounts(this).none { it.optString("id") == acct }) acct = "kb"
        allItems = (kb.filter { !it.optBoolean("_gone") } + manual()).sortedByDescending { it.optLong("time") }
        // 잔액이 알림에 없는 카카오 통장(캠퍼스=군디)은 기준 잔액에서 이어 계산
        MoneyBills.accounts(this).filter { it.optString("bank", "kakao") == "kakao" }.forEach { MoneyBills.fillBalance(this, it.optString("id"), allItems) }
        items = allItems.filter { it.optString("acct", "kb") == acct }
        draw(v, helperErr)
    }

    /**
     * 도우미가 잘못 받은 것 바로잡기 (도우미를 다시 깔지 않아도):
     * ① '매일 잔액 알림 — 잔액이 490,000원 줄었어요' 같은 하루 요약은 거래가 아니라 지움 (T 2026-12-11 '48만원')
     * ② 국민은행 기업 '입출금통지'(지부): 사용처가 '통지'로 잘못 들어간 것 → 계좌번호 뒤~금액 앞 글자로, 입금/출금은 직전 잔액과 비교
     */
    private fun fixHelperItems(kb: List<JSONObject>) {
        val summary = Regex("매일\\s*잔액|잔액이\\s*[\\d,]+\\s*원\\s*(줄었|늘었)|계좌별\\s*잔액")
        for (e in kb) if (summary.containsMatchIn(e.optString("raw"))) {
            if (NotifyHelper.moneyDelete(this, e.optString("id"))) e.put("_gone", true)
        }
        val notice = Regex("\\*{2,}\\d{2,4}\\s+(.+?)\\s+(\\d{1,3}(?:,\\d{3})+|\\d+)\\s*원?\\s*잔액")
        val byAcct = kb.filter { !it.optBoolean("_gone") }.groupBy { it.optString("acct", "kb") }
        for ((_, l) in byAcct) {
            var prev: Long? = null
            for (e in l.sortedBy { it.optLong("time") }) {
                val raw = e.optString("raw")
                val m = if (raw.contains("통지")) notice.find(raw) else null
                if (m != null && e.optBoolean("noticeFixed").not()) {
                    val place = m.groupValues[1].trim().take(24)
                    val amt = m.groupValues[2].replace(",", "").toLongOrNull()
                    val bal = if (e.has("balance")) e.getLong("balance") else null
                    var dir = e.optString("dir")
                    if (amt != null && bal != null && prev != null) {
                        if (prev + amt == bal) dir = "in" else if (prev - amt == bal) dir = "out"
                    } else if (Regex("이자|입금|급여|환급|정산|반환").containsMatchIn(place)) dir = "in"
                    val p = JSONObject().put("place", place).put("dir", dir).put("noticeFixed", true)
                    if (amt != null) p.put("amount", amt)
                    if (NotifyHelper.moneyPatch(this, e.optString("id"), p.toString())) {
                        e.put("place", place); e.put("dir", dir); e.put("noticeFixed", true); amt?.let { e.put("amount", it) }
                    }
                }
                if (e.has("balance")) prev = e.getLong("balance")
            }
        }
    }

    private fun fixKbAccounts(kb: List<JSONObject>) {
        val others = MoneyBills.accounts(this).filter { it.optString("bank") == "kb" }
        if (others.isEmpty()) return
        for (e in kb) {
            if (e.optString("acct", "kb") != "kb") continue
            val raw = e.optString("raw")
            val hit = others.firstOrNull { a -> MoneyBills.kbMatches(raw, a.optString("match")) } ?: continue
            if (NotifyHelper.moneyPatch(this, e.optString("id"), JSONObject().put("acct", hit.optString("id")).put("acctName", hit.optString("name")).toString())) {
                e.put("acct", hit.optString("id")); e.put("acctName", hit.optString("name"))
            }
        }
    }

    private fun group(e: JSONObject): String? = e.optString("group").takeIf { it.isNotBlank() }
    private fun signed(e: JSONObject): Long = e.optLong("amount") * (if (e.optString("dir") == "in") 1 else -1)

    /** 묶음별 (들어온 − 나간) */
    private fun groups(): Map<String, Long> {
        val m = LinkedHashMap<String, Long>()
        items.filter { it.has("amount") }.sortedByDescending { it.optLong("time") }.forEach { e ->
            group(e)?.let { g -> m[g] = (m[g] ?: 0L) + signed(e) }
        }
        return m
    }

    // ------------------------------------------------------------------ 화면
    private var lastV = 0; private var lastErr: String? = null
    private fun redrawAll() = draw(lastV, lastErr)
    private fun draw(helperVersion: Int, helperErr: String?) {
        lastV = helperVersion; lastErr = helperErr
        box.removeAllViews()

        // 제목 줄
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(txt("₩", 20f, C.bg, bold = true, gravity = Gravity.CENTER).apply {
            background = rounded(dash, dpf(12f))
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(10) })
        top.addView(txt("가계부", 26f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(txt("⚙", 20f, C.dim, gravity = Gravity.CENTER).apply {
            setOnClickListener {
                val sheet = if (SheetSync.url(this@MoneyActivity).isBlank()) "구글 시트 연결 (DSM 통장장부)" else "구글 시트 연결 — 지금 보내기·주소 바꾸기"
                AlertDialog.Builder(this@MoneyActivity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                    .setItems(arrayOf("빠른 메모·자동 메모", sheet, "카카오 통장 잔액 맞추기", "지금 통장 내역 내려받기 (엑셀)", "구글 시트에서 내역 불러오기")) { _, w ->
                        when (w) {
                            0 -> manageMemos(); 1 -> sheetDialog(); 2 -> fixBalanceDialog()
                            4 -> {
                                Toast.makeText(this@MoneyActivity, "시트에서 불러오는 중…", Toast.LENGTH_SHORT).show()
                                val have = allItems.map { it.optString("id") }.toSet()
                                Thread {
                                    val msg = try { val n = CloudBackup.importFromSheet(this@MoneyActivity, have); "${n}건 불러왔어요" } catch (e: Exception) { "불러오지 못했어요: ${e.message}" }
                                    runOnUiThread { Toast.makeText(this@MoneyActivity, msg, Toast.LENGTH_LONG).show(); load() }
                                }.start()
                            }
                            else -> {
                                val an = if (acct == "kb") MoneyBills.kbName(this@MoneyActivity) else MoneyBills.accounts(this@MoneyActivity).firstOrNull { it.optString("id") == acct }?.optString("name") ?: "통장"
                                MoneyReport.exportDialog(this@MoneyActivity, items, an)
                            }
                        }
                    }.show()
            }
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(6) })
        top.addView(txt("+ 직접 추가", 14f, C.text, bold = true).apply {
            background = rounded(C.panel, dpf(18f), dp(1), C.line)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { addManual() }
        })
        box.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        // 통장 고르기: KB · 군디 · + 통장 (완전히 따로 봄)
        val accRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val accs = MoneyBills.accounts(this)
        accRow.addView(chip(MoneyBills.kbName(this), acct == "kb") { switchAcct("kb") })
        accs.forEach { a ->
            accRow.addView(chip(a.optString("name"), acct == a.optString("id")) { switchAcct(a.optString("id")) }.apply {
                setOnLongClickListener { editAccount(a); true }
            })
        }
        accRow.addView(chip("+ 통장", false) { editAccount(null) })
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(accRow) },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // 도우미 상태 안내
        if (helperVersion < NEED_HELPER || helperErr != null) {
            val msg = when {
                helperErr != null -> "KB 내역을 못 읽었어요. 도우미 앱에서 알림 접근이 켜져 있는지 확인해 주세요."
                helperVersion == 0 -> "KB 알림을 자동으로 받으려면 '쿠비스 알림 도우미'가 필요해요. 컴퓨터로 한 번 설치해야 해요."
                else -> "'쿠비스 알림 도우미'를 새 버전으로 바꿔야 KB 내역·빠른 메모·고정 메모가 돼요."
            }
            box.addView(LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(C.panel, dpf(14f)); setPadding(dp(14), dp(12), dp(14), dp(12))
                addView(txt(msg, 14f, dash))
                addView(txt("도우미 열기 ›", 14f, C.accent, bold = true).apply {
                    setPadding(0, dp(8), 0, 0)
                    setOnClickListener {
                        packageManager.getLaunchIntentForPackage(NotifyHelper.PKG)?.let { startActivity(it) }
                            ?: Toast.makeText(this@MoneyActivity, "도우미 앱이 아직 없어요.", Toast.LENGTH_SHORT).show()
                    }
                })
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        // 이번 달 수입·지출 (맡은 돈은 빼고)
        val cal = Calendar.getInstance()
        val month = cal.get(Calendar.MONTH); val year = cal.get(Calendar.YEAR)
        var inSum = 0L; var outSum = 0L
        for (e in items) {
            if (!e.has("amount") || group(e) != null) continue
            cal.timeInMillis = e.optLong("time")
            if (cal.get(Calendar.MONTH) != month || cal.get(Calendar.YEAR) != year) continue
            if (e.optString("dir") == "in") inSum += e.getLong("amount") else outSum += e.getLong("amount")
        }
        val sum = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C.panel, dpf(18f)); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        // 누르면 입금만/출금만, 다시 누르면 전체 (T 2026-12-11). 고른 칸은 테두리
        sum.addView(stat("${month + 1}월 수입", "+" + won(inSum), C.green).apply {
            if (filter == Filter.IN) background = rounded(C.bg, dpf(14f), dp(2), C.green)
            setOnClickListener { filter = if (filter == Filter.IN) Filter.ALL else Filter.IN; groupFilter = null; memoFilter = null; redrawAll() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) })
        sum.addView(stat("${month + 1}월 지출", "−" + won(outSum), red).apply {
            if (filter == Filter.OUT) background = rounded(C.bg, dpf(14f), dp(2), red)
            setOnClickListener { filter = if (filter == Filter.OUT) Filter.ALL else Filter.OUT; groupFilter = null; memoFilter = null; redrawAll() }
        }, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(5) })
        box.addView(sum, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        drawBills()

        // 맡은 돈 묶음 (정산 끝난 것은 숨김)
        val open = groups().filter { it.value != 0L }
        if (open.isNotEmpty()) {
            val gb = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                background = rounded(C.panel, dpf(18f)); setPadding(dp(14), dp(12), dp(14), dp(8))
            }
            gb.addView(txt("맡은 돈", 13f, C.dim, bold = true).apply { setPadding(0, 0, 0, dp(4)) })
            for ((g, net) in open) {
                val r = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(6), 0, dp(6))
                    if (filter == Filter.GROUP && groupFilter == g) background = rounded(C.bg, dpf(10f), dp(2), violet)
                    setOnClickListener {
                        if (filter == Filter.GROUP && groupFilter == g) { filter = Filter.ALL; groupFilter = null; memoFilter = null; subFilter = null } else { filter = Filter.GROUP; groupFilter = g; memoFilter = null }
                        redrawAll()
                    }
                }
                r.setOnLongClickListener { groupMenu(g); true }
                val desc = groupDesc(g)
                r.addView(LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    addView(txt(g, 16f, bold = true))
                    if (desc.isNotBlank()) addView(txt(desc, 12.5f, C.dim).apply { maxLines = 2 })
                }, LinearLayout.LayoutParams(0, -2, 1f))
                r.addView(txt(if (net < 0) "받을 돈 " + won(-net) else "남은 돈 " + won(net), 16f,
                    if (net < 0) dash else violet, bold = true))
                gb.addView(r)
            }
            box.addView(gb, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        // 빠진 내역 경고
        val gaps = items.count { it.optBoolean("gap") }
        if (gaps > 0) {
            box.addView(txt("⚠ 잔액이 안 맞는 곳이 ${gaps}군데 있어요. 빨간 테두리 줄 바로 앞에 놓친 내역이 있을 수 있어요.", 14f, red).apply {
                background = rounded(C.panel, dpf(12f)); setPadding(dp(14), dp(12), dp(14), dp(12))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        paintTabs()
        val acctName = if (acct == "kb") MoneyBills.kbName(this) else MoneyBills.accounts(this).firstOrNull { it.optString("id") == acct }?.optString("name") ?: "통장"
        if (tab == 1) {
            box.addView(MoneyReport.build(this, items, acctName) { dir, cat ->
                val ym = Calendar.getInstance().let { it.get(Calendar.YEAR) * 12 + it.get(Calendar.MONTH) }
                showPopup("${Calendar.getInstance().get(Calendar.MONTH) + 1}월 · $cat (${if (dir == "in") "수입" else "지출"})") { e ->
                    val c = Calendar.getInstance().apply { timeInMillis = e.optLong("time") }
                    e.has("amount") && group(e) == null && (e.optString("dir") == "in") == (dir == "in") &&
                        c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH) == ym && e.optString("memo").trim().ifBlank { "메모 없음" } == cat
                }
            }); refreshPopup(); return
        }
        if (tab == 2) {
            box.addView(MoneyReport.buildCalendar(this, items, acctName) { t ->
                showPopup(SimpleDateFormat("M월 d일 (E)", Locale.KOREAN).format(Date(t)) + " 내역") { e ->
                    val tt = e.optLong("time"); tt >= t && tt < t + 86_400_000L
                }
            }); refreshPopup(); return
        }
        refreshPopup()

        // 검색
        val search = EditText(this).apply {
            setText(query); setSelection(query.length)
            hint = "메모나 사용처 검색"
            setHintTextColor(C.dim); setTextColor(C.text); textSize = 15f
            isSingleLine = true
            background = rounded(C.panel, dpf(16f), dp(1), C.line)
            setPadding(dp(16), dp(12), dp(16), dp(12))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) { query = s?.toString()?.trim() ?: ""; drawList() }
            })
        }
        box.addView(search, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) })

        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })
        subChips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        subWrap = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(subChips) }
        box.addView(subWrap, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listBox)
        drawList()
    }

    // ---- 작은 창: 달력 날짜·한눈에 분류를 누르면 그 내역만. 뒤로가기면 창만 닫힘 (T 2026-12-28)
    private var popup: android.app.Dialog? = null
    private var popupTitle = ""
    private var popupPick: ((JSONObject) -> Boolean)? = null
    private var popupList: LinearLayout? = null

    private fun showPopup(title: String, pick: (JSONObject) -> Boolean) {
        popupTitle = title; popupPick = pick
        val list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(14), dp(4), dp(14), dp(14)) }
        popupList = list
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; background = rounded(C.bg, dpf(20f))
            addView(txt(title, 17f, bold = true).apply { setPadding(dp(18), dp(16), dp(18), dp(8)) })
            addView(ScrollView(this@MoneyActivity).apply { addView(list) }, LinearLayout.LayoutParams(-1, -2))
        }
        popup?.dismiss()
        popup = android.app.Dialog(this).apply {
            requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
            setContentView(wrap)
            window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            window?.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), (resources.displayMetrics.heightPixels * 0.72).toInt())
            setOnDismissListener { if (popup === this) { popup = null; popupPick = null; popupList = null } }
            show()
        }
        fillPopup()
    }

    private fun fillPopup() {
        val list = popupList ?: return; val pick = popupPick ?: return
        list.removeAllViews()
        val shown = items.filter(pick)
        val sumIn = shown.filter { it.optString("dir") == "in" }.sumOf { it.optLong("amount") }
        val sumOut = shown.filter { it.optString("dir") != "in" }.sumOf { it.optLong("amount") }
        list.addView(txt("${shown.size}건 · " + listOfNotNull(if (sumIn > 0) "+" + won(sumIn) else null, if (sumOut > 0) "−" + won(sumOut) else null).joinToString(" · "), 13f, C.dim).apply { setPadding(dp(4), 0, 0, dp(8)) })
        if (shown.isEmpty()) list.addView(txt("내역이 없어요.", 14f, C.dim))
        val f = SimpleDateFormat("M/d HH:mm", Locale.KOREAN)
        for (e in shown) list.addView(row(e, f.format(Date(e.optLong("time")))), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
    }

    /** 메모를 고쳐 화면을 다시 그린 뒤에도 떠 있던 작은 창 내용은 새로 */
    private fun refreshPopup() { if (popup?.isShowing == true) fillPopup() }

    /** 뒤로가기: 바로 닫지 않고 물어봄 (작은 창은 창이 알아서 닫힘) (T 2026-12-28) */
    @Deprecated("Activity 뒤로가기")
    override fun onBackPressed() {
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setMessage("가계부를 닫을까요?")
            .setPositiveButton("닫기") { _, _ -> finish() }
            .setNegativeButton("취소", null).show()
    }

    private fun paintTabs() {
        tabBar.removeAllViews()
        listOf("내역", "한눈에", "달력").forEachIndexed { i, n ->
            tabBar.addView(txt(n, 14.5f, if (tab == i) C.text else C.dim, bold = tab == i, gravity = Gravity.CENTER).apply {
                if (tab == i) background = rounded(C.line, dpf(10f))
                setOnClickListener { if (tab != i) { tab = i; redrawAll(); scroll.scrollTo(0, 0) } }
            }, LinearLayout.LayoutParams(0, -1, 1f).apply { setMargins(dp(4), dp(4), dp(4), dp(4)) })
        }
    }

    private fun drawList() {
        val empty = items.count { it.has("amount") && it.optString("memo").isBlank() && group(it) == null }
        chips.removeAllViews()
        // 칩: '메모 없음' + T가 쓴 메모들(많이 쓴 순, 개수). 누르면 그것만, 다시 누르면 전체 (T 2026-12-22)
        fun pick(f: Filter, m: String?) {
            val wasOther = filter == Filter.IN || filter == Filter.OUT || filter == Filter.GROUP
            if (filter == f && memoFilter == m) { filter = Filter.ALL; memoFilter = null } else { filter = f; memoFilter = m }
            subFilter = null
            groupFilter = null
            if (wasOther) redrawAll() else drawList()
        }
        chips.addView(chip(if (empty > 0) "메모 없음 $empty" else "메모 없음", filter == Filter.EMPTY) { pick(Filter.EMPTY, null) })
        items.filter { it.has("amount") }.mapNotNull { it.optString("memo").trim().takeIf { m -> m.isNotBlank() } }
            .groupingBy { it }.eachCount().entries.sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .forEach { (m, n) -> chips.addView(chip("$m $n", filter == Filter.MEMO && memoFilter == m) { pick(Filter.MEMO, m) }) }
        // 분류 칩을 고르면 그 안의 '세부' 칩이 한 줄 더
        subChips.removeAllViews()
        val subs = if (filter == Filter.MEMO) items.filter { it.has("amount") && it.optString("memo").trim() == memoFilter }
            .mapNotNull { it.optString("sub").trim().takeIf { x -> x.isNotBlank() } }.groupingBy { it }.eachCount().entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key }) else emptyList()
        if (subFilter != null && subs.none { it.key == subFilter }) subFilter = null
        subs.forEach { (x, n) -> subChips.addView(chip("└ $x $n", subFilter == x) { subFilter = if (subFilter == x) null else x; drawList() }) }
        subWrap.visibility = if (subs.isEmpty()) View.GONE else View.VISIBLE

        listBox.removeAllViews()
        if (items.isEmpty()) {
            listBox.addView(txt("아직 내역이 없어요.\n체크카드로 결제하거나 입금되면 여기에 바로 생겨요.", 15f, C.dim).apply { setPadding(0, dp(24), 0, 0) })
            return
        }
        val q = query.replace(" ", "").lowercase()
        val shown = items.filter { e ->
            when (filter) {
                Filter.ALL -> true
                Filter.EMPTY -> e.has("amount") && e.optString("memo").isBlank() && group(e) == null
                Filter.IN -> e.has("amount") && e.optString("dir") == "in"
                Filter.OUT -> e.has("amount") && e.optString("dir") != "in"
                Filter.GROUP -> group(e) != null && (groupFilter == null || group(e) == groupFilter)
                Filter.MEMO -> e.optString("memo").trim() == memoFilter && (subFilter == null || e.optString("sub").trim() == subFilter)
            }
        }.filter { e ->
            q.isEmpty() || (e.optString("memo") + e.optString("place") + e.optString("group") + e.optString("raw"))
                .replace(" ", "").lowercase().contains(q)
        }
        if (shown.isEmpty()) {
            listBox.addView(txt(if (filter == Filter.EMPTY && q.isEmpty()) "모든 내역에 메모가 있어요 ✓" else "맞는 내역이 없어요.", 15f, C.dim).apply { setPadding(0, dp(24), 0, 0) })
            return
        }
        var lastDay = ""
        dayHeads.clear()
        for (e in shown) {
            val t = Date(e.optLong("time"))
            val day = dayFmt.format(t)
            if (day != lastDay) {
                lastDay = day
                // 날짜 줄을 누르면 달력 → 고른 날짜로 목록을 내려감, '오늘'은 맨 위로 (T 2026-12-22)
                val head = txt("$day  ▾", 13f, C.dim, bold = true).apply {
                    setPadding(dp(2), dp(16), dp(24), dp(6))
                    setOnClickListener { pickDay(e.optLong("time")) }
                }
                listBox.addView(head)
                val c = java.util.Calendar.getInstance().apply { time = t; set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0) }
                dayHeads.add(c.timeInMillis to head)
            }
            listBox.addView(row(e, timeFmt.format(t)), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    /** 그 날짜 줄(없으면 가장 가까운 날짜)이 화면 맨 위에 오게 */
    private fun scrollToDay(want: Long) {
        val target = dayHeads.minByOrNull { kotlin.math.abs(it.first - want) }?.second ?: return
        var y0 = 0; var v: View? = target
        while (v != null && v !== scroll) { y0 += v.top; v = v.parent as? View }
        scroll.smoothScrollTo(0, maxOf(0, y0 - dp(4)))
    }

    private fun pickDay(cur: Long) {
        val c = java.util.Calendar.getInstance().apply { timeInMillis = cur }
        val dlg = android.app.DatePickerDialog(this, android.R.style.Theme_DeviceDefault_Dialog_Alert, { _, y, m, d ->
            scrollToDay(java.util.Calendar.getInstance().apply { set(y, m, d, 0, 0, 0); set(java.util.Calendar.MILLISECOND, 0) }.timeInMillis)
        }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH))
        dlg.setButton(android.content.DialogInterface.BUTTON_NEUTRAL, "오늘") { _, _ -> scroll.smoothScrollTo(0, 0) }
        dlg.show()
    }

    private fun tag(text: String, color: Int): TextView = txt(text, 12f, color, bold = true).apply {
        background = rounded(Color.argb(40, Color.red(color), Color.green(color), Color.blue(color)), dpf(8f))
        setPadding(dp(8), dp(3), dp(8), dp(3))
    }

    private fun row(e: JSONObject, time: String): View {
        val parsed = e.has("amount")
        val inn = e.optString("dir") == "in"
        val memo = e.optString("memo")
        val g = group(e)
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.panel, dpf(18f), if (e.optBoolean("gap")) dp(1) else 0, red)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        // 1줄: [출금] [맡은 돈] 시간 ········ 금액
        val l1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tagText = when { !parsed -> "확인 필요"; e.optBoolean("manual") && !e.optBoolean("bankSeed") -> if (inn) "현금 입금" else "현금"; inn -> "입금"; else -> "출금" }
        l1.addView(tag(tagText, when { !parsed -> dash; inn -> C.green; else -> red }))
        if (g != null) l1.addView(tag(g, violet), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(6) })
        l1.addView(txt(time, 13f, C.dim).apply { setPadding(dp(8), 0, 0, 0); maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        if (parsed) l1.addView(txt((if (inn) "+" else "−") + won(e.getLong("amount")), 19f,
            when { g != null -> violet; inn -> C.green; else -> C.text }, bold = true))
        card.addView(l1)

        // 2줄: 사용처 ········ 잔액
        val l2 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, dp(4), 0, 0) }
        val place = e.optString("place").ifBlank { if (parsed) (if (inn) "입금" else "출금") else "읽지 못한 알림" }
        l2.addView(txt(place, 17f, bold = true).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        if (e.has("balance")) l2.addView(txt("잔액 " + won(e.getLong("balance")), 12f, C.dim))
        card.addView(l2)

        if (!parsed) {
            card.addView(txt(e.optString("raw"), 13f, C.dim).apply { setPadding(0, dp(8), 0, 0) })
            card.addView(txt("길게 눌러 원본을 복사해 Claude에게 보여 주세요", 12f, dash).apply { setPadding(0, dp(6), 0, 0) })
        } else if (memo.isBlank() && g == null) {  // 맡은 돈은 그 표시가 곧 메모라 메모 칸 없음 (T 2026-12-27)
            card.addView(txt("+ 메모 남기기", 15f, dash, bold = true, gravity = Gravity.CENTER).apply {
                background = GradientDrawable().apply {
                    setColor(Color.argb(18, 251, 191, 36)); cornerRadius = dpf(14f)
                    setStroke(dp(1), dash, dpf(6f), dpf(4f))
                }
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { editMemo(e) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        } else {
            val m = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                background = rounded(C.bg, dpf(12f)); setPadding(dp(12), dp(10), dp(12), dp(10))
            }
            val sub = e.optString("sub").trim()
            m.addView(txt("✎ $memo" + (if (sub.isNotBlank()) " · $sub" else ""), 15f, C.text), LinearLayout.LayoutParams(0, -2, 1f))
            if (e.optBoolean("auto")) m.addView(txt("자동", 11f, C.dim))
            card.addView(m, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        }
        card.setOnClickListener { if (parsed) editMemo(e) else rowMenu(e) }
        card.setOnLongClickListener { rowMenu(e); true }
        return card
    }

    private fun stat(label: String, value: String, color: Int): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C.bg, dpf(14f)); setPadding(dp(14), dp(12), dp(14), dp(12))
        addView(txt(label, 13f, C.dim))
        addView(txt(value, 19f, color, bold = true).apply { setPadding(0, dp(4), 0, 0); maxLines = 1 })
    }

    // ------------------------------------------------------------------ 메모 쓰기
    /** dir: "in" 입금이면 수입 빠른 메모, "out"이면 지출 빠른 메모, null이면 둘 다 */
    private fun memoChoices(dir: String?): List<String> {
        val base = when (dir) { "in" -> quickIn; null -> quick + quickIn; else -> quick }
        val recent = items.filter { dir == null || (it.optString("dir") == "in") == (dir == "in") }.map { it.optString("memo") }.filter { it.isNotBlank() }
        return (base + recent).distinct().take(12)
    }

    private fun memoField(hintText: String, initial: String, wrap: LinearLayout, dir: String? = null): EditText {
        val et = EditText(this).apply {
            setText(initial); setSelection(text.length)
            hint = hintText; inputType = InputType.TYPE_CLASS_TEXT
        }
        wrap.addView(et)
        val choices = memoChoices(dir)
        if (choices.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            choices.forEach { m -> row.addView(chip(m, false) { et.setText(m); et.setSelection(m.length) }) }
            wrap.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        return et
    }

    private fun editMemo(e: JSONObject) {
        val inn = e.optString("dir") == "in"
        val place = e.optString("place")
        val ruleKey = "$place|${if (inn) "in" else "out"}"
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        wrap.addView(txt("분류", 12.5f, C.dim, bold = true))
        val et = memoField(if (inn) "무슨 돈이에요? (예: 후원금)" else "어디에 썼어요? (예: 사역비)", e.optString("memo"), wrap, if (inn) "in" else "out")
        // 세부 (안 써도 됨) — 같은 분류에서 썼던 세부를 칩으로
        wrap.addView(txt("세부 (안 써도 돼요)", 12.5f, C.dim, bold = true).apply { setPadding(0, dp(12), 0, 0) })
        val subEt = EditText(this).apply { setText(e.optString("sub")); hint = "예: 간식, 교통"; inputType = InputType.TYPE_CLASS_TEXT }
        wrap.addView(subEt)
        val subRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        wrap.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(subRow) }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(6) })
        fun paintSubs() {
            subRow.removeAllViews()
            val cat = et.text.toString().trim()
            items.filter { it.optString("memo").trim() == cat }.mapNotNull { it.optString("sub").trim().takeIf { x -> x.isNotBlank() } }
                .distinct().take(10).forEach { x -> subRow.addView(chip(x, false) { subEt.setText(x); subEt.setSelection(x.length) }) }
        }
        paintSubs()
        et.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun onTextChanged(a: CharSequence?, b: Int, c: Int, d: Int) {}
            override fun afterTextChanged(x: android.text.Editable?) { paintSubs() }
        })

        // 고정 메모
        val fixed = if (place.isNotBlank() && helperOk && !e.optBoolean("manual")) CheckBox(this).apply {
            text = "'$place' ${if (inn) "입금" else "출금"}은 앞으로 늘 이 메모"
            isChecked = rules.optString(ruleKey).isNotBlank()
        }.also { wrap.addView(it, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(10) }) } else null

        // 맡은 돈
        val groupCb = CheckBox(this).apply {
            text = if (inn) "맡은 돈이에요 (청소년부 돈 받음·돌려받음 등)" else "맡은 돈이에요 (먼저 쓰고 돌려받을 돈 등)"
            isChecked = group(e) != null
        }
        wrap.addView(groupCb)
        var groupName: String? = group(e)
        val groupPick = txt("", 14f, violet, bold = true).apply { setPadding(dp(32), 0, 0, dp(4)) }
        fun paintGroup() {
            groupPick.visibility = if (groupCb.isChecked) View.VISIBLE else View.GONE
            groupPick.text = "묶음: ${groupName ?: "고르기"} ›"
        }
        groupPick.setOnClickListener { pickGroup(groupName) { groupName = it; paintGroup() } }
        groupCb.setOnCheckedChangeListener { _, on ->
            if (on && groupName == null) pickGroup(null) { groupName = it; paintGroup() }
            paintGroup()
        }
        wrap.addView(groupPick)
        paintGroup()

        val title = (if (inn) "+" else "−") + won(e.getLong("amount")) + (place.takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("저장") { _, _ ->
                val memo = et.text.toString().trim()
                val subV = subEt.text.toString().trim()
                val p = JSONObject().put("memo", memo).put("auto", JSONObject.NULL).put("sub", if (subV.isNotBlank()) subV else JSONObject.NULL)
                p.put("group", if (groupCb.isChecked && groupName != null) groupName else JSONObject.NULL)
                if (!patch(e, p)) Toast.makeText(this, "저장하지 못했어요.", Toast.LENGTH_SHORT).show()
                if (fixed != null) {
                    if (fixed.isChecked && memo.isNotBlank()) rules.put(ruleKey, memo) else rules.remove(ruleKey)
                    NotifyHelper.moneyRules(this, rules.toString())
                }
                load()
            }
            .setNegativeButton("취소", null)
            .show()
        et.requestFocus()
    }

    // ---- 맡은 돈 묶음: 설명 메모·이름 바꾸기·지우기 (T 2026-12-30)
    private fun groupDesc(g: String) = getSharedPreferences(PREF, MODE_PRIVATE).getString("groupDesc_$g", "") ?: ""
    private fun setGroupDesc(g: String, d: String) { getSharedPreferences(PREF, MODE_PRIVATE).edit().apply { if (d.isBlank()) remove("groupDesc_$g") else putString("groupDesc_$g", d) }.apply() }

    private fun groupMenu(g: String) {
        val n = allItems.count { group(it) == g }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle(g)
            .setItems(arrayOf("설명 쓰기", "이름 바꾸기", "묶음 지우기")) { _, w ->
                when (w) {
                    0 -> {
                        val et = EditText(this).apply { setText(groupDesc(g)); hint = "무엇 때문인지 (예: 겨울수련회 간식비 먼저 냄)"; inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE }
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("$g 설명")
                            .setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) })
                            .setPositiveButton("저장") { _, _ -> setGroupDesc(g, et.text.toString().trim()); redrawAll() }
                            .setNegativeButton("취소", null).show()
                    }
                    1 -> {
                        val et = EditText(this).apply { setText(g); inputType = InputType.TYPE_CLASS_TEXT }
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("새 이름")
                            .setView(LinearLayout(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)) })
                            .setPositiveButton("바꾸기") { _, _ ->
                                val nn = et.text.toString().trim()
                                if (nn.isBlank() || nn == g) return@setPositiveButton
                                allItems.filter { group(it) == g }.forEach { patch(it, JSONObject().put("group", nn)) }
                                setGroupDesc(nn, groupDesc(g)); setGroupDesc(g, "")
                                if (groupFilter == g) groupFilter = nn
                                load()
                            }.setNegativeButton("취소", null).show()
                    }
                    else -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("'$g' 묶음을 지울까요?")
                        .setMessage("이 묶음에 든 내역 ${n}건은 가계부에 그대로 남고, 묶음 표시만 빠져요.")
                        .setPositiveButton("지우기") { _, _ ->
                            allItems.filter { group(it) == g }.forEach { patch(it, JSONObject().put("group", JSONObject.NULL)) }
                            setGroupDesc(g, "")
                            if (groupFilter == g) { filter = Filter.ALL; groupFilter = null }
                            load()
                        }.setNegativeButton("취소", null).show()
                }
            }.show()
    }

    /** 맡은 돈 묶음 고르기 (있는 것 + 새로 만들기) */
    private fun pickGroup(current: String?, done: (String) -> Unit) {
        val names = (items.mapNotNull { group(it) } + listOfNotNull(current)).distinct()
        val opts = names + "+ 새 묶음"
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("어느 묶음이에요?")
            .setItems(opts.toTypedArray()) { _, w ->
                if (w < names.size) done(names[w])
                else {
                    val et = EditText(this).apply { hint = "누구·어떤 단체 (예: 청소년부)"; inputType = InputType.TYPE_CLASS_TEXT }
                    val de = EditText(this).apply { hint = "설명 — 무엇 때문인지 (안 써도 돼요)"; inputType = InputType.TYPE_CLASS_TEXT }
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("새 묶음")
                        .setView(LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0); addView(et, LinearLayout.LayoutParams(-1, -2)); addView(de, LinearLayout.LayoutParams(-1, -2)) })
                        .setPositiveButton("만들기") { _, _ -> et.text.toString().trim().takeIf { it.isNotBlank() }?.let { nm -> setGroupDesc(nm, de.text.toString().trim()); done(nm) } }
                        .setNegativeButton("취소", null).show()
                }
            }.show()
    }

    // ------------------------------------------------------------------ 빠른 메모 · 고정 메모 관리
    /** 카카오 알림엔 잔액이 없어서 — 앱에서 본 지금 잔액을 넣으면 그 뒤로 이어 계산 */
    private fun fixBalanceDialog() {
        val kakao = MoneyBills.accounts(this).filter { it.optString("bank", "kakao") == "kakao" }
        val a = kakao.firstOrNull { it.optString("id") == acct } ?: kakao.firstOrNull()
        if (a == null) { Toast.makeText(this, "카카오 통장이 없어요.", Toast.LENGTH_SHORT).show(); return }
        val id = a.optString("id")
        val last = allItems.filter { it.optString("acct", "kb") == id && it.has("amount") }.maxByOrNull { it.optLong("time") }
        val et = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER; hint = "지금 카카오뱅크 앱에 보이는 잔액"
            last?.takeIf { it.has("balance") }?.let { setText(it.optLong("balance").toString()) }
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(txt("'${a.optString("name")}' 통장의 지금 잔액을 넣어 주세요. 마지막 내역(" +
                (last?.let { SimpleDateFormat("M/d HH:mm", Locale.KOREAN).format(Date(it.optLong("time"))) + " " + it.optString("place") } ?: "없음") +
                ") 뒤 잔액이에요. 이걸 기준으로 앞뒤 잔액을 계산해요.", 13f, C.dim))
            addView(et)
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("잔액 맞추기").setView(wrap)
            .setPositiveButton("맞추기") { _, _ ->
                val b = et.text.toString().replace(",", "").toLongOrNull() ?: return@setPositiveButton
                MoneyBills.setAnchor(this, id, last?.optLong("time") ?: System.currentTimeMillis(), b)
                load(); SheetSync.pushQuietly(this, force = true)
            }.setNegativeButton("닫기", null).show()
    }

    /** 지부·캠퍼스(군디) 내역을 구글 시트 'DSM 통장장부'의 '돈메모' 탭으로 (T 2026-12-18) */
    private fun sheetDialog() {
        val et = EditText(this).apply {
            setText(SheetSync.url(this@MoneyActivity)); hint = "https://script.google.com/macros/s/…/exec?k=…"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI; textSize = 13f
        }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0)
            addView(txt("지부·캠퍼스(군디)는 DSM 통장장부의 돈메모 탭으로, 개인 통장은 따로 가계부 시트로 바로 보내요. Claude가 알려 준 주소를 붙여 넣어 주세요.", 13f, C.dim))
            addView(et)
            SheetSync.lastResult(this@MoneyActivity).takeIf { it.isNotBlank() }?.let { addView(txt("마지막: $it", 12f, C.dim).apply { setPadding(0, dp(6), 0, 0) }) }
        }
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("구글 시트 연결").setView(wrap)
            .setPositiveButton("저장하고 보내기") { _, _ ->
                val u = et.text.toString().trim()
                if (u != SheetSync.url(this)) SheetSync.setUrl(this, u)
                if (u.isBlank()) return@setPositiveButton
                Toast.makeText(this, "시트로 보내는 중…", Toast.LENGTH_SHORT).show()
                SheetSync.pushQuietly(this, force = true) { r -> Toast.makeText(this, "시트: $r", Toast.LENGTH_LONG).show() }
            }
            .setNeutralButton("다시 다 보내기") { _, _ ->
                SheetSync.setUrl(this, et.text.toString().trim())
                SheetSync.pushQuietly(this, force = true) { r -> Toast.makeText(this, "시트: $r", Toast.LENGTH_LONG).show() }
            }
            .setNegativeButton("닫기", null).show()
    }

    private fun manageMemos() {
        if (!helperOk) { Toast.makeText(this, "알림 도우미를 설치한 뒤에 쓸 수 있어요.", Toast.LENGTH_LONG).show(); return }
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), dp(8)) }
        lateinit var dlg: AlertDialog
        fun redraw() {
            wrap.removeAllViews()
            // 빠른 메모 — 지출 / 수입 따로
            fun section(title: String, list: List<String>, hintEx: String, save: (List<String>) -> Unit) {
                wrap.addView(txt(title, 15f, C.text, bold = true))
                list.forEachIndexed { i, m ->
                    wrap.addView(txt("✕  $m", 15f, C.text).apply {
                        setPadding(0, dp(8), 0, dp(8))
                        setOnClickListener { save(list.toMutableList().apply { removeAt(i) }); redraw() }
                    })
                }
                val add = EditText(this).apply { hint = hintEx; inputType = InputType.TYPE_CLASS_TEXT }
                wrap.addView(add)
                wrap.addView(txt("+ 추가", 14f, C.accent, bold = true).apply {
                    setPadding(0, dp(6), 0, dp(14))
                    setOnClickListener {
                        val m = add.text.toString().trim()
                        if (m.isNotBlank() && m !in list) { save(list + m); redraw() }
                    }
                })
            }
            wrap.addView(txt("메모 창과 알림에서 먼저 떠요. 나간 돈엔 지출 메모, 들어온 돈엔 수입 메모가 떠요. 누르면 지워요.", 12f, C.dim).apply { setPadding(0, dp(2), 0, dp(8)) })
            section("빠른 메모 — 지출", quick, "새 지출 메모 (예: 청소년부 간식)") { l -> quick = l; NotifyHelper.moneyQuick(this@MoneyActivity, JSONArray(l).toString()) }
            section("빠른 메모 — 수입", quickIn, "새 수입 메모 (예: 사례비)") { l -> quickIn = l; saveQuickIn() }
            wrap.addView(txt("고정 메모", 15f, C.text, bold = true))
            wrap.addView(txt("같은 사람·가게는 이 메모가 자동으로 붙어요. 따로 정하지 않아도 같은 메모가 3번 이어지면 자동으로 붙어요. 누르면 지워요.", 12f, C.dim).apply { setPadding(0, dp(2), 0, dp(6)) })
            val keys = rules.keys().asSequence().toList()
            if (keys.isEmpty()) wrap.addView(txt("아직 없어요. 메모 창에서 '앞으로 늘 이 메모'를 체크하면 생겨요.", 13f, C.dim))
            keys.forEach { k ->
                val (who, d) = k.split("|").let { (it.getOrNull(0) ?: "") to (it.getOrNull(1) ?: "") }
                wrap.addView(txt("✕  $who ${if (d == "in") "입금" else "출금"} → ${rules.optString(k)}", 15f, C.text).apply {
                    setPadding(0, dp(8), 0, dp(8))
                    setOnClickListener { rules.remove(k); NotifyHelper.moneyRules(this@MoneyActivity, rules.toString()); redraw() }
                })
            }
        }
        redraw()
        dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("빠른 메모 · 고정 메모")
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("닫기") { _, _ -> load() }
            .show()
    }

    // ------------------------------------------------------------------ 직접 추가 (현금 등)
    private fun addManual() {
        var inn = false
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val dirRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lateinit var outChip: TextView
        lateinit var inChip: TextView
        fun paint() {
            for ((c, on) in listOf(outChip to !inn, inChip to inn)) {
                c.background = rounded(if (on) C.accent else C.panel, dpf(16f))
                c.setTextColor(if (on) C.bg else C.text)
            }
        }
        outChip = chip("출금", true) { inn = false; paint() }
        inChip = chip("입금", false) { inn = true; paint() }
        dirRow.addView(outChip); dirRow.addView(inChip)
        wrap.addView(dirRow)
        val amountEt = EditText(this).apply { hint = "금액 (원)"; inputType = InputType.TYPE_CLASS_NUMBER }
        val placeEt = EditText(this).apply { hint = "사용처 (예: 시장, 헌금)"; inputType = InputType.TYPE_CLASS_TEXT }
        wrap.addView(amountEt, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        wrap.addView(placeEt)
        val memoEt = memoField("메모", "", wrap)
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("직접 내역 추가")
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("추가", null)
            .setNegativeButton("취소", null)
            .show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val amount = amountEt.text.toString().replace(",", "").toLongOrNull()
            if (amount == null || amount <= 0) { amountEt.error = "금액을 넣어 주세요"; return@setOnClickListener }
            val now = System.currentTimeMillis()
            val l = manual()
            l.add(JSONObject().apply {
                put("id", "m$now"); put("time", now); put("manual", true)
                put("amount", amount); put("dir", if (inn) "in" else "out")
                put("place", placeEt.text.toString().trim()); put("memo", memoEt.text.toString().trim())
                put("raw", "직접 추가"); put("acct", acct)
            })
            saveManual(l)
            dlg.dismiss(); load()
        }
        amountEt.requestFocus()
    }

    private fun rowMenu(e: JSONObject) {
        val manual = e.optBoolean("manual")
        val opts = if (manual) arrayOf("다른 통장으로 옮기기", "이 내역 지우기") else arrayOf("다른 통장으로 옮기기", "원본 알림 보기", "원본 알림 복사", "이 내역 지우기")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setItems(opts) { _, w ->
                when (opts[w]) {
                    "다른 통장으로 옮기기" -> {
                        val ids = listOf("kb") + MoneyBills.accounts(this).map { it.optString("id") }
                        val names = listOf(MoneyBills.kbName(this)) + MoneyBills.accounts(this).map { it.optString("name") }
                        val cur = e.optString("acct", "kb")
                        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                            .setTitle("어느 통장으로 옮길까요?")
                            .setItems(names.mapIndexed { k, n -> if (ids[k] == cur) "$n (지금)" else n }.toTypedArray()) { _, k ->
                                if (ids[k] != cur) {
                                    val p = JSONObject().put("acct", ids[k]).put("acctName", if (ids[k] == "kb") JSONObject.NULL else names[k])
                                    if (patch(e, p)) Toast.makeText(this, "'${names[k]}' 통장으로 옮겼어요.", Toast.LENGTH_SHORT).show()
                                    load()
                                }
                            }.show()
                    }
                    "원본 알림 보기" -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("원본 알림").setMessage(e.optString("raw")).setPositiveButton("닫기", null).show()
                    "원본 알림 복사" -> {
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("KB 알림", e.optString("raw")))
                        Toast.makeText(this, "복사했어요.", Toast.LENGTH_SHORT).show()
                    }
                    "이 내역 지우기" -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("이 내역을 지울까요? 되돌릴 수 없어요.")
                        .setPositiveButton("지우기") { _, _ ->
                            if (manual) saveManual(manual().filter { it.optString("id") != e.optString("id") })
                            else NotifyHelper.moneyDelete(this, e.optString("id"))
                            load()
                        }
                        .setNegativeButton("취소", null).show()
                }
            }.show()
    }

    // ------------------------------------------------------------------ 통장
    private fun switchAcct(id: String) {
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("curAcct", id).apply()
        filter = Filter.ALL; groupFilter = null; memoFilter = null; subFilter = null
        load()
    }

    /** 통장 추가·고치기 (a == null이면 새로) */
    private fun editAccount(a: JSONObject?) {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val nameEt = EditText(this).apply { hint = "통장 이름 (예: 군디)"; setText(a?.optString("name") ?: ""); inputType = InputType.TYPE_CLASS_TEXT }
        val matchEt = EditText(this).apply {
            hint = "계좌번호 끝자리 (예: 1234)"; setText(a?.optString("match") ?: ""); inputType = InputType.TYPE_CLASS_TEXT
        }
        val isKb = a?.optString("bank") == "kb"
        wrap.addView(txt(if (isKb) "은행: 국민은행" else "은행: 카카오뱅크", 14f, C.dim))
        wrap.addView(nameEt); wrap.addView(matchEt)
        wrap.addView(txt("카카오뱅크 알림에 이 글자가 있는 것만 이 통장으로 받아요. 끝번호 대신 알림에 보이는 통장 이름을 넣어도 되고, 쉼표로 여러 개 넣을 수 있어요. 다른 카카오뱅크 계좌 알림은 받지 않아요.", 12f, C.dim).apply { setPadding(0, dp(6), 0, 0) })
        val b = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (a == null) "통장 추가" else "통장 고치기")
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("저장", null)
            .setNegativeButton("취소", null)
        if (a != null) b.setNeutralButton("지우기") { _, _ ->
            AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setMessage("'${a.optString("name")}' 통장을 지울까요? 받아 둔 내역은 남아 있지만 보이지 않게 돼요.")
                .setPositiveButton("지우기") { _, _ ->
                    MoneyBills.saveAccounts(this, MoneyBills.accounts(this).filter { it.optString("id") != a.optString("id") })
                    switchAcct("kb")
                }.setNegativeButton("취소", null).show()
        }
        val dlg = b.show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameEt.text.toString().trim()
            val match = matchEt.text.toString().trim()
            if (name.isEmpty()) { nameEt.error = "이름을 넣어 주세요"; return@setOnClickListener }
            if (match.replace(",", "").replace(" ", "").length < 2) { matchEt.error = "끝번호나 통장 이름을 넣어 주세요"; return@setOnClickListener }
            val l = MoneyBills.accounts(this)
            val id = a?.optString("id") ?: "acc${System.currentTimeMillis()}"
            l.removeAll { it.optString("id") == id }
            l.add(JSONObject().put("id", id).put("name", name).put("bank", a?.optString("bank", "kakao") ?: "kakao").put("match", match))
            MoneyBills.saveAccounts(this, l)
            dlg.dismiss()
            switchAcct(id)
        }
    }

    // ------------------------------------------------------------------ 꼭 보낼 돈 (달마다 확인)
    private fun drawBills() {
        val bills = MoneyBills.bills(this).filter { it.optString("acct") == acct }
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.panel, dpf(18f)); setPadding(dp(14), dp(12), dp(14), dp(8))
        }
        val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(txt("꼭 보낼 돈 · 달마다", 13f, C.dim, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        head.addView(txt("+ 추가", 13f, C.accent, bold = true).apply { setPadding(dp(8), dp(2), 0, dp(2)); setOnClickListener { editBill(null) } })
        card.addView(head)
        if (bills.isEmpty()) {
            card.addView(txt("달마다 꼭 보내야 하는 돈을 넣어 두면, 이번 달에 안 보냈거나 지난달을 놓쳤을 때 빨간색으로 알려 줘요.", 13f, C.dim).apply { setPadding(0, dp(6), 0, dp(6)) })
        }
        val order = listOf(MoneyBills.State.LATE, MoneyBills.State.NOW, MoneyBills.State.PAID)
        bills.map { it to MoneyBills.status(it, allItems) }.sortedBy { order.indexOf(it.second.state) }.forEach { (b, st) ->
            val color = if (st.state == MoneyBills.State.PAID) C.green else red
            val r = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
                setPadding(dp(10), dp(9), dp(10), dp(9))
                if (st.state == MoneyBills.State.LATE) background = rounded(Color.argb(46, 248, 113, 113), dpf(12f), dp(1), red)
                else if (st.state == MoneyBills.State.NOW) background = rounded(Color.argb(22, 248, 113, 113), dpf(12f))
                setOnClickListener { billMenu(b, st) }
            }
            val left = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            left.addView(txt(b.optString("name"), 16f, if (st.state == MoneyBills.State.PAID) C.text else red, bold = true))
            left.addView(txt(won(b.optLong("amount")) + " · 달마다" +
                (b.optString("who").takeIf { it.isNotBlank() }?.let { " · $it" } ?: ""), 12f, C.dim))
            r.addView(left, LinearLayout.LayoutParams(0, -2, 1f))
            r.addView(txt(st.label, 14f, color, bold = true).apply { gravity = Gravity.END })
            card.addView(r, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(4) })
        }
        box.addView(card, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
    }

    private fun billMenu(b: JSONObject, st: MoneyBills.Status) {
        val opts = mutableListOf<String>()
        st.unpaid.forEach { opts.add("${MoneyBills.monthLabel(it)}은 보냈어요") }
        val manual = MoneyBills.paidMonths(b).sorted()
        manual.forEach { opts.add("${MoneyBills.monthLabel(it)} '보냈어요' 취소") }
        opts.add("고치기"); opts.add("지우기")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(b.optString("name"))
            .setItems(opts.toTypedArray()) { _, w ->
                val l = MoneyBills.bills(this)
                val m = l.firstOrNull { it.optString("id") == b.optString("id") } ?: return@setItems
                val o = opts[w]
                val paid = MoneyBills.paidMonths(m)
                when {
                    o.endsWith("은 보냈어요") -> {
                        st.unpaid.firstOrNull { o.startsWith(MoneyBills.monthLabel(it)) }?.let { paid.add(it) }
                        m.put("paidMonths", JSONArray(paid.sorted())); MoneyBills.saveBills(this, l); load()
                    }
                    o.endsWith("'보냈어요' 취소") -> {
                        manual.firstOrNull { o.startsWith(MoneyBills.monthLabel(it)) }?.let { paid.remove(it) }
                        m.put("paidMonths", JSONArray(paid.sorted())); MoneyBills.saveBills(this, l); load()
                    }
                    o == "고치기" -> editBill(b)
                    o == "지우기" -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("'${b.optString("name")}'을(를) 꼭 보낼 돈에서 지울까요?")
                        .setPositiveButton("지우기") { _, _ -> MoneyBills.saveBills(this, l.filter { it.optString("id") != b.optString("id") }); load() }
                        .setNegativeButton("취소", null).show()
                }
            }.show()
    }

    private fun editBill(b: JSONObject?) {
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val nameEt = EditText(this).apply { hint = "무엇 (예: DSM 회비)"; setText(b?.optString("name") ?: ""); inputType = InputType.TYPE_CLASS_TEXT }
        val amountEt = EditText(this).apply { hint = "금액 (원)"; setText(b?.optLong("amount")?.takeIf { it > 0 }?.toString() ?: ""); inputType = InputType.TYPE_CLASS_NUMBER }
        val whoEt = EditText(this).apply { hint = "받는 곳 이름 (예: 빚진자들선교회, 없어도 됨)"; setText(b?.optString("who") ?: ""); inputType = InputType.TYPE_CLASS_TEXT }
        listOf(nameEt, amountEt, whoEt).forEach { wrap.addView(it) }
        wrap.addView(txt("달마다 이 통장에서 같은 금액이 나가면(받는 곳을 넣었으면 그 이름까지 맞으면) 자동으로 '보냄 ✓'. 날짜는 상관없고, 안 보낸 채 다음 달이 되면 지난달도 '안 보냄'으로 남아요.", 12f, C.dim).apply { setPadding(0, dp(6), 0, 0) })
        val dlg = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (b == null) "꼭 보낼 돈 추가" else "꼭 보낼 돈 고치기")
            .setView(ScrollView(this).apply { addView(wrap) })
            .setPositiveButton("저장", null).setNegativeButton("취소", null).show()
        dlg.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameEt.text.toString().trim()
            val amount = amountEt.text.toString().replace(",", "").toLongOrNull()
            if (name.isEmpty()) { nameEt.error = "무엇인지 넣어 주세요"; return@setOnClickListener }
            if (amount == null || amount <= 0) { amountEt.error = "금액을 넣어 주세요"; return@setOnClickListener }
            val l = MoneyBills.bills(this)
            val id = b?.optString("id") ?: "bill${System.currentTimeMillis()}"
            val old = l.firstOrNull { it.optString("id") == id }
            l.removeAll { it.optString("id") == id }
            l.add(JSONObject().put("id", id).put("acct", b?.optString("acct") ?: acct).put("name", name)
                .put("amount", amount).put("who", whoEt.text.toString().trim())
                .put("start", old?.optString("start")?.takeIf { it.isNotBlank() } ?: MoneyBills.ymFmt.format(Date()))
                .put("paidMonths", old?.optJSONArray("paidMonths") ?: JSONArray()))
            MoneyBills.saveBills(this, l)
            dlg.dismiss(); load()
        }
    }

    // ------------------------------------------------------------------ 작은 부품
    private fun won(v: Long) = wonFmt.format(v) + "원"

    private fun chip(label: String, on: Boolean, click: () -> Unit): TextView =
        txt(label, 14f, if (on) C.bg else C.text, bold = true).apply {
            background = rounded(if (on) C.accent else C.panel, dpf(18f), if (on) 0 else dp(1), C.line)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8); topMargin = dp(4) }
            setOnClickListener { click() }
        }
}
