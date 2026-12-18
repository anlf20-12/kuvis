package com.t.kuvis

import android.Manifest
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.content.ContentUris
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.provider.CalendarContract
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT

/** 페이지 공통: 위아래 스크롤 + 카드 만들기 */
abstract class Page(val home: HomeActivity) : ScrollView(home) {
    val body = LinearLayout(home).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(home.dp(2), home.dp(2), home.dp(2), home.dp(8))
    }

    init {
        isVerticalScrollBarEnabled = false
        isFillViewport = true
        addView(body, LayoutParams(MATCH, WRAP))
    }

    abstract fun refresh()

    /** false면 스스로 스크롤하지 않음 (3번 장처럼 바깥 스크롤 안에 넣을 때) */
    var scrollable = true
    override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean = scrollable && super.onInterceptTouchEvent(ev)
    @android.annotation.SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: android.view.MotionEvent): Boolean = scrollable && super.onTouchEvent(ev)

    protected fun card(): LinearLayout = LinearLayout(home).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(C.card, home.dpf(22f))
        setPadding(home.dp(16), home.dp(14), home.dp(16), home.dp(14))
    }

    protected fun lp(top: Int = 12) = LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = home.dp(top) }

    protected fun iconBtn(label: String, onClick: () -> Unit) = TextView(home).apply {
        text = label; textSize = 20f; setTextColor(C.text); gravity = Gravity.CENTER
        setPadding(home.dp(10), home.dp(2), home.dp(10), home.dp(2))
        setOnClickListener { onClick() }
    }
}

// =========================================================================
// 왼쪽: 달력
class CalendarPage(home: HomeActivity) : Page(home) {

    private data class Ev(
        val id: Long, val title: String, val begin: Long, val end: Long,
        val allDay: Boolean, val location: String?, val color: Int,
        val holiday: Boolean = false, val recurring: Boolean = false
    ) {
        val zone: ZoneId get() = if (allDay) ZoneOffset.UTC else ZoneId.systemDefault()
        val startDate: LocalDate get() = Instant.ofEpochMilli(begin).atZone(zone).toLocalDate()
        /** 끝 날짜(포함) */
        val endDate: LocalDate get() {
            val e = Instant.ofEpochMilli(maxOf(begin, end - 1)).atZone(zone).toLocalDate()
            return if (e.isBefore(startDate)) startDate else e
        }
    }

    // 일정 색은 구글 캘린더(휴대폰 캘린더)에 정해진 색을 그대로 씀 — T가 교회·공동체·개인 캘린더/색을 거기서 고름

