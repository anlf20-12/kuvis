package com.t.kuvis

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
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
import java.util.Date
import java.util.Locale

/**
 * 돈 메모: 알림 도우미가 받아 둔 KB 입출금 내역을 보고 메모를 남기는 화면.
 * 내역·메모는 도우미 앱 안에 저장되어 있고, 여기서는 읽고 메모만 고친다.
 */
class MoneyActivity : Activity() {

    companion object {
        fun open(ctx: Context) {
            ctx.startActivity(Intent(ctx, MoneyActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private lateinit var box: LinearLayout
    private var onlyEmpty = false
    private var items: List<JSONObject> = emptyList()
    private val wonFmt = DecimalFormat("#,###")
    private val dayFmt = SimpleDateFormat("M월 d일 (E)", Locale.KOREAN)
    private val timeFmt = SimpleDateFormat("a h:mm", Locale.KOREAN)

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

    private fun load() {
        val v = NotifyHelper.version(this)
        if (v < 2) { drawSetup(v); return }
        items = try {
            val a = JSONArray(NotifyHelper.moneyList(this))
            List(a.length()) { a.getJSONObject(it) }
        } catch (e: Exception) {
            drawError(e.message ?: e.toString()); return
        }
        draw()
    }

    // ------------------------------------------------------------------ 화면
    private fun header(sub: String? = null) {
        box.removeAllViews()
        box.addView(txt("돈 메모", 26f, bold = true))
        if (sub != null) box.addView(txt(sub, 14f, C.dim).apply { setPadding(0, dp(4), 0, dp(12)) })
    }

    private fun drawSetup(v: Int) {
        header()
        val msg = if (v == 0)
            "KB 알림을 받으려면 '쿠비스 알림 도우미'가 필요해요.\n\n아직 설치되어 있지 않거나, 알림 접근이 꺼져 있어요."
        else
            "'쿠비스 알림 도우미'를 새 버전으로 바꿔야 해요.\n\n새 도우미에 KB 입출금 알림 받기와 메모 알림이 들어 있어요."
        box.addView(txt(msg, 16f).apply { setPadding(0, dp(16), 0, dp(16)) })
        box.addView(button("도우미 열기") {
            packageManager.getLaunchIntentForPackage(NotifyHelper.PKG)?.let { startActivity(it) }
                ?: Toast.makeText(this, "도우미 앱이 아직 없어요.", Toast.LENGTH_SHORT).show()
        })
    }

    private fun drawError(m: String) {
        header()
        box.addView(txt("내역을 못 읽었어요.\n$m", 15f, C.err).apply { setPadding(0, dp(16), 0, 0) })
        box.addView(button("도우미 열기 (알림 접근 확인)") {
            packageManager.getLaunchIntentForPackage(NotifyHelper.PKG)?.let { startActivity(it) }
        })
    }

    private fun draw() {
        val money = items.filter { it.has("amount") }
        val empty = money.count { it.optString("memo").isBlank() }
        val gaps = money.count { it.optBoolean("gap") }
        header(if (money.isEmpty()) null else if (empty == 0) "모든 내역에 메모가 있어요 ✓" else "메모 없는 내역 ${empty}건")

        if (gaps > 0) {
            box.addView(txt("⚠ 잔액이 안 맞는 곳이 ${gaps}군데 있어요. 그 사이에 놓친 내역이 있을 수 있어요 (표시된 줄 바로 앞).", 14f, C.sun).apply {
                background = rounded(C.panel, dpf(12f)); setPadding(dp(14), dp(12), dp(14), dp(12))
            }, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(12) })
        }

        // 전체 / 메모 없음
        val tabs = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        tabs.addView(chip("전체", !onlyEmpty) { onlyEmpty = false; draw() })
        tabs.addView(chip("메모 없음 $empty", onlyEmpty) { onlyEmpty = true; draw() })
        box.addView(tabs, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(8) })

        if (items.isEmpty()) {
            box.addView(txt("아직 받은 내역이 없어요.\n체크카드로 결제하거나 입금되면 여기에 바로 생겨요.", 15f, C.dim).apply { setPadding(0, dp(24), 0, 0) })
            return
        }

        val shown = if (onlyEmpty) money.filter { it.optString("memo").isBlank() } else items
        var lastDay = ""
        for (e in shown) {
            val t = Date(e.optLong("time"))
            val day = dayFmt.format(t)
            if (day != lastDay) {
                lastDay = day
                box.addView(txt(day, 13f, C.dim, bold = true).apply { setPadding(dp(2), dp(14), 0, dp(6)) })
            }
            box.addView(row(e, timeFmt.format(t)), LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(6) })
        }
    }

    private fun row(e: JSONObject, time: String): View {
        val parsed = e.has("amount")
        val inn = e.optString("dir") == "in"
        val memo = e.optString("memo")
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(C.panel, dpf(14f), if (e.optBoolean("gap")) dp(1) else 0, C.sun)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val top = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val place = e.optString("place").ifBlank { if (parsed) (if (inn) "입금" else "출금") else "읽지 못한 알림" }
        top.addView(txt(place, 16f, bold = true).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
        if (parsed) top.addView(txt((if (inn) "+" else "−") + wonFmt.format(e.getLong("amount")) + "원", 17f,
            if (inn) C.green else C.text, bold = true))
        card.addView(top)

        val sub = buildString {
            append(time)
            if (e.has("balance")) append(" · 잔액 ").append(wonFmt.format(e.getLong("balance"))).append("원")
        }
        card.addView(txt(sub, 12f, C.dim).apply { setPadding(0, dp(2), 0, 0) })

        if (!parsed) {
            card.addView(txt(e.optString("raw"), 13f, C.dim).apply { setPadding(0, dp(6), 0, 0) })
        } else {
            card.addView(txt(if (memo.isBlank()) "✎ 메모 남기기" else memo, 15f,
                if (memo.isBlank()) C.accent else C.text).apply {
                setPadding(0, dp(8), 0, 0)
                if (memo.isBlank()) typeface = Typeface.DEFAULT_BOLD
            })
        }
        card.setOnClickListener { if (parsed) editMemo(e) else rowMenu(e) }
        card.setOnLongClickListener { rowMenu(e); true }
        return card
    }

    // ------------------------------------------------------------------ 메모 쓰기
    private fun editMemo(e: JSONObject) {
        val inn = e.optString("dir") == "in"
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(8), dp(20), 0) }
        val et = EditText(this).apply {
            setText(e.optString("memo")); setSelection(text.length)
            hint = if (inn) "무슨 돈이에요?" else "어디에 썼어요?"
            inputType = InputType.TYPE_CLASS_TEXT
        }
        wrap.addView(et)
        // 최근에 쓴 메모를 눌러서 바로 넣기
        val recent = items.map { it.optString("memo") }.filter { it.isNotBlank() }.distinct().take(8)
        if (recent.isNotEmpty()) {
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            recent.forEach { m -> row.addView(chip(m, false) { et.setText(m); et.setSelection(m.length) }) }
            wrap.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) },
                LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }
        val title = (if (inn) "+" else "−") + wonFmt.format(e.getLong("amount")) + "원" +
            (e.optString("place").takeIf { it.isNotBlank() }?.let { " · $it" } ?: "")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(title)
            .setView(wrap)
            .setPositiveButton("저장") { _, _ ->
                if (NotifyHelper.moneyMemo(this, e.optString("id"), et.text.toString())) load()
                else Toast.makeText(this, "저장하지 못했어요.", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("취소", null)
            .show()
        et.requestFocus()
    }

    private fun rowMenu(e: JSONObject) {
        val opts = arrayOf("원본 알림 보기", "원본 알림 복사", "이 내역 지우기")
        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setItems(opts) { _, w ->
                when (w) {
                    0 -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("원본 알림").setMessage(e.optString("raw")).setPositiveButton("닫기", null).show()
                    1 -> {
                        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("KB 알림", e.optString("raw")))
                        Toast.makeText(this, "복사했어요.", Toast.LENGTH_SHORT).show()
                    }
                    2 -> AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("이 내역을 지울까요? 되돌릴 수 없어요.")
                        .setPositiveButton("지우기") { _, _ -> NotifyHelper.moneyDelete(this, e.optString("id")); load() }
                        .setNegativeButton("취소", null).show()
                }
            }.show()
    }

    // ------------------------------------------------------------------ 작은 부품
    private fun chip(label: String, on: Boolean, click: () -> Unit): TextView =
        txt(label, 14f, if (on) C.bg else C.text, bold = on).apply {
            background = rounded(if (on) C.accent else C.panel, dpf(16f))
            setPadding(dp(14), dp(7), dp(14), dp(7))
            layoutParams = LinearLayout.LayoutParams(-2, -2).apply { rightMargin = dp(8) }
            setOnClickListener { click() }
        }

    private fun button(label: String, click: () -> Unit): TextView =
        txt(label, 16f, C.bg, bold = true, gravity = Gravity.CENTER).apply {
            background = rounded(C.accent, dpf(14f))
            setPadding(dp(16), dp(14), dp(16), dp(14))
            setOnClickListener { click() }
        }
}
