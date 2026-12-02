package com.caltracker.app

import android.app.Activity
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import java.util.TreeSet
import kotlin.math.roundToInt

class Line(val date: LocalDate, val name: String?, val cls: Int?)

/** Frozen snapshot of a calculation: later edits to records never change it. */
class Res(val cal: String, val tracker: String, val lines: List<Line>, val cnt: Cnt, val at: String) {
    fun line(l: Line) = "%02d — %s".format(l.date.dayOfMonth, if (l.name == null) "Not reported" else "${l.name} [${CLS[l.cls!!]}]")
    fun monthName(ym: YearMonth) = ym.month.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + ym.year
    fun report(): String {
        val sb = StringBuilder()
        sb.append("PROGRESS REPORT\n===============\nCalendar: $cal\nTracker: $tracker\nGenerated: $at\n")
        sb.append("Period: ${lines.first().date} to ${lines.last().date}\n")
        sb.append("Selected dates (${lines.size}): ${lines.joinToString(", ") { it.date.toString() }}\n\n")
        sb.append("SUMMARY\nTotal selected dates: ${cnt.total}\nTick: ${cnt.tick}\nUntick: ${cnt.un}\nOther: ${cnt.other}\nNot reported: ${cnt.nr}\n")
        sb.append("Completion: ${cnt.pctText()}\n(Tick / (Tick + Untick) x 100; Other and Not reported are excluded)\n\nDAILY RECORDS\n")
        lines.groupBy { YearMonth.from(it.date) }.forEach { (ym, ls) -> sb.append("\n${monthName(ym)}\n"); ls.forEach { sb.append(line(it)).append('\n') } }
        return sb.toString()
    }
}

class MainActivity : Activity() {
    companion object { var startTab = 0 }

    lateinit var db: Db
    lateinit var content: FrameLayout
    private val navItems = ArrayList<LinearLayout>()
    var tab = 0
    var calId: String? = null; var trackerId: String? = null
    var month: YearMonth = YearMonth.now(); var selDate: LocalDate = LocalDate.now()
    var iMonth: YearMonth = YearMonth.now(); val sel = TreeSet<LocalDate>(); var anchor: LocalDate? = null; var result: Res? = null
    private val pending = HashMap<Int, (Uri) -> Unit>(); private var codeSeq = 100
    val ctx: Context get() = this
    val ws: Int get() = Prefs.get(this).getInt("ws", 1)