    /** 휴대폰 캘린더 계정들을 바로 동기화 (구글 등). 몇 초 뒤 다시 그림 */
    private fun syncNow() {
        try {
            val seen = HashSet<String>()
            home.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
                arrayOf(CalendarContract.Calendars.ACCOUNT_NAME, CalendarContract.Calendars.ACCOUNT_TYPE), null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val name = c.getString(0) ?: continue; val type = c.getString(1) ?: continue
                    if (type == CalendarContract.ACCOUNT_TYPE_LOCAL || !seen.add("$type/$name")) continue
                    val b = android.os.Bundle().apply {
                        putBoolean(android.content.ContentResolver.SYNC_EXTRAS_MANUAL, true)
                        putBoolean(android.content.ContentResolver.SYNC_EXTRAS_EXPEDITED, true)
                    }
                    try { android.content.ContentResolver.requestSync(android.accounts.Account(name, type), CalendarContract.AUTHORITY, b) } catch (_: Exception) {}
                }
            }
        } catch (_: Exception) {}
        syncing = true; refresh()
        ui.postDelayed({ refresh() }, 3000)
        ui.postDelayed({ syncing = false; refresh() }, 12000)
    }

    // 캘린더가 바뀌면(동기화로 새 일정이 들어오면) 바로 다시 그림 — 버튼 누르고 기다리지 않게 (T 2026-12-11 '동기화 느림')
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var syncing = false
    private val redraw = Runnable { try { refresh() } catch (_: Exception) {} }
    private val calObserver = object : android.database.ContentObserver(ui) {
        override fun onChange(selfChange: Boolean) { ui.removeCallbacks(redraw); ui.postDelayed(redraw, 400) }
    }
    init {
        try { home.contentResolver.registerContentObserver(CalendarContract.Events.CONTENT_URI, true, calObserver) } catch (_: Exception) {}
    }
    private var ym: YearMonth = YearMonth.now()
    private var selected: LocalDate = LocalDate.now()
    private var events: List<Ev> = emptyList()

    override fun refresh() {
        body.removeAllViews()
        val c = card()
        body.addView(c, lp(4))

        // 머리줄
        val head = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        head.addView(iconBtn("‹") { ym = ym.minusMonths(1); refresh() })
        head.addView(home.txt("${ym.year}년 ${ym.monthValue}월", 20f, C.text, bold = true).apply {
            setOnLongClickListener { showHidden(); true }
        })
        head.addView(iconBtn("›") { ym = ym.plusMonths(1); refresh() })
        head.addView(View(home), LinearLayout.LayoutParams(0, 1, 1f))
        head.addView(home.txt("오늘", 15f, C.text).apply {
            setPadding(home.dp(10), home.dp(6), home.dp(10), home.dp(6))
            setOnClickListener { ym = YearMonth.now(); selected = LocalDate.now(); refresh() }
        })
        head.addView(iconBtn("+") { addEvent() })
        c.addView(head)

        if (home.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) {
            c.addView(home.txt("캘린더를 보려면 권한이 필요해요.", 14f, C.dim).apply { setPadding(0, home.dp(16), 0, home.dp(8)) })
            c.addView(Button(home).apply {
                text = "권한 허용"; isAllCaps = false
                setOnClickListener { home.askPermissions() }
            })
            return
        }

        // 요일
        val week = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, home.dp(10), 0, home.dp(4)) }
        listOf("일", "월", "화", "수", "목", "금", "토").forEachIndexed { i, d ->
            week.addView(home.txt(d, 14f, when (i) { 0 -> C.sun; 6 -> C.sat; else -> C.dim }, gravity = Gravity.CENTER),
                LinearLayout.LayoutParams(0, WRAP, 1f))
        }
        c.addView(week)

        // 이번 달 칸들 (일요일 시작, 6주)
        val first = ym.atDay(1)
        val gridStart = first.minusDays((first.dayOfWeek.value % 7).toLong())
        events = loadEvents(gridStart, gridStart.plusDays(42))
        val today = LocalDate.now()
        for (w in 0 until 6) c.addView(weekRow(gridStart.plusDays((w * 7).toLong()), today), LinearLayout.LayoutParams(MATCH, home.dp(86)))

        // 고른 날 일정
        val list = card()
        body.addView(list, lp())
        val f = DateTimeFormatter.ofPattern("M월 d일 EEEE", Locale.KOREAN)
        // 날짜 줄 오른쪽에 작은 '동기화' 버튼 (T: 오늘 버튼과 따로)
        val dayHead = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        dayHead.addView(home.txt(selected.format(f), 16f, C.text, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        dayHead.addView(home.txt(if (syncing) "⟳ 받는 중…" else "⟳ 동기화", 12.5f, if (syncing) C.text else C.dim).apply {
            setPadding(home.dp(10), home.dp(4), home.dp(10), home.dp(4))
            background = rounded(Color.argb(40, 255, 255, 255), home.dpf(10f))
            setOnClickListener {
                if (!syncing) syncNow()
            }
        })
        list.addView(dayHead)
        val dayEvents = events.filter { !selected.isBefore(it.startDate) && !selected.isAfter(it.endDate) }
            .sortedWith(compareBy<Ev> { !it.allDay }.thenBy { it.begin })
        val tf = DateTimeFormatter.ofPattern("a h:mm", Locale.KOREAN)
        for (e in dayEvents) {
            val time = if (e.allDay) "종일" else
                Instant.ofEpochMilli(e.begin).atZone(ZoneId.systemDefault()).format(tf) + " ~ " +
                        Instant.ofEpochMilli(e.end).atZone(ZoneId.systemDefault()).format(tf)
            val row = LinearLayout(home).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, home.dp(10), 0, 0)
                setOnClickListener {
                    home.safeStart(Intent(Intent.ACTION_VIEW, ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, e.id)))
                }
                // 꾹 누르면 쿠비스 달력에서 숨기기 (공휴일처럼 캘린더 앱에서 못 지우는 것도)
                setOnLongClickListener { askHide(e); true }
            }
            row.addView(View(home).apply { background = rounded(e.color, home.dpf(2f)) },
                LinearLayout.LayoutParams(home.dp(4), MATCH).apply { rightMargin = home.dp(10) })
            val col = LinearLayout(home).apply { orientation = LinearLayout.VERTICAL }
            col.addView(home.txt(e.title, 15f, C.text))
            col.addView(home.txt(time + (e.location?.let { "  ·  $it" } ?: ""), 12f, C.dim))
            row.addView(col)
            list.addView(row)
        }
    }

    /** 한 주: 아래는 날짜 칸(누르면 선택), 위에는 일정 막대. 여러 날 이어지는 일정은 한 막대로 이어 그림 */
    private fun weekRow(d0: LocalDate, today: LocalDate): View {
        val d6 = d0.plusDays(6)
        val frame = FrameLayout(home)
        val days = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in 0 until 7) days.addView(dayCell(d0.plusDays(d.toLong()), d, today), LinearLayout.LayoutParams(0, MATCH, 1f))
        frame.addView(days, FrameLayout.LayoutParams(MATCH, MATCH))

        // 이 주에 걸친 일정 → 칸(줄) 배정
        data class Seg(val e: Ev, val from: Int, val to: Int)
        val segs = events.filter { !it.endDate.isBefore(d0) && !it.startDate.isAfter(d6) }.map {
            val a = if (it.startDate.isBefore(d0)) 0 else (it.startDate.toEpochDay() - d0.toEpochDay()).toInt()
            val b = if (it.endDate.isAfter(d6)) 6 else (it.endDate.toEpochDay() - d0.toEpochDay()).toInt()
            Seg(it, a, b)
        }.sortedWith(compareBy<Seg> { -(it.to - it.from) }.thenBy { it.from }.thenBy { !it.e.allDay }.thenBy { it.e.begin })
        // 이름이 길면 두 줄 막대(높이 30dp), 아니면 한 줄(17dp). 칸 높이 안에 들어가는 만큼만 줄을 쌓음
        // 칸 너비: 화면 양옆 여백 + 달력 카드 안쪽 여백(16dp×2) 등을 빼고 7로 나눔 (전에는 여백을 작게 잡아 '준상 결혼'처럼 조금 긴 이름이 한 줄로 잘못 판단됨)
        val cellW = (home.resources.displayMetrics.widthPixels - home.dp(64)) / 7f
        val tp = android.graphics.Paint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 11.5f, home.resources.displayMetrics) }
        // 조금이라도 넘치면 두 줄로 (T: 짧아도 안 들어가면 내려가게)
        // 막대 안 글씨 자리 (양옆 여백 1dp + 안쪽 2dp·1dp)
        fun avail(sg: Seg) = cellW * (sg.to - sg.from + 1) - home.dp(5)
        // 조금(15%까지) 넘치는 건 글씨를 살짝 줄여 한 줄로 (T: '준상 결혼'처럼 두 글자 띄고 두 글자까지는 한 줄), 그보다 길면 두 줄
        fun twoLine(sg: Seg) = tp.measureText(sg.e.title) > avail(sg) * 1.15f
        // 높이는 실제 글자 크기(휴대폰 글꼴 크기 설정 포함)로 잼 — 두 줄 글자가 잘리지 않게 (단위: px)
        val fs = tp.fontSpacing
        val H1 = maxOf(home.dp(17), kotlin.math.ceil(fs).toInt() + home.dp(2))
        val H2 = kotlin.math.ceil(fs * 1.95f).toInt() + home.dp(3)
        val GAP = home.dp(2); val BUDGET = home.dp(58)
        // 날짜 칸마다 쌓기 (T 2026-12-11): 각 일정은 자기가 걸친 날들 중 가장 많이 찬 높이 바로 아래에 붙음.
        // 옆 날짜에 두 줄 막대가 있어도 내 칸에 빈 줄이 생기지 않음.
        // 1) 모두 한 줄 높이로 놓아 보고 들어가는 것만 고름 — 일정이 빠지지 않는 게 우선
        data class Put(val sg: Seg, val top: Int, val h: Int)
        fun place(list: List<Seg>, height: (Seg) -> Int): Pair<List<Put>, List<Seg>> {
            val fill = IntArray(7)
            val out = mutableListOf<Put>(); val miss = mutableListOf<Seg>()
            for (sg in list) {
                val top = (sg.from..sg.to).maxOf { fill[it] }
                var h = height(sg)
                if (top + h > BUDGET && h > H1) h = H1
                if (top + h > BUDGET) { miss.add(sg); continue }
                out.add(Put(sg, top, h))
                for (c in sg.from..sg.to) fill[c] = top + h + GAP
            }
            return out to miss
        }
        val (firstPass, missed) = place(segs) { H1 }
        val hidden = IntArray(7)
        for (sg in missed) for (c in sg.from..sg.to) hidden[c]++
        // 2) 들어간 일정만 다시 놓되, 이름이 긴 것은 자리가 되면 두 줄 (안 되면 한 줄)
        val keep = firstPass.map { it.sg }
        val (second, lost) = place(keep) { if (twoLine(it)) H2 else H1 }
        val puts = if (lost.isEmpty()) second else firstPass
        val bars = FrameLayout(home).apply { setPadding(0, home.dp(28), 0, 0) }
        for (pt in puts) {
            val sg = pt.sg; val barH = pt.h
            val row = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = Gravity.TOP }
            if (sg.from > 0) row.addView(View(home), LinearLayout.LayoutParams(0, 1, sg.from.toFloat()))
            val contL = sg.e.startDate.isBefore(d0); val contR = sg.e.endDate.isAfter(d6)
            val r = home.dpf(3f)
            row.addView(TextView(home).apply {
                text = sg.e.title; textSize = 11.5f
                // 밝은(파스텔) 막대엔 진한 글씨, 어두운 막대엔 흰 글씨
                val c = sg.e.color
                val lum = (0.299 * Color.red(c) + 0.587 * Color.green(c) + 0.114 * Color.blue(c)) / 255
                setTextColor(if (lum > 0.62) Color.rgb(40, 40, 48) else Color.WHITE)
                includeFontPadding = false
                maxLines = if (barH >= H2) 2 else 1; ellipsize = TextUtils.TruncateAt.END
                setLineSpacing(0f, 0.95f)
                setPadding(home.dp(2), 0, home.dp(1), 0)
                // 한 줄 막대인데 글씨가 조금 넘치면 그 막대만 글씨를 살짝 줄여 맞춤 (최소 10sp)
                if (barH < H2) {
                    val need = tp.measureText(sg.e.title); val room = avail(sg)
                    if (need > room) setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, maxOf(tp.textSize * room / need, tp.textSize * 10f / 11.5f))
                }
                gravity = if (sg.to > sg.from) Gravity.CENTER else Gravity.CENTER_VERTICAL
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(sg.e.color)
                    cornerRadii = floatArrayOf(if (contL) 0f else r, if (contL) 0f else r, if (contR) 0f else r, if (contR) 0f else r,
                        if (contR) 0f else r, if (contR) 0f else r, if (contL) 0f else r, if (contL) 0f else r)
                }
            }, LinearLayout.LayoutParams(0, barH, (sg.to - sg.from + 1).toFloat()).apply {
                leftMargin = if (contL) 0 else home.dp(1); rightMargin = if (contR) 0 else home.dp(1)
            })
            if (sg.to < 6) row.addView(View(home), LinearLayout.LayoutParams(0, 1, (6 - sg.to).toFloat()))
            bars.addView(row, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = home.dp(2) + pt.top })
        }
        if (hidden.any { it > 0 }) {
            val more = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL }
            for (c in 0 until 7) more.addView(home.txt(if (hidden[c] > 0) "+${hidden[c]}" else "", 11f, C.dim, gravity = Gravity.CENTER),
                LinearLayout.LayoutParams(0, WRAP, 1f))
            bars.addView(more, FrameLayout.LayoutParams(MATCH, WRAP).apply { topMargin = home.dp(2) + BUDGET })
        }
        // 막대는 누르기를 가로채지 않음 → 아래 날짜 칸이 눌림
        frame.addView(bars, FrameLayout.LayoutParams(MATCH, MATCH))
        return frame
    }

    private fun dayCell(date: LocalDate, dow: Int, today: LocalDate): View {
        val cell = LinearLayout(home).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(home.dp(1), home.dp(3), home.dp(1), 0)
            if (date == selected) background = rounded(Color.argb(60, 255, 255, 255), home.dpf(8f))
            setOnClickListener {
                selected = date
                refresh()
            }
        }
        val inMonth = YearMonth.from(date) == ym
        val base = when (dow) { 0 -> C.sun; 6 -> C.sat; else -> C.text }
        val num = home.txt(date.dayOfMonth.toString(), 15f, if (inMonth) base else Color.argb(90, 255, 255, 255), gravity = Gravity.CENTER)
        if (date == today) {
            num.setTextColor(Color.WHITE)
            num.background = rounded(C.err, home.dpf(13f))
        }
        val numWrap = FrameLayout(home)
        numWrap.addView(num, FrameLayout.LayoutParams(home.dp(26), home.dp(26), Gravity.CENTER_HORIZONTAL))
        cell.addView(numWrap)
        return cell
    }

    private fun loadEvents(from: LocalDate, to: LocalDate): List<Ev> {
        val zone = ZoneId.systemDefault()
        // 종일 일정(UTC 기준) 때문에 앞뒤로 하루씩 넉넉히
        val begin = from.minusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val end = to.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val proj = arrayOf(
            CalendarContract.Instances.EVENT_ID, CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION,
            CalendarContract.Instances.DISPLAY_COLOR, CalendarContract.Instances.RRULE,
            CalendarContract.Instances.ORIGINAL_ID, CalendarContract.Instances.CALENDAR_DISPLAY_NAME
        )
        val out = mutableListOf<Ev>()
        try {
            // 캘린더 앱에서 '숨긴' 캘린더(VISIBLE=0)는 쿠비스 달력에도 안 보이게
            val uri = CalendarContract.Instances.CONTENT_URI.buildUpon()
                .appendPath(begin.toString()).appendPath(end.toString()).build()
            home.contentResolver.query(uri, proj, "${CalendarContract.Instances.VISIBLE}=1", null, null)?.use { c ->
                while (c.moveToNext()) {
                    val color = if (c.isNull(6)) C.chip else (c.getInt(6) or 0xFF000000.toInt())
                    val cal = c.getString(9) ?: ""
                    val holiday = cal.contains("휴일") || cal.contains("공휴일") || cal.contains("Holiday", true)
                    val rep = !c.getString(7).isNullOrBlank() || !c.isNull(8)
                    out.add(Ev(c.getLong(0), c.getString(1) ?: "(제목 없음)", c.getLong(2), c.getLong(3),
                        c.getInt(4) == 1, c.getString(5)?.takeIf { it.isNotBlank() }, color, holiday, rep))
                }
            }
        } catch (_: Exception) {}
        // 삼성 '공휴일'과 구글 '대한민국의 휴일'처럼 같은 날 같은 이름은 하나만
        val hiddenTitles = hiddenTitles()
        val uniq = out.filter { it.title.replace(" ", "") !in hiddenTitles }.distinctBy { Triple(it.title.replace(" ", ""), it.startDate, if (it.allDay) -1L else it.begin) }
        // 색은 구글 캘린더에 정해진 색 그대로 (일정 색 → 없으면 그 캘린더 색)
        return uniq
    }

    /** 쿠비스 달력에서만 숨긴 일정 이름 (휴대폰 캘린더에는 그대로 있음) */
    private fun hiddenTitles(): Set<String> = Prefs(home).p.getStringSet("calHidden", emptySet()) ?: emptySet()
    private fun setHiddenTitles(s: Set<String>) = Prefs(home).p.edit().putStringSet("calHidden", HashSet(s)).apply()

    private fun askHide(e: Ev) {
        AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("'${e.title}' 숨기기")
            .setMessage("쿠비스 달력에서 이 이름의 일정을 모두 안 보이게 해요. 휴대폰 캘린더에서는 지워지지 않아요.\n다시 보이게 하려면 달력 위 '년 월' 글씨를 꾹 누르세요.")
            .setPositiveButton("숨기기") { _, _ -> setHiddenTitles(hiddenTitles() + e.title.replace(" ", "")); refresh() }
            .setNegativeButton("취소", null).show()
    }

    private fun showHidden() {
        val list = hiddenTitles().sorted()
        if (list.isEmpty()) { android.widget.Toast.makeText(home, "숨긴 일정이 없어요", android.widget.Toast.LENGTH_SHORT).show(); return }
        AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("숨긴 일정 — 누르면 다시 보여요")
            .setItems(list.toTypedArray()) { _, i -> setHiddenTitles(hiddenTitles() - list[i]); refresh() }
            .setNegativeButton("닫기", null).show()
    }

    private fun addEvent() {
        val start = selected.atTime(9, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        home.safeStart(
            Intent(Intent.ACTION_INSERT).setData(CalendarContract.Events.CONTENT_URI)
                .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, start)
                .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, start + 3_600_000L)
        )
    }
}

