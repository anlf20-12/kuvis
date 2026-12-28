package com.t.kuvis

import android.app.Activity
import android.app.AlertDialog
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.os.Build
import android.provider.MediaStore
import android.view.Gravity
import android.view.View
import android.widget.GridLayout
import android.widget.LinearLayout
import android.widget.Toast
import org.json.JSONObject
import java.text.DecimalFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * 가계부 맨 아래 '한눈에 보기' (T 2026-12-27): 지금 고른 통장 기준
 * ① 지난달과 비교 한 줄 ② 달별 수입·지출 막대(최근 6달) ③ 이번 달 메모별 지출 비율 ④ 달력(날마다 쓴 돈)
 * + 내려받기(엑셀에서 열리는 .csv). 맡은 돈은 합계에서 뺌(위 수입·지출 칸과 같게).
 */
object MoneyReport {
    private val red = Color.parseColor("#F87171")
    private val wonFmt = DecimalFormat("#,###")
    private fun won(v: Long) = wonFmt.format(v) + "원"
    /** 막대·달력에 쓰는 짧은 숫자: 12.3만, 8천 */
    private fun short(v: Long): String = when {
        v >= 100_000_000 -> String.format(Locale.KOREAN, "%.1f억", v / 1e8)
        v >= 10_000 -> (if (v >= 1_000_000) "${v / 10_000}" else String.format(Locale.KOREAN, "%.1f", v / 1e4).removeSuffix(".0")) + "만"
        v >= 1_000 -> "${v / 1_000}천"
        else -> "$v"
    }

    private fun counted(e: JSONObject) = e.has("amount") && e.optString("group").isBlank()
    private fun ym(t: Long): Int { val c = Calendar.getInstance().apply { timeInMillis = t }; return c.get(Calendar.YEAR) * 12 + c.get(Calendar.MONTH) }

    private var calYm = -1   // 달력에서 보는 달 (년*12+월)