    @Suppress("DEPRECATION")
    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        db = Db.get(this); P.load(this)
        Notifs.channel(this); Notifs.rescheduleAll(this); Backup.schedule(this)
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
        window.statusBarColor = P.bg; window.navigationBarColor = P.surface; window.setBackgroundDrawable(ColorDrawable(P.bg))
        if (!P.dark) window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setBackgroundColor(P.bg) }
        content = FrameLayout(this); root.add(content, MATCH, 0, wt = 1f)
        val nav = LinearLayout(this).apply { setBackgroundColor(P.surface); elevation = dp(6).toFloat() }
        listOf(R.drawable.ic_home to "Home", R.drawable.ic_calendar to "Calendar", R.drawable.ic_insights to "Insights", R.drawable.ic_settings to "Settings")
            .forEachIndexed { i, (ic, lb) ->
                val item = vbox().apply { gravity = Gravity.CENTER; setPadding(0, dp(8), 0, dp(8)); setOnClickListener { show(i) } }
                item.add(icon(ic, P.sub, 0), dp(24), dp(24)); item.add(tv(lb, 11f, P.sub).apply { gravity = Gravity.CENTER }, WRAP, WRAP, t = 2)
                nav.add(item, 0, WRAP, wt = 1f); navItems.add(item)
            }
        root.add(nav); setContentView(root)
        val st = startTab; startTab = 0; show(st)
        if (Prefs.get(this).getBoolean("appOpen", false)) { val n = db.pendingToday().size; if (n > 0) toast("$n tracker(s) still need today's status") }
    }

    fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    fun alert(s: String) { dlg().setMessage(s).setPositiveButton("OK", null).show() }
    fun stamp(): String = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmm"))
    fun restart() { startTab = 3; recreate() }

    fun show(t: Int) {
        tab = t; content.removeAllViews()
        content.addView(when (t) { 0 -> homeView(); 1 -> calView(); 2 -> insightsView(); else -> settingsView() })
        navItems.forEachIndexed { i, v -> val c = if (i == t) P.accent else P.sub; (v.getChildAt(0) as ImageView).imageTintList = ColorStateList.valueOf(c); (v.getChildAt(1) as TextView).setTextColor(c) }
    }
    fun refresh() = show(tab)

    // ---------- activity result plumbing (Storage Access Framework)
    fun launch(i: Intent, cb: (Uri) -> Unit) { val c = codeSeq++; pending[c] = cb; startActivityForResult(i, c) }
    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, d: Intent?) {
        super.onActivityResult(rc, res, d)
        val cb = pending.remove(rc); val u = d?.data
        if (res == RESULT_OK && u != null && cb != null) cb(u)
    }
    fun readUri(u: Uri): String = contentResolver.openInputStream(u)!!.use { it.readBytes().toString(Charsets.UTF_8) }
    fun saveText(name: String, mime: String, text: String) {
        val f = Backup.folder(this)
        if (f != null) {
            try { val d = f.createFile(mime, name)!!; contentResolver.openOutputStream(d.uri, "wt")!!.use { it.write(text.toByteArray()) }; toast("Saved to recovery folder: ${d.name}"); return } catch (e: Exception) { }
        }
        launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType(mime).putExtra(Intent.EXTRA_TITLE, name)) { u ->
            try { contentResolver.openOutputStream(u, "wt")!!.use { it.write(text.toByteArray()) }; toast("Saved") } catch (e: Exception) { alert("Could not save: ${e.message}") }
        }
    }

    // ---------- shared builders
    fun page(f: LinearLayout.() -> Unit): ScrollView {
        val box = vbox().apply { setPadding(dp(16), dp(16), dp(16), dp(24)); f() }
        return ScrollView(this).apply { addView(box) }
    }
    fun bgWrap(c: Cal?, v: View): View {
        if (c == null || (c.bg == 0 && c.bgImage.isEmpty())) return v
        val fl = FrameLayout(this); if (c.bg != 0) fl.setBackgroundColor(c.bg)
        if (c.bgImage.isNotEmpty()) BitmapFactory.decodeFile(c.bgImage)?.let { bm ->
            fl.addView(ImageView(this).apply { setImageBitmap(bm); scaleType = ImageView.ScaleType.CENTER_CROP; alpha = c.bgAlpha / 100f }, FrameLayout.LayoutParams(MATCH, MATCH))
        }
        fl.addView(v, FrameLayout.LayoutParams(MATCH, MATCH)); return fl
    }
    fun emptyCard(msg: String, vararg actions: Pair<String, () -> Unit>): View {
        val c = card(); c.add(tv(msg, 15f, P.sub)); actions.forEach { (l, f) -> c.add(btn(l, true, f), t = 12) }; return c
    }
    fun pickCal(cals: List<Cal>): Cal? = (cals.find { it.id == calId } ?: cals.firstOrNull()).also { calId = it?.id }
    fun selectors(box: LinearLayout, cals: List<Cal>, cal: Cal, trs: List<Tracker>, tr: Tracker?) {
        val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = hbox()
        cals.forEach { c -> row.add(chip(c.name + if (c.active) "" else " (inactive)", c.accent, c.id == cal.id) { calId = c.id; trackerId = null; result = null; refresh() }, r = 8) }
        hs.addView(row); box.add(hs, b = 8)
        if (trs.isNotEmpty()) { val fl = Flow(this); trs.forEach { t -> fl.addView(chip(t.name, P.accent, t.id == tr?.id) { trackerId = t.id; result = null; refresh() }) }; box.add(fl, b = 12) }
    }
    fun monthHeader(box: LinearLayout, ym: YearMonth, active: Boolean, prev: () -> Unit, next: () -> Unit, selAll: (() -> Unit)?) {
        val h = hbox()
        h.add(icon(R.drawable.ic_left, P.text, 8).apply { setOnClickListener { prev() } }, dp(40), dp(40))
        h.add(tv(ym.month.getDisplayName(TextStyle.FULL, Locale.getDefault()) + " " + ym.year, 17f, bold = true).apply { gravity = Gravity.CENTER }, 0, WRAP, wt = 1f)
        if (selAll != null) h.add(icon(R.drawable.ic_check, if (active) P.accent else P.sub, 8).apply { setOnClickListener { selAll() } }, dp(40), dp(40))
        h.add(icon(R.drawable.ic_right, P.text, 8).apply { setOnClickListener { next() } }, dp(40), dp(40))
        box.add(h, b = 4)
    }
    fun monthGrid(ym: YearMonth, weekSel: ((List<LocalDate>) -> Unit)?, bind: (TextView, LocalDate) -> Unit, click: (LocalDate) -> Unit, long: ((LocalDate) -> Unit)? = null): LinearLayout {
        val g = vbox(); val off = (ym.atDay(1).dayOfWeek.value - ws + 7) % 7; val len = ym.lengthOfMonth()
        val hdr = hbox(); if (weekSel != null) hdr.add(View(this), dp(30), dp(20))
        for (i in 0 until 7) hdr.add(tv(DayOfWeek.of((ws - 1 + i) % 7 + 1).getDisplayName(TextStyle.NARROW, Locale.getDefault()), 12f, P.sub).apply { gravity = Gravity.CENTER }, 0, WRAP, wt = 1f)
        g.add(hdr, b = 4)
        for (r in 0 until (off + len + 6) / 7) {
            val row = hbox(); val days = ArrayList<LocalDate>()
            for (c in 0 until 7) { val n = r * 7 + c - off + 1; if (n in 1..len) days.add(ym.atDay(n)) }
            if (weekSel != null) row.add(icon(R.drawable.ic_check, P.sub, 8).apply { setOnClickListener { weekSel(days) } }, dp(30), dp(30))
            for (c in 0 until 7) {
                val n = r * 7 + c - off + 1; val cell = FrameLayout(this)
                if (n in 1..len) {
                    val d = ym.atDay(n); val t = tv(n.toString(), 15f).apply { gravity = Gravity.CENTER }
                    cell.addView(t, FrameLayout.LayoutParams(dp(38), dp(38), Gravity.CENTER)); bind(t, d); cell.setOnClickListener { click(d) }
                    val lg = long; if (lg != null) cell.setOnLongClickListener { lg(d); true }
                }
                row.add(cell, 0, dp(44), wt = 1f)
            }
            g.add(row)
        }
        return g
    }
    fun oval(fill: Int, ring: Int = 0, w: Int = 2) = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(fill); if (ring != 0) setStroke(dp(w), ring) }

    // ---------- stats
    fun streak(tid: String, sm: Map<String, Status>): Int {
        val today = LocalDate.now(); val r = db.recs(tid, today.minusDays(400).toString(), today.toString()); var d = today
        if (r[d.toString()] == null) d = d.minusDays(1)
        var n = 0
        while (true) { val st = r[d.toString()]?.let { sm[it] } ?: break; if (st.cls == TICK) n++ else if (st.cls == UNTICK) break; d = d.minusDays(1) }
        return n
    }
    fun summary(t: Tracker): String {
        val today = LocalDate.now(); val sm = db.statusMap(t.id); val c = Cnt()
        db.recs(t.id, today.withDayOfMonth(1).toString(), today.toString()).values.forEach { c.add(sm[it]?.cls) }
        return (c.pct?.let { "${it.roundToInt()}% this month" } ?: "No Tick/Untick records this month") + " · ${streak(t.id, sm)} day streak"
    }

    // ---------- HOME
    fun quickStart() {
        val c = Cal(uid(), "School", 0xFF2E7D6B.toInt(), 0, "", 40, true); db.saveCal(c)
        val t = Tracker(uid(), c.id, "School attendance", 0, "", "", false, 8, 0, true); db.saveTracker(t); db.addTemplate(t.id, 0); refresh()
    }
    fun homeView(): View {
        val today = LocalDate.now(); val ts = today.toString()
        val items = db.cals().filter { it.active }.flatMap { c -> db.trackers(c.id).filter { it.state == 0 && inRange(it, ts) }.map { c to it } }
        val recs = items.associate { it.second.id to db.rec(it.second.id, ts) }
        val pend = items.filter { recs[it.second.id] == null }; val done = items.filter { recs[it.second.id] != null }
        return page {
            add(tv(today.format(DateTimeFormatter.ofPattern("EEEE")), 14f, P.sub))
            add(tv(today.format(DateTimeFormatter.ofPattern("d MMMM yyyy")), 26f, bold = true), b = 12)
            if (items.isEmpty()) { add(emptyCard("Nothing to report today. Create a calendar and a tracker to get started.", "Quick start: School attendance" to { quickStart() }, "Open Settings" to { show(3) })); return@page }
            val c = card(); c.add(tv("${done.size} of ${items.size} reported today", 16f, bold = true))
            c.add(ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal).apply { max = items.size; progress = done.size; progressTintList = ColorStateList.valueOf(P.accent); progressBackgroundTintList = ColorStateList.valueOf(P.line) }, MATCH, dp(8), t = 10)
            c.add(tv(if (pend.isEmpty()) "All caught up for today." else "${pend.size} still waiting for a status.", 13f, P.sub), t = 8)
            add(c, b = 16)
            if (pend.isNotEmpty()) { add(tv("NEEDS REPORTING", 12f, WARN, true), b = 8); pend.forEach { (c2, t) -> add(trackerCard(c2, t, ts, null), b = 10) } }
            if (done.isNotEmpty()) { add(tv("REPORTED", 12f, P.sub, true), t = 8, b = 8); done.forEach { (c2, t) -> add(trackerCard(c2, t, ts, recs[t.id]), b = 10) } }
        }
    }
    fun trackerCard(c: Cal, t: Tracker, ts: String, cur: String?): View {
        val card = card(); if (cur == null) card.background = shape(P.surface, 16, 2, WARN)
        val head = hbox(); val col = vbox(); col.add(tv(t.name, 17f, bold = true)); col.add(tv(c.name, 12f, c.accent))
        head.add(View(ctx).apply { background = oval(c.accent) }, dp(10), dp(10), r = 10); head.add(col, 0, WRAP, wt = 1f); card.add(head)
        val sts = db.statuses(t.id)
        if (sts.isEmpty()) card.add(tv("No statuses yet. Add some in Settings > Trackers.", 13f, P.sub), t = 8)
        else { val fl = Flow(ctx); sts.forEach { s -> fl.addView(chip(s.name, s.color, s.id == cur) { db.setRec(t.id, ts, s.id); refresh() }) }; card.add(fl, t = 10) }
        card.add(tv(summary(t), 12f, P.sub), t = 10)
        return card
    }

    // ---------- CALENDAR
    fun calView(): View {
        val cals = db.cals(); val cal = pickCal(cals) ?: return page { add(emptyCard("Create a calendar in Settings first.", "Open Settings" to { show(3) })) }
        val trs = db.trackers(cal.id); val tr = trs.find { it.id == trackerId } ?: trs.firstOrNull(); trackerId = tr?.id
        val sm = tr?.let { db.statusMap(it.id) } ?: emptyMap()
        val recs = tr?.let { db.recs(it.id, month.atDay(1).toString(), month.atEndOfMonth().toString()) } ?: emptyMap()
        val today = LocalDate.now()
        return bgWrap(cal, page {
            selectors(this, cals, cal, trs, tr)
            monthHeader(this, month, false, { month = month.minusMonths(1); refresh() }, { month = month.plusMonths(1); refresh() }, null)
            add(monthGrid(month, null, { t, d ->
                val st = recs[d.toString()]?.let { sm[it] }
                t.background = oval(st?.color ?: Color.TRANSPARENT, if (d == selDate) P.text else if (d == today) P.accent else 0, if (d == selDate) 3 else 2)
                t.setTextColor(if (st != null) Color.WHITE else P.text)
            }, { d -> selDate = d; month = YearMonth.from(d); refresh() }), b = 12)
            val c = card(); val ds = selDate.toString()
            c.add(tv(selDate.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy")), 16f, bold = true), b = 4)
            if (trs.isEmpty()) c.add(tv("No trackers in this calendar yet.", 13f, P.sub))
            trs.forEach { t ->
                val cur = db.rec(t.id, ds); val sm2 = db.statusMap(t.id)
                c.add(tv(t.name + if (t.state == 1) " (paused)" else if (t.state == 2) " (completed)" else "", 14f, P.sub, true), t = 10, b = 6)
                val fl = Flow(ctx); db.statuses(t.id).forEach { s -> fl.addView(chip(s.name, s.color, s.id == cur) { db.setRec(t.id, ds, s.id); refresh() }) }
                if (cur != null) {
                    if (sm2[cur]?.let { it.id !in db.statuses(t.id).map { x -> x.id } } == true) fl.addView(chip(sm2[cur]!!.name + " (removed)", sm2[cur]!!.color, true) {})
                    fl.addView(chip("Clear", P.sub, false) { db.setRec(t.id, ds, null); refresh() })
                } else c.add(tv("Not reported", 12f, WARN), b = 4)
                c.add(fl)
            }
            add(c)
        })
    }

    // ---------- INSIGHTS
    fun toggle(days: List<LocalDate>) { if (days.isNotEmpty() && days.all { it in sel }) sel.removeAll(days.toSet()) else sel.addAll(days) }
    fun calc(cal: Cal, tr: Tracker) {
        if (sel.isEmpty()) { toast("Select at least one date first"); return }
        val dates = sel.toList(); val sm = db.statusMap(tr.id); val r = db.recs(tr.id, dates.first().toString(), dates.last().toString()); val cnt = Cnt()
        val lines = dates.map { d -> val st = r[d.toString()]?.let { sm[it] }; cnt.add(st?.cls); Line(d, st?.name, st?.cls) }
        result = Res(cal.name, tr.name, lines, cnt, LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")))
    }
    fun insightsView(): View {
        val cals = db.cals(); val cal = pickCal(cals) ?: return page { add(emptyCard("Create a calendar and tracker in Settings first.", "Open Settings" to { show(3) })) }
        val trs = db.trackers(cal.id); val tr = trs.find { it.id == trackerId } ?: trs.firstOrNull(); trackerId = tr?.id
        val today = LocalDate.now()
        return page {
            add(tv("Insights", 26f, bold = true), b = 8)
            selectors(this, cals, cal, trs, tr)
            if (tr == null) { add(emptyCard("This calendar has no trackers yet.")); return@page }
            val allDays = (1..iMonth.lengthOfMonth()).map { iMonth.atDay(it) }
            monthHeader(this, iMonth, allDays.all { it in sel }, { iMonth = iMonth.minusMonths(1); refresh() }, { iMonth = iMonth.plusMonths(1); refresh() }) { toggle(allDays); refresh() }
            add(monthGrid(iMonth, { days -> toggle(days); refresh() }, { t, d ->
                val on = d in sel
                t.background = oval(if (on) P.accent else Color.TRANSPARENT, if (!on && d == today) P.accent else 0)
                t.setTextColor(if (on) Color.WHITE else P.text)
            }, { d -> if (d in sel) sel.remove(d) else { sel.add(d); anchor = d }; refresh() },
                { d -> anchor?.let { a -> var x = if (a < d) a else d; val e = if (a < d) d else a; while (!x.isAfter(e)) { sel.add(x); x = x.plusDays(1) } }; anchor = d; refresh() }), b = 8)
            add(tv("Tap a date to select or deselect it. The tick beside a week or the month header selects all of it. Long-press a date to select a range from the last tapped date.", 11f, P.sub), b = 8)
            val info = hbox(); info.add(tv("${sel.size} date(s) selected", 14f), 0, WRAP, wt = 1f)
            if (sel.isNotEmpty()) info.add(tv("Clear", 14f, P.accent).apply { setPadding(dp(8), dp(8), dp(8), dp(8)); setOnClickListener { sel.clear(); result = null; refresh() } })
            add(info, b = 8)
            add(btn("Calculate") { calc(cal, tr); refresh() }.apply { textSize = 16f }, b = 16)
            result?.let { resultCard(this, it) }
        }
    }
    fun resultCard(box: LinearLayout, r: Res) {
        val c = card(); c.add(tv("Results · ${r.tracker}", 18f, bold = true), b = 8)
        fun stat(l: String, v: String) { val h = hbox(); h.add(tv(l, 14f, P.sub), 0, WRAP, wt = 1f); h.add(tv(v, 14f, bold = true)); c.add(h, t = 4) }
        stat("Total selected dates", r.cnt.total.toString()); stat("Tick", r.cnt.tick.toString()); stat("Untick", r.cnt.un.toString())
        stat("Other", r.cnt.other.toString()); stat("Not reported", r.cnt.nr.toString()); stat("Completion", r.cnt.pctText())
        c.add(tv("Completion = Tick / (Tick + Untick) × 100", 11f, P.sub), t = 6)
        r.lines.groupBy { YearMonth.from(it.date) }.forEach { (ym, ls) ->
            c.add(tv(r.monthName(ym), 14f, P.text, true), t = 14, b = 4)
            ls.forEach { l -> c.add(tv(r.line(l), 14f, when (l.cls) { TICK -> 0xFF2E9E5B.toInt(); UNTICK -> 0xFFD64545.toInt(); OTHER -> P.sub; else -> WARN }), t = 2) }
        }
        c.add(btn("Save as Text Progress", false) { reportDialog(r) }, t = 16); box.add(c, b = 8)
    }
    fun reportDialog(r: Res) {
        val text = r.report()
        val v = tv(text, 12f).apply { typeface = Typeface.MONOSPACE; setTextIsSelectable(true) }
        dlg().setTitle("Text progress").setView(ScrollView(this).apply { setPadding(dp(20), dp(8), dp(20), 0); addView(v) })
            .setPositiveButton("Copy") { _, _ -> (getSystemService(CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("progress", text)); toast("Copied to clipboard") }
            .setNeutralButton("Export TXT") { _, _ -> saveText("progress_${r.tracker.replace(Regex("[^A-Za-z0-9]+"), "_")}_${stamp()}.txt", "text/plain", text) }
            .setNegativeButton("Close", null).show()
    }

    // ---------- SETTINGS
    fun sec(box: LinearLayout, title: String): LinearLayout {
        box.add(tv(title.uppercase(), 12f, P.sub, true), t = 14, b = 6)
        val c = card(); c.setPadding(dp(16), dp(4), dp(16), dp(4)); box.add(c); return c
    }
    fun row(c: LinearLayout, title: String, sub: String? = null, dot: Int = 0, end: View? = null, f: (() -> Unit)? = null) {
        if (c.childCount > 0) c.add(View(ctx).apply { setBackgroundColor(P.line) }, MATCH, 1)
        val r = hbox(); r.setPadding(0, dp(12), 0, dp(12))
        if (dot != 0) r.add(View(ctx).apply { background = oval(dot) }, dp(12), dp(12), r = 12)
        val col = vbox(); col.add(tv(title, 15f)); if (sub != null) col.add(tv(sub, 12f, P.sub))
        r.add(col, 0, WRAP, wt = 1f); if (end != null) r.add(end)
        if (f != null) r.setOnClickListener { f() }
        c.add(r)
    }
    fun sw(on: Boolean, f: (Boolean) -> Unit) = Switch(this).apply {
        isChecked = on
        val st = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(st, intArrayOf(P.accent, P.sub)); trackTintList = ColorStateList(st, intArrayOf((P.accent and 0xFFFFFF) or 0x66000000, P.line))
        setOnCheckedChangeListener { _, v -> f(v) }
    }
    fun labeled(label: String, v: View): View { val r = hbox(); r.setPadding(0, dp(8), 0, dp(8)); r.add(tv(label), 0, WRAP, wt = 1f); r.add(v); return r }
    fun edit(hint: String, text: String) = EditText(this).apply { this.hint = hint; setText(text); setSingleLine() }
    fun timeDialog(h: Int, m: Int, f: (Int, Int) -> Unit) { TimePickerDialog(this, dialogTheme(), { _, hh, mm -> f(hh, mm) }, h, m, true).show() }

    fun settingsView(): View {
        val p = Prefs.get(this); val cals = db.cals(); val modes = listOf("System", "Light", "Dark")
        return page {
            add(tv("Settings", 26f, bold = true), b = 4)
            var c = sec(this, "Appearance")
            row(c, "Theme mode", modes[p.getInt("mode", 0)]) { choose("Theme mode", modes) { p.edit().putInt("mode", it).apply(); restart() } }
            row(c, "Color theme", P.presets[p.getInt("preset", 0).coerceIn(0, 5)].first) { choose("Color theme", P.presets.map { it.first }) { p.edit().putInt("preset", it).putInt("accent", 0).apply(); restart() } }
            row(c, "Accent color", "Buttons and highlights", P.accent) { pickColor(P.accent) { p.edit().putInt("accent", it).apply(); restart() } }
            row(c, "Week starts on", if (ws == 1) "Monday" else "Sunday") { choose("Week starts on", listOf("Monday", "Sunday")) { p.edit().putInt("ws", if (it == 0) 1 else 7).apply(); refresh() } }

            c = sec(this, "Calendars")
            cals.forEach { cal -> row(c, cal.name, if (cal.active) "Active" else "Inactive", cal.accent) { editCal(cal) } }
            row(c, "Add calendar") { editCal(null) }

            cals.forEach { cal ->
                c = sec(this, "Trackers · ${cal.name}")
                db.trackers(cal.id).forEach { t -> row(c, t.name, listOf("Active", "Paused", "Completed")[t.state] + if (t.remind) " · reminder %02d:%02d".format(t.rh, t.rm) else "") { editTracker(t, cal.id) } }
                row(c, "Add tracker") { editTracker(null, cal.id) }
            }

            c = sec(this, "Notifications")
            val g = p.getBoolean("gRemind", false)
            row(c, "Daily check-in reminder", "Lists trackers still unreported", 0, sw(g) { p.edit().putBoolean("gRemind", it).apply(); Notifs.rescheduleAll(ctx); refresh() })
            if (g) row(c, "Check-in time", "%02d:%02d".format(p.getInt("gH", 20), p.getInt("gM", 0))) { timeDialog(p.getInt("gH", 20), p.getInt("gM", 0)) { h, m -> p.edit().putInt("gH", h).putInt("gM", m).apply(); Notifs.rescheduleAll(ctx); refresh() } }
            row(c, "App-open reminder", "Show pending count when the app opens", 0, sw(p.getBoolean("appOpen", false)) { p.edit().putBoolean("appOpen", it).apply() })
            row(c, "Notification permission", "Allow or review notifications") {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission("android.permission.POST_NOTIFICATIONS") != PackageManager.PERMISSION_GRANTED) requestPermissions(arrayOf("android.permission.POST_NOTIFICATIONS"), 1)
                else startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
            }

            c = sec(this, "Data & recovery")
            val folder = Backup.folder(ctx)
            row(c, "Recovery folder", folder?.name ?: if ((p.getString("folder", "") ?: "").isEmpty()) "Not set (app storage only)" else "Folder unavailable, choose again") {
                launch(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)) { u ->
                    try { contentResolver.takePersistableUriPermission(u, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION) } catch (e: Exception) { }
                    p.edit().putString("folder", u.toString()).apply()
                    Thread { val r = Backup.run(ctx); runOnUiThread { toast(r); refresh() } }.start()
                }
            }
            row(c, "Last backup", p.getString("lastBackup", "Never"))
            row(c, "Back up now", "Verified copy; previous copy is kept") { Thread { val r = Backup.run(ctx); runOnUiThread { toast(r); refresh() } }.start() }
            row(c, "Restore from recovery copy", "Latest or previous automatic backup") {
                val files = Backup.recoveryFiles(ctx)
                if (files.isEmpty()) toast("No recovery copies found") else choose("Choose recovery copy", files.map { it.first }) { importText(files[it].second) }
            }
            row(c, "Export full backup (JSON)", "Calendars, trackers, statuses, records, settings") { saveText("caltracker_backup_${stamp()}.json", "application/json", db.dump().toString(2)) }
            row(c, "Export all records (CSV)", "Spreadsheet compatible") { saveText("caltracker_records_${stamp()}.csv", "text/csv", db.csv(null)) }
            row(c, "Import backup or records", "JSON backup or CSV history") { launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")) { u -> try { importText(readUri(u)) } catch (e: Exception) { alert("Could not read file: ${e.message}") } } }

            c = sec(this, "About")
            row(c, "Calendar Tracker 1.0", "All data stays on this device. No account needed.")
        }
    }

    fun importText(text: String) {
        val t = text.trim()
        if (t.startsWith("{")) {
            try {
                val o = JSONObject(t); val err = validate(o)
                if (err != null) { alert("Cannot import: $err. Nothing was changed."); return }
                dlg().setTitle("Import backup").setMessage("File has ${o.getJSONArray("calendars").length()} calendar(s), ${o.getJSONArray("trackers").length()} tracker(s) and ${o.getJSONArray("records").length()} record(s).\n\nMerge keeps everything you have and only adds what is missing. Replace swaps all current data for the file; your current data is saved to a safety copy first.")
                    .setPositiveButton("Merge") { _, _ -> doImport(o, false) }
                    .setNeutralButton("Replace") { _, _ -> confirm("Replace ALL current data with this file?", "Replace") { doImport(o, true) } }
                    .setNegativeButton("Cancel", null).show()
            } catch (e: Exception) { alert("Corrupted or unreadable file: ${e.message}. Nothing was changed.") }
        } else {
            try { alert(db.importCsv(t)); refresh() } catch (e: Exception) { alert("Cannot import CSV: ${e.message}. Nothing was changed.") }
        }
    }
    fun doImport(o: JSONObject, replace: Boolean) {
        try {
            var note = ""
            if (replace) { val f = File(filesDir, "pre_import_${stamp()}.json"); f.writeText(db.dump().toString()); note = "\nSafety copy of previous data: ${f.name} (app storage)." }
            val m = db.restore(o, replace); Notifs.rescheduleAll(this); alert(m + note)
            if (replace) restart() else refresh()
        } catch (e: Exception) { alert("Import failed, no changes were made: ${e.message}") }
    }

    // ---------- editors
    fun colorRow(label: String, get: () -> Int, set: (Int) -> Unit, none: Boolean = false): View {
        val r = hbox(); r.setPadding(0, dp(10), 0, dp(10)); val s = View(this)
        fun paint() { s.background = oval(if (get() == 0) Color.TRANSPARENT else get(), P.sub, 1) }
        paint(); r.add(tv(label), 0, WRAP, wt = 1f); r.add(s, dp(28), dp(28))
        r.setOnClickListener {
            if (none) choose(label, listOf("Pick color", "None")) { i -> if (i == 0) pickColor(get()) { set(it); paint() } else { set(0); paint() } }
            else pickColor(get()) { set(it); paint() }
        }
        return r
    }
    fun dateRow(label: String, get: () -> String, set: (String) -> Unit): View {
        val r = hbox(); r.setPadding(0, dp(10), 0, dp(10)); val v = tv("", 14f, P.accent)
        fun upd() { v.text = get().ifEmpty { "Not set" } }; upd()
        r.add(tv(label), 0, WRAP, wt = 1f); r.add(v)
        r.setOnClickListener {
            val d = get().takeIf { it.isNotEmpty() }?.let { LocalDate.parse(it) } ?: LocalDate.now()
            val pk = DatePickerDialog(this, dialogTheme(), { _, y, m, dd -> set(LocalDate.of(y, m + 1, dd).toString()); upd() }, d.year, d.monthValue - 1, d.dayOfMonth)
            pk.setButton(DialogInterface.BUTTON_NEUTRAL, "Clear") { _, _ -> set(""); upd() }; pk.show()
        }
        return r
    }
    fun saveBg(u: Uri, id: String): String {
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
        var s = 1; while (o.outWidth / s > 1600 || o.outHeight / s > 1600) s *= 2
        val bm = contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) } ?: return ""
        val f = File(filesDir, "bg_${id}_${System.currentTimeMillis()}.jpg"); FileOutputStream(f).use { bm.compress(Bitmap.CompressFormat.JPEG, 85, it) }; return f.path
    }

    fun editCal(c0: Cal?) {
        val c = c0?.copy() ?: Cal(uid(), "", P.accent, 0, "", 40, true); val name = edit("Calendar name", c.name)
        form(if (c0 == null) "New calendar" else "Edit calendar", neutral = if (c0 != null) "Delete" else null,
            onNeutral = { confirm("Delete \"${c.name}\"? It disappears from the app; its history stays in backups.", "Delete") { db.deleteCal(c.id); refresh() } },
            build = {
                add(name)
                add(colorRow("Accent color", { c.accent }, { c.accent = it }))
                add(colorRow("Background color", { c.bg }, { c.bg = it }, true))
                val lbl = tv(if (c.bgImage.isEmpty()) "Background image: none" else "Background image: set", 14f)
                val ir = hbox(); ir.setPadding(0, dp(8), 0, dp(8)); ir.add(lbl, 0, WRAP, wt = 1f)
                ir.add(btn("Choose", false) { launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*")) { u -> c.bgImage = saveBg(u, c.id); lbl.text = if (c.bgImage.isEmpty()) "Could not load image" else "Background image: set" } }, r = 6)
                ir.add(btn("Remove", false) { c.bgImage = ""; lbl.text = "Background image: none" }); add(ir)
                val op = tv("Image opacity: ${c.bgAlpha}%", 14f)
                add(op); add(SeekBar(ctx).apply {
                    max = 100; progress = c.bgAlpha; progressTintList = ColorStateList.valueOf(P.accent); thumbTintList = ColorStateList.valueOf(P.accent)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { c.bgAlpha = p; op.text = "Image opacity: $p%" }
                        override fun onStartTrackingTouch(s: SeekBar?) {}
                        override fun onStopTrackingTouch(s: SeekBar?) {}
                    })
                })
                add(labeled("Active (shown on Home)", sw(c.active) { c.active = it }))
            },
            onOk = { if (name.text.isBlank()) { toast("Enter a name"); false } else { c.name = name.text.toString().trim(); db.saveCal(c); Notifs.rescheduleAll(ctx); refresh(); true } })
    }

    fun editTracker(t0: Tracker?, cid: String) {
        if (t0 != null) { trackerForm(t0, cid, 0); return }
        choose("Start from", listOf("Attendance (Present, Absent, Tuition, No School, Holiday, Leave)", "Habit (Done, Missed, Rest day)", "Empty (add my own statuses)")) { trackerForm(null, cid, it) }
    }
    fun trackerForm(t0: Tracker?, cid: String, kind: Int) {
        val t = t0?.copy() ?: Tracker(uid(), cid, "", 0, "", "", false, 20, 0, true); val name = edit("Tracker name", t.name)
        form(if (t0 == null) "New tracker" else "Edit tracker", neutral = if (t0 != null) "Delete" else null,
            onNeutral = { confirm("Delete \"${t.name}\"? It disappears from the app; its records stay in backups.", "Delete") { db.deleteTracker(t.id); Notifs.cancel(ctx, t.id); refresh() } },
            build = {
                add(name)
                add(dateRow("Start date", { t.startD }, { t.startD = it })); add(dateRow("End date", { t.endD }, { t.endD = it }))
                add(tv("State", 13f, P.sub), t = 8, b = 6)
                val fl = Flow(ctx)
                fun draw() { fl.removeAllViews(); listOf("Active", "Paused", "Completed").forEachIndexed { i, n -> fl.addView(chip(n, P.accent, t.state == i) { t.state = i; draw() }) } }
                draw(); add(fl, b = 6)
                add(labeled("Daily reminder", sw(t.remind) { t.remind = it }))
                val tl = tv("%02d:%02d".format(t.rh, t.rm), 14f, P.accent)
                add(labeled("Reminder time", tl.apply { setOnClickListener { timeDialog(t.rh, t.rm) { h, m -> t.rh = h; t.rm = m; text = "%02d:%02d".format(h, m) } } }))
                add(labeled("Status buttons in notification", sw(t.quick) { t.quick = it }))
                if (t0 != null) {
                    add(btn("Manage statuses", false) { statusManager(t.id) }, t = 8)
                    add(btn("Export this tracker (CSV)", false) { saveText("tracker_${t.name.replace(Regex("[^A-Za-z0-9]+"), "_")}_${stamp()}.csv", "text/csv", db.csv(t.id)) }, t = 8)
                }
            },
            onOk = {
                if (name.text.isBlank()) { toast("Enter a name"); false }
                else if (t.startD.isNotEmpty() && t.endD.isNotEmpty() && t.endD < t.startD) { toast("End date is before start date"); false }
                else { t.name = name.text.toString().trim(); db.saveTracker(t); if (t0 == null) db.addTemplate(t.id, kind); Notifs.update(ctx, t); refresh(); true }
            })
    }

    fun statusManager(tid: String) {
        lateinit var d: android.app.AlertDialog
        val box = vbox().apply { setPadding(dp(20), dp(8), dp(20), dp(8)) }
        db.statuses(tid).forEach { s ->
            val r = hbox(); r.setPadding(0, dp(10), 0, dp(10))
            r.add(View(ctx).apply { background = oval(s.color) }, dp(14), dp(14), r = 12); r.add(tv(s.name), 0, WRAP, wt = 1f); r.add(tv(CLS[s.cls], 13f, P.sub))
            r.setOnClickListener { d.dismiss(); editStatus(s, tid) }; box.add(r)
        }
        box.add(btn("Add status", false) { d.dismiss(); editStatus(null, tid) }, t = 8)
        box.add(tv("Tick = completed. Untick = not completed. Other = neither (holiday, leave...). Analytics use these classes, not the names.", 11f, P.sub), t = 10)
        d = dlg().setTitle("Statuses").setView(ScrollView(this).apply { addView(box) }).setPositiveButton("Done", null).create(); d.show()
    }
    fun editStatus(s0: Status?, tid: String) {
        val s = s0?.copy() ?: Status(uid(), tid, "", TICK, 0xFF2E9E5B.toInt()); val name = edit("Status name", s.name)
        form(if (s0 == null) "New status" else "Edit status", neutral = if (s0 != null) "Delete" else null,
            onNeutral = { confirm("Delete this status? Existing records keep showing its name.", "Delete") { db.deleteStatus(s.id); statusManager(tid) } },
            build = {
                add(name); add(tv("Classification", 13f, P.sub), t = 10, b = 6)
                val fl = Flow(ctx)
                fun draw() { fl.removeAllViews(); CLS.forEachIndexed { i, n -> fl.addView(chip(n, P.accent, s.cls == i) { s.cls = i; draw() }) } }
                draw(); add(fl); add(colorRow("Color", { s.color }, { s.color = it }))
            },
            onOk = { if (name.text.isBlank()) { toast("Enter a name"); false } else { s.name = name.text.toString().trim(); db.saveStatus(s); statusManager(tid); true } })
    }
}