// =========================================================================
// 오른쪽: 메모
class MemoPage(home: HomeActivity) : Page(home) {

    private val store = Store(home)

    override fun refresh() {
        body.removeAllViews()
        // 3번 장: 메모(위)와 할 일(아래)이 한 카드 — 그래서 여기엔 카드 배경 없이, 글씨는 작게 (T 2026-12-11)
        val head = LinearLayout(home).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(home.dp(4), home.dp(2), 0, home.dp(2))
        }
        head.addView(home.txt("메모", 17f, C.text, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
        head.addView(iconBtn("+") { edit(null) })
        body.addView(head, lp(0))

        val memos = store.memos()
        if (memos.isEmpty()) body.addView(home.txt("메모가 없어요. + 로 적어 보세요.", 12.5f, C.dim).apply { setPadding(home.dp(4), home.dp(4), 0, 0) })
        // 메모 쪽지는 왼쪽·오른쪽 두 줄로 — 새 쪽지는 더 짧은 쪽에 (T 2026-12-18, 구글 Keep처럼)
        val cols = LinearLayout(home).apply { orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false }
        val colL = LinearLayout(home).apply { orientation = LinearLayout.VERTICAL }
        val colR = LinearLayout(home).apply { orientation = LinearLayout.VERTICAL }
        cols.addView(colL, LinearLayout.LayoutParams(0, WRAP, 1f).apply { rightMargin = home.dp(3) })
        cols.addView(colR, LinearLayout.LayoutParams(0, WRAP, 1f).apply { leftMargin = home.dp(3) })
        if (memos.isNotEmpty()) body.addView(cols, lp(4))
        var hL = 0; var hR = 0
        for (m in memos) {
            val c = LinearLayout(home).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(home.dp(10), home.dp(7), home.dp(10), home.dp(7))
                background = rounded(Color.argb(28, 255, 255, 255), home.dpf(12f))
                setOnClickListener { edit(m) }
            }
            val lines = m.text.trim().lines()
            c.addView(home.txt((if (m.pinned) "📌 " else "") + lines.first(), 14f, C.text, bold = true).apply {
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            })
            val rest = lines.drop(1).joinToString("\n").trim()
            if (rest.isNotEmpty()) c.addView(home.txt(rest, 12.5f, C.text).apply {
                maxLines = 6; ellipsize = TextUtils.TruncateAt.END; setPadding(0, home.dp(2), 0, 0)
            })
            // 높이 어림: 제목 1~2줄 + 나머지 줄(최대 6줄), 반 칸 너비라 한 줄 ≈ 11자
            val est = 2 + lines.drop(1).sumOf { 1 + it.length / 11 }.coerceAtMost(6) + lines.first().length / 11
            val toLeft = hL <= hR
            (if (toLeft) colL else colR).addView(c, LinearLayout.LayoutParams(MATCH, WRAP).apply { bottomMargin = home.dp(6) })
            if (toLeft) hL += est + 1 else hR += est + 1
        }
    }

