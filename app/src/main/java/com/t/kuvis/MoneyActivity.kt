package com.t.kuvis

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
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
 * KB 내역·메모는 도우미 앱 안에, 직접 넣은 내역은 쿠비스 안(money_manual)에 저장.
 */
class MoneyActivity : Activity() {

    companion object {
        private const val PREF = "money_manual"
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, MoneyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private enum class Filter(val label: String) { ALL("전체"), EMPTY("메모 없음"), IN("입금만"), OUT("출금만") }

    private lateinit var box: LinearLayout
    private lateinit var chips: LinearLayout
    private lateinit var listBox: LinearLayout
    private var filter = Filter.ALL
    private var query = ""
    private var items: List<JSONObject> = emptyList()
    private val wonFmt = DecimalFormat("#,###")
    private val dayFmt = SimpleDateFormat("M월 d일 (E)", Locale.KOREAN)
    private val timeFmt = SimpleDateFormat("a h:mm", Locale.KOREAN)

    private val red = Color.parseColor("#F87171")
    private val dash = Color.parseColor("#FBBF24")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = C.bg
        window.navigationBarColor = C.bg
        val scroll = ScrollView(this).apply { setBackgroundColor(C.bg); fitsSystemWindows = true }
        box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(16), dp(18), dp(32))
        }
        scroll.addView(box)
        setContentView(scroll)
    }

    override fun onResume() {
        super.onResume()
        load()
    }

    // ------------------------------------------------------------------ 읽기
    private fun manual(): MutableList<JSONObject> {
        val a = try { JSONArray(getSharedPreferences(PREF, MODE_PRIVATE).getString("list", "[]")) } catch (_: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    private fun saveManual(l: List<JSONObject>) {
        val a = JSONArray(); l.forEach { a.put(it) }
        getSharedPreferences(PREF, MODE_PRIVATE).edit().putString("list", a.toString()).apply()
    }

    private fun load() {
        val v = NotifyHelper.version(this)
        var helperErr: String? = null
        val kb: List<JSONObject> = if (v >= 2) try {
            val a = JSONArray(NotifyHelper.moneyList(this)); List(a.length()) { a.getJSONObject(it) }
        } catch (e: Exception) { helperErr = e.message ?: e.toString(); emptyList() } else emptyList()
        items = (kb + manual()).sortedByDescending { it.optLong("time") }
        draw(v, helperErr)
    }

    // ------------------------------------------------------------------ 화면
    private fun draw(helperVersion: Int, helperErr: String?) {
        box.removeAllViews()

        // 제목 줄: ₩ 돈 메모 ··· + 직접 추가
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        top.addView(txt("₩", 20f, C.bg, bold = true, gravity = Gravity.CENTER).apply {
            background = rounded(Color.parseColor("#FBBF24"), dpf(12f))
        }, LinearLayout.LayoutParams(dp(40), dp(40)).apply { rightMargin = dp(10) })
        top.addView(txt("돈 메모", 26f, bold = true), LinearLayout.LayoutParams(0, -2, 1f))
        top.addView(txt("+ 직접 추가", 14f, C.text, bold = true).apply {
            background = rounded(C.panel, dpf(18f), dp(1), C.line)
            setPadding(dp(14), dp(9), dp(14), dp(9))
            setOnClickListener { addManual() }
        })
        box.addView(top, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(14) })

        // 도우미 상태 안내
        if (helperVersion < 2 || helperErr != null) {
            val msg = when {
                helperErr != null -> "KB 내역을 못 읽었어요. 도우미 앱에서 알림 접근이 켜져 있는지 확인해 주세요."
                helperVersion == 0 -> "KB 알림을 자동으로 받으려면 '쿠비스 알림 도우미'가 필요해요."
                else -> "'쿠비스 알림 도우미'를 새 버전으로 바꿔야 KB 내역이 들어와요."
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

        // 이번 달 수입·지출
        val cal = Calendar.getInstance()
        val month = cal.get(Calendar.MONTH); val year = cal.get(Calendar.YEAR)
        var inSum = 0L; var outSum = 0L
        for (e in items) {
            if (!e.has("amount")) continue
            cal.timeInMillis = e.optLong("time")
            if (cal.get(Calendar.MONTH) != month || cal.get(Calendar.YEAR) != year) continue
            if (e.optString("dir") == "in") inSum += e.getLong("amount") else outSum += e.getLong("amount")
        }
        val sum = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = rounded(C.panel, dpf(18f)); setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        sum.addView(stat("${month + 1}월 수입", "+" + won(inSum), C.green), LinearLayout.LayoutParams(0, -2, 1f).apply { rightMargin = dp(5) })
        sum.addView(stat("${month + 1}월 지출", "−" + won(outSum), red), LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(5) })
        box.addView(sum, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })

        // 빠진 내역 경고
        val gaps = items.count { it.optBoolean("gap") }
        if (gaps > 0) {
            box.addView(txt("⚠ 잔액이 안 맞는 곳이 ${gaps}군데 있어요. 빨간 테두리 줄 바로 앞에 놓친 내역이 있을 수 있어요.", 14f, red).apply {
                background = rounded(C.panel, dpf(12f)); setPadding(dp(14), dp(12), dp(14), dp(12))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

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

        // 필터
        chips = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        box.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(chips) },
            LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(4) })

        listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(listBox)
        drawList()
    }

    private fun drawList() {
        val empty = items.count { it.has("amount") && it.optString("memo").isBlank() }
        chips.removeAllViews()
        for (f in Filter.values()) {
            val label = if (f == Filter.EMPTY && empty > 0) "${f.label} $empty" else f.label
            chips.addView(chip(label, filter == f) { filter = f; drawList() })
        }

        listBox.removeAllViews()
        if (items.isEmpty()) {
            listBox.addView(txt("아직 내역이 없어요.\n체크카드로 결제하거나 입금되면 여기에 바로 생겨요.", 15f, C.dim).apply { setPadding(0, dp(24), 0, 0) })
            return
        }
        val q = query.replace(" ", "").lowercase()
        val shown = items.filter { e ->
            when (filter) {
                Filter.ALL -> true
                Filter.EMPTY -> e.has("amount") && e.optString("memo").isBlank()
                Filter.IN -> e.has("amount") && e.optString("dir") == "in"
                Filter.OUT -> e.has("amount") && e.optString("dir") != "in"
            }
        }.filter { e ->
            q.isEmpty() || (e.optString("memo") + e.optString("place") + e.optString("raw")).replace(" ", "").lowercase().contains(q)
        }
        if (shown.isEmpty()) {
            listBox.addView(txt(if (filter == Filter.EMPTY && q.isEmpty()) "모든 내역에 메모가 있어요 ✓" else "맞는 내역이 없어요.", 15f, C.dim).apply { setPadding(0, dp(24), 0, 0) })
            return
        }
        var lastDay = ""
        for (e in shown) {
            val t = Date(e.optLong("time"))
            val day = dayFmt.format(t)
            if (day != lastDay) {
                lastDay = day
                listBox.addView(txt(day, 13f, C.dim, bold = true).apply { setPadding(dp(2), dp(16), 0, dp(6)) })
            }
            listBox.addView(row(e, timeFmt.format(t)), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })
        }
    }

    private fun row(e: JSONObject, time: String): View {
        val parsed = e.has("amount")
        val inn = e.optString("dir") == "in"
        val memo = e.optString("memo")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.panel, dpf(18f), if (e.optBoolean("gap")) dp(1) else 0, red)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        // 1줄: [출금] 시간 ········ 금액
        val l1 = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val tagText = when { !parsed -> "확인 필요"; e.optBoolean("manual") -> if (inn) "현금 입금" else "현금"; inn -> "입금"; else -> "출금" }
        val tagColor = when { !parsed -> dash; inn -> C.green; else -> red }
        l1.addView(txt(tagText, 12f, tagColor, bold = true).apply {
            background = rounded(Color.argb(40, Color.red(tagColor), Color.green(tagColor), Color.blue(tagColor)), dpf(8f))
            setPadding(dp(8), dp(3), dp(8), dp(3))
        })
        l1.addView(txt(time, 13f, C.dim).apply { setPadding(dp(8), 0, 0, 0) }, LinearLayout.LayoutParams(0, -2, 1f))
        if (parsed) l1.addView(txt((if (inn) "+" else "−") + won(e.getLong("amount")), 19f, if (inn) C.green else C.text, bold = true))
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
        } else if (memo.isBlank()) {
            // 점선 큰 버튼
            card.addView(txt("+ 메모 남기기", 15f, dash, bold = true, gravity = Gravity.CENTER).apply {
                background = GradientDrawable().apply {
                    setColor(Color.argb(18, 251, 191, 36)); cornerRadius = dpf(14f)
                    setStroke(dp(1), dash, dpf(6f), dpf(4f))
                }
                setPadding(0, dp(12), 0, dp(12))
                setOnClickListener { editMemo(e) }
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
        } else {
            card.addView(txt("✎ $memo", 15f, C.text).apply {
                background = rounded(C.bg, dpf(12f)); setPadding(dp(12), dp(10), dp(12), dp(10))
            }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(12) })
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
    private fun recentMemos() = items.map { it.optString("memo") }.filter { it.isNotBlank() }.distinct().take(8)

    private fun memoField(hintText: String, initial: String, wrap: LinearLayout): EditText {
        val et = EditText(this).apply {
            setText(initial); setSelection(text.length)
            hint = hintText; inputType = InputType.TYPE_CLASS_TEXT
        }
        wrap.addView(et)
        val recent = recentMemos()
        if (recent.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            recent.forEach { m -> row.addView(chip(m, false) { et.setText(m); et.setSelection(m.length) }) }
            wrap.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        return et
    }

    private fun editMemo(e: JSONObject) {
        val inn = e.optString("dir") == "in"
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val et = memoField(if (inn) "무슨 돈이에요?" else "어디에 썼어요?", e.optString("memo"), wrap)
        val title = (if (inn) "+" else "−") + won(e.getLong("amount")) +
            (e.optString("place").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("저장") { _, _ -> setMemo(e, et.text.toString().trim()) }
            .setNegativeButton("취소", null)
            .show()
        et.requestFocus()
    }

    private fun setMemo(e: JSONObject, memo: String) {
        if (e.optBoolean("manual")) {
            val l = manual(); l.firstOrNull { it.optString("id") == e.optString("id") }?.put("memo", memo); saveManual(l); load()
        } else if (NotifyHelper.moneyMemo(this, e.optString("id"), memo)) load()
        else Toast.makeText(this, "저장하지 못했어요.", Toast.LENGTH_SHORT).show()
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
            .setView(wrap)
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
                put("raw", "직접 추가")
            })
            saveManual(l)
            dlg.dismiss(); load()
        }
        amountEt.requestFocus()
    }

    private fun rowMenu(e: JSONObject) {
        val manual = e.optBoolean("manual")
        val opts = if (manual) arrayOf("이 내역 지우기") else arrayOf("원본 알림 보기", "원본 알림 복사", "이 내역 지우기")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setItems(opts) { _, w ->
                when (opts[w]) {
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