    fun build(a: Activity, items: List<JSONObject>, acctName: String, onCat: (String, String) -> Unit): View {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(8), 0, 0) }
        box.addView(a.txt("한눈에 보기 · $acctName", 18f, bold = true).apply { setPadding(a.dp(2), 0, 0, a.dp(8)) })
        val now = Calendar.getInstance(); val thisYm = now.get(Calendar.YEAR) * 12 + now.get(Calendar.MONTH)
        val c = items.filter { counted(it) }
        fun sum(ymv: Int, dir: String) = c.filter { ym(it.optLong("time")) == ymv && (it.optString("dir") == "in") == (dir == "in") }.sumOf { it.optLong("amount") }

        // ① 지난달과 비교
        val outNow = sum(thisYm, "out"); val outPrev = sum(thisYm - 1, "out")
        val d = outNow - outPrev
        val cmp = when {
            outPrev == 0L && outNow == 0L -> "이번 달도 지난달도 나간 돈이 없어요."
            d > 0 -> "이번 달 지출 ${won(outNow)} · 지난달보다 ${won(d)} 많아요"
            d < 0 -> "이번 달 지출 ${won(outNow)} · 지난달보다 ${won(-d)} 적어요"
            else -> "이번 달 지출 ${won(outNow)} · 지난달과 같아요"
        }
        box.addView(panel(a).apply { addView(a.txt(cmp, 14.5f, if (d > 0) red else C.text, bold = true)) }, gap(a))

        // ② 달별 수입·지출 막대
        val months = (5 downTo 0).map { thisYm - it }
        val bars = months.map { Triple(it, sum(it, "in"), sum(it, "out")) }
        box.addView(panel(a).apply {
            addView(a.txt("달별 수입·지출 (최근 6달)", 13f, C.dim, bold = true).apply { setPadding(0, 0, 0, a.dp(6)) })
            addView(BarsView(a, bars), LinearLayout.LayoutParams(-1, a.dp(170)))
            addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER
                addView(a.txt("■ 수입  ", 12f, C.green)); addView(a.txt("■ 지출", 12f, red))
            })
        }, gap(a))

        // ③ 이번 달 분류별 지출·수입 — 줄을 누르면 그 분류 내역이 작은 창으로 (T 2026-12-28)
        val colorsOut = intArrayOf(Color.parseColor("#F87171"), Color.parseColor("#FBBF24"), Color.parseColor("#60A5FA"),
            Color.parseColor("#A78BFA"), Color.parseColor("#34D399"), Color.parseColor("#F472B6"), Color.parseColor("#94A3B8"))
        val colorsIn = intArrayOf(Color.parseColor("#22C55E"), Color.parseColor("#2DD4BF"), Color.parseColor("#38BDF8"),
            Color.parseColor("#A3E635"), Color.parseColor("#FACC15"), Color.parseColor("#818CF8"), Color.parseColor("#94A3B8"))
        for (inn in listOf(false, true)) {
            val byMemo = c.filter { ym(it.optLong("time")) == thisYm && (it.optString("dir") == "in") == inn }
                .groupBy { it.optString("memo").trim().ifBlank { "메모 없음" } }
                .mapValues { (_, l) -> l.sumOf { it.optLong("amount") } }
                .entries.sortedByDescending { it.value }
            box.addView(panel(a).apply {
                addView(a.txt("${now.get(Calendar.MONTH) + 1}월 " + (if (inn) "어디서 들어왔나 (분류별 수입)" else "어디에 썼나 (분류별 지출)"), 13f, C.dim, bold = true).apply { setPadding(0, 0, 0, a.dp(6)) })
                if (byMemo.isEmpty()) addView(a.txt(if (inn) "이번 달 들어온 돈이 없어요." else "이번 달 나간 돈이 없어요.", 13f, C.dim))
                val total = byMemo.sumOf { it.value }.coerceAtLeast(1)
                val colors = if (inn) colorsIn else colorsOut
                byMemo.forEachIndexed { i, (m, v) ->
                    val pct = (v * 100.0 / total)
                    addView(LinearLayout(a).apply {
                        orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(6), 0, a.dp(6))
                        addView(LinearLayout(a).apply {
                            addView(a.txt(m, 14f).apply { maxLines = 1 }, LinearLayout.LayoutParams(0, -2, 1f))
                            addView(a.txt("${won(v)} · ${String.format(Locale.KOREAN, "%.0f", pct)}%  ›", 13f, C.dim))
                        })
                        addView(ShareBar(a, (pct / 100).toFloat(), colors[minOf(i, colors.size - 1)]), LinearLayout.LayoutParams(-1, a.dp(8)).apply { topMargin = a.dp(3) })
                        setOnClickListener { onCat(if (inn) "in" else "out", m) }
                    })
                }
            }, gap(a))
        }

        return box
    }

    /** 달력 화면 — 날마다 나간 돈·들어온 돈, 쓴 날을 누르면 내역의 그날로 */
    fun buildCalendar(a: Activity, items: List<JSONObject>, acctName: String, onDay: (Long) -> Unit): View {
        val box = LinearLayout(a).apply { orientation = LinearLayout.VERTICAL; setPadding(0, a.dp(8), 0, 0) }
        box.addView(a.txt("달력 · $acctName", 18f, bold = true).apply { setPadding(a.dp(2), 0, 0, a.dp(8)) })
        val now = Calendar.getInstance(); val thisYm = now.get(Calendar.YEAR) * 12 + now.get(Calendar.MONTH)
        val c = items.filter { counted(it) }
        if (calYm < 0) calYm = thisYm
        val calBox = panel(a)
        fun drawCal() {
            calBox.removeAllViews()
            val y = calYm / 12; val m = calYm % 12
            calBox.addView(LinearLayout(a).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(a.txt("‹", 22f, C.text, bold = true).apply { setPadding(a.dp(8), 0, a.dp(16), 0); setOnClickListener { calYm--; drawCal() } })
                addView(a.txt("${y}년 ${m + 1}월 달력", 14f, bold = true, gravity = Gravity.CENTER), LinearLayout.LayoutParams(0, -2, 1f))
                addView(a.txt("›", 22f, C.text, bold = true).apply { setPadding(a.dp(16), 0, a.dp(8), 0); setOnClickListener { calYm++; drawCal() } })
            })
            val grid = GridLayout(a).apply { columnCount = 7 }
            listOf("일", "월", "화", "수", "목", "금", "토").forEachIndexed { i, w ->
                grid.addView(a.txt(w, 11f, when (i) { 0 -> C.sun; 6 -> C.sat; else -> C.dim }, gravity = Gravity.CENTER), cell(a))
            }
            val first = Calendar.getInstance().apply { set(y, m, 1, 0, 0, 0); set(Calendar.MILLISECOND, 0) }
            val lead = first.get(Calendar.DAY_OF_WEEK) - 1
            val days = first.getActualMaximum(Calendar.DAY_OF_MONTH)
            val inDay = LongArray(32); val outDay = LongArray(32)
            val cc = Calendar.getInstance()
            for (e in c) {
                if (ym(e.optLong("time")) != calYm) continue
                cc.timeInMillis = e.optLong("time"); val dd = cc.get(Calendar.DAY_OF_MONTH)
                if (e.optString("dir") == "in") inDay[dd] += e.optLong("amount") else outDay[dd] += e.optLong("amount")
            }
            repeat(lead) { grid.addView(View(a), cell(a)) }
            for (dd in 1..days) {
                val cellV = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL
                    setPadding(0, a.dp(4), 0, a.dp(4))
                    val dow = (lead + dd - 1) % 7
                    addView(a.txt("$dd", 12f, when (dow) { 0 -> C.sun; 6 -> C.sat; else -> C.text }, gravity = Gravity.CENTER))
                    addView(a.txt(if (outDay[dd] > 0) "−" + short(outDay[dd]) else " ", 9.5f, red, gravity = Gravity.CENTER).apply { maxLines = 1 })
                    addView(a.txt(if (inDay[dd] > 0) "+" + short(inDay[dd]) else " ", 9.5f, C.green, gravity = Gravity.CENTER).apply { maxLines = 1 })
                    if (inDay[dd] > 0 || outDay[dd] > 0) {
                        val t = Calendar.getInstance().apply { set(y, m, dd, 0, 0, 0); set(Calendar.MILLISECOND, 0) }.timeInMillis
                        setOnClickListener { onDay(t) }
                    }
                }
                grid.addView(cellV, cell(a))
            }
            calBox.addView(grid, LinearLayout.LayoutParams(-1, -2).apply { topMargin = a.dp(6) })
            calBox.addView(a.txt("쓴 날을 누르면 그날 내역이 떠요", 11.5f, C.dim, gravity = Gravity.CENTER).apply { setPadding(0, a.dp(6), 0, 0) },
                LinearLayout.LayoutParams(-1, -2))
        }
        drawCal()
        box.addView(calBox, gap(a))
        return box
    }

    fun exportDialog(a: Activity, items: List<JSONObject>, acctName: String) {
        val now = Calendar.getInstance(); val thisYm = now.get(Calendar.YEAR) * 12 + now.get(Calendar.MONTH)
        val y = now.get(Calendar.YEAR)
        val opts = arrayOf("이번 달", "지난달", "${y}년 전체", "모든 내역")
        AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("$acctName 내역 내려받기")
            .setItems(opts) { _, w ->
                val pick = items.filter { it.has("amount") }.filter {
                    val v = ym(it.optLong("time"))
                    when (w) { 0 -> v == thisYm; 1 -> v == thisYm - 1; 2 -> v / 12 == y; else -> true }
                }.sortedBy { it.optLong("time") }
                if (pick.isEmpty()) { Toast.makeText(a, "그 기간엔 내역이 없어요.", Toast.LENGTH_SHORT).show(); return@setItems }
                val label = when (w) { 0 -> "${now.get(Calendar.MONTH) + 1}월"; 1 -> "${(thisYm - 1) % 12 + 1}월"; 2 -> "${y}년"; else -> "전체" }
                save(a, pick, "가계부_${acctName}_$label")
            }.show()
    }

    private fun csv(s: String) = "\"" + s.replace("\"", "\"\"") + "\""

    private fun save(a: Activity, list: List<JSONObject>, name: String) {
        val df = SimpleDateFormat("yyyy-MM-dd", Locale.KOREAN); val tf = SimpleDateFormat("HH:mm", Locale.KOREAN)
        val sb = StringBuilder("\uFEFF날짜,시간,구분,금액,사용처,분류,세부,맡은 돈,잔액\r\n")
        for (e in list) {
            val t = Date(e.optLong("time"))
            sb.append(listOf(df.format(t), tf.format(t), if (e.optString("dir") == "in") "입금" else "출금",
                e.optLong("amount").toString(), csv(e.optString("place")), csv(e.optString("memo")), csv(e.optString("sub")), csv(e.optString("group")),
                if (e.has("balance")) e.optLong("balance").toString() else "").joinToString(",")).append("\r\n")
        }
        val stamp = SimpleDateFormat("MMdd_HHmm", Locale.KOREAN).format(Date())
        val file = "${name}_$stamp.csv"
        try {
            val uri = if (Build.VERSION.SDK_INT >= 29) {
                val cv = ContentValues().apply {
                    put(MediaStore.Downloads.DISPLAY_NAME, file); put(MediaStore.Downloads.MIME_TYPE, "text/csv")
                    put(MediaStore.Downloads.RELATIVE_PATH, "Download/가계부")
                }
                a.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv)
            } else null
            if (uri == null) { Toast.makeText(a, "이 휴대폰에선 저장할 수 없어요.", Toast.LENGTH_LONG).show(); return }
            a.contentResolver.openOutputStream(uri)?.use { it.write(sb.toString().toByteArray(Charsets.UTF_8)) }
            AlertDialog.Builder(a, android.R.style.Theme_DeviceDefault_Dialog_Alert).setTitle("저장했어요")
                .setMessage("내 파일 > 다운로드 > 가계부 폴더에 '$file'로 저장했어요. 엑셀에서 열려요. (${list.size}건)")
                .setPositiveButton("보내기") { _, _ ->
                    a.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
                        type = "text/csv"; putExtra(Intent.EXTRA_STREAM, uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }, "가계부 보내기"))
                }.setNegativeButton("닫기", null).show()
        } catch (ex: Exception) {
            Toast.makeText(a, "저장하지 못했어요: ${ex.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun panel(a: Context) = LinearLayout(a).apply {
        orientation = LinearLayout.VERTICAL; background = rounded(C.panel, a.dpf(18f)); setPadding(a.dp(14), a.dp(12), a.dp(14), a.dp(12))
    }
    private fun gap(a: Context) = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = a.dp(10) }
    private fun cell(a: Context) = GridLayout.LayoutParams(GridLayout.spec(GridLayout.UNDEFINED), GridLayout.spec(GridLayout.UNDEFINED, 1f)).apply { width = 0 }

    private class ShareBar(ctx: Context, val frac: Float, val color: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(cv: Canvas) {
            val r = height / 2f
            p.color = C.line; cv.drawRoundRect(RectF(0f, 0f, width.toFloat(), height.toFloat()), r, r, p)
            p.color = color; cv.drawRoundRect(RectF(0f, 0f, maxOf(height.toFloat(), width * frac.coerceIn(0f, 1f)), height.toFloat()), r, r, p)
        }
    }

    private class BarsView(ctx: Context, val bars: List<Triple<Int, Long, Long>>) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        private val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        override fun onDraw(cv: Canvas) {
            val d = resources.displayMetrics.density
            val labelH = 18 * d; val valH = 14 * d
            val top = valH; val bottom = height - labelH
            val max = bars.maxOf { maxOf(it.second, it.third) }.coerceAtLeast(1)
            val slot = width / bars.size.toFloat(); val bw = minOf(slot * 0.3f, 18 * d)
            bars.forEachIndexed { i, (ymv, inn, out) ->
                val cx = slot * i + slot / 2
                for ((k, v) in listOf(inn, out).withIndex()) {
                    val x = if (k == 0) cx - bw - 1.5f * d else cx + 1.5f * d
                    val h = (bottom - top) * v / max
                    p.color = if (k == 0) C.green else Color.parseColor("#F87171")
                    if (v > 0) cv.drawRoundRect(RectF(x, bottom - h, x + bw, bottom), 3 * d, 3 * d, p)
                    if (v > 0) { tp.color = C.dim; tp.textSize = 9 * d; cv.drawText(short(v), x + bw / 2, bottom - h - 3 * d, tp) }
                }
                tp.color = C.text; tp.textSize = 11.5f * d
                cv.drawText("${ymv % 12 + 1}월", cx, height - 4 * d, tp)
            }
        }
    }
}