    private fun edit(m: Memo?) {
        val et = EditText(home).apply {
            setText(m?.text ?: ""); hint = "첫 줄이 제목이 돼요"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4; gravity = Gravity.TOP
        }
        val wrap = FrameLayout(home).apply { setPadding(home.dp(20), home.dp(8), home.dp(20), 0); addView(et) }
        val b = AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle(if (m == null) "새 메모" else "메모")
            .setView(wrap)
            .setPositiveButton("저장") { _, _ ->
                val text = et.text.toString().trim()
                if (text.isNotEmpty()) {
                    if (m == null) store.addMemo(text) else store.editMemo(m.id) { it.copy(text = text) }
                }
                refresh()
            }
            .setNegativeButton(if (m == null) "취소" else "삭제") { _, _ ->
                if (m != null) {
                    AlertDialog.Builder(home, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setMessage("이 메모를 지울까요?")
                        .setPositiveButton("지우기") { _, _ -> store.editMemo(m.id) { null }; refresh() }
                        .setNegativeButton("아니요", null).show()
                }
            }
        if (m != null) {
            b.setNeutralButton(if (m.pinned) "고정 풀기" else "맨 위 고정") { _, _ ->
                store.editMemo(m.id) { it.copy(pinned = !it.pinned) }; refresh()
            }
        }
        b.show()
    }
}
